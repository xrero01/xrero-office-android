"""Self-tests of scripts/ci/expect_fail.py (the verdict of an expect=fail proof run) on made-up runs shaped like
engine.yml / build.yml: JUnit XML of every module, the Gradle log of the proof, `am instrument -r` and plain
`am instrument` output, the jobs API.

Layout-free: job names, matrix legs and artifact names are read from this tree's workflow files, so adding a module,
an emulator leg or a workflow (docs/qa/CI-NOTIFICATIONS.md, "Adding or changing a workflow") needs no edit here."""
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
ENGINE = wflib.load((REPO_WF / 'engine.yml').read_text(encoding='utf-8'))
BUILD = wflib.load((REPO_WF / 'build.yml').read_text(encoding='utf-8'))
COMBINED = 'Unit tests, lint, debug APK, androidTest APK, release bundle (unsigned, R8)'
UNIT_STEP = 'Unit + UI tests and screenshots (every module)'
APKS, PROOF = 'engine-apks', 'engine-proof-reports'


def legs_of(wf, jid):
    """[(leg name, combo, [artifact names])] of one job, as the jobs API names them."""
    job = wf['jobs'][jid]
    return [(n, c, wflib.uploads(job, c)) for n, c in wflib.leg_names(jid, job)]


BUILD_LEG = legs_of(ENGINE, 'build')[0][0]
EMU = legs_of(ENGINE, 'emulator')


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


def gradle_log(failures):
    """Gradle's console output (as scripts/ui/gradle-retry.sh keeps it) with these failures: [(task, detail)]."""
    if not failures:
        return '> Task :app:testDebugUnitTest\n\nBUILD SUCCESSFUL in 9m 1s\n'
    out = [f'> Task {t} FAILED' for t, _d in failures] + ['']
    if len(failures) == 1:
        t, d = failures[0]
        out += ['FAILURE: Build failed with an exception.', '', '* What went wrong:', f"Execution failed for task '{t}'.",
                f'> {d}', '', '* Try:', '> Run with --scan to get full insights.', '']
    else:
        out += [f'FAILURE: Build completed with {len(failures)} failures.', '']
        for i, (t, d) in enumerate(failures, 1):
            out += [f'{i}: Task failed with an exception.', '-----------', '* What went wrong:',
                    f"Execution failed for task '{t}'.", f'> {d}', '', '* Try:', '> Run with --stacktrace.', '',
                    '=' * 78, '']
    return '\n'.join(out + ['BUILD FAILED in 9m 57s', ''])


TESTS_FAILED = 'There were failing tests. See the report at: file:///home/runner/work/x/report/index.html'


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
    """A workflow of this tree (every leg of every job concluded success) + a jobs API listing + artifacts in a temp
    folder (one sub-folder per artifact name, as the expect-verdict job downloads them)."""
    next_id = 100

    def __init__(self, wf=ENGINE):
        self.dir = tempfile.mkdtemp()
        self.wf = wf
        self.jobs = []
        for jid, job in wf['jobs'].items():
            if wflib.is_call(job) or jid == expect_fail.VERDICT_JOB:
                continue
            for name, _c in wflib.leg_names(jid, job):
                self.add_job(name, [])
        if wf is ENGINE:
            self.files({f'{APKS}/app/build/outputs/apk/debug/app-debug.apk': 'x',
                        f'{APKS}/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk': 'x',
                        f'{APKS}/app/build/reports/lint-results-debug.xml': '<issues><issue id="Typo" severity="Warning"/></issues>'})
            for m in ('app', 'ui'):
                self.files({f'{PROOF}/{m}/build/reports/lint-results-debug.xml': '<issues/>'})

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
    def unit_fail(self, s, state='fail', msg='seeded proof failure', more=()):
        """engine.yml proof: ProofTest#fails in :app (state), every emulator leg clean. more = extra Gradle failures
        [(task, detail)] for the kept Gradle log."""
        xml = junit([('com.xrero.office.ProofTest', 'fails', state, msg), ('com.xrero.office.OtherTest', 'ok', 'pass', '')])
        s.files({f'{APKS}/app/build/test-results/testDebugUnitTest/TEST-a.xml': xml,
                 f'{PROOF}/app/build/test-results/testDebugUnitTest/TEST-a.xml': xml,
                 f'{PROOF}/ui/build/test-results/testDebugUnitTest/TEST-ui.xml': junit([('com.xrero.office.ui.HomeTest', 'ok', 'pass', '')])})
        failures = ([(':app:testDebugUnitTest', TESTS_FAILED)] if state == 'fail' else []) + list(more)
        s.files({f'{PROOF}/{expect_fail.GRADLE_LOG}': gradle_log(failures)})
        if failures:
            s.add_job(BUILD_LEG, [COMBINED])
        for _n, _c, ups in EMU:
            s.files({f'{ups[0]}/instrument-gate.txt': r_output([('com.xrero.office.engine.WebViewGateTest', 'a', 0, '')])})

    def test_layout_is_read_from_the_workflow_files(self):
        self.assertIn(APKS, legs_of(ENGINE, 'build')[0][2])
        self.assertIn(PROOF, legs_of(ENGINE, 'build')[0][2])
        self.assertTrue(EMU and all(ups for _n, _c, ups in EMU))
        steps = {st.get('name') for st in ENGINE['jobs']['build']['steps']}
        self.assertIn(COMBINED, steps, 'engine.yml renamed its Gradle step: update expect_fail.ALLOWED (engine-combined)')
        self.assertTrue(any(rx.match(COMBINED) and k == 'engine-combined' for rx, k in expect_fail.ALLOWED))

    def test_announced_unit_failure_passes(self):
        s = Scenario()
        self.unit_fail(s)
        ok, problems = s.verdict(r'ProofTest#fails', 'seeded proof')
        self.assertTrue(ok, problems)

    def test_same_test_passing_fails_the_proof(self):
        s = Scenario()
        self.unit_fail(s, state='pass')
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('did not fail' in p for p in problems), problems)
        self.assertTrue(any('PASSED' in p for p in problems), problems)

    def test_wrong_reason_fails(self):
        s = Scenario()
        self.unit_fail(s, msg='NullPointerException somewhere else')
        ok, problems = s.verdict(r'ProofTest#fails', 'seeded proof')
        self.assertFalse(ok)
        self.assertTrue(any('another reason' in p for p in problems), problems)

    def test_unannounced_failure_fails(self):
        s = Scenario()
        self.unit_fail(s)
        s.files({f'{APKS}/app/build/test-results/testDebugUnitTest/TEST-b.xml': junit([('com.xrero.office.Flaky', 'x', 'fail', 'boom')])})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('Flaky#x failed but was not announced' in p for p in problems), problems)

    def test_unannounced_failure_in_another_module_fails(self):
        # the review finding: engine.yml's one Gradle step runs the tests and lint of EVERY module; a :ui failure next
        # to the announced :app failure must turn the proof red
        s = Scenario()
        self.unit_fail(s, more=[(':ui:testDebugUnitTest', TESTS_FAILED)])
        s.files({f'{PROOF}/ui/build/test-results/testDebugUnitTest/TEST-ui.xml': junit([
            ('com.xrero.office.ui.HomeTest', 'ok', 'pass', ''), ('com.xrero.office.ui.UiProofTest', 'unannounced', 'fail', 'ui broke')])})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('UiProofTest#unannounced failed but was not announced' in p for p in problems), problems)

    def test_lint_or_compile_failure_in_any_module_fails(self):
        for task, detail in ((':ui:lintDebug', 'Lint found errors in the project; aborting build.'),
                             (':scan:compileDebugKotlin', 'Compilation error. See log for more details'),
                             (':editor-chrome:bundleReleaseResources', 'A failure occurred while executing a task')):
            s = Scenario()
            self.unit_fail(s, more=[(task, detail)])
            ok, problems = s.verdict(r'ProofTest#fails')
            self.assertFalse(ok, task)
            self.assertTrue(any(task in p and 'not a unit-test task' in p for p in problems), problems)

    def test_lint_error_report_of_another_module_fails(self):
        s = Scenario()
        self.unit_fail(s)
        s.files({f'{PROOF}/ui/build/reports/lint-results-debug.xml': '<issues><issue id="NewApi" severity="Error"/></issues>'})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('not intact' in p and 'NewApi' in p for p in problems), problems)

    def test_test_task_that_died_without_failing_tests_fails(self):
        s = Scenario()
        self.unit_fail(s, more=[(':ui:testDebugUnitTest', "Process 'Gradle Test Executor 3' finished with non-zero exit value 137")])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any(':ui:testDebugUnitTest' in p and 'without failing tests' in p for p in problems), problems)

    def test_failed_test_task_of_a_module_without_results_fails(self):
        s = Scenario()
        self.unit_fail(s, more=[(':files:testDebugUnitTest', TESTS_FAILED)])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any("module 'files'" in p for p in problems), problems)

    def test_gradle_failure_outside_a_task_fails(self):
        s = Scenario()
        self.unit_fail(s)
        s.files({f'{PROOF}/{expect_fail.GRADLE_LOG}': gradle_log([(':app:testDebugUnitTest', TESTS_FAILED)]).replace(
            "Execution failed for task ':app:testDebugUnitTest'.", "Could not resolve all files for configuration ':ui:debugRuntimeClasspath'.")})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('Could not resolve all files' in p for p in problems), problems)

    def test_missing_gradle_log_fails(self):
        s = Scenario()
        self.unit_fail(s)
        os.remove(pathlib.Path(s.dir) / PROOF / expect_fail.GRADLE_LOG)
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('Gradle log' in p and 'not in the artifacts' in p for p in problems), problems)

    def test_failed_non_test_step_fails(self):
        s = Scenario()
        self.unit_fail(s)
        s.add_job(BUILD_LEG, ['Download the editors package from the iOS release and check its size and SHA-256'])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('not a test step' in p for p in problems), problems)

    def test_broken_build_is_not_a_proof(self):
        s = Scenario()
        self.unit_fail(s)
        s.files({f'{APKS}/app/build/reports/lint-results-debug.xml': '<issues><issue id="NewApi" severity="Error"/></issues>'})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('not intact' in p and 'NewApi' in p for p in problems), problems)
        os.remove(pathlib.Path(s.dir) / APKS / 'app/build/outputs/apk/debug/app-debug.apk')
        s.files({f'{APKS}/app/build/reports/lint-results-debug.xml': '<issues/>'})
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any("missing ['app-debug.apk']" in p for p in problems), problems)

    def test_emulator_failure_r_format_and_crash(self):
        leg_a, ups_a, others = EMU[0][0], EMU[0][2], EMU[1:]
        s = Scenario()
        stack = 'java.lang.AssertionError: rotation leaked the editor\n\tat com.xrero.office.engine.EngineSpikeTest.g(EngineSpikeTest.kt:1)'
        s.files({f'{ups_a[0]}/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'a', 0, ''),
            ('com.xrero.office.engine.EngineSpikeTest', 'g', -2, stack)])})
        for _n, _c, ups in others:
            s.files({f'{ups[0]}/instrument-spike.txt': r_output([
                ('com.xrero.office.engine.EngineSpikeTest', 'g', -4, 'org.junit.AssumptionViolatedException: WebView 74')])})
        s.add_job(leg_a, ['Engine spike on the emulator', 'Independent check of the saved files (scripts/engine/check_engine.py)'])
        ok, problems = s.verdict(r'EngineSpikeTest#g$', 'rotation leaked')
        self.assertTrue(ok, problems)
        # a crash while #g runs counts as #g failing; the old output of a system crash is ignored
        s.files({f'{ups_a[0]}/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'a', 0, ''),
            ('com.xrero.office.engine.EngineSpikeTest', 'g', 0, '')], crash_in=('com.xrero.office.engine.EngineSpikeTest', 'g')),
            f'{ups_a[0]}/instrument-spike.system-crash.txt': r_output([('com.xrero.office.engine.EngineSpikeTest', 'z', -2, 'x')])})
        ok, problems = s.verdict(r'EngineSpikeTest#g$', 'Process crashed')
        self.assertTrue(ok, problems)

    def test_planned_kill_runs_are_not_failures(self):
        # LifecycleKillTest phase 1 ends in the SIGKILL its own test makes ("Process crashed." by design); the engine
        # script keeps such a run as instrument-<case>.plannedkill.txt (crash_guard.py skips it). Every engine /
        # build proof on API 36 has them: they must not count as unannounced failures (proof runs 47874953105,
        # 47873731138, 47872974222 were refused for exactly these four)
        leg_a, ups_a = EMU[0][0], EMU[0][2]
        s = Scenario()
        stack = 'java.lang.AssertionError: F-011: the editor closed\n\tat com.xrero.office.engine.LifecycleTest.h0(LifecycleTest.kt:1)'
        s.files({f'{ups_a[0]}/instrument-lifecycle.txt': r_output([
            ('com.xrero.office.engine.LifecycleTest', 'a', 0, ''),
            ('com.xrero.office.engine.LifecycleTest', 'h0', -2, stack)])})
        for case in ('kill-1s', 'swipe-300'):
            s.files({f'{ups_a[0]}/instrument-{case}.plannedkill.txt': r_output(
                [('com.xrero.office.engine.LifecycleKillTest', 'a1', 0, '')],
                crash_in=('com.xrero.office.engine.LifecycleKillTest', 'a1'))})
        s.add_job(leg_a, ['Engine spike on the emulator'])
        ok, problems = s.verdict(r'LifecycleTest#h0$', 'F-011: ')
        self.assertTrue(ok, problems)
        # the same crash in a run that is NOT a planned kill is still an unannounced failure
        s.files({f'{ups_a[0]}/instrument-kill-1s.txt': r_output(
            [('com.xrero.office.engine.LifecycleKillTest', 'a1', 0, '')],
            crash_in=('com.xrero.office.engine.LifecycleKillTest', 'a1'))})
        ok, problems = s.verdict(r'LifecycleTest#h0$', 'F-011: ')
        self.assertFalse(ok)
        self.assertTrue(any('LifecycleKillTest#a1 failed but was not announced' in p for p in problems), problems)

    def test_test_step_failed_without_a_parsed_failure(self):
        s = Scenario()
        self.unit_fail(s)
        s.add_job(EMU[-1][0], ['Engine spike on the emulator'])   # e.g. the install failed
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('no test failure was parsed' in p for p in problems), problems)

    def test_checker_step_only_in_a_leg_with_an_expected_failure(self):
        s = Scenario()
        self.unit_fail(s)
        s.add_job(EMU[0][0], ['Independent check of the saved files (scripts/engine/check_engine.py)'])
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('no expected failure' in p for p in problems), problems)

    def test_leg_that_did_not_run(self):
        s = Scenario()
        self.unit_fail(s)
        s.jobs = [j for j in s.jobs if j['name'] != EMU[-1][0]]
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        s = Scenario()
        self.unit_fail(s)
        s.add_job(EMU[-1][0], [], conclusion='cancelled')
        ok, problems = s.verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any('did not run to the end' in p for p in problems), problems)

    def test_nothing_announced(self):
        s = Scenario()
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

    def spike_leg(self, s, extra):
        """engine.yml proof: EngineSpikeTest#r_ fails (F-015) in the first emulator leg, + extra files of that leg."""
        leg_a, ups_a = EMU[0][0], EMU[0][2]
        stack = 'java.lang.AssertionError: F-015: the label says 1\n\tat com.xrero.office.engine.EngineSpikeTest.r_(EngineSpikeTest.kt:1)'
        s.files({f'{ups_a[0]}/instrument-spike.txt': r_output([
            ('com.xrero.office.engine.EngineSpikeTest', 'a', 0, ''),
            ('com.xrero.office.engine.EngineSpikeTest', 'r_', -2, stack)])})
        s.files({f'{ups_a[0]}/{k}': v for k, v in extra.items()})
        s.add_job(leg_a, ['Engine spike on the emulator'])
        return ups_a[0]

    def test_a_planned_kill_is_not_a_crash(self):
        # scripts/engine/run-engine-tests.sh kill_run: a LifecycleKillTest phase-1 run ends in "Process crashed" BY
        # DESIGN; it is kept as instrument-<case>.plannedkill.txt only once the test wrote that it reached its planned
        # SIGKILL (scripts/ci/crash_guard.py skips it too) - proofs 47874471620 and 47874953105 counted it as a failure
        kill = ('com.xrero.office.engine.LifecycleKillTest', 'a1_kill1sAfterHome')
        s = Scenario()
        up = self.spike_leg(s, {'instrument-kill-1s.plannedkill.txt': r_output([kill + (0, '')], crash_in=kill)})
        ok, problems = s.verdict(r'EngineSpikeTest#r_', 'F-015')
        self.assertTrue(ok, problems)
        # a kill run that did NOT reach its planned kill keeps its name: its crash is a failure of the test
        os.rename(pathlib.Path(s.dir) / up / 'instrument-kill-1s.plannedkill.txt', pathlib.Path(s.dir) / up / 'instrument-kill-1s.txt')
        ok, problems = s.verdict(r'EngineSpikeTest#r_', 'F-015')
        self.assertFalse(ok)
        self.assertTrue(any('LifecycleKillTest#a1_kill1sAfterHome failed but was not announced' in p for p in problems), problems)

    def test_a_quarantined_failure_counts_only_when_announced(self):
        # run-engine-tests.sh quarantines a run of a known open defect (F-011, h_gboardKeyEventsThroughRotation): a
        # normal run does not fail on it, so neither does a proof of something else; a proof that announces it counts it
        gboard = 'java.lang.AssertionError: the editor closed while the key events were typed\n\tat com.xrero.office.engine.LifecycleTest.h(LifecycleTest.kt:1)'
        run = r_output([('com.xrero.office.engine.LifecycleTest', 'h_gboardKeyEventsThroughRotation', -2, gboard)])
        quarantine = '   QUARANTINED FAIL (F-011 open, not gating): lifecycle-gboard\n'
        s = Scenario()
        self.spike_leg(s, {'instrument-lifecycle-gboard.txt': run, 'quarantine.txt': quarantine})
        ok, problems = s.verdict(r'EngineSpikeTest#r_', 'F-015')
        self.assertTrue(ok, problems)
        ok, problems = s.verdict(r'EngineSpikeTest#r_,LifecycleTest#h_gboardKeyEventsThroughRotation$', 'F-015|editor closed')
        self.assertTrue(ok, problems)
        ok, problems = s.verdict(r'EngineSpikeTest#r_,LifecycleTest#h_gboardKeyEventsThroughRotation$', 'F-015')
        self.assertFalse(ok)
        self.assertTrue(any('h_gboardKeyEventsThroughRotation failed for another reason' in p for p in problems), problems)
        # the quarantine names one run: the same failure in a run it does not name counts
        s = Scenario()
        self.spike_leg(s, {'instrument-lifecycle-gboard.txt': run, 'quarantine.txt': quarantine.replace('lifecycle-gboard', 'lifecycle-other')})
        ok, problems = s.verdict(r'EngineSpikeTest#r_', 'F-015')
        self.assertFalse(ok)
        self.assertTrue(any('h_gboardKeyEventsThroughRotation failed but was not announced' in p for p in problems), problems)
        # the verdict lists what it did not count
        s = Scenario()
        self.spike_leg(s, {'instrument-lifecycle-gboard.txt': run, 'quarantine.txt': quarantine})
        ok, problems, lines = expect_fail.verdict(s.wf, s.jobs, s.dir, r'EngineSpikeTest#r_', 'F-015')
        md = expect_fail.markdown(ok, problems, lines, r'EngineSpikeTest#r_', 'F-015')
        self.assertIn('LifecycleTest#h_gboardKeyEventsThroughRotation (F-011 open, not gating)', md)

    def build_scenario(self, more=()):
        """build.yml proof: ProofTest#fails in :app through the checks job's Gradle unit-test step."""
        s = Scenario(BUILD)
        xml = junit([('com.xrero.office.ProofTest', 'fails', 'fail', 'seeded'), ('com.xrero.office.OtherTest', 'ok', 'pass', '')])
        s.files({'checks-reports/app/build/test-results/testDebugUnitTest/TEST-a.xml': xml,
                 f'checks-reports/{expect_fail.GRADLE_LOG}': gradle_log([(':app:testDebugUnitTest', TESTS_FAILED)] + list(more))
                 + gradle_log([])})                                                   # + the lint step, green
        checks = legs_of(BUILD, 'checks')[0][0]
        s.add_job(checks, [UNIT_STEP])
        return s

    def test_build_yml_unit_step_follows_the_gradle_rule(self):
        ok, problems = self.build_scenario().verdict(r'ProofTest#fails', 'seeded')
        self.assertTrue(ok, problems)
        ok, problems = self.build_scenario(more=[(':editor-chrome:compileDebugUnitTestKotlin', 'Compilation error')]).verdict(r'ProofTest#fails')
        self.assertFalse(ok)
        self.assertTrue(any(':editor-chrome:compileDebugUnitTestKotlin' in p for p in problems), problems)

    def test_build_yml_legs_map_to_jobs(self):
        # every leg of build.yml's emulator matrix (whatever it holds) is named, uploads its own artifact and runs an
        # allowed test step - derived from the file, so a new leg needs no edit here
        emu = BUILD['jobs']['emulator']
        include = emu['strategy']['matrix']['include']
        names = [n for jid, job in BUILD['jobs'].items() if not wflib.is_call(job) and jid != expect_fail.VERDICT_JOB
                 for n, _ in wflib.leg_names(jid, job)]
        emu_legs = wflib.leg_names('emulator', emu)
        self.assertEqual(len(emu_legs), len(include))
        for (n, c), inc in zip(emu_legs, include):
            self.assertEqual(n, f"Emulator {inc['name']}")
            self.assertIn(n, names)
            self.assertIn(f"emulator-out-{inc['suite']}-api{inc['api']}-{inc['profile']}", wflib.uploads(emu, c))
            steps = {wflib.expand(st.get('name', ''), c) for st in emu['steps']}
            run_step = f"{inc['suite']} suite on the emulator"
            self.assertIn(run_step, steps)
            self.assertTrue(any(rx.match(run_step) and k == 'test' for rx, k in expect_fail.ALLOWED), run_step)
        self.assertEqual(len(names), len(set(names)), 'two legs of build.yml with one name: the jobs API cannot tell them apart')
        steps = {st.get('name') for st in BUILD['jobs']['checks']['steps']}
        self.assertIn(UNIT_STEP, steps, 'build.yml renamed its unit-test step: update expect_fail.ALLOWED (gradle-test)')

    def test_bridge_js_checks_are_read_in_an_engine_proof(self):
        # engine.yml: in a proof, bridge_js_test.js writes its checks as JUnit XML (XR_JUNIT) under a folder the proof's
        # reports upload (*/build/test-results/), and a failed check does not fail the step: the verdict reads them
        step = next(st for st in ENGINE['jobs']['build']['steps'] if 'bridge_js_test.js' in str(st.get('run', '')))
        junit_path = str(step.get('env', {}).get('XR_JUNIT', ''))
        self.assertIn("inputs.expect == 'fail'", junit_path, 'XR_JUNIT only in an expect=fail proof')
        self.assertIn("github.ref != 'refs/heads/main'", junit_path)
        rel = junit_path.split("&& '")[-1].split("'")[0]
        self.assertRegex(rel, r'^[^/*]+/build/test-results/.+\.xml$', 'not under a */build/test-results/ folder')
        proof_up = next(st for st in ENGINE['jobs']['build']['steps'] if (st.get('with') or {}).get('name') == PROOF)
        self.assertIn('*/build/test-results/', str(proof_up['with']['path']))
        self.assertIn('else\n  node scripts/engine/bridge_js_test.js\nfi', step['run'], 'a normal run fails on a failed check')
        cls = 'scripts.engine.bridge_js_test'
        xml = junit([(cls, "inWindow: asked once after 'loaded'", 'fail', 'inWindow never asked'),
                     (cls, 'other commands go at once', 'pass', '')])
        s = Scenario()
        s.files({f'{PROOF}/{rel}': xml, f'{PROOF}/{expect_fail.GRADLE_LOG}': gradle_log([])})
        for _n, _c, ups in EMU:
            s.files({f'{ups[0]}/instrument-gate.txt': r_output([('com.xrero.office.engine.WebViewGateTest', 'a', 0, '')])})
        ok, problems = s.verdict(r'bridge_js_test#inWindow: asked once', 'inWindow never asked')
        self.assertTrue(ok, problems)
        ok, problems = s.verdict(r'bridge_js_test#other commands')         # announced, but it passed
        self.assertFalse(ok)
        ok, problems = s.verdict(r'ProofTest#fails')                       # the bridge failure was not announced
        self.assertFalse(ok)
        self.assertTrue(any('bridge_js_test#inWindow' in p for p in problems), problems)


if __name__ == '__main__':
    unittest.main()
