#!/usr/bin/env python3
"""check_triggers.py [--dir .github/workflows] - keeps "one push = one run" true (docs/qa/CI-NOTIFICATIONS.md).

GitHub e-mails the person who started a run when it fails. A push to main / integrate/** used to start up to 11 runs
(build + every module workflow with a matching path), so one bad push could send 11 e-mails. Now build.yml is the only
workflow that runs on such a push; it calls every module workflow inside the same run. This check (job ci-hygiene of
build.yml, every event) fails the build when a change would bring the fan-out back or silently drop coverage.

Every workflow file must be in one class:
  umbrella        build.yml - triggers exactly push [main, integrate/**] + pull_request + workflow_dispatch(inputs below)
  module          has workflow_call (called by build.yml) + workflow_dispatch, NO push; its concurrency group contains
                  github.run_id (a called copy must never share a group with build-<ref> or with a dispatch)
  dispatch-only   DISPATCH_ONLY below: heavy suites started by hand (workflow_dispatch only)
  store-graphics  store-graphics.yml: push [main] + pull_request, both only for store/graphics/** (its own gate tests
                  assert this workflow's path, so it cannot be called)
ERRORS (exit 1): a class rule broken; build.yml's call jobs, its modules ALL list and the set of workflow_call files
differ; a call job with a name: or an id that is not the file stem; pull_request_target anywhere; a pull_request trigger
outside PR_PATHS_ALLOW (paths required); a push that can fire on main or integrate/** outside build.yml (store-graphics
excepted); a workflow in no class; two jobs of one build run uploading the same artifact name; a workflow with an
`expect` dispatch input (expect=fail proofs) without the step GUARD_STEP, or with a continue-on-error / expect-verdict
condition on inputs.expect that does not exclude main and integrate/** (a proof there would be a green run with failed
tests on a commit integrators check).
WARNINGS (exit 0): a push limited to other named branches (e.g. fix/* while the branch is not merged), schedule,
workflow_run.
"""
import argparse
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import wflib  # noqa: E402

UMBRELLA = 'build.yml'
STORE_GRAPHICS = 'store-graphics.yml'
STORE_PATHS = {'store/graphics/**', '.github/workflows/store-graphics.yml'}
DISPATCH_ONLY = {
    'matrix.yml': 'device + keyboard matrix, 18 emulators, about an hour',
    'stress.yml': 'stress suites, hours of emulator time',
    'real-user.yml': 'the 200-page real-user flow on two emulators',
    'perf.yml': 'macrobenchmarks + baseline profile (four emulator rows)',
    'web-roundtrip.yml': 'golden corpus round trip in Chromium',
    'release.yml': 'builds and (pre-)releases the bundle; started by hand from main only',
    'perf-fix.yml': "fix/perf's own before/after proof (PRE-FIX vs HEAD of that branch); dispatch only since it reached main",
    'store-shots.yml': 'the Play store screenshots: the ciRelease build on three emulators (phone, 7" and 10" tablet)',
}
PR_PATHS_ALLOW = {'store-graphics.yml', 'rtl-tables.yml'}
BUILD_PUSH = {'branches': ['main', 'integrate/**']}
BUILD_INPUTS = {
    'modules': {'type': 'string', 'default': ''},
    'expect': {'type': 'choice', 'default': 'pass', 'options': ['pass', 'fail']},
    'expect_failing': {'type': 'string', 'default': ''},
    'expect_reason': {'type': 'string', 'default': ''},
}
PROBE = ('main', 'integrate/x')
# expect=fail proofs (scripts/ci/expect_fail.py) are refused on main and integrate/**
GUARD_STEP = 'Refuse expect=fail on main and integrate/**'
REF_CONDITIONS = ("github.ref != 'refs/heads/main'", "!startsWith(github.ref, 'refs/heads/integrate/')")
RECIPE = """  How to fix (docs/qa/CI-NOTIFICATIONS.md, "Adding or changing a workflow"):
    1. a workflow that should run on every push to main / integrate/**: replace its `push:` with `workflow_call:`
       (keep workflow_dispatch and its inputs as they are);
    2. give it the module concurrency group:
       group: ${{ github.workflow == '<name>' && format('<prefix>-{0}', github.ref) || format('<prefix>-{0}-in-{1}-{2}', github.ref, github.workflow, github.run_id) }}
    3. add <stem> to ALL in build.yml's `modules` job and the call job
       `<stem>: {needs: modules, if: contains(needs.modules.outputs.list, ' <stem> '), uses: ./.github/workflows/<stem>.yml}`
       (no name:, id = file stem);
    4. a `pull_request: paths:` trigger may stay only when the file is listed in PR_PATHS_ALLOW (scripts/ci/check_triggers.py);
    5. a heavy harness started by hand goes into DISPATCH_ONLY (scripts/ci/check_triggers.py) with the reason.
    scripts/ci/tests need no edits for steps 1-5: they read ALL, the job names and the matrix legs from the workflow
    files. Then run: python3 scripts/ci/check_triggers.py && python3 -m unittest discover -s scripts/ci/tests"""


class Report:
    def __init__(self):
        self.errors, self.warnings = [], []

    def error(self, f, msg):
        self.errors.append(f'{f}: {msg}')

    def warn(self, f, msg):
        self.warnings.append(f'{f}: {msg}')


def push_fires_on(cfg):
    return [b for b in PROBE if wflib.branch_selected(cfg, b)]


def module_list(build):
    job = (build.get('jobs') or {}).get('modules') or {}
    raw = str((job.get('env') or {}).get('ALL') or '')
    return raw.split()


def check(wf_dir):
    rep = Report()
    files = sorted([p for p in pathlib.Path(wf_dir).iterdir() if p.suffix in ('.yml', '.yaml')])
    wfs = {}
    for p in files:
        try:
            wfs[p.name] = wflib.load(p.read_text(encoding='utf-8'))
        except Exception as e:  # noqa: BLE001 - any parse error is an error of this check
            rep.error(p.name, f'not valid YAML: {e}')
    modules = {}
    for f, wf in wfs.items():
        trig = wflib.triggers(wf)
        cls = None
        if 'pull_request_target' in trig:
            rep.error(f, 'pull_request_target is not allowed (it runs with write access on code from forks)')
        for ev in ('schedule', 'workflow_run'):
            if ev in trig:
                rep.warn(f, f'{ev} trigger: its runs are started by GitHub on behalf of the last editor of the file and e-mail them on failure')
        if f == UMBRELLA:
            cls = 'umbrella'
            check_umbrella(f, wf, trig, rep)
        elif 'workflow_call' in trig:
            cls = 'module'
            modules[f] = wf
            check_module(f, wf, trig, rep)
        elif f in DISPATCH_ONLY:
            cls = 'dispatch-only'
        elif f == STORE_GRAPHICS:
            cls = 'store-graphics'
        # push and pull_request rules for every non-umbrella workflow
        if f != UMBRELLA:
            if 'push' in trig:
                cfg = trig['push'] or {}
                fires = push_fires_on(cfg)
                if f == STORE_GRAPHICS and fires and set(map(str, cfg.get('paths') or [])) == STORE_PATHS \
                        and 'paths-ignore' not in cfg and cfg.get('branches') == ['main']:
                    pass
                elif fires:
                    rep.error(f, f"push can start a run on {' and '.join(fires)} (filter {cfg or 'none'}): only build.yml may run on a push there\n{RECIPE}")
                    cls = cls or 'push-error'      # reported above: not also "in no class"
                elif cls is None:
                    cls = 'branch-only'
                    rep.warn(f, f"push limited to other branches ({cfg.get('branches') or cfg.get('tags')}): convert it (workflow_call, step 1-3 of the recipe) before it reaches main")
            if 'pull_request' in trig:
                cfg = trig['pull_request'] or {}
                if f not in PR_PATHS_ALLOW:
                    rep.error(f, f'pull_request trigger: only {sorted(PR_PATHS_ALLOW)} may run on pull requests besides build.yml\n{RECIPE}')
                elif not cfg.get('paths'):
                    rep.error(f, 'pull_request trigger without paths: PR_PATHS_ALLOW allows it only with a paths filter')
        if 'expect' in ((trig.get('workflow_dispatch') or {}).get('inputs') or {}):
            check_proof_guard(f, wf, rep)
        if cls is None:
            rep.error(f, f"in no class (not build.yml, no workflow_call, not in DISPATCH_ONLY, not store-graphics): a push trigger deleted without converting would silently drop its tests\n{RECIPE}")
        elif cls == 'dispatch-only':
            other = sorted(set(trig) - {'workflow_dispatch'})
            if other and not set(other) <= {'push', 'pull_request', 'schedule', 'workflow_run'}:
                rep.error(f, f'dispatch-only workflow with other triggers {other}')
    build = wfs.get(UMBRELLA)
    if build is None:
        rep.error(UMBRELLA, 'missing: the umbrella workflow is required')
        return rep
    check_wiring(build, modules, rep)
    check_artifacts(build, modules, rep)
    return rep


def check_umbrella(f, wf, trig, rep):
    want = {'push', 'pull_request', 'workflow_dispatch'}
    if set(trig) != want:
        rep.error(f, f'triggers must be exactly {sorted(want)}, found {sorted(trig)}')
    if (trig.get('push') or {}) != BUILD_PUSH:
        rep.error(f, f"push must stay {BUILD_PUSH}, found {trig.get('push')}")
    if trig.get('pull_request'):
        rep.error(f, f"pull_request must stay unfiltered (every pull request runs build), found {trig.get('pull_request')}")
    inputs = ((trig.get('workflow_dispatch') or {}).get('inputs') or {})
    got = {}
    for k, v in inputs.items():
        v = v or {}
        g = {'type': v.get('type', 'string'), 'default': v.get('default', '')}
        if 'options' in v:
            g['options'] = v['options']
        got[k] = g
    if got != BUILD_INPUTS:
        rep.error(f, f'workflow_dispatch inputs must stay {BUILD_INPUTS}, found {got} (agents and docs/qa/CI-NOTIFICATIONS.md rely on them)')


def check_module(f, wf, trig, rep):
    if 'push' in trig:
        rep.error(f, f'module (workflow_call) with a push trigger: build.yml already runs it on every push\n{RECIPE}')
    if 'workflow_dispatch' not in trig:
        rep.error(f, 'module without workflow_dispatch: it must stay startable by name (gh workflow run <file>)')
    call = trig.get('workflow_call') or {}
    for k, v in (call.get('inputs') or {}).items():
        if (v or {}).get('required') and 'default' not in (v or {}):
            rep.error(f, f"workflow_call input '{k}' is required: build.yml calls modules without inputs")
    conc = wf.get('concurrency')
    group = conc.get('group') if isinstance(conc, dict) else conc
    if not group or 'github.run_id' not in str(group):
        rep.error(f, f"module concurrency group must contain github.run_id when called (found {group!r}): otherwise the called copy shares a group with build-<ref> (deadlock) or with a dispatch (cross-cancel)\n{RECIPE}")


def check_proof_guard(f, wf, rep):
    """A workflow that offers expect=fail: GUARD_STEP refuses it on main / integrate/**, and no continue-on-error or
    expect-verdict condition on inputs.expect can be true there (the guard's own job must still fail the run)."""
    guards = []
    for jid, job in (wf.get('jobs') or {}).items():
        if wflib.is_call(job):
            continue
        for st in job.get('steps') or []:
            if st.get('name') == GUARD_STEP:
                guards.append((jid, str(st.get('run') or '')))
        coe = str(job.get('continue-on-error', ''))
        if 'inputs.expect' in coe and not all(c in coe for c in REF_CONDITIONS):
            rep.error(f, f"job {jid}: continue-on-error on inputs.expect must also hold {' && '.join(REF_CONDITIONS)} "
                         f"(found {coe!r}): an expect=fail run on main / integrate/** must fail on a failed test")
        if jid == 'expect-verdict' and not all(c in str(job.get('if', '')) for c in REF_CONDITIONS):
            rep.error(f, f"job expect-verdict: its if must hold {' && '.join(REF_CONDITIONS)} (found {job.get('if')!r})")
    if not guards:
        rep.error(f, f"has an expect input but no step '{GUARD_STEP}': expect=fail must be refused on main and integrate/**")
    for jid, run in guards:
        if not all(x in run for x in ('refs/heads/main', 'refs/heads/integrate/', 'EXPECT', 'exit 1')):
            rep.error(f, f"job {jid}: step '{GUARD_STEP}' must exit 1 for EXPECT=fail on refs/heads/main and "
                         f"refs/heads/integrate/* (found {run!r})")


def check_wiring(build, modules, rep):
    jobs = build.get('jobs') or {}
    calls = {}
    for jid, job in jobs.items():
        if wflib.is_call(job):
            uses = str(job['uses'])
            mo = re.fullmatch(r'\./\.github/workflows/([A-Za-z0-9_.-]+)\.ya?ml', uses)
            if not mo:
                rep.error(UMBRELLA, f"call job '{jid}' uses {uses}: only local workflows of this repository")
                continue
            stem = mo.group(1)
            calls[jid] = stem
            if 'name' in job:
                rep.error(UMBRELLA, f"call job '{jid}' has a name: (its jobs must show as '{stem} / <job>')")
            if jid != stem:
                rep.error(UMBRELLA, f"call job id '{jid}' is not the file stem '{stem}'")
            need = job.get('needs')
            if need != 'modules' and need != ['modules']:
                rep.error(UMBRELLA, f"call job '{jid}' must have needs: modules (found {need!r})")
            want_if = f"contains(needs.modules.outputs.list, ' {stem} ')"
            if str(job.get('if', '')).replace('${{', '').replace('}}', '').strip() != want_if:
                rep.error(UMBRELLA, f"call job '{jid}' must have if: {want_if} (found {job.get('if')!r})")
    all_list = module_list(build)
    if len(all_list) != len(set(all_list)):
        rep.error(UMBRELLA, f'ALL lists a module twice: {all_list}')
    sets = {
        'call jobs': set(calls.values()),
        'ALL (job modules, env)': set(all_list),
        'workflow_call files': {pathlib.Path(f).stem for f in modules},
    }
    if len({frozenset(s) for s in sets.values()}) != 1:
        detail = '; '.join(f'{k}: {sorted(v)}' for k, v in sets.items())
        rep.error(UMBRELLA, f'call jobs, ALL and the workflow_call files differ - {detail}\n{RECIPE}')


def check_artifacts(build, modules, rep):
    """Every artifact name uploaded in one build run (build.yml's jobs + every called module) is unique, and no
    pattern download of one workflow matches an artifact of another (they share one run)."""
    owner = {}
    sources = [(UMBRELLA, build)] + sorted(modules.items())
    for f, wf in sources:
        for jid, job in (wf.get('jobs') or {}).items():
            if wflib.is_call(job):
                continue
            combos = wflib.matrix_combos(job)
            for c in (combos if combos else [{}]):
                for n in wflib.uploads(job, c):
                    key = n
                    if key in owner and owner[key][0] != (f, jid):
                        rep.error(f, f"artifact name '{n}' (job {jid}) is also uploaded by {owner[key][0][0]} job {owner[key][0][1]}: one build run, one name space")
                    owner.setdefault(key, ((f, jid), c))
    for f, wf in sources:
        for jid, job in (wf.get('jobs') or {}).items():
            if wflib.is_call(job):
                continue
            for kind, val in wflib.downloads(job):
                if kind != 'pattern':
                    continue
                rx = wflib.glob_regex(val)
                foreign = sorted(n for n, ((of, _), _c) in owner.items() if of != f and rx.match(n))
                if foreign:
                    rep.error(f, f"job {jid} downloads pattern '{val}', which in a build run also matches {foreign} of other workflows")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--dir', default='.github/workflows')
    a = ap.parse_args(argv)
    rep = check(a.dir)
    for w in rep.warnings:
        print(f'::warning::check_triggers: {w}'.split('\n')[0])
        print('WARNING ' + w)
    for e in rep.errors:
        print(f'::error::check_triggers: {e}'.split('\n')[0])
        print('ERROR ' + e)
    n = len(list(pathlib.Path(a.dir).glob('*.y*ml')))
    print(f'check_triggers: {n} workflow files, {len(rep.errors)} error(s), {len(rep.warnings)} warning(s)')
    return 1 if rep.errors else 0


if __name__ == '__main__':
    sys.exit(main())
