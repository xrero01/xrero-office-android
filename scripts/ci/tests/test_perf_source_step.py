"""Self-test of perf.yml's "Source under test" step (job bench), run as GitHub runs it (`bash -e -o pipefail`) with a
stub scripts/perf/engine_trace_preview.py: since contract v2 (fa2961e) the preview exits 1 when the tree IMPLEMENTS
the contract, and the step's old `python3 ... | tee` + `RC=${PIPESTATUS[0]}` ended the step at that exit 1 before RC
was read, so every engine-contract row said NOT MEASURED (perf runs on main 47fad63). The step must:
  exit 1 + the script's "implements the perf trace contract v2" line -> ok=true (measure);
  exit 2 (cannot apply)                                                -> ok=false, the step itself succeeds;
  exit 1 from a Python error (no such line, or a traceback) / any other code -> the step fails loudly;
  the branch rows never call the preview                               -> ok=true."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

import yaml

HERE = pathlib.Path(__file__).resolve()
PERF = HERE.parents[3] / '.github' / 'workflows' / 'perf.yml'
BASH = shutil.which('bash')
GIT = shutil.which('git')

STUB = '''import sys
mode = {mode!r}
if mode == "applied":
    print("test session: app/src/release TestSession = the debug one, switched on (runner only)")
    print("the editor implements the perf trace contract v2: only the CI diagnostic is applied")
    sys.exit(1)
if mode == "cannot":
    print("engine-contract preview NOT applied: the editor does not implement the perf trace contract v2")
    sys.exit(2)
if mode == "crash":
    raise RuntimeError("boom")
if mode == "applied-then-crash":
    print("the editor implements the perf trace contract v2: only the CI diagnostic is applied")
    raise RuntimeError("the diagnostic could not be written")
sys.exit(0)
'''


def step_script():
    wf = yaml.safe_load(PERF.read_text(encoding='utf-8'))
    for s in wf['jobs']['bench']['steps']:
        if s.get('name') == 'Source under test':
            return s['run']
    raise AssertionError('perf.yml bench has no "Source under test" step')


@unittest.skipIf(BASH is None or GIT is None, 'bash / git not available')
class PerfSourceStep(unittest.TestCase):
    def run_step(self, source, mode):
        d = pathlib.Path(tempfile.mkdtemp(prefix='perf-src-'))
        self.addCleanup(shutil.rmtree, d, True)
        (d / 'scripts' / 'perf').mkdir(parents=True)
        (d / 'scripts' / 'perf' / 'engine_trace_preview.py').write_text(STUB.format(mode=mode), encoding='utf-8')
        (d / 'scripts' / 'perf' / 'check_trace_contract.py').write_text('print("trace contract: ok")\n',
                                                                       encoding='utf-8')
        git = [GIT, '-c', 'user.name=t', '-c', 'user.email=t@example.invalid', '-c', 'commit.gpgsign=false']
        subprocess.run(git + ['init', '-q'], cwd=d, check=True)
        subprocess.run(git + ['add', '-A'], cwd=d, check=True)
        subprocess.run(git + ['commit', '-q', '-m', 'perf source step self-test'], cwd=d, check=True)
        script = step_script().replace('${{ matrix.source }}', source)
        (d / 'step.sh').write_text(script, encoding='utf-8', newline='\n')
        out = d / 'github-output.txt'
        out.write_text('', encoding='utf-8')
        env = dict(os.environ, GITHUB_OUTPUT=str(out))
        # GitHub's default shell for `run:` on Linux runners: bash --noprofile --norc -eo pipefail {0}
        p = subprocess.run([BASH, '--noprofile', '--norc', '-eo', 'pipefail', 'step.sh'], cwd=d, env=env,
                           capture_output=True, text=True)
        oks = [ln.split('=', 1)[1] for ln in out.read_text(encoding='utf-8').splitlines() if ln.startswith('ok=')]
        return p.returncode, oks, p.stdout + p.stderr

    def test_contract_applied_is_measured(self):
        rc, oks, log = self.run_step('engine-contract', 'applied')
        self.assertEqual((rc, oks), (0, ['true']), log)

    def test_cannot_apply_is_not_measured_and_the_step_passes(self):
        rc, oks, log = self.run_step('engine-contract', 'cannot')
        self.assertEqual((rc, oks), (0, ['false']), log)

    def test_a_python_error_fails_the_step(self):
        rc, oks, log = self.run_step('engine-contract', 'crash')
        self.assertNotEqual(rc, 0, log)
        self.assertNotIn('true', oks, log)

    def test_a_python_error_after_the_applied_line_fails_the_step(self):
        rc, oks, log = self.run_step('engine-contract', 'applied-then-crash')
        self.assertNotEqual(rc, 0, log)
        self.assertNotIn('true', oks, log)

    def test_an_unexpected_exit_fails_the_step(self):
        rc, oks, log = self.run_step('engine-contract', 'zero')
        self.assertNotEqual(rc, 0, log)
        self.assertNotIn('true', oks, log)

    def test_branch_rows_do_not_call_the_preview(self):
        rc, oks, log = self.run_step('branch', 'crash')
        self.assertEqual((rc, oks), (0, ['true']), log)


if __name__ == '__main__':
    unittest.main()
