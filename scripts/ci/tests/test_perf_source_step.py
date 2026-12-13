"""perf.yml 'Source under test' runs under GitHub's `bash -e` (+ its own `set -uo pipefail`): engine_trace_preview.py
answers exit 1 when the editor already implements the trace contract v2 (= the normal case), so the step must go on
to ok=true, not die on the pipeline's status. Run 49124270300 (main d80fa65): 'the editor implements the perf trace
contract v2: only the CI diagnostic is applied' then 'Process completed with exit code 1' - both engine-contract rows
red with no numbers. Exit 2 (cannot apply) = ok=false and a green step; any other status fails the step."""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE.parents[1]))
import wflib  # noqa: E402

BASH = shutil.which('bash')


def source_step():
    wf = wflib.load((ROOT / '.github' / 'workflows' / 'perf.yml').read_text(encoding='utf-8'))
    for job in wf['jobs'].values():
        for step in job.get('steps', []):
            if step.get('name') == 'Source under test':
                return step['run']
    raise AssertionError("perf.yml has no 'Source under test' step")


@unittest.skipIf(BASH is None, 'bash not available')
class PerfSourceStep(unittest.TestCase):
    def run_step(self, preview_exit, source='engine-contract'):
        d = pathlib.Path(tempfile.mkdtemp(prefix='perf-src-'))
        self.addCleanup(shutil.rmtree, d, True)
        subprocess.run(['git', 'init', '-q', str(d)], check=True)
        subprocess.run(['git', '-C', str(d), '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q',
                        '--allow-empty', '-m', 'under test'], check=True)
        (d / 'scripts' / 'perf').mkdir(parents=True)
        (d / 'scripts' / 'perf' / 'engine_trace_preview.py').write_text(
            f"print('the editor implements the perf trace contract v2: only the CI diagnostic is applied')\n"
            f"raise SystemExit({preview_exit})\n", encoding='utf-8')
        (d / 'scripts' / 'perf' / 'check_trace_contract.py').write_text("print('contract ok')\n", encoding='utf-8')
        script = source_step().replace('${{ matrix.source }}', source)
        (d / 'step.sh').write_text(script, encoding='utf-8', newline='\n')
        out = d / 'gh-output.txt'
        out.write_text('', encoding='utf-8')
        py = d / 'bin'
        py.mkdir()
        (py / 'python3').write_text(f'#!/bin/sh\nexec "{pathlib.Path(sys.executable).as_posix()}" "$@"\n',
                                    encoding='utf-8', newline='\n')
        os.chmod(py / 'python3', 0o755)
        env = dict(os.environ, GITHUB_OUTPUT=str(out), PATH=f"{py}{os.pathsep}{os.environ.get('PATH', '')}")
        # exactly GitHub's default run shell: bash --noprofile --norc -eo pipefail
        p = subprocess.run([BASH, '--noprofile', '--norc', '-eo', 'pipefail', 'step.sh'], cwd=d, env=env,
                           capture_output=True, text=True)
        return p, out.read_text(encoding='utf-8')

    def test_contract_implemented_exit_1_goes_on_to_measure(self):
        p, out = self.run_step(1)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn('ok=true', out)

    def test_cannot_apply_exit_2_is_not_measured_and_green(self):
        p, out = self.run_step(2)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn('ok=false', out)
        self.assertNotIn('ok=true', out)

    def test_a_crash_of_the_preview_fails_the_step(self):
        p, out = self.run_step(3)
        self.assertNotEqual(p.returncode, 0)
        self.assertNotIn('ok=true', out)

    def test_branch_rows_do_not_run_the_preview(self):
        p, out = self.run_step(3, source='branch')
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn('ok=true', out)


if __name__ == '__main__':
    unittest.main()
