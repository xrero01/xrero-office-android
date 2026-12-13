#!/usr/bin/env python3
"""expect_fail.py - the verdict of an expect=fail proof run (build.yml / engine.yml dispatched with -f expect=fail).

A "fails-before" proof used to be a red run, i.e. one more failure e-mail to whoever started it, and nobody could tell
a planned red from a real one. Now the test jobs of such a run carry continue-on-error and this script decides: the run
is GREEN only when the tests fail exactly as announced, and RED when they pass or fail in any other way.

  expect_fail.py --workflow .github/workflows/build.yml --jobs jobs.json --artifacts DIR [--md verdict.md]
                 [--expect-failing 'rx1,rx2'] [--expect-reason 'rx']      (default: $EXPECT_FAILING, $EXPECT_REASON)

jobs.json = gh api repos/R/actions/runs/ID/attempts/N/jobs?per_page=100 of the run itself. DIR holds the downloaded
artifacts, one folder per artifact name (download-artifact `name:` into DIR/<name>, or `pattern:` into DIR).

PASS only if all of these hold:
 1. every expect_failing regex (re.search on fq.Class#method) matches at least one failed test;
 2. every matched failure's message / stack matches expect_reason (re.search; empty = any reason);
 3. no test outside expect_failing failed (a failure in a run that scripts/engine/run-engine-tests.sh quarantines - a
    known open defect, quarantine.txt "QUARANTINED FAIL (<why>): <name>" next to instrument-<name>.txt, which does not
    fail a normal run either - counts only when announced; otherwise the verdict lists it and does not count it);
 4. no test matching expect_failing passed in any leg (a skip is neutral);
 5. every failed step is a test-execution step on the allow-list (ALLOWED below; steps with step-level
    continue-on-error are ignored); a failure anywhere else - checkout, provenance, lint, assemble, download,
    upload, a job that did not run or was cancelled / timed out - means "failed differently": FAIL;
 6. an allowed test step that failed has at least one parsed test failure in its leg (otherwise it was an install
    failure, a crash outside a test or a timeout): FAIL;
 7. a failed Gradle step (kinds gradle-test, engine-combined) must have its Gradle log in the leg's artifacts
    (GRADLE_LOG, written by scripts/ui/gradle-retry.sh with GRADLE_RETRY_KEEP_LOG in a proof) and EVERY failure in
    it must be "Execution failed for task ':<module>:test<Variant>UnitTest'" with "There were failing tests", for a
    module whose parsed test results hold a failed test. A failed lint, compile, assemble, bundle or resolve task in
    ANY module, or a unit-test task that died without failing tests, means "failed differently": FAIL. (A Gradle step
    covers every module of settings.gradle.kts: the proof uploads every module's test results and reports.)
Parsed: JUnit XML (**/test-results/**/*.xml), `am instrument -r` output (instrument*.txt; *.system-crash.txt is
ignored - the repeat is authoritative; *.plannedkill.txt is ignored - a LifecycleKillTest run that reached the SIGKILL
its own test planned, as in scripts/ci/crash_guard.py; "Process crashed" is a failure of the test that was running),
plain `am instrument` output ("N) method(fq.Class)").
"""
import argparse
import glob
import json
import os
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import wflib  # noqa: E402

VERDICT_JOB = 'expect-verdict'
# the Gradle log a proof keeps (scripts/ui/gradle-retry.sh, GRADLE_RETRY_KEEP_LOG) and uploads with its reports
GRADLE_LOG = 'gradle-proof.log'
UNIT_TASK = re.compile(r'^:(?P<mod>.+):test[A-Za-z0-9]*UnitTest$')
GRADLE_TASK_FAILED = re.compile(r'^> Task (\S+) FAILED\s*$')
GRADLE_EXEC_FAILED = re.compile(r"^Execution failed for task '([^']+)'\.?\s*$")
# a line of quarantine.txt (scripts/engine/run-engine-tests.sh): the run instrument-<name>.txt next to it failed with a
# known open defect and does not gate the run (rule 3)
QUARANTINE = re.compile(r'^\s*QUARANTINED FAIL \(([^)]*)\): (\S+)\s*$')
# step name -> kind. test: a test run on an emulator; gradle-test: a Gradle test step over every module (rule 7);
# engine-combined: engine.yml's one Gradle step (tests + lint + APKs of every module), allowed only under rule 7 and
# when no lint report has an Error / Fatal and both APKs exist; leg-expected: a checker of a leg's outputs, allowed
# only in a leg that has an expected failure
ALLOWED = [
    (re.compile(r'^Unit \+ UI tests and screenshots \(every module\)$'), 'gradle-test'),
    (re.compile(r'^\S.* suite on the emulator$'), 'test'),
    (re.compile(r'^Engine spike on the emulator$'), 'test'),
    (re.compile(r'^Unit tests, lint, debug APK, androidTest APK, release bundle \(unsigned, R8\)$'), 'engine-combined'),
    (re.compile(r'^Independent check of the saved files'), 'leg-expected'),
    (re.compile(r'^Keyboard corpus gate'), 'leg-expected'),
]


class Leg:
    def __init__(self, job_id, job, name, combo, test_job):
        self.job_id, self.job, self.name, self.combo, self.test_job = job_id, job, name, combo, test_job
        self.api = None
        self.failed = {}      # test id -> reason text
        self.failed_mod = {}  # test id -> Gradle module dir (JUnit XML under <module>/build/test-results/), if any
        self.passed = set()
        self.skipped = set()
        self.notes = []       # leg-level parse notes (crash without a running test, ...)
        self.quarantined = {}  # test id -> (why, reason text): failed in a quarantined run, not counted unless announced
        self.dirs = []


def parse_junit(path, leg, module=None):
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError as e:
        leg.notes.append(f'unreadable JUnit XML {path}: {e}')
        return
    for tc in root.iter('testcase'):
        tid = f"{tc.get('classname', '')}#{tc.get('name', '')}"
        bad = tc.find('failure')
        if bad is None:
            bad = tc.find('error')
        if bad is not None:
            leg.failed[tid] = ((bad.get('message') or '') + '\n' + (bad.text or '')).strip()
            if module:
                leg.failed_mod[tid] = module
        elif tc.find('skipped') is not None:
            leg.skipped.add(tid)
        else:
            leg.passed.add(tid)


def parse_instrument_r(text, leg, src):
    cur, last_key, started = {}, None, None
    result = {}
    in_result = False
    for line in text.splitlines():
        if line.startswith('INSTRUMENTATION_STATUS: '):
            k, _, v = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            cur[k] = v
            last_key, in_result = k, False
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            try:
                code = int(line.split(':', 1)[1].strip())
            except ValueError:
                code = None
            tid = f"{cur.get('class')}#{cur.get('test')}" if cur.get('class') and cur.get('test') else None
            if tid:
                if code == 1:
                    started = tid
                else:
                    if code == 0:
                        leg.passed.add(tid)
                    elif code in (-1, -2):
                        leg.failed[tid] = cur.get('stack', '').strip()
                    elif code in (-3, -4):
                        leg.skipped.add(tid)
                    if started == tid:
                        started = None
            cur, last_key = {}, None
        elif line.startswith('INSTRUMENTATION_RESULT: '):
            k, _, v = line[len('INSTRUMENTATION_RESULT: '):].partition('=')
            result[k] = v
            last_key, in_result = k, True
        elif line.startswith('INSTRUMENTATION_'):
            result[line.split(':', 1)[0]] = line.split(':', 1)[-1].strip()
            last_key, in_result = None, False
        elif last_key is not None:
            if in_result:
                result[last_key] += '\n' + line
            else:
                cur[last_key] += '\n' + line
    crashed = 'Process crashed' in text or 'shortMsg' in result or 'INSTRUMENTATION_FAILED' in result \
        or 'INSTRUMENTATION_ABORTED' in result
    if crashed:
        why = (result.get('shortMsg') or result.get('INSTRUMENTATION_FAILED') or result.get('INSTRUMENTATION_ABORTED')
               or 'Process crashed').strip()
        if started:
            leg.failed[started] = f"{why}\n{result.get('longMsg', '')}".strip()
        else:
            leg.notes.append(f'{src}: {why} outside any test')


PLAIN_FAIL = re.compile(r'^(\d+)\) (.+?)\(([\w.$]+)\)\s*$')


def parse_instrument_plain(text, leg, src):
    cur, buf = None, []
    def flush():
        if cur:
            leg.failed[cur] = '\n'.join(buf).strip()
    for line in text.splitlines():
        mo = PLAIN_FAIL.match(line)
        if mo:
            flush()
            cur, buf = f'{mo.group(3)}#{mo.group(2)}', []
        elif line.startswith('FAILURES!!!') or line.startswith('Tests run:') or line.startswith('OK ('):
            flush()
            cur, buf = None, []
        elif cur:
            buf.append(line)
    flush()
    if re.search(r'Process crashed|INSTRUMENTATION_FAILED|shortMsg=', text):
        leg.notes.append(f'{src}: the instrumentation crashed (plain output names no running test)')


def quarantined_runs(d):
    """{normalized path of instrument-<name>.txt: why} for every run a quarantine.txt under d names (rule 3)."""
    out = {}
    for q in glob.glob(os.path.join(d, '**', 'quarantine.txt'), recursive=True):
        for line in pathlib.Path(q).read_text(encoding='utf-8', errors='replace').splitlines():
            mo = QUARANTINE.match(line)
            if mo:
                out[os.path.normpath(os.path.join(os.path.dirname(q), f'instrument-{mo.group(2)}.txt'))] = mo.group(1)
    return out


def parse_leg_dir(d, leg):
    for p in sorted(glob.glob(os.path.join(d, '**', 'test-results', '**', '*.xml'), recursive=True)):
        rel = os.path.relpath(p, d).replace(os.sep, '/')
        parse_junit(p, leg, rel.split('/build/test-results/')[0] if '/build/test-results/' in rel else None)
    quarantine = quarantined_runs(d)
    for p in sorted(glob.glob(os.path.join(d, '**', 'instrument*.txt'), recursive=True)):
        # a system crash's first output (the repeat is authoritative); a run that ended in its own test's planned
        # SIGKILL (LifecycleKillTest phase 1: "Process crashed." by design, crash_guard.py skips it too)
        if p.endswith('.system-crash.txt') or p.endswith('.plannedkill.txt'):
            continue
        text = pathlib.Path(p).read_text(encoding='utf-8', errors='replace')
        why = quarantine.get(os.path.normpath(p))
        into = leg if why is None else Leg(leg.job_id, leg.job, leg.name, leg.combo, leg.test_job)
        if 'INSTRUMENTATION_STATUS' in text:
            parse_instrument_r(text, into, p)
        else:
            parse_instrument_plain(text, into, p)
        if why is not None:
            leg.passed |= into.passed
            leg.skipped |= into.skipped
            leg.notes += into.notes
            for t, r in into.failed.items():
                leg.quarantined[t] = (why, r)


def gradle_failures(dirs):
    """None when the leg's artifacts hold no Gradle log (GRADLE_LOG); else [(headline, detail, task or None)]: every
    "* What went wrong:" block of every Gradle invocation in the log, every "> Task :x FAILED" line that has no block,
    and a BUILD FAILED with neither."""
    logs = []
    for d in dirs:
        logs += glob.glob(os.path.join(d, '**', GRADLE_LOG), recursive=True)
    if not logs:
        return None
    out = []
    for p in sorted(set(logs)):
        lines = pathlib.Path(p).read_text(encoding='utf-8', errors='replace').splitlines()
        failed_tasks, blocks = set(), []
        for i, line in enumerate(lines):
            mo = GRADLE_TASK_FAILED.match(line)
            if mo:
                failed_tasks.add(mo.group(1))
            if line.strip() == '* What went wrong:':
                head = lines[i + 1].strip() if i + 1 < len(lines) else ''
                detail, k = [], i + 2
                while k < len(lines) and not lines[k].startswith('* ') and not lines[k].startswith('====='):
                    detail.append(lines[k])
                    k += 1
                mt = GRADLE_EXEC_FAILED.match(head)
                blocks.append((head, '\n'.join(detail).strip(), mt.group(1) if mt else None))
        named = {b[2] for b in blocks if b[2]}
        for t in sorted(failed_tasks - named):
            blocks.append((f'> Task {t} FAILED (no failure summary in the log)', '', None))
        if not blocks and any(ln.startswith('BUILD FAILED') for ln in lines):
            blocks.append(('BUILD FAILED without a parsed reason', '', None))
        out += blocks
    return out


def gradle_problems(leg, step):
    """Rule 7 for a failed Gradle step of this leg: [] when every Gradle failure is a unit-test task of a module with a
    parsed failed test (rule 3 then decides whether those failures were announced)."""
    gf = gradle_failures(leg.dirs)
    if gf is None:
        return [f"{leg.name}: step '{step}' failed and its Gradle log ({GRADLE_LOG}) is not in the artifacts: which "
                f"tasks of which modules failed is unknown"]
    out = []
    for head, detail, task in gf:
        mo = UNIT_TASK.match(task or '')
        if not mo:
            out.append(f"{leg.name}: Gradle: {head} {detail[:160]!r} - not a unit-test task: failed differently")
        elif 'There were failing tests' not in detail:
            out.append(f"{leg.name}: Gradle: {head} {detail[:160]!r} - the test task failed without failing tests "
                       f"(test JVM crash, timeout): failed differently")
        else:
            mod = mo.group('mod').replace(':', '/')
            if mod not in set(leg.failed_mod.values()):
                out.append(f"{leg.name}: Gradle: {task} failed, but no failed test of module '{mod}' was parsed from "
                           f"its test results (not uploaded or unreadable)")
    return out


def lint_clean(dirs):
    """(clean?, detail) - every lint-results*.xml of the leg has no Error / Fatal issue; False when none exists."""
    found = []
    for d in dirs:
        found += glob.glob(os.path.join(d, '**', 'lint-results*.xml'), recursive=True)
    if not found:
        return False, 'no lint report (lint-results*.xml) in the leg\'s artifacts'
    for p in found:
        try:
            root = ET.parse(p).getroot()
        except ET.ParseError as e:
            return False, f'unreadable lint report {p}: {e}'
        bad = [i.get('id') for i in root.iter('issue') if i.get('severity') in ('Error', 'Fatal')]
        if bad:
            return False, f'lint errors in {os.path.basename(p)}: {sorted(set(bad))[:10]}'
    return True, f'{len(found)} lint report(s), no Error / Fatal'


def apks_present(dirs):
    names = set()
    for d in dirs:
        names |= {os.path.basename(p) for p in glob.glob(os.path.join(d, '**', '*.apk'), recursive=True)}
    missing = [n for n in ('app-debug.apk', 'app-debug-androidTest.apk') if n not in names]
    return (not missing), (f'missing {missing}' if missing else 'app-debug.apk + app-debug-androidTest.apk present')


def coe_steps(job, combo):
    """Names of the job's steps with step-level continue-on-error: true (their failures are ignored)."""
    out = set()
    for s in job.get('steps') or []:
        if s.get('continue-on-error') is True and s.get('name'):
            out.add(wflib.expand(str(s['name']), combo or {}))
    return out


def is_test_job(job):
    coe = str(job.get('continue-on-error', ''))
    return 'expect' in coe


def build_legs(wf, jobs_api):
    legs = []
    for jid, job in (wf.get('jobs') or {}).items():
        if wflib.is_call(job) or jid == VERDICT_JOB:
            continue
        for name, combo in wflib.leg_names(jid, job):
            legs.append(Leg(jid, job, name, combo, is_test_job(job)))
    api_jobs = [j for j in jobs_api if not (j.get('name') or '').startswith('Expected-fail verdict')]
    used = set()
    for leg in legs:
        rx = wflib.name_regex(leg.name)
        for j in api_jobs:
            if j['id'] not in used and rx.match(j.get('name') or ''):
                leg.api = j
                used.add(j['id'])
                break
    extra = [j for j in api_jobs if j['id'] not in used]
    return legs, extra


def verdict(wf, jobs_api, art_root, expect_failing, expect_reason):
    problems, lines = [], []
    rxs = [r.strip() for r in (expect_failing or '').split(',') if r.strip()]
    if not rxs:
        problems.append('expect_failing is empty: a proof must name the tests it expects to fail')
    try:
        pats = [re.compile(r) for r in rxs]
        reason = re.compile(expect_reason, re.S) if expect_reason else None
    except re.error as e:
        return False, [f'invalid regex: {e}'], []
    legs, extra = build_legs(wf, jobs_api)
    for j in extra:
        if j.get('conclusion') not in ('success', 'skipped', None):
            problems.append(f"job '{j.get('name')}' ({j.get('conclusion')}) is not in the workflow file")
    for leg in legs:
        for n in wflib.uploads(leg.job, leg.combo):
            d = os.path.join(art_root, n)
            if os.path.isdir(d):
                leg.dirs.append(d)
                parse_leg_dir(d, leg)
    expected_hit = {r.pattern: [] for r in pats}
    for leg in legs:
        # rule 3: a failure of a quarantined run counts only when announced (a proof of that very defect)
        for t in [t for t in leg.quarantined if any(p.search(t) for p in pats)]:
            leg.failed[t] = leg.quarantined.pop(t)[1]
        leg.expected = [t for t in leg.failed if any(p.search(t) for p in pats)]
        for t in leg.expected:
            for p in pats:
                if p.search(t):
                    expected_hit[p.pattern].append((leg.name, t))
    # 1
    for r, hits in expected_hit.items():
        if not hits:
            problems.append(f"expected failure '{r}' did not fail in any leg")
    for leg in legs:
        # 2
        if reason:
            for t in leg.expected:
                if not reason.search(leg.failed[t]):
                    problems.append(f"{leg.name}: {t} failed for another reason (expect_reason '{reason.pattern}' not in: {leg.failed[t][:300]!r})")
        # 3
        for t in leg.failed:
            if t not in leg.expected:
                problems.append(f'{leg.name}: {t} failed but was not announced: {leg.failed[t][:200]!r}')
        # 4
        for t in leg.passed:
            if any(p.search(t) for p in pats):
                problems.append(f'{leg.name}: {t} matches expect_failing but PASSED')
        # 5 + 6
        j = leg.api
        if j is None:
            problems.append(f'{leg.name}: no such job in this run (it did not run)')
            continue
        concl = j.get('conclusion')
        if concl in ('cancelled', 'skipped') or j.get('status') != 'completed':
            problems.append(f'{leg.name}: job {concl or j.get("status")} - it did not run to the end')
        ignore = coe_steps(leg.job, leg.combo)
        failed_steps = [s for s in j.get('steps') or [] if s.get('conclusion') in ('failure', 'cancelled', 'timed_out')
                        and s.get('name') not in ignore]
        if concl == 'failure' and not failed_steps:
            problems.append(f'{leg.name}: job failed without a failed step (timeout or lost runner)')
        for s in failed_steps:
            name = s.get('name') or ''
            kind = next((k for rx, k in ALLOWED if rx.match(name)), None)
            if s.get('conclusion') != 'failure':
                problems.append(f"{leg.name}: step '{name}' {s.get('conclusion')} (timeout / cancel = failed differently)")
                continue
            if not leg.test_job or kind is None:
                problems.append(f"{leg.name}: step '{name}' failed - not a test step: failed differently")
                continue
            if kind == 'leg-expected':
                if not leg.expected:
                    problems.append(f"{leg.name}: step '{name}' failed in a leg with no expected failure")
                continue
            if kind in ('gradle-test', 'engine-combined'):
                problems += gradle_problems(leg, name)
            if kind == 'engine-combined':
                ok, why = lint_clean(leg.dirs)
                ok2, why2 = apks_present(leg.dirs)
                if not (ok and ok2):
                    problems.append(f"{leg.name}: step '{name}' failed and its build is not intact ({why}; {why2})")
            if not leg.failed:
                problems.append(f"{leg.name}: step '{name}' failed but no test failure was parsed in this leg "
                                f"(install failure, crash outside a test or timeout){': ' + '; '.join(leg.notes) if leg.notes else ''}")
        lines.append((leg, failed_steps))
    return (not problems), problems, lines


def markdown(ok, problems, lines, expect_failing, expect_reason):
    out = [f"### Expected-fail proof: {'PASS - the announced tests failed, nothing else did' if ok else 'FAIL'}", '',
           f'expect_failing `{expect_failing}`, expect_reason `{expect_reason or "(any)"}`', '',
           '| leg | job | failed steps | failed tests (expected marked *) | passed | skipped |', '|---|---|---|---|---|---|']
    for leg, steps in lines:
        ft = ', '.join(('*' if t in leg.expected else '') + t for t in sorted(leg.failed)) or '-'
        st = ', '.join(s.get('name', '') for s in steps) or '-'
        out.append(f"| {leg.name} | {(leg.api or {}).get('conclusion', 'missing')} | {st} | {ft[:600]} | {len(leg.passed)} | {len(leg.skipped)} |")
    q = [f'- {leg.name}: {t} ({why}): {r[:200]!r}' for leg, _s in lines for t, (why, r) in sorted(leg.quarantined.items())]
    if q:
        out += ['', '**Quarantined, not counted** (failed in a run scripts/engine/run-engine-tests.sh quarantines; a '
                'normal run does not fail on it either):', ''] + q
    if problems:
        out += ['', '**Why not:**', ''] + [f'- {p}' for p in problems]
    return '\n'.join(out) + '\n'


def main(argv=None):
    ap = argparse.ArgumentParser(description='verdict of an expect=fail proof run')
    ap.add_argument('--workflow', required=True)
    ap.add_argument('--jobs', required=True, help='jobs API JSON of this run attempt')
    ap.add_argument('--artifacts', required=True)
    ap.add_argument('--md')
    ap.add_argument('--expect-failing', default=os.environ.get('EXPECT_FAILING', ''))
    ap.add_argument('--expect-reason', default=os.environ.get('EXPECT_REASON', ''))
    a = ap.parse_args(argv)
    wf = wflib.load(pathlib.Path(a.workflow).read_text(encoding='utf-8'))
    jobs = json.loads(pathlib.Path(a.jobs).read_text(encoding='utf-8'))
    jobs = jobs.get('jobs', jobs) if isinstance(jobs, dict) else jobs
    ok, problems, lines = verdict(wf, jobs, a.artifacts, a.expect_failing, a.expect_reason)
    md = markdown(ok, problems, lines, a.expect_failing, a.expect_reason)
    print(md)
    if a.md:
        pathlib.Path(a.md).write_text(md, encoding='utf-8')
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
