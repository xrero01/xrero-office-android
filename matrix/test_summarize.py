"""Self-test of the matrix verdict step (F-029): a cell whose instrumentation crashed must fail its emulator job.

    python3 -m unittest discover -s matrix -p "test_*.py" -v      (build.yml runs it on every push)

Run 47590027980 had 13 cells with "Process crashed" whose emulator jobs were green: "PASS / FAIL of this emulator"
printed the tables and always exited 0.
"""
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
SUMMARIZE = HERE / "summarize.py"


def write_cell(root, cid, steps, instrument=None):
    d = root / cid
    d.mkdir(parents=True)
    (d / "cell.json").write_text(json.dumps({"cell": cid, "suite": "cell", "steps": steps}), encoding="utf-8")
    if instrument is not None:
        (d / "instrument-cell.txt").write_text(instrument, encoding="utf-8")


def run(root, *extra):
    return subprocess.run([sys.executable, str(SUMMARIZE), str(root), *extra], capture_output=True, text=True)


PASS_STEPS = [{"step": "new", "editor": "word", "status": "PASS"}, {"step": "saved-text", "editor": "word", "status": "PASS"}]


class VerdictExitCode(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_crashed_cell_fails_the_step(self):
        write_cell(self.root, "api36-phone-en-light-1.0", PASS_STEPS)
        write_cell(self.root, "api36-phone-ar-dark-1.0", PASS_STEPS[:1],
                   "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n"
                   "Process crashed while executing cell(com.xrero.office.matrix.MatrixCellTest)\n")
        r = run(self.root, "--fail-on", "CRASH,FAIL")
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("api36-phone-ar-dark-1.0 CRASH", r.stderr)
        self.assertNotIn("api36-phone-en-light-1.0", r.stderr)
        self.assertIn("| Verdict |", r.stdout, "the tables are still printed")

    def test_failed_step_fails_the_step(self):
        write_cell(self.root, "api34-tablet-en-dark-2.0",
                   [{"step": "saved-text", "editor": "word", "status": "FAIL", "detail": "text lost"}],
                   "INSTRUMENTATION_CODE: -1\n")
        r = run(self.root, "--fail-on", "CRASH,FAIL")
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("api34-tablet-en-dark-2.0 FAIL", r.stderr)

    def test_passing_and_blocked_cells_pass(self):
        write_cell(self.root, "api29-phone-en-light-1.0", PASS_STEPS, "INSTRUMENTATION_CODE: -1\n")
        write_cell(self.root, "api29-phone-ar-dark-1.0",
                   [{"step": "open", "editor": "word", "status": "BLOCKED", "detail": "WebView too old"}],
                   "INSTRUMENTATION_CODE: -1\n")
        r = run(self.root, "--fail-on", "CRASH,FAIL")
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_no_results_fails_the_step(self):
        """an emulator job whose cells wrote nothing at all has not passed"""
        r = run(self.root, "--fail-on", "CRASH,FAIL")
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("no matrix results", r.stderr)

    def test_without_fail_on_it_only_reports(self):
        write_cell(self.root, "api36-tablet-ar-light-2.0", PASS_STEPS[:1], "Process crashed while executing cell\n")
        self.assertEqual(run(self.root).returncode, 0, "the report job reads every cell and must not stop on one")


if __name__ == "__main__":
    unittest.main()
