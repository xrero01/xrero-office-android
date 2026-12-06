"""Self-tests of scripts/ci/check_triggers.py and the glob / matrix helpers of scripts/ci/wflib.py.
python3 -m unittest discover -s scripts/ci/tests -v   (build.yml job ci-hygiene)"""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[1]))
import check_triggers  # noqa: E402
import wflib  # noqa: E402

REPO_WF = HERE.parents[3] / '.github' / 'workflows'

BUILD = textwrap.dedent('''\
    name: build
    on:
      workflow_dispatch:
        inputs:
          modules: {type: string, default: ""}
          expect: {type: choice, options: [pass, fail], default: pass}
          expect_failing: {type: string, default: ""}
          expect_reason: {type: string, default: ""}
      push:
        branches: [main, "integrate/**"]
      pull_request:
    jobs:
      checks:
        runs-on: ubuntu-24.04
        steps: [{run: "true"}, {uses: actions/upload-artifact@v7, with: {name: checks-reports, path: x}}]
      modules:
        runs-on: ubuntu-24.04
        env: {ALL: "alpha", EXPECT: "${{ inputs.expect }}"}
        steps:
          - name: Refuse expect=fail on main and integrate/**
            run: |
              case "$GITHUB_REF" in refs/heads/main|refs/heads/integrate/*) [ "$EXPECT" = fail ] && exit 1 ;; esac
              true
      alpha:
        needs: modules
        if: contains(needs.modules.outputs.list, ' alpha ')
        uses: ./.github/workflows/alpha.yml
    ''')
ALPHA = textwrap.dedent('''\
    name: alpha
    on:
      workflow_dispatch:
      workflow_call:
    concurrency:
      group: ${{ github.workflow == 'alpha' && format('alpha-{0}', github.ref) || format('alpha-{0}-in-{1}-{2}', github.ref, github.workflow, github.run_id) }}
      cancel-in-progress: true
    jobs:
      t:
        runs-on: ubuntu-24.04
        steps: [{uses: actions/upload-artifact@v7, with: {name: alpha-out, path: x}}]
    ''')


def run_check(files):
    with tempfile.TemporaryDirectory() as d:
        for name, text in files.items():
            (pathlib.Path(d) / name).write_text(text, encoding='utf-8')
        return check_triggers.check(d)


class CheckTriggers(unittest.TestCase):
    def test_this_repository_passes(self):
        rep = check_triggers.check(REPO_WF)
        self.assertEqual(rep.errors, [], '\n'.join(rep.errors))

    def test_minimal_layout_passes(self):
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA})
        self.assertEqual(rep.errors, [])

    def test_module_with_push_fails(self):
        bad = ALPHA.replace('  workflow_call:\n', '  workflow_call:\n  push:\n    branches: [main]\n')
        rep = run_check({'build.yml': BUILD, 'alpha.yml': bad})
        self.assertTrue(any('alpha.yml' in e and 'push' in e for e in rep.errors), rep.errors)

    def test_module_without_run_id_group_fails(self):
        bad = ALPHA.replace("group: ${{ github.workflow == 'alpha' && format('alpha-{0}', github.ref) || format('alpha-{0}-in-{1}-{2}', github.ref, github.workflow, github.run_id) }}",
                            'group: alpha-${{ github.ref }}')
        rep = run_check({'build.yml': BUILD, 'alpha.yml': bad})
        self.assertTrue(any('github.run_id' in e for e in rep.errors), rep.errors)

    def test_module_without_dispatch_fails(self):
        bad = ALPHA.replace('  workflow_dispatch:\n', '')
        rep = run_check({'build.yml': BUILD, 'alpha.yml': bad})
        self.assertTrue(any('workflow_dispatch' in e for e in rep.errors), rep.errors)

    def test_new_push_workflow_on_integrate_fails(self):
        extra = 'name: beta\non:\n  push:\n    branches: ["fix/beta", "integrate/**"]\njobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n'
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'beta.yml': extra})
        self.assertTrue(any('beta.yml' in e and 'integrate/x' in e for e in rep.errors), rep.errors)

    def test_push_without_branch_filter_fails(self):
        extra = 'name: beta\non:\n  push:\n    paths: ["beta/**"]\njobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n'
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'beta.yml': extra})
        self.assertTrue(any('beta.yml' in e and 'main' in e for e in rep.errors), rep.errors)

    def test_push_on_other_branch_only_warns(self):
        extra = 'name: crash\non:\n  push:\n    branches: [fix/crash]\n  workflow_dispatch:\njobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n'
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'crash.yml': extra})
        self.assertEqual(rep.errors, [])
        self.assertTrue(any('crash.yml' in w for w in rep.warnings), rep.warnings)

    def test_dispatch_only_outside_the_list_fails(self):
        extra = 'name: gamma\non:\n  workflow_dispatch:\njobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n'
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'gamma.yml': extra})
        self.assertTrue(any('gamma.yml' in e and 'no class' in e for e in rep.errors), rep.errors)

    def test_pull_request_outside_allow_list_fails(self):
        bad = ALPHA.replace('  workflow_call:\n', '  workflow_call:\n  pull_request:\n    paths: ["alpha/**"]\n')
        rep = run_check({'build.yml': BUILD, 'alpha.yml': bad})
        self.assertTrue(any('pull_request' in e for e in rep.errors), rep.errors)

    def test_pull_request_target_fails(self):
        extra = 'name: matrix\non:\n  workflow_dispatch:\n  pull_request_target:\njobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n'
        rep = run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'matrix.yml': extra})
        self.assertTrue(any('pull_request_target' in e for e in rep.errors), rep.errors)

    def test_build_trigger_change_fails(self):
        rep = run_check({'build.yml': BUILD.replace('[main, "integrate/**"]', '[main]'), 'alpha.yml': ALPHA})
        self.assertTrue(any('push must stay' in e for e in rep.errors), rep.errors)
        rep = run_check({'build.yml': BUILD.replace('default: pass', 'default: fail'), 'alpha.yml': ALPHA})
        self.assertTrue(any('inputs must stay' in e for e in rep.errors), rep.errors)

    def test_all_list_and_call_jobs_must_agree(self):
        rep = run_check({'build.yml': BUILD.replace('ALL: "alpha"', 'ALL: "alpha delta"'), 'alpha.yml': ALPHA})
        self.assertTrue(any('differ' in e for e in rep.errors), rep.errors)
        no_call = BUILD.split('  alpha:\n')[0]
        rep = run_check({'build.yml': no_call, 'alpha.yml': ALPHA})
        self.assertTrue(any('differ' in e for e in rep.errors), rep.errors)

    def test_call_job_with_name_or_wrong_id_fails(self):
        named = BUILD.replace('  alpha:\n    needs: modules\n', '  alpha:\n    name: Alpha\n    needs: modules\n')
        rep = run_check({'build.yml': named, 'alpha.yml': ALPHA})
        self.assertTrue(any('has a name' in e for e in rep.errors), rep.errors)
        renamed = BUILD.replace('  alpha:\n    needs: modules\n', '  al:\n    needs: modules\n')
        rep = run_check({'build.yml': renamed, 'alpha.yml': ALPHA})
        self.assertTrue(any('not the file stem' in e for e in rep.errors), rep.errors)

    def test_artifact_name_collision_fails(self):
        clash = ALPHA.replace('name: alpha-out', 'name: checks-reports')
        rep = run_check({'build.yml': BUILD, 'alpha.yml': clash})
        self.assertTrue(any("'checks-reports'" in e for e in rep.errors), rep.errors)

    def test_store_graphics_exception(self):
        sg = ('name: store-graphics\non:\n  workflow_dispatch:\n  push:\n    branches: [main]\n'
              '    paths: ["store/graphics/**", ".github/workflows/store-graphics.yml"]\n'
              '  pull_request:\n    paths: ["store/graphics/**", ".github/workflows/store-graphics.yml"]\n'
              'jobs: {t: {runs-on: x, steps: [{run: "true"}]}}\n')
        self.assertEqual(run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'store-graphics.yml': sg}).errors, [])
        wider = sg.replace('    paths: ["store/graphics/**", ".github/workflows/store-graphics.yml"]\n  pull', '    paths: ["store/**"]\n  pull')
        self.assertTrue(run_check({'build.yml': BUILD, 'alpha.yml': ALPHA, 'store-graphics.yml': wider}).errors)


GUARD_NAME = check_triggers.GUARD_STEP
PROOF = textwrap.dedent('''\
    name: beta
    on:
      workflow_dispatch:
        inputs:
          expect: {type: choice, options: [pass, fail], default: pass}
      workflow_call:
    concurrency:
      group: ${{ github.workflow == 'beta' && format('beta-{0}', github.ref) || format('beta-{0}-in-{1}-{2}', github.ref, github.workflow, github.run_id) }}
    jobs:
      t:
        runs-on: ubuntu-24.04
        continue-on-error: ${{ github.event_name == 'workflow_dispatch' && inputs.expect == 'fail' && github.ref != 'refs/heads/main' && !startsWith(github.ref, 'refs/heads/integrate/') }}
        steps:
          - name: Refuse expect=fail on main and integrate/**
            run: |
              case "$GITHUB_REF" in refs/heads/main|refs/heads/integrate/*) [ "$EXPECT" = fail ] && exit 1 ;; esac
          - {run: "true"}
      expect-verdict:
        needs: t
        if: ${{ always() && inputs.expect == 'fail' && github.ref != 'refs/heads/main' && !startsWith(github.ref, 'refs/heads/integrate/') }}
        runs-on: ubuntu-24.04
        steps: [{run: "true"}]
    ''')


class ProofGuard(unittest.TestCase):
    """expect=fail turns failed tests into a green run: refused on main and integrate/** (review finding 6)."""

    def files(self, beta):
        b = BUILD.replace('ALL: "alpha"', 'ALL: "alpha beta"') + (
            "  beta:\n    needs: modules\n    if: contains(needs.modules.outputs.list, ' beta ')\n"
            "    uses: ./.github/workflows/beta.yml\n")
        return {'build.yml': b, 'alpha.yml': ALPHA, 'beta.yml': beta}

    def test_guarded_proof_workflow_passes(self):
        self.assertEqual(run_check(self.files(PROOF)).errors, [])

    def test_expect_input_without_guard_step_fails(self):
        rep = run_check(self.files(PROOF.replace(GUARD_NAME, 'Something else')))
        self.assertTrue(any('beta.yml' in e and 'no step' in e for e in rep.errors), rep.errors)

    def test_continue_on_error_without_ref_condition_fails(self):
        bad = PROOF.replace(" && github.ref != 'refs/heads/main' && !startsWith(github.ref, 'refs/heads/integrate/') }}\n    steps:",
                            " }}\n    steps:")
        self.assertNotEqual(bad, PROOF)
        rep = run_check(self.files(bad))
        self.assertTrue(any('beta.yml' in e and 'continue-on-error' in e for e in rep.errors), rep.errors)

    def test_verdict_without_ref_condition_fails(self):
        bad = PROOF.replace("if: ${{ always() && inputs.expect == 'fail' && github.ref != 'refs/heads/main' && !startsWith(github.ref, 'refs/heads/integrate/') }}",
                            "if: ${{ always() && inputs.expect == 'fail' }}")
        rep = run_check(self.files(bad))
        self.assertTrue(any('beta.yml' in e and 'expect-verdict' in e for e in rep.errors), rep.errors)

    @unittest.skipIf(shutil.which('bash') is None, 'bash not available')
    def test_the_real_guard_steps_refuse_main_and_integrate(self):
        # runs the guard step text of this tree's build.yml and engine.yml as GitHub would (bash -e)
        found = 0
        for wf_file in sorted(REPO_WF.glob('*.yml')):
            wf = wflib.load(wf_file.read_text(encoding='utf-8'))
            if 'expect' not in ((wflib.triggers(wf).get('workflow_dispatch') or {}).get('inputs') or {}):
                continue
            runs = [st['run'] for job in wf['jobs'].values() if not wflib.is_call(job)
                    for st in job.get('steps') or [] if st.get('name') == GUARD_NAME]
            self.assertTrue(runs, wf_file.name)
            for run in runs:
                found += 1
                for ref, expect, rc in (('refs/heads/main', 'fail', 1), ('refs/heads/integrate/rc3', 'fail', 1),
                                        ('refs/heads/integrate/repair-2', 'fail', 1), ('refs/heads/proof/x', 'fail', 0),
                                        ('refs/heads/ci/quiet-notifications', 'fail', 0), ('refs/heads/main', 'pass', 0),
                                        ('refs/heads/main', '', 0), ('refs/heads/integrate/rc3', 'pass', 0)):
                    env = dict(os.environ, GITHUB_REF=ref, EXPECT=expect)
                    out = subprocess.run([shutil.which('bash'), '-e', '-c', run], env=env, capture_output=True, text=True)
                    self.assertEqual(out.returncode, rc, f'{wf_file.name} {ref} expect={expect}: {out.stdout}{out.stderr}')
        self.assertGreaterEqual(found, 2)


class Globs(unittest.TestCase):
    def test_branch_filters(self):
        self.assertTrue(wflib.branch_selected({'branches': ['main']}, 'main'))
        self.assertFalse(wflib.branch_selected({'branches': ['main']}, 'integrate/x'))
        self.assertTrue(wflib.branch_selected({'branches': ['integrate/**']}, 'integrate/x'))
        self.assertFalse(wflib.branch_selected({'branches': ['integrate/*']}, 'integrate/a/b'))
        self.assertTrue(wflib.branch_selected({'branches': ['ma*']}, 'main'))
        self.assertTrue(wflib.branch_selected({'branches': ['**']}, 'integrate/x'))
        self.assertFalse(wflib.branch_selected({'branches': ['**', '!main']}, 'main'))
        self.assertTrue(wflib.branch_selected({'branches-ignore': ['fix/**']}, 'main'))
        self.assertFalse(wflib.branch_selected({'tags': ['v*']}, 'main'))
        self.assertTrue(wflib.branch_selected({'paths': ['x/**']}, 'main'))
        self.assertTrue(wflib.branch_selected(None, 'main'))

    def test_matrix_names(self):
        job = {'name': 'Emulator ${{ matrix.name }}', 'strategy': {'matrix': {'include': [{'api': 36, 'name': 'A'}, {'api': 29, 'name': 'B'}]}}}
        self.assertEqual([n for n, _ in wflib.leg_names('emulator', job)], ['Emulator A', 'Emulator B'])
        job = {'name': 'Spike API ${{ matrix.api }}', 'strategy': {'matrix': {'api': [36, 29]}}}
        self.assertEqual([n for n, _ in wflib.leg_names('e', job, 'engine / ')], ['engine / Spike API 36', 'engine / Spike API 29'])
        job = {'name': 'Plain', 'strategy': {'matrix': {'api': [36, 29], 'include': [{'api': 36, 'x': 1}]}}}
        self.assertEqual([n for n, _ in wflib.leg_names('p', job)], ['Plain (36, 1)', 'Plain (29)'])


if __name__ == '__main__':
    unittest.main()
