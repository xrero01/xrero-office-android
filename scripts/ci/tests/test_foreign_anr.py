"""Another app's "isn't responding" dialog on the emulator is infrastructure, never a product failure.
Main push run 49145293818 (8ff1db6), job 151182509119 (API 33 keyboard corpus): logcat 'Dropping injected touch event
... window "Application Not Responding: com.google.android.apps.nexuslauncher"' from 18:30:10, during the IME replay;
only scripts/engine/run-engine-tests.sh set hide_error_dialogs, and later, so the dialog already on screen stayed and
all 10 shipped-editor rounds failed with 'Targeted input event injection ... not directed at a window owned by uid'.
Checks: every emulator suite hides error dialogs and closes system dialogs BEFORE its suite starts
(scripts/ci/emulator-run.sh before its case, scripts/ime/run-ime-replay.sh before the instrumentation), and the
classifier scripts/ci/foreign_anr.py on the saved log lines."""
import pathlib
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE.parents[1]))

LAUNCHER = ('12-13 18:30:10.884 W/InputDispatcher(  512): Dropping injected touch event: window '
            '"Application Not Responding: com.google.android.apps.nexuslauncher" is not owned by uid 10174')
OWN = 'I/ActivityManager: ANR in com.xrero.office (com.xrero.office/.editor.EditorActivity) - window ' \
      '"Application Not Responding: com.xrero.office"'
INJECT = ('INSTRUMENTATION_RESULT: error=java.lang.IllegalArgumentException: Targeted input event injection from '
          'pid 4434 was not directed at a window owned by uid 10174.')


def before(text, marker, anchor):
    """the index of the first line containing marker is lower than the first line containing anchor"""
    lines = text.splitlines()
    m = next((i for i, l in enumerate(lines) if marker in l and not l.lstrip().startswith('#')), None)
    a = next((i for i, l in enumerate(lines) if anchor in l and not l.lstrip().startswith('#')), None)
    return m is not None and a is not None and m < a


class Dialogs(unittest.TestCase):
    def test_emulator_run_hides_dialogs_before_every_suite(self):
        sh = (ROOT / 'scripts' / 'ci' / 'emulator-run.sh').read_text(encoding='utf-8')
        self.assertTrue(before(sh, 'hide_error_dialogs 1', 'case "$SUITE" in'), 'hide_error_dialogs before the case')
        self.assertTrue(before(sh, 'CLOSE_SYSTEM_DIALOGS', 'case "$SUITE" in'), 'CLOSE_SYSTEM_DIALOGS before the case')

    def test_ime_replay_hides_dialogs_before_the_instrumentation(self):
        sh = (ROOT / 'scripts' / 'ime' / 'run-ime-replay.sh').read_text(encoding='utf-8')
        self.assertTrue(before(sh, 'hide_error_dialogs 1', 'am instrument'))
        self.assertTrue(before(sh, 'CLOSE_SYSTEM_DIALOGS', 'am instrument'))

    def test_classifier_on_saved_lines(self):
        import foreign_anr
        self.assertEqual(foreign_anr.packages(INJECT + '\n' + LAUNCHER), ['com.google.android.apps.nexuslauncher'])
        self.assertEqual(foreign_anr.packages(OWN), [])          # the app's own ANR is a product failure
        self.assertEqual(foreign_anr.packages(INJECT), [])       # an injection error alone proves nothing
        with tempfile.TemporaryDirectory() as d:
            f = pathlib.Path(d, 'logcat.txt')
            f.write_text(INJECT + '\n' + LAUNCHER + '\n' + LAUNCHER + '\n', encoding='utf-8')
            r = subprocess.run([sys.executable, str(HERE.parents[1] / 'foreign_anr.py'), str(f)],
                               capture_output=True, text=True)
            self.assertEqual((r.returncode, r.stdout.split()), (0, ['com.google.android.apps.nexuslauncher']))
            f.write_text(OWN + '\n', encoding='utf-8')
            r = subprocess.run([sys.executable, str(HERE.parents[1] / 'foreign_anr.py'), str(f)],
                               capture_output=True, text=True)
            self.assertEqual((r.returncode, r.stdout.strip()), (1, ''))


if __name__ == '__main__':
    unittest.main()
