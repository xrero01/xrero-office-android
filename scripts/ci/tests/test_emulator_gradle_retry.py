"""Every Gradle call of qa-gates-selftest.yml and scan.yml that runs inside the emulator goes through
scripts/ui/gradle-retry.sh (429 retry + Maven Central mirror). Main push run 49123579067 (d80fa65): qa-gates-selftest's emulator step
called ./gradlew directly; the step before it had passed only through the mirror on its second attempt, so the
emulator's own resolution of ':qa-tests:checkTestedAppObfuscationDebug' went to Maven Central again and died on 'Received status code 429' (':qa-tests:checkTestedAppObfuscationDebug FAILED') - the third infra-red run of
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
        calls = [seg.strip() for s in scripts for m in GRADLE_CALL.finditer(s) for seg in m.group('line').split(';')
                 if re.search(r'\./gradlew\b|gradle-retry\.sh', seg)]
        self.assertTrue(calls, f'{name}: no Gradle call in the emulator step')
        for c in calls:
            self.assertRegex(c, r'^bash scripts/ui/gradle-retry\.sh ', f'{name}: a bare Gradle call on the emulator: {c}')

    def test_qa_gates_selftest_emulator_gradle_is_retried(self):
        self.assert_all_retried('qa-gates-selftest.yml')

    def test_scan_emulator_gradle_is_retried(self):
        self.assert_all_retried('scan.yml')

    def test_editor_chrome_emulator_gradle_is_retried(self):
        # main push run 49212521480 (95b1cba): the emulator step's bare ./gradlew died on 'Plugin [id:
        # org.jetbrains.kotlin.plugin.compose ...] was not found' right after the step before it passed through the mirror
        self.assert_all_retried('editor-chrome.yml')

    def test_no_workflow_has_a_bare_gradle_call_on_an_emulator(self):
        for wf in sorted((ROOT / '.github' / 'workflows').glob('*.yml')):
            for s in emulator_scripts(wf.name):
                for seg in re.split(r'[;\n]', s):
                    if re.search(r'\./gradlew\b|gradle-retry\.sh', seg):
                        self.assertRegex(seg.strip(), r'^bash scripts/ui/gradle-retry\.sh ', f'{wf.name}: {seg.strip()}')


if __name__ == '__main__':
    unittest.main()
