#!/usr/bin/env python3
"""Self-test of the stress harness's device-independent decisions (tools/stress/xr.py, run_suite.py, summarize.py),
with adb, logcat and the accessibility tree faked. Run by build.yml (checks):

    python3 -m unittest discover -s tools/stress -p "test_*.py" -v

What it pins (main 47fad63, stress runs 47776422829 / 47781653996):
  - the WebView gate's TOO_OLD line ("XrWebViewGate: ... TOO_OLD - older than 105") is the answer on an image whose
    WebView is below the minimum: open_editor returns 'too-old' at once instead of waiting 300 s for an XrEditor line
    that never comes ("no 'ready' in 300 s" x 57 FAIL rows on API 29);
  - such an editor scenario is BLOCKED (never PASS / FAIL) and the update screen must be on top: a missing screen FAILs;
  - a failed `adb install` ("Broken pipe (32)") stops the suite loudly instead of 10 "run-as: unknown package" rows;
  - summarize.py counts BLOCKED.
"""
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import xr  # noqa: E402
import run_suite  # noqa: E402

GATE_LINE = ("12-07 08:17:49.793  4321  4321 I XrWebViewGate: WebView com.google.android.webview 74.0.3729.185 "
             "(major 74, minimum 105): TOO_OLD - older than 105")
READY_LINE = "12-07 08:17:52.100  4321  4321 I XrEditor: docx ready in 2345 ms"
CHANGED_LINE = ("12-07 08:17:49.793  4321  4321 I XrWebViewGate: WebView com.google.android.webview 133.0.6943.137 "
                "(major 133, minimum 105): UNAVAILABLE - WebView just changed, loading it in a moment")


class FakeLog:
    """xr.Logcat without adb: the lines the app logged after the start"""

    def __init__(self, lines):
        self.lines = list(lines)

    def mark(self):
        return 0

    def text(self, since=0):
        return "\n".join(self.lines)

    def wait(self, pattern, since, timeout, fail_pattern=None):
        import re
        for ln in self.lines:
            if re.search(pattern, ln):
                return ln
        time.sleep(min(timeout, 0.05))
        return None

    def grep(self, pattern, since=0):
        import re
        return [ln for ln in self.lines if re.search(pattern, ln)]


def tmpdir(test):
    d = tempfile.mkdtemp(prefix="xr-stress-test-")
    test.addCleanup(shutil.rmtree, d, True)
    return d


def fake_sh(cmd, timeout=180):
    if cmd.startswith("am start"):
        return "Starting: Intent { cmp=com.xrero.office/.editor.EditorActivity }\nStatus: ok\n"
    return ""


class OpenEditorTest(unittest.TestCase):
    def setUp(self):
        self.run_ = xr.Run(tmpdir(self), "29", "lifecycle")

    def open_with(self, lines, timeout=2):
        self.run_.log = FakeLog(lines)
        with mock.patch.object(xr, "sh", side_effect=fake_sh):
            t0 = time.time()
            r = self.run_.open_editor("s2.docx", timeout=timeout)
            return r, time.time() - t0

    def test_gate_too_old_line_is_the_answer(self):
        (st, v), dt = self.open_with([GATE_LINE], timeout=2)
        self.assertEqual(st, "too-old", f"the gate's TOO_OLD line must end the wait (got {st}: {v})")
        self.assertIn("TOO_OLD", v)
        self.assertLess(dt, 1.5, "no waiting for an XrEditor line that never comes")

    def test_ready_is_still_ready(self):
        (st, v), _ = self.open_with(["I XrWebViewGate: WebView x 133 (major 133, minimum 105): READY - ok", READY_LINE])
        self.assertEqual((st, v), ("ready", 2345))

    def test_transient_unavailable_is_not_too_old(self):
        # "just changed, loading it in a moment" passes by itself: keep waiting for the editor
        (st, v), _ = self.open_with([CHANGED_LINE], timeout=0.2)
        self.assertEqual(st, "failed")

    def test_editor_own_too_old_line_still_counts(self):
        (st, _), _ = self.open_with(["I XrEditor: WebView 74 -> too old"])
        self.assertEqual(st, "too-old")


class FakeRun:
    """the parts of xr.Run that run_suite.editor_or_blocked uses"""

    def __init__(self, screen_shown):
        self.rows = []
        self.screen_shown = screen_shown

    def update_screen(self, timeout=20):
        return self.screen_shown, "title 'Update Android System WebView', button 'Update on Google Play'" \
            if self.screen_shown else "title None, button None, top activity com.xrero.office/.MainActivity"

    def record(self, scenario, check, status, detail="", shots=None, data=None):
        self.rows.append((scenario, check, status, detail))

    def check(self, scenario, check, ok, detail="", shot_name=None, data=None):
        self.record(scenario, check, "PASS" if ok else "FAIL", detail)

    def info(self, scenario, check, detail="", shot_name=None, data=None):
        self.record(scenario, check, "INFO", detail)


class BlockedTest(unittest.TestCase):
    def test_too_old_is_blocked_with_the_update_screen_checked(self):
        r = FakeRun(screen_shown=True)
        self.assertFalse(run_suite.editor_or_blocked(r, "2-rotate-fold-dark", "too-old", GATE_LINE))
        statuses = [s for _, _, s, _ in r.rows]
        self.assertIn("BLOCKED", statuses)
        self.assertIn("PASS", statuses)          # the update screen is there
        self.assertNotIn("FAIL", statuses)
        self.assertNotIn("SKIP", statuses)

    def test_too_old_without_the_update_screen_fails(self):
        r = FakeRun(screen_shown=False)
        run_suite.editor_or_blocked(r, "4-renderer-sigkill", "too-old", GATE_LINE)
        self.assertIn("FAIL", [s for _, _, s, _ in r.rows], "TOO_OLD but no update screen = the app is wrong")

    def test_no_ready_is_still_a_failure(self):
        r = FakeRun(screen_shown=False)
        self.assertFalse(run_suite.editor_or_blocked(r, "6-open-close-leaks", "failed", "no 'ready' in 300 s"))
        self.assertEqual([s for _, _, s, _ in r.rows], ["FAIL"])


class InstallTest(unittest.TestCase):
    BROKEN = ("adb: failed to install stress-in/app-debug.apk: cmd: Failure calling service package: "
              "Broken pipe (32)")

    def setup_with(self, install_answers, pm_path):
        run = xr.Run(tmpdir(self), "29", "lifecycle")
        answers = list(install_answers)

        def fake_adb(args, timeout=180, binary=False, data=None):
            if args and args[0] == "install":
                return answers.pop(0) if answers else self.BROKEN
            return ""

        def fake_sh2(cmd, timeout=180):
            if cmd.startswith("pm path"):
                return pm_path
            return ""

        with mock.patch.object(xr, "adb", side_effect=fake_adb), mock.patch.object(xr, "sh", side_effect=fake_sh2), \
                mock.patch.object(xr, "wait_boot", return_value=True), mock.patch.object(xr, "root", return_value=True), \
                mock.patch.object(xr, "Logcat", side_effect=lambda path: FakeLog([])), \
                mock.patch.object(xr.time, "sleep"):
            try:
                facts = run.setup("app-debug.apk")
                return run, facts, None
            except Exception as e:  # noqa: BLE001
                return run, None, e

    def test_failed_install_stops_loudly(self):
        run, facts, err = self.setup_with([self.BROKEN] * 3, pm_path="")
        self.assertIsNotNone(err, "a failed adb install must not be stored and ignored")
        self.assertIsInstance(err, xr.InstallFailed)
        self.assertIn("Broken pipe", str(err))
        fails = [r for r in run.results if r["status"] == "FAIL"]
        self.assertTrue(fails and "installed" in fails[0]["check"], run.results)
        with open(os.path.join(run.out, "device.json"), encoding="utf-8") as fh:
            dev = json.load(fh)
        self.assertIn("Broken pipe", dev["install"])

    def test_install_retried_after_a_transient_failure(self):
        run, facts, err = self.setup_with([self.BROKEN, "Performing Streamed Install\nSuccess\n"],
                                          pm_path="package:/data/app/~~x/com.xrero.office-y/base.apk")
        self.assertIsNone(err)
        self.assertIn("Success", facts["install"])

    def test_place_without_the_app_says_so(self):
        run = xr.Run(tmpdir(self), "29", "lifecycle")
        f = os.path.join(run.out, "blank.docx")
        with open(f, "wb") as fh:
            fh.write(b"PK" + b"x" * 2000)
        with mock.patch.object(xr, "adb", return_value=""), \
                mock.patch.object(xr, "sh", return_value="run-as: unknown package: com.xrero.office"):
            with self.assertRaises(xr.InstallFailed) as cm:
                run.place(f, "s2.docx")
        self.assertIn("not installed", str(cm.exception))


class SummarizeTest(unittest.TestCase):
    def test_blocked_is_counted(self):
        root = pathlib.Path(tmpdir(self))
        d = root / "stress-out-api29-lifecycle" / "api29-lifecycle"
        d.mkdir(parents=True)
        (d / "results.json").write_text(json.dumps({"api": "29", "suite": "lifecycle", "series": {}, "results": [
            {"scenario": "2-rotate-fold-dark", "check": "the app shows its update screen", "status": "PASS",
             "detail": "", "shots": []},
            {"scenario": "2-rotate-fold-dark", "check": "editor scenario", "status": "BLOCKED", "detail": "WebView 74",
             "shots": []}]}), encoding="utf-8")
        md, js = root / "s.md", root / "f.json"
        p = subprocess.run([sys.executable, str(HERE / "summarize.py"), str(root), "--md", str(md), "--json", str(js)],
                           capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)
        text = md.read_text(encoding="utf-8")
        self.assertIn("| BLOCKED |", text)
        self.assertIn("| 29 | lifecycle | 1 | 0 | 0 | 0 | 1 | 0 | 0 |", text)  # PASS FAIL ERROR INVALID BLOCKED SKIP INFO
        self.assertEqual(json.loads(js.read_text(encoding="utf-8")), [])


    def test_xfail_is_counted_listed_and_never_a_failure(self):
        """F-002 part 2b: the kill-1s 'ON_STOP save' check is XFAIL (a known ledger finding): it has its own
        column and section, it is not a PASS, and it is not written to the failures json."""
        root = pathlib.Path(tmpdir(self))
        d = root / "stress-out-api36-lifecycle" / "api36-lifecycle"
        d.mkdir(parents=True)
        (d / "results.json").write_text(json.dumps({"api": "36", "suite": "lifecycle", "series": {}, "results": [
            {"scenario": "3-background-kill-1s", "check": "no data loss", "status": "PASS", "detail": "", "shots": []},
            {"scenario": "3-background-kill-1s", "check": "the ON_STOP save wrote the typed text before the app went away",
             "status": "XFAIL", "detail": "F-002 part 2b", "shots": []}]}), encoding="utf-8")
        md, js = root / "s.md", root / "f.json"
        p = subprocess.run([sys.executable, str(HERE / "summarize.py"), str(root), "--md", str(md), "--json", str(js)],
                           capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)
        text = md.read_text(encoding="utf-8")
        self.assertIn("| INFO | XFAIL | folder |", text)
        self.assertIn("| 36 | lifecycle | 1 | 0 | 0 | 0 | 0 | 0 | 0 | 1 |", text)  # ... BLOCKED SKIP INFO XFAIL
        self.assertIn("## XFAIL", text)
        self.assertIn("3-background-kill-1s / the ON_STOP save wrote the typed text", text)
        self.assertEqual(json.loads(js.read_text(encoding="utf-8")), [])

if __name__ == "__main__":
    unittest.main()
