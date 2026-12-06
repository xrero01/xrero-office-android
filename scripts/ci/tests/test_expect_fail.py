"""Self-tests of scripts/ci/expect_fail.py (the verdict of an expect=fail proof run) on made-up runs shaped like
engine.yml / build.yml: JUnit XML, `am instrument -r` and plain `am instrument` output, the jobs API."""
import json
import os
import pathlib
import sys
import tempfile
import textwrap
import unittest

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[1]))
import expect_fail  # noqa: E402
import wflib  # noqa: E402

REPO_WF = HERE.parents[3] / '.github' / 'workflows'
COMBINED = 'Unit tests, lint, debug APK, androidTest APK, release bundle (unsigned, R8)'


def junit(cases):
    rows = []
    for cls, name, state, msg in cases:
        if state == 'fail':
            rows.append(f'<testcase classname="{cls}" name="{name}"><failure message="{msg}">java.lang.AssertionError: {msg}\n\tat {cls}.{name}</failure></testcase>')
        elif state == 'skip':
            rows.append(f'<testcase classname="{cls}" name="{name}"><skipped/></testcase>')
        else:
            rows.append(f'<testcase classname="{cls}" name="{name}"/>')
    return f'<?xml version="1.0"?><testsuite tests="{len(cases)}">' + ''.join(rows) + '</testsuite>'


def r_output(tests, crash_in=None):
    """`am instrument -r` text: tests = [(cls, name, code, stack)]; crash_in = (cls, name) that never ends."""
    out = []
    for i, (cls, name, code, stack) in enumerate(tests, 1):
        head = [f'INSTRUMENTATION_STATUS: class={cls}', f'INSTRUMENTATION_STATUS: current={i}',
                'INSTRUMENTATION_STATUS: id=AndroidJUnitRunner', f'INSTRUMENTATION_STATUS: numtests={len(tests)}',
                'INSTRUMENTATION_STATUS: stream=', f'INSTRUMENTATION_STATUS: test={name}']
        out += head + ['INSTRUMENTATION_STATUS_CODE: 1']
        if (cls, name) == crash_in:
            out += ['INSTRUMENTATION_RESULT: shortMsg=Process crashed.', 'INSTRUMENTATION_CODE: 0']
            return '\n'.join(out) + '\n'
        out += head
        if stack:
            out += [f'INSTRUMENTATION_STATUS: stack={stack.splitlines()[0]}'] + stack.splitlines()[1:]
        out += [f'INSTRUMENTATION_STATUS_CODE: {code}']
    out += ['INSTRUMENTATION_RESULT: stream=', 'Time: 1.0', '', 'OK (%d tests)' % len(tests), '', 'INSTRUMENTATION_CODE: -1']
    return '\n'.join(out) + '\n'


class Scenario:
    """engine.yml (the real file) + a jobs API listing + artifacts in a temp folder."""
    next_id = 100

    def __init__(self, t):
        self.t = t
        self.dir = tempfile.mkdtemp()
        self.wf = wflib.load((REPO_WF / 'engine.yml').read_text(encoding='utf-8'))
        self.jobs = []
        self.add_job('Bridge checks, unit tests, lint, debug + test APKs, bundle size', [])
        for api in (36, 29):
            self.add_job(f'Engine spike API {api}', [])
        self.files({'engine-apks/app/build/outputs/apk/debug/app-debug.apk': 'x',
                    'engine-apks/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk': 'x',
                    'engine-apks/app/build/reports/lint-results-debug.xml': '<issues><issue id="Typo" severity="Warning"/></issues>'})

    def add_job(self, name, failed_steps, conclusion='success'):
        steps = [{'name': 'Set up job', 'conclusion': 'success', 'number': 1}]
        steps += [{'name': s, 'conclusion': 'failure', 'number': i + 2} for i, s in enumerate(failed_steps)]
        self.jobs = [j for j in self.jobs if j['name'] != name]
        Scenario.next_id += 1
        self.jobs.append({'id': Scenario.next_id, 'name': name, 'status': 'completed', 'conclusion': conclusion, 'steps': steps})

    def files(self, mapping):
        for rel, text in mapping.items():
            p = pathlib.Path(self.dir) / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding='utf-8')

    def verdict(self, failing, reason=''):
        ok, problems, _ = expect_fail.verdict(self.wf, self.jobs, self.dir, failing, reason)
        return ok, problems


class ExpectFail(unittest.TestCase):
    def unit_fail(self, s, state='fail', msg='seeded proof failure'):
        s.files({'engine-apks/app/build/test-results/testDebugUnitTest/TEST-a.xml': junit([
            ('com.xrero.office.ProofTest', 'fails', state, msg), ('com.xrero.office.OtherTest', 'ok', 'pass', '')])})
        if state == 'fail':
            s.add_job('Bridge checks, unit tests, lint, debug + test APKs, bundle size', [COMBINED])
        for api in (36, 29):
            s.files({f'engine-out-api{api}/instrument-gate.txt': r_output([('com.xrero.office.engine.WebViewGateTest', 'a', 0, '')])})

    def test_announced_unit_failure_passes(self):
        s = Scenario(self)
        self.unit_fail(s)
        ok, problems = s.verdict(r'ProofTest#fails', 'seeded proof')
        self.assertTrue(ok, problems)

    def test_same_test_passing_fails_the_proof(self):
        s = Scenario(self)
        self.unit_fail(s, state='pass')
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('did not fail' in p for p in problems), problems)
        self.assertTrue(any('PASSED' in p for p in problems), problems)

    def test_wrong_reason_fails(self):
        s = Scenario(self)
        self.unit_fail(s, msg='NullPointerException somewhere else')
        ok, problems = s.verdict(r'ProofTest#fails', 'seeded proof')
        self.assertFalse(ok)
        self.assertTrue(any('another reason' in p for p in problems), problems)

    def test_unannounced_failure_fails(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.files({'engine-apks/app/build/test-results/testDebugUnitTest/TEST-b.xml': junit([('com.xrero.office.Flaky', 'x', 'fail', 'boom')])})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('Flaky#x failed but was not announced' in p for p in problems), problems)

    def test_failed_non_test_step_fails(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.add_job('Bridge checks, unit tests, lint, debug + test APKs, bundle size',
                  ['Download the editors package from the iOS release and check its size and SHA-256'])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('not a test step' in p for p in problems), problems)

    def test_broken_build_is_not_a_proof(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.files({'engine-apks/app/build/reports/lint-results-debug.xml': '<issues><issue id="NewApi" severity="Error"/></issues>'})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('not intact' in p and 'NewApi' in p for p in problems), problems)
        os.remove(pathlib.Path(s.dir) / 'engine-apks/app/build/outputs/apk/debug/app-debug.apk')
        s.files({'engine-apks/app/build/reports/lint-results-debug.xml': '<issues/>'})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any("missing ['app-debug.apk']" in p for p in problems), problems)

    def test_emulator_failure_r_format_and_crash(self):
        s = Scenario(self)
        stack = 'java.lang.AssertionError: rotation leaked the editor\n\tat com.xrero.office.engine.EngineSpikeTest.g(EngineSpikeTest.kt:1)'
        s.files({'engine-out-api36/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'a', 0, ''),
            ('com.xrero.office.engine.EngineSpikeTest', 'g', -2, stack)])})
        s.files({'engine-out-api29/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'g', -4, 'org.junit.AssumptionViolatedException: WebView 74')])})
        s.add_job('Engine spike API 36', ['Engine spike on the emulator', 'Independent check of the saved files (scripts/engine/check_engine.py)'])
        ok, problems = s.verdict(r'EngineSpikeTest#g$', 'rotation leaked')
        self.assertTrue(ok, problems)
        # a crash while #g runs counts as #g failing; the old output of a system crash is ignored
        s.files({'engine-out-api36/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'a', 0, ''),
            ('com.xrero.office.engine.EngineSpikeTest', 'g', 0, '')], crash_in=('com.xrero.office.engine.EngineSpikeTest', 'g')),
            'engine-out-api36/instrument-spike.system-crash.txt': r_output([('com.xrero.office.engine.EngineSpikeTest', 'z', -2, 'x')])})
        ok, problems = s.verdict(r'EngineSpikeTest#g$', 'Process crashed')
        self.assertTrue(ok, problems)

    def test_test_step_failed_without_a_parsed_failure(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.add_job('Engine spike API 29', ['Engine spike on the emulator'])   # e.g. the install failed
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('no test failure was parsed' in p for p in problems), problems)

    def test_checker_step_only_in_a_leg_with_an_expected_failure(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.add_job('Engine spike API 36', ['Independent check of the saved files (scripts/engine/check_engine.py)'])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('no expected failure' in p for p in problems), problems)

    def test_leg_that_did_not_run(self):
        s = Scenario(self)
        self.unit_fail(s)
        s.jobs = [j for j in s.jobs if j['name'] != 'Engine spike API 29']
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        s = Scenario(self)
        self.unit_fail(s)
        s.add_job('Engine spike API 29', [], conclusion='cancelled')
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('did not run to the end' in p for p in problems), problems)

    def test_nothing_announced(self):
        s = Scenario(self)
        self.unit_fail(s)
        ok, problems = s.verdict('')
        self.assertFalse(ok)

    def test_plain_am_instrument_output(self):
        leg = expect_fail.Leg('e', {}, 'x', {}, True)
        text = textwrap.dedent('''\
            com.xrero.office.ui.WallTest:.E
            Time: 3.2
            There was 1 failure:
            1) noWayPast(com.xrero.office.ui.WallTest)
            java.lang.AssertionError: Home was reachable
            \tat com.xrero.office.ui.WallTest.noWayPast(WallTest.kt:40)

            FAILURES!!!
            Tests run: 2,  Failures: 1
            ''')
        expect_fail.parse_instrument_plain(text, leg, 'instrument.txt')
        self.assertEqual(list(leg.failed), ['com.xrero.office.ui.WallTest#noWayPast'])
        self.assertIn('Home was reachable', leg.failed['com.xrero.office.ui.WallTest#noWayPast'])

    def test_build_yml_legs_map_to_jobs(self):
        wf = wflib.load((REPO_WF / 'build.yml').read_text(encoding='utf-8'))
        names = [n for jid, job in wf['jobs'].items() if not wflib.is_call(job) and jid != 'expect-verdict'
                 for n, _ in wflib.leg_names(jid, job)]
        self.assertIn('Emulator API 33 keyboard corpus (layer on = gate)', names)
        self.assertEqual(len([n for n in names if n.startswith('Emulator ')]), 6)
        emu = wf['jobs']['emulator']
        ups = {u for _n, c in wflib.leg_names('emulator', emu) for u in wflib.uploads(emu, c)}
        self.assertIn('emulator-out-keyboard-api33-pixel_6', ups)
        steps = {wflib.expand(s.get('name', ''), {'suite': 'app'}) for s in emu['steps']}
        self.assertTrue(any(rx.match('app suite on the emulator') for rx, _k in expect_fail.ALLOWED))
        self.assertIn('app suite on the emulator', steps)


if __name__ == '__main__':
    unittest.main()
