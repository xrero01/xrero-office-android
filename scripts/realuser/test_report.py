"""Self-test of scripts/realuser/report.py: a known failure (an OPEN ledger finding a row checks, status XFAIL) is
listed apart in the totals and never counted as a PASS.

Why (skeptic review of test/harness-r2 round 1): B3.3 now reads the reading view's native page capsule, which shows
the right page, so it PASSES while F-015 (the web status bar's "Page X of Y" follows the caret, web/xr-host.js) is
still OPEN in edit mode. B3.4 checks F-015 in edit mode and records XFAIL while it reproduces (realuser Known.f015);
the report must show that row as a known failure, not hide it among the passes or drop it from the totals.

    python3 -m unittest discover -s scripts/realuser -p "test_*.py" -v
"""
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
REPORT = HERE / 'report.py'


def run_report(steps):
    with tempfile.TemporaryDirectory() as d:
        dev = pathlib.Path(d) / 'realuser-out'
        dev.mkdir()
        (dev / 'steps-b-200p.json').write_text(json.dumps({'test': 'b-200p', 'steps': steps, 'metrics': {}}),
                                               encoding='utf-8')
        r = subprocess.run([sys.executable, str(REPORT), d, '--profile', 'API 36 phone', '--app-commit', 'abc'],
                           capture_output=True, text=True, encoding='utf-8')
        return r


class KnownFailuresInTheReport(unittest.TestCase):
    STEPS = [
        {'id': 'B3.3', 'title': 'the page indicator shows the page on screen after scrolling', 'status': 'PASS',
         'detail': "indicator 'Page 200 of 200' from the reading view's page capsule"},
        {'id': 'B3.4', 'title': "edit mode: the web status bar's page label after a finger scroll (known failure F-015)",
         'status': 'XFAIL', 'detail': "known failure F-015 (OPEN, web/xr-host.js): the web status bar says 'Page 180 of "
                                      "200' while page 158 is on screen"},
        {'id': 'B10', 'title': 'reopen from Recent', 'status': 'FAIL', 'detail': "'real-200p' is not in Home's Recent"},
    ]

    def test_totals_list_the_known_failure_apart_and_not_as_a_pass(self):
        r = run_report(self.STEPS)
        self.assertEqual(r.returncode, 0, r.stderr)
        head = next(l for l in r.stdout.splitlines() if l.startswith('**'))
        self.assertIn('1 PASS', head, head)
        self.assertIn('1 FAIL', head, head)
        self.assertIn('1 known failure (XFAIL, not a pass): B3.4 F-015', head, head)

    def test_the_known_failure_row_shows_its_status(self):
        r = run_report(self.STEPS)
        row = next(l for l in r.stdout.splitlines() if l.startswith('| B3.4 '))
        self.assertIn('**XFAIL**', row)

    def test_no_known_failure_no_mention(self):
        r = run_report([s for s in self.STEPS if s['status'] != 'XFAIL'])
        head = next(l for l in r.stdout.splitlines() if l.startswith('**'))
        self.assertNotIn('XFAIL', head, head)


if __name__ == '__main__':
    unittest.main()
