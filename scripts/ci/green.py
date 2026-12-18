#!/usr/bin/env python3
"""green.py <sha> [--modules all|m1,m2] [--allow-gate-only] [--json f] [--repo owner/name]

Is this exact commit green? The one answer integrators, suite runners and agents should use instead of reading run
lists by hand (docs/qa/CI-NOTIFICATIONS.md). Read-only: 1 call for the runs of the commit
(repos/R/actions/runs?head_sha=<sha>&per_page=100) + 1 call per candidate run for the jobs of its LATEST attempt
(repos/R/actions/runs/ID/attempts/N/jobs?per_page=30, up to 20 pages). The workflow files are read at <sha> with `git show`
(the contents API when the commit is not in the local clone).

Targets: build itself + every module (build.yml's modules job, env ALL, at that sha; for a commit from before the
umbrella layout: every workflow whose push could fire on main). A target is GREEN only if some run on that sha -
a build.yml run (push, or a dispatch whose jobs include the module: "<module> / <job>") or a standalone <module>.yml
run (push or dispatch) - has ALL its expected legs (job names with the matrix expanded from the workflow file at
that sha), every leg concluded success in the latest attempt, none of the target's jobs concluded failure (job-level
continue-on-error), its expect-verdict job is absent or skipped and the run title does not say EXPECTED-FAIL.
Pull-request runs are never evidence (they test a merge commit, not <sha>).
Jobs run only on request (`if:` on inputs.claims, the claims jobs of qa-gates-selftest) are not legs; a failed one
on the run still makes the target RED.
Not green: RED (a leg failed / is missing), NOT-CALLED (the call job was skipped), PARTIAL (webview-gate run with
[gate-only]: its scan / chromium / verdict jobs skipped; accepted with --allow-gate-only), NO-EVIDENCE (no run, no
jobs). The evidence (run id, attempt, event, every job id and name relied on) is printed.

Red elsewhere (repair round 3): "some run is green" must not hide a red run of the same workflows on the same sha
(8ff1db6: green.py said GREEN from an integrate/repair-r4-2 push while main's own push run 49145293818 had three red
legs, one of them the product defect F-041). Every other completed push / dispatch run of build.yml or of a target
module's workflow on the sha (every attempt; expected-fail proofs left out) is read, and each of its failed or
timed-out jobs is listed with its run id, attempt and job id. Each is classified INFRA only by an explicit rule
(INFRA_RULES, matched on the job's log): runner I/O errors, an emulator that never booted, HTTP 429, a dialog of
another app ('Application Not Responding: <not com.xrero.office>'), or a harness 'xr-infra:' line. Anything else is
UNCLASSIFIED.
Exit: 0 = build and every requested module GREEN and no unclassified red leg on the sha; 3 = GREEN-WITH-RED (green
evidence exists, but some other run on the sha has an unclassified red leg: quote those runs in the hand-off); 1 = not
green.
"""
import argparse
import base64
import json
import os
import pathlib
import re
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import wflib  # noqa: E402

UMBRELLA = '.github/workflows/build.yml'
VERDICT_JOB = 'expect-verdict'
RANK = {'GREEN': 5, 'PARTIAL': 4, 'RED': 3, 'NOT-CALLED': 2, 'NO-EVIDENCE': 1}
RED_CONCLUSIONS = ('failure', 'timed_out')
# (name, regex on the failed job's log): the only ways a red leg is called infrastructure, never a product failure
INFRA_RULES = [
    ('runner I/O error', re.compile(r'Input/output error|System\.IO\.IOException|No space left on device'
                                    r'|The runner has received a shutdown signal|lost communication with the server')),
    ('emulator never booted', re.compile(r'could not connect to TCP port 5554|Timeout waiting for emulator to boot'
                                         r'|emulator did not boot')),
    # the emulator's system_server died under the instrumentation (build 49155608465, ui / API 29, job 151216225328)
    ('emulator system crashed', re.compile(r'INSTRUMENTATION_ABORTED: System has crashed')),
    ('HTTP 429', re.compile(r'429 Too Many Requests|status code 429')),
    ('dialog of another app', re.compile(r'Application Not Responding: (?!com\.xrero\.office\b)[\w.]+')),
    ('harness infra line', re.compile(r'^(?:\S+\s)?xr-infra: ', re.M)),
]


# a 429 that gradle-retry.sh got past does not excuse a test that failed afterwards
TEST_FAILED = re.compile(r'tests completed, \d+ failed|There were failing tests|FAILURES!!!|INSTRUMENTATION_CODE: -1\b'
                         r'|INSTRUMENTATION_STATUS_CODE: -2\b')


def classify(log):
    """the INFRA rule that matches a failed job's log, or None (UNCLASSIFIED)."""
    for name, rx in INFRA_RULES:
        if rx.search(log or ''):
            if name == 'HTTP 429' and TEST_FAILED.search(log):
                continue
            return name
    return None


class GitHub:
    """gh api + git show; replaced by a fake in scripts/ci/tests/test_green.py."""

    def __init__(self, repo):
        self.repo = repo
        self.calls = 0

    def api(self, path):
        self.calls += 1
        out = subprocess.run(['gh', 'api', path], capture_output=True, text=True, encoding='utf-8')
        if out.returncode != 0:
            raise RuntimeError(f'gh api {path}: {out.stderr.strip()}')
        return json.loads(out.stdout)

    def job_log(self, job_id):
        self.calls += 1
        out = subprocess.run(['gh', 'api', f'repos/{self.repo}/actions/jobs/{job_id}/logs'], capture_output=True,
                             text=True, encoding='utf-8', errors='replace')
        return out.stdout if out.returncode == 0 else ''

    def read(self, sha, path):
        out = subprocess.run(['git', 'show', f'{sha}:{path}'], capture_output=True, text=True, encoding='utf-8')
        if out.returncode == 0:
            return out.stdout
        try:
            d = self.api(f'repos/{self.repo}/contents/{path}?ref={sha}')
        except RuntimeError:
            return None
        return base64.b64decode(d['content']).decode('utf-8')

    def listdir(self, sha, path):
        out = subprocess.run(['git', 'ls-tree', '--name-only', f'{sha}:{path}'], capture_output=True, text=True)
        if out.returncode == 0:
            return [n for n in out.stdout.split() if n]
        d = self.api(f'repos/{self.repo}/contents/{path}?ref={sha}')
        return [e['name'] for e in d]


ON_DEMAND = 'inputs.claims'


def expected_legs(wf, prefix, allow_gate_only=False, gate_only=False):
    """[(name, job_id, may_skip)] - every leg of the workflow (call jobs and expect-verdict left out)."""
    legs = []
    for jid, job in (wf.get('jobs') or {}).items():
        if wflib.is_call(job) or jid == VERDICT_JOB:
            continue
        cond = str(job.get('if', ''))
        # an on-demand job (qa-gates-selftest's claims jobs: workflow_dispatch input claims=true) is not a leg of a
        # normal run; when it does run and fails, it is still a failed job of the target (RED below)
        if ON_DEMAND in cond and '!' + ON_DEMAND not in cond:
            continue
        gate_job = '[gate-only]' in cond
        for name, _c in wflib.leg_names(jid, job, prefix):
            legs.append((name, jid, gate_job and gate_only))
    return legs


def evaluate(run, jobs, wf, prefix, allow_gate_only):
    """(status, detail, relied jobs) of one target in one run."""
    title = run.get('display_title') or ''
    if 'EXPECTED-FAIL' in title:
        return 'NO-EVIDENCE', f'run {run["id"]} is an expected-fail proof ({title!r})', []
    if prefix:
        mine = [j for j in jobs if (j.get('name') or '').startswith(prefix)]
    else:
        # build's own jobs: everything except the jobs of the modules it called ("<stem> / <job>")
        stems = [jid for jid, job in (wf.get('jobs') or {}).items() if wflib.is_call(job)]
        mine = [j for j in jobs if not any((j.get('name') or '').startswith(f'{s} / ') for s in stems)]
    if prefix:
        stem = prefix[:-3]
        call = [j for j in jobs if j.get('name') == stem]
        if not mine:
            if call and call[0].get('conclusion') == 'skipped':
                return 'NOT-CALLED', f'run {run["id"]}: call job {stem!r} was skipped (not in this run\'s modules)', call
            return 'NO-EVIDENCE', f'run {run["id"]}: no {stem} jobs', []
    if not mine:
        return 'NO-EVIDENCE', f'run {run["id"]}: no jobs', []
    gate_only = '[gate-only]' in (run.get('head_commit') or {}).get('message', '') and run.get('event') == 'push'
    legs = expected_legs(wf, prefix, allow_gate_only, gate_only)
    relied, missing, bad, partial = [], [], [], []
    used = set()
    for name, jid, may_skip in legs:
        rx = wflib.name_regex(name)
        hit = next((j for j in mine if j['id'] not in used and rx.match(j.get('name') or '')), None)
        if hit is None:
            missing.append(name)
            continue
        used.add(hit['id'])
        relied.append(hit)
        if hit.get('conclusion') == 'success':
            continue
        if may_skip and hit.get('conclusion') == 'skipped':
            partial.append(name)
            continue
        bad.append(f"{name}: {hit.get('conclusion') or hit.get('status')}")
    for j in mine:
        if j['id'] in used:
            continue
        nm = j.get('name') or ''
        if nm.endswith('Expected-fail verdict'):
            if j.get('conclusion') not in ('skipped', None):
                bad.append(f"{nm}: {j.get('conclusion')} (an expected-fail proof is not evidence)")
        elif j.get('conclusion') == 'failure':
            bad.append(f'{nm}: failure (job outside the expected legs)')
    if missing or bad:
        return 'RED', '; '.join(([f'missing legs {missing}'] if missing else []) + bad), relied
    if partial:
        if allow_gate_only:
            return 'GREEN', f'[gate-only] run, skipped by design: {partial}', relied
        return 'PARTIAL', f'[gate-only] run: {partial} skipped (use --allow-gate-only to accept)', relied
    return 'GREEN', f'{len(relied)} legs success', relied


def module_files_old_layout(gh, sha):
    out = []
    for n in gh.listdir(sha, '.github/workflows'):
        if not n.endswith(('.yml', '.yaml')) or n in ('build.yml', 'store-graphics.yml'):
            continue
        wf = wflib.load(gh.read(sha, f'.github/workflows/{n}') or '')
        push = wflib.triggers(wf).get('push', 'absent')
        if push != 'absent' and wflib.branch_selected(push or {}, 'main'):
            out.append(pathlib.Path(n).stem)
    return out


def check(gh, sha, modules_arg=None, allow_gate_only=False):
    build_text = gh.read(sha, UMBRELLA)
    if build_text is None:
        return False, {'sha': sha, 'error': f'no {UMBRELLA} at {sha}'}
    build = wflib.load(build_text)
    umbrella = 'modules' in (build.get('jobs') or {})
    all_list = str(((build['jobs'].get('modules') or {}).get('env') or {}).get('ALL') or '').split() if umbrella \
        else module_files_old_layout(gh, sha)
    if modules_arg in (None, '', 'all'):
        mods = all_list
    else:
        mods = [m.strip() for m in modules_arg.split(',') if m.strip()]
        known = all_list if umbrella else [pathlib.Path(n).stem for n in gh.listdir(sha, '.github/workflows')]
        unknown = [m for m in mods if m not in known]
        if unknown:
            return False, {'sha': sha, 'error': f'unknown module(s) {unknown}; at this sha: {all_list}'}
    data = gh.api(f'repos/{gh.repo}/actions/runs?head_sha={sha}&per_page=100')
    runs = list(data.get('workflow_runs') or [])
    page = 1
    while len(runs) < int(data.get('total_count') or 0) and page < 10:
        page += 1
        more = gh.api(f'repos/{gh.repo}/actions/runs?head_sha={sha}&per_page=100&page={page}').get('workflow_runs') or []
        if not more:
            break
        runs += more
    runs = [r for r in runs if r.get('event') in ('push', 'workflow_dispatch') and r.get('status') == 'completed']
    runs.sort(key=lambda r: r.get('created_at') or '', reverse=True)
    jobs_cache = {}

    def jobs_of(r, attempt=None):
        key = (r['id'], attempt or r.get('run_attempt') or 1)
        if key not in jobs_cache:
            base = f"repos/{gh.repo}/actions/runs/{r['id']}/attempts/{key[1]}/jobs?per_page=30"
            d = gh.api(base)
            js = list(d.get('jobs') or [])
            p = 1
            while len(js) < int(d.get('total_count') or 0) and p < 20:
                p += 1
                js += gh.api(base + f'&page={p}').get('jobs') or []
            jobs_cache[key] = js
        return jobs_cache[key]

    def wf_path(r):
        return (r.get('path') or '').split('@')[0]

    targets = [('build', UMBRELLA, '')] + [(m, f'.github/workflows/{m}.yml', f'{m} / ') for m in mods]
    report = {'sha': sha, 'layout': 'umbrella' if umbrella else 'per-workflow (before the umbrella)',
              'modules': mods, 'targets': {}}
    docs = {}
    for name, path, prefix in targets:
        if path not in docs:
            text = gh.read(sha, path)
            docs[path] = wflib.load(text) if text else None
        wf = docs[path]
        best = ('NO-EVIDENCE', 'no run on this commit', None, [])
        if wf is None:
            best = ('NO-EVIDENCE', f'{path} does not exist at {sha}', None, [])
        else:
            cands = []
            if name == 'build':
                cands = [(r, '') for r in runs if wf_path(r) == UMBRELLA]
            else:
                cands = [(r, prefix) for r in runs if wf_path(r) == UMBRELLA and umbrella] + \
                        [(r, '') for r in runs if wf_path(r) == path]
            for r, pfx in cands:
                st, detail, relied = evaluate(r, jobs_of(r), wf, pfx, allow_gate_only)
                if RANK[st] > RANK[best[0]] or best[2] is None:
                    best = (st, detail, r, relied)
                if st == 'GREEN':
                    break
        st, detail, r, relied = best
        report['targets'][name] = {
            'status': st, 'detail': detail,
            'run': None if r is None else {'id': r['id'], 'workflow': r.get('name'), 'event': r.get('event'),
                                           'attempt': r.get('run_attempt'), 'branch': r.get('head_branch'),
                                           'title': r.get('display_title')},
            'jobs': [{'id': j['id'], 'name': j.get('name'), 'conclusion': j.get('conclusion')} for j in relied],
        }
    # red elsewhere: every failed / timed-out job of every other run of these workflows on the sha, every attempt
    paths = {UMBRELLA} | {p for _n, p, _x in targets}
    red = []
    for r in runs:
        if wf_path(r) not in paths or 'EXPECTED-FAIL' in (r.get('display_title') or ''):
            continue
        for att in range(1, int(r.get('run_attempt') or 1) + 1):
            for j in jobs_of(r, att):
                if j.get('conclusion') not in RED_CONCLUSIONS or (j.get('name') or '').endswith('Expected-fail verdict'):
                    continue
                rule = classify(gh.job_log(j['id']))
                red.append({'run': r['id'], 'attempt': att, 'event': r.get('event'), 'branch': r.get('head_branch'),
                            'job': j['id'], 'name': j.get('name'), 'conclusion': j.get('conclusion'),
                            'class': f'INFRA ({rule})' if rule else 'UNCLASSIFIED'})
    report['red_elsewhere'] = red
    report['api_calls'] = gh.calls
    green_all = all(t['status'] == 'GREEN' for t in report['targets'].values())
    unclassified = [x for x in red if x['class'] == 'UNCLASSIFIED']
    report['state'] = ('GREEN-WITH-RED' if unclassified else 'GREEN') if green_all else 'NOT-GREEN'
    report['green'] = report['state'] == 'GREEN'
    return report['green'], report


def print_report(rep):
    if 'error' in rep:
        print(f"green.py {rep['sha']}: ERROR {rep['error']}")
        return
    print(f"green.py {rep['sha']} ({rep['layout']}; modules: {' '.join(rep['modules']) or '-'})")
    for name, t in rep['targets'].items():
        r = t['run']
        where = f"run {r['id']} ({r['workflow']}, {r['event']}, attempt {r['attempt']}, {r['branch']})" if r else 'no run'
        print(f"  {t['status']:<11} {name:<18} {where}: {t['detail']}")
        for j in t['jobs']:
            print(f"      job {j['id']} {j['conclusion']:<8} {j['name']}")
    if rep['red_elsewhere']:
        print('  red legs in other runs on this sha (quote them in the hand-off):')
        for x in rep['red_elsewhere']:
            print(f"      {x['class']:<34} run {x['run']} attempt {x['attempt']} ({x['event']}, {x['branch']}) "
                  f"job {x['job']} {x['conclusion']}: {x['name']}")
    verdict = {'GREEN': 'GREEN - build and every module', 'NOT-GREEN': 'NOT GREEN',
               'GREEN-WITH-RED': 'GREEN-WITH-RED - green evidence, but unclassified red legs in other runs on this sha'}
    print(f"green.py: {verdict[rep['state']]} on {rep['sha']} ({rep['api_calls']} API calls)")


def main(argv=None):
    ap = argparse.ArgumentParser(description='is this exact commit green?')
    ap.add_argument('sha')
    ap.add_argument('--modules', help='all (default) or a comma list')
    ap.add_argument('--allow-gate-only', action='store_true')
    ap.add_argument('--json')
    ap.add_argument('--repo', default=os.environ.get('GITHUB_REPOSITORY') or 'xrero01/xrero-office-android')
    a = ap.parse_args(argv)
    sha = a.sha
    full = subprocess.run(['git', 'rev-parse', '--verify', '--quiet', f'{sha}^{{commit}}'], capture_output=True, text=True)
    if full.returncode == 0:
        sha = full.stdout.strip()
    gh = GitHub(a.repo)
    ok, rep = check(gh, sha, a.modules, a.allow_gate_only)
    print_report(rep)
    if a.json:
        pathlib.Path(a.json).write_text(json.dumps(rep, indent=1), encoding='utf-8')
    if 'error' in rep:
        return 1
    return {'GREEN': 0, 'GREEN-WITH-RED': 3}.get(rep['state'], 1)


if __name__ == '__main__':
    sys.exit(main())
