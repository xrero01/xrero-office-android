"""Self-tests of scripts/ci/green.py ("is this exact commit green?") against a fake GitHub API and this tree's
workflow files: one umbrella push run, standalone dispatches, skipped calls, partial and expected-fail runs.

Layout-free: the modules come from build.yml's ALL and every leg from the workflow files, so converting a workflow,
adding a module or an emulator leg (docs/qa/CI-NOTIFICATIONS.md, "Adding or changing a workflow") needs no edit here."""
import pathlib
import sys
import unittest

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[1]))
import check_triggers  # noqa: E402
import green  # noqa: E402
import wflib  # noqa: E402

ROOT = HERE.parents[3]
SHA = 'a' * 40


class FakeGitHub:
    repo = 'o/r'

    def __init__(self, runs, jobs, logs=None):
        self.runs, self.jobs, self.calls, self.logs = runs, jobs, 0, logs or {}

    def job_log(self, job_id):
        self.calls += 1
        return self.logs.get(job_id, '')

    def api(self, path):
        self.calls += 1
        if '/actions/runs?head_sha=' in path:
            return {'total_count': len(self.runs), 'workflow_runs': self.runs}
        rid = int(path.split('/actions/runs/')[1].split('/')[0])
        return {'total_count': len(self.jobs[rid]), 'jobs': self.jobs[rid]}

    def read(self, sha, path):
        p = ROOT / path
        return p.read_text(encoding='utf-8') if p.exists() else None

    def listdir(self, sha, path):
        return [p.name for p in (ROOT / path).iterdir()]


def legs(path, prefix=''):
    wf = wflib.load((ROOT / path).read_text(encoding='utf-8'))
    return [n for n, _j, _s in green.expected_legs(wf, prefix)]


def jobs_for(names, conclusion='success', start=1000):
    return [{'id': start + i, 'name': n, 'status': 'completed', 'conclusion': conclusion} for i, n in enumerate(names)]


def run(rid, path, event='push', title='a commit', attempt=1, message='a commit'):
    return {'id': rid, 'name': pathlib.Path(path).stem, 'path': path, 'event': event, 'status': 'completed',
            'run_attempt': attempt, 'display_title': title, 'head_branch': 'main', 'created_at': f'2026-12-06T00:00:{rid % 60:02d}Z',
            'head_commit': {'message': message}}


# every module build.yml calls (job modules, env ALL) - read from the file, never listed here
MODULES = check_triggers.module_list(wflib.load((ROOT / '.github/workflows/build.yml').read_text(encoding='utf-8')))


def umbrella_jobs(skip=(), fail=None, start=1000):
    names = legs('.github/workflows/build.yml') + ['Modules in this run']
    names = list(dict.fromkeys(names))
    out = jobs_for(names, start=start)
    n = start + 500
    for m in MODULES:
        if m in skip:
            out.append({'id': n, 'name': m, 'status': 'completed', 'conclusion': 'skipped'})
            n += 1
            continue
        for leg in legs(f'.github/workflows/{m}.yml', f'{m} / '):
            out.append({'id': n, 'name': leg, 'status': 'completed', 'conclusion': 'failure' if leg == fail else 'success'})
            n += 1
    out.append({'id': n, 'name': 'Expected-fail verdict', 'status': 'completed', 'conclusion': 'skipped'})
    return out


class Green(unittest.TestCase):
    def test_one_umbrella_push_run_is_green(self):
        gh = FakeGitHub([run(1, '.github/workflows/build.yml')], {1: umbrella_jobs()})
        ok, rep = green.check(gh, SHA)
        self.assertTrue(ok, rep)
        self.assertEqual(sorted(rep['targets']), sorted(['build'] + MODULES))
        self.assertEqual(gh.calls, 2)            # the runs of the commit + the jobs of one run
        for m in MODULES:
            self.assertEqual(len(rep['targets'][m]['jobs']), len(legs(f'.github/workflows/{m}.yml', f'{m} / ')), m)

    def test_on_demand_claims_jobs_are_not_legs(self):
        # qa-gates-selftest's claims jobs run only on a claims=true dispatch: skipped in a normal run, still green
        claims = ['qa-gates-selftest / Claims - which claim controls run on which profile',
                  'qa-gates-selftest / Claims on ${{ matrix.profile }} (${{ matrix.count }} controls, EN + AR)']
        self.assertFalse(any(n.startswith('qa-gates-selftest / Claims') for n in
                             legs('.github/workflows/qa-gates-selftest.yml', 'qa-gates-selftest / ')))
        extra = [{'id': 9000 + i, 'name': n, 'status': 'completed', 'conclusion': 'skipped'} for i, n in enumerate(claims)]
        gh = FakeGitHub([run(1, '.github/workflows/build.yml')], {1: umbrella_jobs() + extra})
        ok, rep = green.check(gh, SHA)
        self.assertTrue(ok, rep)
        # one that ran and failed is a failed job of the target
        extra[1]['conclusion'] = 'failure'
        gh = FakeGitHub([run(1, '.github/workflows/build.yml')], {1: umbrella_jobs() + extra})
        ok, rep = green.check(gh, SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['targets']['qa-gates-selftest']['status'], 'RED')

    def test_a_failed_leg_is_red_and_only_that_module(self):
        bad = 'engine / Engine spike API 29'
        gh = FakeGitHub([run(1, '.github/workflows/build.yml')], {1: umbrella_jobs(fail=bad)})
        ok, rep = green.check(gh, SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['targets']['engine']['status'], 'RED')
        self.assertEqual(rep['targets']['ui']['status'], 'GREEN')

    def test_dispatch_without_modules_then_standalone_runs(self):
        # build dispatched without modules (calls skipped) + engine dispatched on its own: build and engine green,
        # the rest NOT-CALLED
        runs = [run(1, '.github/workflows/build.yml', event='workflow_dispatch', title='build'),
                run(2, '.github/workflows/engine.yml', event='workflow_dispatch', title='engine')]
        jobs = {1: umbrella_jobs(skip=MODULES), 2: jobs_for(legs('.github/workflows/engine.yml'), start=5000)}
        ok, rep = green.check(FakeGitHub(runs, jobs), SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['targets']['build']['status'], 'GREEN')
        self.assertEqual(rep['targets']['engine']['status'], 'GREEN')
        self.assertEqual(rep['targets']['engine']['run']['id'], 2)
        self.assertEqual(rep['targets']['ui']['status'], 'NOT-CALLED')
        ok, rep = green.check(FakeGitHub(runs, jobs), SHA, 'engine')
        self.assertTrue(ok, rep)

    def test_expected_fail_proof_is_never_evidence(self):
        runs = [run(1, '.github/workflows/engine.yml', event='workflow_dispatch', title='engine EXPECTED-FAIL proof - X#y')]
        jobs = {1: jobs_for(legs('.github/workflows/engine.yml'))}
        gh = FakeGitHub(runs + [run(2, '.github/workflows/build.yml')], {**jobs, 2: umbrella_jobs(skip=['engine'])})
        ok, rep = green.check(gh, SHA, 'engine')
        self.assertFalse(ok)
        self.assertNotEqual(rep['targets']['engine']['status'], 'GREEN')

    def test_missing_leg_is_red(self):
        gone = [n for n in legs('.github/workflows/build.yml') if n.startswith('Emulator ')][-1]
        js = [j for j in umbrella_jobs() if j['name'] != gone]
        ok, rep = green.check(FakeGitHub([run(1, '.github/workflows/build.yml')], {1: js}), SHA)
        self.assertFalse(ok)
        self.assertIn('missing legs', rep['targets']['build']['detail'])

    def test_gate_only_is_partial(self):
        # the jobs of webview-gate.yml that a [gate-only] push skips (their `if` names [gate-only]), read from the file
        wv = wflib.load((ROOT / '.github/workflows/webview-gate.yml').read_text(encoding='utf-8'))
        gate_only = {n for n, _jid, may_skip in green.expected_legs(wv, 'webview-gate / ', gate_only=True) if may_skip}
        self.assertTrue(gate_only)
        js = umbrella_jobs()
        for j in js:
            if j['name'] in gate_only:
                j['conclusion'] = 'skipped'
        r = run(1, '.github/workflows/build.yml', message='android only [gate-only]')
        ok, rep = green.check(FakeGitHub([r], {1: js}), SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['targets']['webview-gate']['status'], 'PARTIAL')
        ok, rep = green.check(FakeGitHub([r], {1: js}), SHA, allow_gate_only=True)
        self.assertTrue(ok, rep)

    def test_pull_request_runs_and_no_runs(self):
        r = run(1, '.github/workflows/build.yml', event='pull_request')
        ok, rep = green.check(FakeGitHub([r], {1: umbrella_jobs()}), SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['targets']['build']['status'], 'NO-EVIDENCE')


class RedElsewhere(unittest.TestCase):
    """repair round 3: 8ff1db6 was GREEN from an integrate push while main's push run on the same sha had red legs."""
    T36 = 'Emulator API 36 tablet (engine + UI + wiring)'

    def two_runs(self, log):
        green_run = run(1, '.github/workflows/build.yml')
        red_run = run(2, '.github/workflows/build.yml')
        red_jobs = umbrella_jobs(start=3000)
        bad = next(j for j in red_jobs if j['name'] == self.T36)
        bad['conclusion'] = 'failure'
        return FakeGitHub([green_run, red_run], {1: umbrella_jobs(), 2: red_jobs}, {bad['id']: log}), bad

    def test_green_run_plus_red_run_on_the_same_sha_is_not_plain_green(self):
        gh, bad = self.two_runs('ClipboardTest > j_longPressWordArabic FAILED\nINSTRUMENTATION_STATUS_CODE: -2\n')
        ok, rep = green.check(gh, SHA)
        self.assertFalse(ok)
        self.assertEqual(rep['state'], 'GREEN-WITH-RED')
        self.assertEqual([(x['run'], x['job'], x['class']) for x in rep['red_elsewhere']], [(2, bad['id'], 'UNCLASSIFIED')])

    def test_infra_red_leg_elsewhere_keeps_green(self):
        gh, _bad = self.two_runs("emulator: ERROR: could not connect to TCP port 5554: Connection refused\n")
        ok, rep = green.check(gh, SHA)
        self.assertTrue(ok, rep)
        self.assertEqual(rep['state'], 'GREEN')
        self.assertEqual(rep['red_elsewhere'][0]['class'], 'INFRA (emulator never booted)')

    def test_exit_codes(self):
        gh, _bad = self.two_runs('a product failure')
        orig = green.GitHub
        green.GitHub = lambda repo: gh
        try:
            self.assertEqual(green.main([SHA]), 3)
        finally:
            green.GitHub = orig

    def test_classify_saved_log_lines(self):
        # lines from the failed legs of main's push run 49145293818 (8ff1db6) and from the rules' other sources
        io = "OSError: [Errno 5] Input/output error: '/usr/lib/python3/dist-packages/PyJWT-2.7.0.dist-info'"
        self.assertEqual(green.classify(io), 'runner I/O error')                       # webview-gate Chromium 79
        inj = ('INSTRUMENTATION_RESULT: error=java.lang.IllegalArgumentException: Targeted input event injection from '
               'pid 4434 was not directed at a window owned by uid 10174.')
        self.assertIsNone(green.classify(inj))                                           # API 33: needs the ANR line
        anr = ('Dropping injected touch event: window "Application Not Responding: com.google.android.apps.nexuslauncher"'
               ' has focus')
        self.assertEqual(green.classify(inj + '\n' + anr), 'dialog of another app')
        self.assertIsNone(green.classify('window "Application Not Responding: com.xrero.office" has focus'))
        self.assertEqual(green.classify('2026-12-13T18:30:11Z xr-infra: foreign ANR dialog'), 'harness infra line')
        self.assertEqual(green.classify('Received status code 429 from server'), 'HTTP 429')
        self.assertIsNone(green.classify('Received status code 429\n12 tests completed, 1 failed'))
        self.assertIsNone(green.classify('toolbarShown FAIL native Copy button: null'))   # API 36: F-041, product
        # build 49155608465 ui / API 29 (job 151216225328): the emulator's system crashed under the instrumentation
        self.assertEqual(green.classify('INSTRUMENTATION_ABORTED: System has crashed.\nUI instrumented tests: FAIL'),
                         'emulator system crashed')
        self.assertIsNone(green.classify('INSTRUMENTATION_RESULT: shortMsg=Process crashed.'))  # the app's own: product


if __name__ == '__main__':
    unittest.main()
