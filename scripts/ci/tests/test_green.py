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

    def __init__(self, runs, jobs):
        self.runs, self.jobs, self.calls = runs, jobs, 0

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


if __name__ == '__main__':
    unittest.main()
