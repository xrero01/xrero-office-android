"""Self-tests of the perf workflows' own shell steps (docs/perf/PERF.md, finding F-014).

perf.yml's bench job, step "Source under test", is tested by test_perf_source_step.py (the same text as
test/harness-r2 02d264d: a crash or an unknown exit of engine_trace_preview.py FAILS the step). Here: what happens
after it - an engine-contract row that is NOT MEASURED fails its job (the signed-in rows are the editor's only gate
since the branch rows are reported only; zero measured is not green).

scripts/perf/run-perf.sh bench, run with a stand-in `adb` (its /proc/stat busy for the first reads, then idle): each
cold-start state (baseline profile, no profile) is its own instrumentation run, started only after the device was
seen settled (>= QUIET_IDLE % idle twice in a row). Run 47776439248 measured the baseline-profile launches first,
right after the emulator booted and the app was installed, on a device busy with its own post-boot work, and gated
them against the no-profile launches measured later on a calmer device (2377 vs 1620 ms).

scripts/perf/report.py on a made-up result folder: the editor's 5 s gate applies to the signed-in rows
(engine-contract: source.txt says the CI test session is on); a signed-out row's editor is behind the account wall,
never on screen, and is reported, not gated (it failed every branch row of run 47776439248). The baseline-profile row
says what ART compiled the app with after that run (speed-profile = the profile was applied)."""
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
PERF = ROOT / '.github' / 'workflows' / 'perf.yml'
RUN_PERF = ROOT / 'scripts' / 'perf' / 'run-perf.sh'
REPORT = ROOT / 'scripts' / 'perf' / 'report.py'
BASH = shutil.which('bash')
GIT = shutil.which('git')

IMPLEMENTS = 'the editor implements the perf trace contract v2: only the CI diagnostic is applied'


def stub(code, lines):
    body = ''.join('print(%r)\n' % l for l in lines)
    return 'import sys\n' + body + 'sys.exit(%d)\n' % code


# a stand-in adb: every call is logged; `shell cat /proc/stat` answers cumulative counters, 100 ticks per read, of
# which 10 idle for the first FAKE_BUSY reads and 95 after them; `am instrument` answers one passed test
FAKE_ADB = r"""#!/bin/bash
echo "$*" >> "$FAKE_DIR/adb.log"
case "$*" in
  "shell cat /proc/stat")
    n=$(( $(cat "$FAKE_DIR/stat-n" 2>/dev/null || echo 0) + 1 )); echo $n > "$FAKE_DIR/stat-n"
    echo "stat-read $n" >> "$FAKE_DIR/adb.log"
    idle=0; k=1
    while [ $k -le $n ]; do if [ $k -le "$FAKE_BUSY" ]; then idle=$((idle + 10)); else idle=$((idle + 95)); fi; k=$((k + 1)); done
    echo "cpu  $((100 * n - idle)) 0 0 $idle 0 0 0 0 0 0"
    echo "cpu0 0 0 0 0 0 0 0 0 0 0" ;;
  *"am instrument"*) echo "INSTRUMENTATION_STATUS_CODE: 0"; echo "OK (1 test)" ;;
esac
exit 0
"""


@unittest.skipIf(BASH is None, 'bash not available')
class RunPerfQuietDevice(unittest.TestCase):
    def run_bench(self, busy, quiet_max_s='60'):
        d = pathlib.Path(tempfile.mkdtemp())
        try:
            (d / 'bin').mkdir()
            (d / 'bin' / 'adb').write_text(FAKE_ADB, encoding='utf-8', newline='\n')
            os.chmod(d / 'bin' / 'adb', 0o755)
            for f in ('app.apk', 'bench.apk'):
                (d / f).write_bytes(b'0' * 1024)
            env = dict(os.environ, FAKE_DIR=d.as_posix(), FAKE_BUSY=str(busy), QUIET_STEP_S='0',
                       QUIET_MAX_S=quiet_max_s, PATH=str(d / 'bin') + os.pathsep + os.environ.get('PATH', ''))
            p = subprocess.run([BASH, RUN_PERF.as_posix(), 'bench', (d / 'app.apk').as_posix(),
                                (d / 'bench.apk').as_posix(), (d / 'out').as_posix()],
                               cwd=d, env=env, capture_output=True, text=True, timeout=300)
            log = (d / 'adb.log').read_text(encoding='utf-8').splitlines() if (d / 'adb.log').exists() else []
            return p.stdout + p.stderr, log
        finally:
            shutil.rmtree(d, ignore_errors=True)

    @staticmethod
    def startup_calls(log):
        """[(index in the log, the instrument call)] of the StartupBenchmark runs"""
        return [(i, l) for i, l in enumerate(log) if 'am instrument' in l and 'StartupBenchmark' in l]

    def test_each_cold_start_state_runs_alone_on_a_settled_device(self):
        out, log = self.run_bench(busy=4)
        calls = self.startup_calls(log)
        print('\n[run-perf.sh quiet device] startup runs: %s' % [c.split('-e class ')[-1].split()[0] for _, c in calls])
        self.assertEqual(len(calls), 2, 'one instrumentation run per compilation state:\n' + '\n'.join(log))
        self.assertIn('#coldStartToHomeBaselineProfile', calls[0][1])
        self.assertIn('#coldStartToHomeNoProfile', calls[1][1])
        installs = [i for i, l in enumerate(log) if l.startswith('install ')]
        prev = installs[-1] if installs else -1
        for i, call in calls:
            reads = [int(l.split()[1]) for l in log[prev:i] if l.startswith('stat-read ')]
            # settled = the last two 5 s windows before the run were idle (reads after the FAKE_BUSY busy ones)
            self.assertGreaterEqual(len(reads), 3, 'no settled-device wait before ' + call)
            self.assertGreater(reads[-2], 4, 'the run started while the device was still busy: ' + call)
            prev = i
        self.assertIn('quiet before startup-bp: yes', out)
        self.assertIn('quiet before startup-none: yes', out)

    def test_a_device_that_never_settles_is_measured_and_says_so(self):
        out, log = self.run_bench(busy=10 ** 6, quiet_max_s='1')
        self.assertEqual(len(self.startup_calls(log)), 2, out)
        self.assertIn('quiet before startup-bp: NO', out)


def metric(median):
    return {'median': median, 'minimum': median, 'maximum': median, 'runs': [median] * 5}


class ReportGates(unittest.TestCase):
    """report.py: which rows gate (exit 1 on a miss) and what the baseline-profile row says"""

    def report(self, signed_in, editor_ms, dexopt, args=()):
        """editor_ms None: the editor tests SKIPPED themselves (skip-<test>.json), as in a tree without the contract"""
        d = pathlib.Path(tempfile.mkdtemp())
        try:
            editor = {} if editor_ms is None else {'editorReadyNewDocument': {'editorReadyFirstMs': metric(editor_ms)},
                                                   'editorReadyArabic50Pages': {'editorReadyFirstMs': metric(editor_ms)}}
            for run, benches in (('startup-bp', {'coldStartToHomeBaselineProfile': {'timeToInitialDisplayMs': metric(900)}}),
                                 ('startup-none', {'coldStartToHomeNoProfile': {'timeToInitialDisplayMs': metric(1100)}}),
                                 ('editor', editor)):
                (d / 'device-out' / run).mkdir(parents=True)
                (d / 'device-out' / run / 'x-benchmarkData.json').write_text(json.dumps(
                    {'benchmarks': [{'name': k, 'metrics': v} for k, v in benches.items()]}), encoding='utf-8')
                (d / ('instrument-%s.txt' % run)).write_text('OK (1 test)\n', encoding='utf-8')
            if editor_ms is None:
                for t in ('editorReadyNewDocument', 'editorReadyArabic50Pages'):
                    (d / 'device-out' / 'editor' / ('skip-%s.json' % t)).write_text(json.dumps(
                        {'test': t, 'reason': 'the build does not implement the trace contract'}), encoding='utf-8')
            (d / 'device-out' / 'memory').mkdir(parents=True)
            (d / 'device-out' / 'memory' / 'memory-ar50p.json').write_text(json.dumps(
                {'runs': [{'totalPssKb': 600000, 'appPssKb': 90000}], 'problems': [], 'device': {}}), encoding='utf-8')
            (d / 'instrument-memory.txt').write_text('OK (1 test)\n', encoding='utf-8')
            (d / 'source.txt').write_text('commit under test: abc\n' + (
                'TestSession = the debug one, switched on\n' if signed_in else ''), encoding='utf-8')
            (d / 'quiet-startup-bp.txt').write_text('quiet before startup-bp: yes after 40 s (idle % per 5 s: 31 85 90)\n'
                                                     'device idle during startup-bp: 61 % (app included)\n', encoding='utf-8')
            (d / 'dexopt-startup-bp.txt').write_text(dexopt, encoding='utf-8')
            p = subprocess.run([sys.executable, str(REPORT), str(d), '--label', 't', '--gate-startup',
                                '--json', str(d / 'r.json')] + list(args), capture_output=True, text=True)
            rows = json.loads((d / 'r.json').read_text(encoding='utf-8'))['rows'] if (d / 'r.json').exists() else []
            return p.returncode, p.stdout + p.stderr, rows
        finally:
            shutil.rmtree(d, ignore_errors=True)

    def editor_verdicts(self, rows):
        return [r['verdict'] for r in rows if r['what'].endswith('XR.editor.ready')]

    def test_signed_out_editor_is_reported_not_gated(self):
        rc, out, rows = self.report(False, 5600, '  [com.xrero.office]\n    x86_64: [status=speed-profile] [reason=cmdline]\n')
        verdicts = self.editor_verdicts(rows)
        print('\n[report.py] signed out, editor 5600 ms -> exit %d, %s' % (rc, verdicts))
        self.assertEqual(len(verdicts), 2, out)
        self.assertTrue(all(v.startswith('over target (reported: signed out') for v in verdicts), out)
        self.assertEqual(rc, 0, out)

    def test_signed_in_editor_is_gated(self):
        rc, out, rows = self.report(True, 5600, '')
        self.assertEqual(self.editor_verdicts(rows), ['FAIL', 'FAIL'], out)
        self.assertEqual(rc, 1, out)
        rc, out, rows = self.report(True, 4900, '')
        self.assertEqual((rc, self.editor_verdicts(rows)), (0, ['PASS', 'PASS']), out)

    def test_baseline_profile_row_says_what_art_compiled(self):
        _, out, rows = self.report(True, 4000, '  [com.xrero.office]\n    path: /data/app/x/base.apk\n'
                                               '      x86_64: [status=speed-profile] [reason=cmdline] [primary-abi]\n')
        art = [r for r in rows if r['what'].startswith('&nbsp;&nbsp;ART after the baseline-profile run')]
        self.assertEqual([(r['value'], r['verdict']) for r in art], [('speed-profile', 'applied')], out)
        _, out, rows = self.report(True, 4000, '  [com.xrero.office]\n      x86_64: [status=verify] [reason=install]\n')
        art = [r for r in rows if r['what'].startswith('&nbsp;&nbsp;ART after the baseline-profile run')]
        self.assertEqual([r['verdict'] for r in art], ['NOT applied (reported)'], out)
        self.assertTrue(any('quiet before startup-bp: yes after 40 s' in r['what'] for r in rows), out)

    def test_a_signed_in_row_must_measure_the_editor(self):
        # perf.yml passes --require-signed-in on the engine-contract rows: their editor rows are the only editor gate,
        # so a SKIPPED editor there fails (without the flag a skip stays a skip, as on the branch rows)
        rc, out, rows = self.report(True, None, '')
        print('\n[report.py] signed in, editor skipped -> exit %d without --require-signed-in' % rc)
        self.assertEqual(rc, 0, out)
        verdicts = [r['verdict'] for r in rows if r['what'].startswith('Editor ready')]
        self.assertEqual(len(verdicts), 2, out)
        self.assertTrue(all(v.startswith('SKIPPED') for v in verdicts), out)
        rc, out, rows = self.report(True, None, '', ['--require-signed-in'])
        verdicts = [r['verdict'] for r in rows if r['what'].startswith('Editor ready')]
        print('[report.py] signed in, editor skipped, --require-signed-in -> exit %d, %s' % (rc, verdicts))
        self.assertEqual(rc, 1, out)
        self.assertEqual(len(verdicts), 2, out)
        self.assertTrue(all(v.startswith('FAIL: skipped on a row that must measure it') for v in verdicts), out)
        rc, out, _ = self.report(True, 4000, '', ['--require-signed-in'])
        self.assertEqual(rc, 0, out)

    def test_require_signed_in_fails_a_signed_out_source(self):
        rc, out, rows = self.report(False, 4000, '', ['--require-signed-in'])
        self.assertEqual(rc, 1, out)
        self.assertTrue(any(r['verdict'].startswith('FAIL: this row must measure the signed-in editor') for r in rows), out)


@unittest.skipIf(BASH is None, 'bash not available')
class PerfReportStep(unittest.TestCase):
    """perf.yml bench, step "Report (targets) -> run summary", run as GitHub runs it, when "Source under test" said
    ok=false (the preview could not apply): the branch rows end green (signed out, reported only), an engine-contract
    row fails its job - the signed-in rows are the editor's only gate, and zero measured is not green."""

    def run_step(self, source, ok):
        wf = yaml.safe_load(PERF.read_text(encoding='utf-8'))
        steps = [s for s in wf['jobs']['bench']['steps'] if s.get('name') == 'Report (targets) -> run summary']
        self.assertEqual(len(steps), 1, 'perf.yml bench: one step "Report (targets) -> run summary"')
        values = {'steps.src.outputs.ok': ok, 'matrix.source': source, 'matrix.profile': 'normal', 'matrix.ram': '4096M'}
        script = re.sub(r'\$\{\{\s*([^}]*?)\s*\}\}', lambda m: values.get(m.group(1), ''), steps[0]['run'])
        d = pathlib.Path(tempfile.mkdtemp())
        try:
            (d / 'source.txt').write_text('commit under test: abc\n', encoding='utf-8')
            (d / 'step.sh').write_text(script, encoding='utf-8', newline='\n')
            env = dict(os.environ, GITHUB_STEP_SUMMARY=(d / 'summary.md').as_posix())
            p = subprocess.run([BASH, '--noprofile', '--norc', '-eo', 'pipefail', 'step.sh'], cwd=d, env=env,
                               capture_output=True, text=True)
            return p.returncode, p.stdout + p.stderr
        finally:
            shutil.rmtree(d, ignore_errors=True)

    def test_an_engine_contract_row_not_measured_fails_its_job(self):
        rc, log = self.run_step('engine-contract', 'false')
        print('\n[perf.yml Report] engine-contract NOT MEASURED -> exit %d' % rc)
        self.assertNotEqual(rc, 0, log)
        self.assertIn('::error::engine-contract / normal NOT MEASURED', log)

    def test_a_branch_row_not_measured_stays_reported(self):
        rc, log = self.run_step('branch', 'false')
        self.assertEqual(rc, 0, log)
        self.assertIn('NOT MEASURED: the source could not be prepared', log)


if __name__ == '__main__':
    unittest.main()
