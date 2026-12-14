"""Self-tests of scripts/ui/gradle-retry.sh with a fake ./gradlew: a transient network failure is absorbed inside
the job (no workflow rerun, no "Attempt #2" e-mail), a real failure is never retried (a network retry must not hide a
flaky test), and the Maven Central mirror is added from the second attempt on."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve()
WRAPPER = HERE.parents[2] / 'ui' / 'gradle-retry.sh'
BASH = shutil.which('bash')

FAKE = r'''#!/bin/bash
# fake gradlew: attempt N prints the N-th scripted outcome (fake-plan.txt, one per line: ok | net | real | netreal | other)
n=$(( $(cat calls.txt 2>/dev/null || echo 0) + 1 )); echo $n > calls.txt
echo "args: $*" >> args.txt
case "$(sed -n "${n}p" fake-plan.txt)" in
  ok) echo "BUILD SUCCESSFUL"; exit 0 ;;
  net) echo "> Could not resolve com.example:lib:1.0."; echo "   > Received status code 429 from server: Too Many Requests"; exit 1 ;;
  real) echo "> There were failing tests. See the report at: file:///x/index.html"; exit 1 ;;
  netreal) echo "Received status code 429 from server"; echo "3 tests completed, 1 failed"; exit 1 ;;
  notfound) echo "   > Could not find org.robolectric:robolectric:4.18.1."; echo "     Searched in the following locations:"; exit 1 ;;
  *) echo "e: file:///x/A.kt:1:1 Unresolved reference: foo"; exit 1 ;;
esac
'''


@unittest.skipIf(BASH is None, 'bash not available')
class GradleRetry(unittest.TestCase):
    def run_plan(self, plan, keep=None):
        d = tempfile.mkdtemp()
        p = pathlib.Path(d)
        (p / 'gradlew').write_text(FAKE, encoding='utf-8', newline='\n')
        os.chmod(p / 'gradlew', 0o755)
        (p / 'fake-plan.txt').write_text('\n'.join(plan) + '\n', encoding='utf-8', newline='\n')
        env = dict(os.environ, GRADLE_RETRY_WAIT_SCALE='0', RUNNER_TEMP=d)
        env.pop('GRADLE_RETRY_KEEP_LOG', None)
        if keep:
            env['GRADLE_RETRY_KEEP_LOG'] = keep
        out = subprocess.run([BASH, WRAPPER.as_posix(), '--no-daemon', 'assembleDebug'], cwd=d, env=env,
                             capture_output=True, text=True)
        calls = int((p / 'calls.txt').read_text().strip())
        args = (p / 'args.txt').read_text().splitlines()
        self.kept = (p / keep).read_text(encoding='utf-8') if keep and (p / keep).exists() else None
        shutil.rmtree(d, ignore_errors=True)
        return out.returncode, calls, args, out.stdout

    def test_transient_429_is_absorbed_in_the_job(self):
        rc, calls, args, out = self.run_plan(['net', 'ok'])
        print(f'\n[gradle-retry self-test] plan net,ok -> exit {rc} after {calls} gradle attempts; last line: {out.strip().splitlines()[-1]}')
        self.assertEqual((rc, calls), (0, 2))
        self.assertIn('-Dorg.gradle.internal.repository.max.retries=8', args[0])
        self.assertNotIn('central-mirror.gradle', args[0])
        self.assertIn('--init-script', args[1])
        self.assertIn('central-mirror.gradle', args[1])

    def test_a_dependency_maven_central_could_not_find_is_retried_through_the_mirror(self):
        # runs 49195437204 / 49200498605: 'Could not find org.robolectric:robolectric:4.18.1.' (the pom is there)
        rc, calls, args, _o = self.run_plan(['notfound', 'ok'])
        self.assertEqual((rc, calls), (0, 2))
        self.assertIn('central-mirror.gradle', args[1])

    def test_real_failure_is_not_retried(self):
        self.assertEqual(self.run_plan(['real', 'ok'])[:2], (1, 1))
        self.assertEqual(self.run_plan(['other', 'ok'])[:2], (1, 1))

    def test_network_error_next_to_a_failed_test_is_not_retried(self):
        self.assertEqual(self.run_plan(['netreal', 'ok'])[:2], (1, 1))

    def test_gives_up_after_four_network_failures(self):
        rc, calls, _a, _o = self.run_plan(['net', 'net', 'net', 'net', 'ok'])
        self.assertEqual((rc, calls), (1, 4))

    def test_keep_log_holds_the_last_attempt_only_and_keeps_the_exit_code(self):
        # expect=fail proofs (GRADLE_RETRY_KEEP_LOG): the verdict reads which tasks failed from this file; a network
        # attempt that was retried must not be in it, and the exit code must stay the step's own
        rc, calls, _a, _o = self.run_plan(['net', 'real'], keep='gradle-proof.log')
        self.assertEqual((rc, calls), (1, 2))
        self.assertIn('There were failing tests', self.kept)
        self.assertNotIn('429', self.kept)
        rc, _c, _a, _o = self.run_plan(['ok'], keep='gradle-proof.log')
        self.assertEqual(rc, 0)
        self.assertIn('BUILD SUCCESSFUL', self.kept)
        self.run_plan(['ok'])
        self.assertIsNone(self.kept)


if __name__ == '__main__':
    unittest.main()
