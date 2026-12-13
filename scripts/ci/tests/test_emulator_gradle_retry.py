"""Every Gradle call of qa-gates-selftest.yml and scan.yml that runs inside the emulator goes through
scripts/ui/gradle-retry.sh (429 retry + Maven Central mirror), and qa-gates-selftest resolves the instrumented test
APK's dependencies BEFORE the emulator starts. Main push run 49123579067 (d80fa65): qa-gates-selftest's emulator step
called ./gradlew directly, resolved kotlinx-coroutines-test 1.9.0 / hamcrest-library 1.3 for the first time there and
died on 'Received status code 429' (':qa-tests:checkTestedAppObfuscationDebug FAILED') - the third infra-red run of
this job (48181296647, 49103853931, 49123579067)."""
import pathlib
import re
import sys
import unittest

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE.parents[1]))
import wflib  # noqa: E402


def steps(name):
    wf = wflib.load((ROOT / '.github' / 'workflows' / name).read_text(encoding='utf-8'))
    for job in wf['jobs'].values():
        for step in job.get('steps', []):
            yield step


def emulator_scripts(name):
    return [s['with']['script'] for s in steps(name)
            if str(s.get('uses', '')).startswith('reactivecircus/android-emulator-runner')]


GRADLE_CALL = re.compile(r'(?m)^(?P<line>.*\b(?:\./gradlew|gradle-retry\.sh)\b.*)$')


class EmulatorGradleRetry(unittest.TestCase):
    def assert_all_retried(self, name):
        scripts = emulator_scripts(name)
        self.assertTrue(scripts, f'{name}: no emulator step')
        calls = [m.group('line').strip() for s in scripts for m in GRADLE_CALL.finditer(s)]
        self.assertTrue(calls, f'{name}: no Gradle call in the emulator step')
        for c in calls:
            self.assertRegex(c, r'^bash scripts/ui/gradle-retry\.sh ', f'{name}: a bare Gradle call on the emulator: {c}')

    def test_qa_gates_selftest_emulator_gradle_is_retried(self):
        self.assert_all_retried('qa-gates-selftest.yml')

    def test_scan_emulator_gradle_is_retried(self):
        self.assert_all_retried('scan.yml')

    def test_qa_tests_androidtest_apk_is_built_before_the_emulator(self):
        before = []
        for s in steps('qa-gates-selftest.yml'):
            if str(s.get('uses', '')).startswith('reactivecircus/android-emulator-runner'):
                break
            before.append(str(s.get('run', '')))
        self.assertTrue(any('gradle-retry.sh' in r and ':qa-tests:assembleDebugAndroidTest' in r for r in before),
                        'qa-gates-selftest: :qa-tests:assembleDebugAndroidTest must run under gradle-retry.sh '
                        'before the emulator step')


if __name__ == '__main__':
    unittest.main()
