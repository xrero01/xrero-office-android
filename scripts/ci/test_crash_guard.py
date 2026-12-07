#!/usr/bin/env python3
"""Tests of crash_guard.py on excerpts of real emulator logs (fixtures/crash-guard/):
  api36-java-crash     matrix run 47590027980, api36-phone-ar-dark-1.0: FATAL EXCEPTION (RejectedExecutionException at
                       EditorEngine.save) after Back - F-029 on WebView 133
  api33-native-abort   the same run, api33-phone-ar-dark-1.0: the same exception thrown into the WebView's callback;
                       Chromium aborts the process ([FATAL:jni_android.cc] -> SIGTRAP tombstone) - F-029 on WebView 109
  clean-other-app-anr  the same run, api36-foldable-en-light-1.0: the LAUNCHER's ANR, a passing cell (must not count)
  app-anr-and-dropbox  written for the test: an ANR of the app, a bridge exception, dropbox entries (ours and not)
  envkill              an instrumentation output matrix/run-device.sh renamed as the emulator's own trouble (skipped)
  (in the test)        a LifecycleKillTest phase-1 run that reached its planned SIGKILL (*.plannedkill.txt, skipped)
Run: python3 scripts/ci/test_crash_guard.py
"""
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
FIX = HERE / "fixtures" / "crash-guard"
sys.path.insert(0, str(HERE))
import crash_guard  # noqa: E402


def run(*paths):
    with tempfile.TemporaryDirectory() as t:
        js = pathlib.Path(t) / "g.json"
        rc = crash_guard.main([str(p) for p in paths] + ["--json", str(js)])
        return rc, json.loads(js.read_text(encoding="utf-8"))


class CrashGuardTest(unittest.TestCase):

    def test_java_crash_of_the_app_fails_with_its_stack(self):
        rc, r = run(FIX / "api36-java-crash")
        self.assertEqual(rc, 1)
        java = [f for f in r["findings"] if f["kind"] == "java-crash"]
        self.assertEqual(len(java), 1, r["findings"])
        self.assertIn("RejectedExecutionException", java[0]["summary"])
        self.assertTrue(any("EditorEngine.save(EditorEngine.kt:305)" in s for s in java[0]["stack"]), java[0]["stack"])
        self.assertEqual(java[0]["pid"], "10224")
        self.assertTrue(any(f["kind"] == "instrumentation" for f in r["findings"]))
        self.assertEqual(r["incidents"], 1)

    def test_chromium_abort_and_tombstone_of_the_app_fail(self):
        rc, r = run(FIX / "api33-native-abort")
        self.assertEqual(rc, 1)
        kinds = [f["kind"] for f in r["findings"]]
        self.assertIn("native-crash", kinds)
        summaries = " ".join(f["summary"] for f in r["findings"])
        self.assertIn("tombstone of com.xrero.office pid 13638", summaries)
        self.assertIn("SIGTRAP", summaries)
        self.assertIn("jni_android", summaries)
        self.assertEqual(r["incidents"], 1)

    def test_another_apps_anr_is_not_the_app(self):
        rc, r = run(FIX / "clean-other-app-anr")
        self.assertEqual(rc, 0, r["findings"])
        self.assertEqual(r["verdict"], "PASS")

    def test_app_anr_bridge_exception_and_dropbox_entries(self):
        rc, r = run(FIX / "app-anr-and-dropbox")
        self.assertEqual(rc, 1)
        kinds = sorted(f["kind"] for f in r["findings"])
        self.assertEqual(kinds, ["anr", "bridge", "dropbox", "dropbox"], r["findings"])
        anr = next(f for f in r["findings"] if f["kind"] == "anr")
        self.assertIn("Input dispatching timed out", anr["summary"])
        dropbox = " ".join(f["summary"] for f in r["findings"] if f["kind"] == "dropbox")
        self.assertIn("data_app_crash", dropbox)
        self.assertIn("SYSTEM_TOMBSTONE", dropbox)
        self.assertNotIn("nexuslauncher", dropbox)

    def test_emulator_trouble_renamed_by_the_harness_is_skipped(self):
        rc, r = run(FIX / "envkill")
        self.assertEqual(rc, 0, r["findings"])

    def test_a_planned_kill_of_the_lifecycle_test_is_skipped_any_other_process_crash_is_not(self):
        # LifecycleKillTest phase 1 ends in the SIGKILL the test makes on purpose; run-engine-tests.sh keeps such a run
        # as instrument-<case>.plannedkill.txt only once the test wrote that it reached that kill
        out = ("INSTRUMENTATION_STATUS: class=com.xrero.office.engine.LifecycleKillTest\n"
               "INSTRUMENTATION_STATUS: test=a1_kill1sAfterHome\nINSTRUMENTATION_STATUS_CODE: 1\n"
               "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n")
        with tempfile.TemporaryDirectory() as t:
            d = pathlib.Path(t)
            (d / "instrument-kill-1s.plannedkill.txt").write_text(out, encoding="utf-8")
            rc, r = run(d)
            self.assertEqual(rc, 0, r["findings"])
            (d / "instrument-kill-after.txt").write_text(out, encoding="utf-8")
            rc, r = run(d)
            self.assertEqual(rc, 1, r["findings"])
            self.assertEqual([f["file"] for f in r["findings"]], ["instrument-kill-after.txt"])

    def test_process_names(self):
        self.assertTrue(crash_guard.is_app("com.xrero.office", "com.xrero.office"))
        self.assertTrue(crash_guard.is_app("com.xrero.office:remote", "com.xrero.office"))
        self.assertTrue(crash_guard.is_app("om.xrero.office", "com.xrero.office"))
        self.assertFalse(crash_guard.is_app("com.xrero.office.test", "com.xrero.office"))
        self.assertFalse(crash_guard.is_app("com.google.android.webview:sandboxed_process0", "com.xrero.office"))
        self.assertFalse(crash_guard.is_app("s.nexuslauncher", "com.xrero.office"))

    def test_command_line_exit_code(self):
        bad = subprocess.run([sys.executable, str(HERE / "crash_guard.py"), str(FIX / "api36-java-crash")],
                             capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(bad.returncode, 1, bad.stdout + bad.stderr)
        self.assertIn("FAIL", bad.stdout)
        good = subprocess.run([sys.executable, str(HERE / "crash_guard.py"), str(FIX / "clean-other-app-anr")],
                              capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(good.returncode, 0, good.stdout + good.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
