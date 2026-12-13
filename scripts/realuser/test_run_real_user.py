"""Self-test of scripts/realuser/run-real-user.sh with a fake `adb` (no emulator): the real-user tests start only
after MediaProvider's boot-time scan of the shared storage has ended.

Why (real-user run 47776416885, API 36 phone, main 47fad63): MediaProvider logged "Scanned external_primary due to
REASON_MOUNTED" at 08:16:53.558, 0.35 s after A2.2's long-press on real-30sheets.xlsx in the Files app. DocumentsUI
reloaded its Downloads listing ("Content updated" x10), the reload dropped the selection ("No active selection",
"Finishing action mode"), and More options showed the folder's menu without "Open with": A2.2 FAILED although the app
was never reached. The script now records MediaProvider's log from boot on and waits for that line.

    python3 -m unittest discover -s scripts/realuser -p "test_*.py" -v
"""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
SCRIPT = HERE / 'run-real-user.sh'
BASH = shutil.which('bash')

FAKE_ADB = r'''#!/bin/bash
# a fake adb: logs every call with its time, answers what run-real-user.sh reads
echo "$(date +%s.%N) $*" >> "$FAKE_ADB_LOG"
case "$*" in
  "logcat -v time -s MediaProvider:I")
    sleep "$FAKE_SCAN_DELAY"
    echo "12-07 08:16:53.227 I/MediaProvider( 1575): Scanned internal due to REASON_MOUNTED, found 227 items in 85281ms"
    echo "12-07 08:16:53.558 I/MediaProvider( 1575): Scanned external_primary due to REASON_MOUNTED, found 19 items in 173ms"
    echo "$(date +%s.%N) SCAN-LOGGED" >> "$FAKE_ADB_LOG"
    exec sleep 600 ;;
  "shell wm size") echo "Physical size: 1080x2400" ;;
  *"am instrument"*) echo "OK (1 test)" ;;
esac
exit 0
'''


@unittest.skipIf(BASH is None, 'bash not available')
class RunRealUserScanWait(unittest.TestCase):
    def run_script(self, scan_delay):
        d = pathlib.Path(tempfile.mkdtemp(prefix='xr-realuser-test-'))
        self.addCleanup(shutil.rmtree, d, True)
        (d / 'bin').mkdir()
        adb = d / 'bin' / 'adb'
        adb.write_text(FAKE_ADB, encoding='utf-8', newline='\n')
        adb.chmod(0o755)
        (d / 'fx').mkdir()
        for f in ('real-200p.docx', 'real-30sheets.xlsx', 'real-60slides.pptx'):
            (d / 'fx' / f).write_bytes(b'PK')
        (d / 'app.apk').write_bytes(b'PK')
        (d / 'test.apk').write_bytes(b'PK')
        log = d / 'adb-calls.txt'
        env = dict(os.environ, FAKE_ADB_LOG=log.as_posix(), FAKE_SCAN_DELAY=str(scan_delay))
        # the fake adb first on PATH (a POSIX path list: Git Bash on Windows, bash on the runner)
        env['PATH'] = (d / 'bin').as_posix() + os.pathsep + env.get('PATH', '')
        p = subprocess.run([BASH, '-c', 'export PATH="$1:$PATH"; exec bash "$2" "$3" "$4" "$5" "$6"', '_',
                            (d / 'bin').as_posix(), SCRIPT.as_posix(), (d / 'app.apk').as_posix(),
                            (d / 'test.apk').as_posix(), (d / 'fx').as_posix(), (d / 'out').as_posix()],
                           cwd=d, env=env, capture_output=True, text=True, timeout=240)
        calls = []
        for ln in log.read_text(encoding='utf-8').splitlines():
            t, _, what = ln.partition(' ')
            calls.append((float(t), what))
        return p, calls

    def first(self, calls, needle):
        return next((t for t, w in calls if needle in w), None)

    def test_tests_start_after_the_boot_scan(self):
        p, calls = self.run_script(scan_delay=12)
        out = p.stdout + p.stderr
        self.assertEqual(p.returncode, 0, out)
        logcat = self.first(calls, 'logcat -v time -s MediaProvider:I')
        self.assertIsNotNone(logcat, "MediaProvider's log is not recorded from boot on:\n" + out)
        scan = self.first(calls, 'SCAN-LOGGED')
        instrument = self.first(calls, 'am instrument')
        self.assertIsNotNone(scan, out)
        self.assertIsNotNone(instrument, out)
        self.assertGreaterEqual(instrument, scan,
                                "the first test ran before MediaProvider's boot scan ended (A2.2's dropped selection)")
        self.assertIn('Scanned external_primary due to REASON_MOUNTED', out)

    def test_no_wait_when_the_scan_is_over(self):
        p, calls = self.run_script(scan_delay=0)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn('waited ', p.stdout)
        waited = int(p.stdout.split('waited ', 1)[1].split(' ', 1)[0])
        self.assertLess(waited, 10, p.stdout)


if __name__ == '__main__':
    unittest.main()
