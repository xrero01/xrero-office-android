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


def proc(rc=0, out=b"", err=b""):
    return subprocess.CompletedProcess(args=["adb"], returncode=rc, stdout=out, stderr=err)


OFFLINE = proc(1, b"", b"adb: device offline\n")


class AdbOfflineTest(unittest.TestCase):
    """Stress round 2 (run 49124310030, API 36 lowram, main d80fa65): 'adb: device offline' was read as an answer -
    pidof's error text as "app alive" (a false PASS) and an empty `exec-out cat` as an empty document (a false
    data-loss FAIL, '5-low-ram-large.docx ... empty file; original paragraphs lost 2240 of 2240')."""

    def adb_with(self, answers):
        calls = []
        plan = list(answers)

        def fake_run(cmd, **kw):
            calls.append(cmd)
            if cmd[1:2] == ["wait-for-device"]:
                return proc()
            return plan.pop(0) if plan else OFFLINE

        return calls, mock.patch.object(xr.subprocess, "run", side_effect=fake_run)

    def test_offline_is_waited_for_once_then_raises_never_an_answer(self):
        calls, p = self.adb_with([OFFLINE, OFFLINE])
        with p, mock.patch.object(xr.time, "sleep"):
            with self.assertRaises(xr.AdbOffline):
                xr.sh("pidof com.xrero.office")
        self.assertIn(["adb", "wait-for-device"], calls, "a device offline is waited for before giving up")

    def test_pid_is_never_alive_while_offline(self):
        _, p = self.adb_with([OFFLINE, OFFLINE])
        with p, mock.patch.object(xr.time, "sleep"):
            with self.assertRaises(xr.Infra):
                xr.pid()

    def test_offline_then_back_gives_the_real_answer(self):
        _, p = self.adb_with([OFFLINE, proc(0, b"3316\n")])
        with p, mock.patch.object(xr.time, "sleep"):
            self.assertEqual(xr.pid(), 3316)

    def test_pidof_without_the_app_is_none_not_offline(self):
        _, p = self.adb_with([proc(1, b"", b"")])
        with p:
            self.assertIsNone(xr.pid())


class PullDocTest(unittest.TestCase):
    """pull_doc compares the bytes with the size the device lists for the file; a short or failed pull is INFRA."""

    DOC = b"PK\x03\x04" + b"x" * 5000

    def pull_with(self, size_answers, cat_answers):
        sizes, cats = list(size_answers), list(cat_answers)

        def fake_run(cmd, **kw):
            if cmd[1:2] == ["wait-for-device"]:
                return proc()
            if "stat" in cmd[-1:] or any("stat -c" in c for c in cmd if isinstance(c, str)):
                return sizes.pop(0) if sizes else OFFLINE
            if "cat" in cmd:
                return cats.pop(0) if cats else OFFLINE
            return proc()

        run = xr.Run(tmpdir(self), "36", "lowram")
        return run, mock.patch.object(xr.subprocess, "run", side_effect=fake_run)

    def test_empty_pull_of_a_full_file_is_infra_not_an_empty_document(self):
        run, p = self.pull_with([proc(0, b"10486089\n")] * 3, [OFFLINE, proc(1, b"", b"error: closed\n")] * 2)
        with p, mock.patch.object(xr.time, "sleep"):
            with self.assertRaises(xr.Infra):
                run.pull_doc("large.docx")

    def test_short_pull_is_retried_once(self):
        n = str(len(self.DOC)).encode()
        run, p = self.pull_with([proc(0, n + b"\n")] * 2, [proc(0, self.DOC[:100]), proc(0, self.DOC)])
        with p, mock.patch.object(xr.time, "sleep"):
            self.assertEqual(run.pull_doc("large.docx"), self.DOC)
        self.assertEqual(run.last_pull["device_bytes"], len(self.DOC))

    def test_a_file_that_really_is_empty_on_the_device_is_returned_as_empty(self):
        # real data loss must stay a FAIL of the scenario, never hidden as INFRA
        run, p = self.pull_with([proc(0, b"0\n")], [proc(0, b"")])
        with p, mock.patch.object(xr.time, "sleep"):
            self.assertEqual(run.pull_doc("large.docx"), b"")
        self.assertEqual(run.last_pull["device_bytes"], 0)


class InfraVerdictTest(unittest.TestCase):
    def test_device_offline_in_a_cell_is_infra_not_fail_or_pass(self):
        r = FakeRun(screen_shown=False)

        def cell():
            r.check("5-low-ram-large.docx", "onTrimMemory(RUNNING_CRITICAL) with the document open: app alive",
                    xr.pid() is not None)

        with mock.patch.object(xr, "sh", side_effect=xr.AdbOffline("adb: device offline (after wait-for-device)")):
            run_suite.infra_cell(r, "5-low-ram-large.docx", cell)
        statuses = [s for _, _, s, _ in r.rows]
        self.assertEqual(statuses, ["INFRA"], r.rows)
        self.assertIn("device offline", r.rows[0][3])

    def test_summary_lists_infra(self):
        root = pathlib.Path(tmpdir(self))
        d = root / "stress-out-api36-lowram" / "api36-lowram"
        d.mkdir(parents=True)
        (d / "results.json").write_text(json.dumps({"api": "36", "suite": "lowram", "series": {}, "results": [
            {"scenario": "5-low-ram-large.docx", "check": "cell", "status": "INFRA", "detail": "adb: device offline",
             "shots": []}]}), encoding="utf-8")
        md, js = root / "s.md", root / "f.json"
        p = subprocess.run([sys.executable, str(HERE / "summarize.py"), str(root), "--md", str(md), "--json", str(js)],
                           capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("- INFRA API 36 lowram 5-low-ram-large.docx", md.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
