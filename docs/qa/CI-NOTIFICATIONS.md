# CI notifications: where the owner's e-mails come from, and what stops them

GitHub e-mails the person who started a workflow run when the run ends (with "Only notify for failed workflows":
when it fails; a re-run that fails again is one more "Attempt #N" e-mail). Every push and every `gh workflow run` of
this repository's agents uses the owner's account, so every red run is an e-mail to the owner.

**Plainly: only the owner's setting (section 1, Email off) brings the Actions e-mails to 0.** The CI change on this
branch (section 2) removes only the e-mails that come from pushes to main / integrate/** and from Maven Central 429s:
about **5-15 % of the e-mails of 6 Dec** (section 0). **It is on main since 7 Dec 2026** (landed by section 6 as one
commit, `git log --grep 'one push = one run' origin/main`): main and every branch cut from main or merged with main
since then have the **new layout** (section 3). The rest come from agents' dispatches and from pushes to their own
branches, which only the agents' own rules (section 3) or the owner's setting can stop.

## 0. Where the e-mails came from (measured)

Source: `gh run list -L 600` at 6 Dec 2026 about 20:40Z (every run of the repository: 424, from 5 Dec 18:29Z to
6 Dec 19:49Z). "E-mails" = failed runs + earlier attempts of re-run runs (each earlier attempt is counted as a failure
e-mail, which is an upper bound). Cancelled runs are listed apart: whether "Only notify for failed workflows" sends
them is not documented.

| Source | Runs | Failed | Cancelled | Earlier attempts | Failure e-mails (est.) | Stopped by this branch? |
|---|---|---|---|---|---|---|
| Agents' dispatches (`gh workflow run ...`, any ref) | 203 | 81 | 32 | 25 | 106 (48 %) | only the 429 part (in-job retry); the rest only if agents follow rules 1-4 (rules 2 and 4 only on a branch with this layout, i.e. after Land: section 3) |
| Pushes to other branches (feat/*, test/*, fix/*, integration/*) | 172 | 91 | 30 | 2 | 93 (42 %) | no (those branches carry their own workflow copies); new branches cut from main after Land have no push trigger at all |
| Pushes to integrate/** | 25 | 12 | 7 | 2 | 14 (6 %) | already 1 run per push before; now 1 run with every module |
| Pushes to main | 24 | 6 | 1 | 3 | 9 (4 %) | yes: up to 10 runs per push become 1 |
| **Total** | 424 | 190 | 70 | 32 | **222** | |

Latest 7.5 hours (6 Dec 12:13Z-19:49Z, 134 runs, about 49 failure e-mails): dispatches 39, pushes to main 5,
integrate pushes 3, a fix/perf push 2. What the CI change alone would have removed there:

- one run per push: the main push a21af5e (18:51Z) started 10 runs of which 3 failed (build 47687764437 on the API 36
  tablet, ime 47687764517, webview-gate 47687764489 with a 429): 3 e-mails become 1. About 3 of 49 (6 %). The two
  integrate push failures (47674418582, 47654093883) were already single build runs: 0 saved there;
- the in-job 429 retry: the failures of 47680809639, 47669537158 and 47649907155 match the retry's network pattern and
  not its real-failure pattern (checked on their logs): at least 3-4 of 49 (8 %);
- over the whole window the same two effects are about 4 (main pushes) + about 8 (429 losses named in
  scripts/ui/gradle-retry.sh plus the three above) of 222: about 5 %.

So the CI change alone takes roughly 5-15 % off at today's traffic; 85-95 % remain until the owner switches e-mail off
(section 1) or, after Land, the agents' prompts carry the rules of section 3 (one dispatch per round instead of about
10 by name, planned failures as expect=fail proofs, no rerun loops, no push triggers on their own branches). Before
Land the running release-candidate workflow can take only rules 1, 3 and 5: its branches do not have this layout
(section 3).

## 1. The owner's setting (the only switch that silences everything at once)

GitHub -> Settings -> Notifications -> System -> **Actions**: choose **On GitHub** only (untick **Email**) and tick
**Only notify for failed workflows**. Failures still show in the bell on github.com; no Actions e-mail is sent, also
not from agents whose prompts cannot change any more. Arabic, for the owner:

> افتح GitHub ← Settings ← Notifications ← قسم System ← **Actions**: اختر **On GitHub** فقط وألغِ **Email**، وفعّل
> **Only notify for failed workflows**. بعدها لا تصل رسائل بريد من GitHub Actions، وتبقى الأعطال ظاهرة في جرس
> الإشعارات داخل GitHub.

Whether GitHub counts a *cancelled* run as "failed" for that filter is not documented; with Email off it does not
matter.

## 2. What changed in CI (branch ci/quiet-notifications, on main since 7 Dec 2026)

| Before | Now |
|---|---|
| A push to main started up to 10 runs (build + every module whose paths matched; 11 with crash.yml, 12 with rtl-tables.yml) | **1 run**: `build`. Its job `modules` calls every module workflow inside the same run (engine, ui, files, ime, editor-chrome, scan, webview-gate, qa-gates-selftest, crash, rtl-tables); their jobs show as `engine / Engine spike API 36`, `ui / ...`, `crash / ...`, ... |
| A push to integrate/** ran build only | build **and every module**, in the same one run (no path filter: nothing is skipped) |
| Modules ran on main only when their paths changed | every module on every push to main / integrate/** (a superset) |
| A dispatch of build on a ref cancelled the push run of that ref (same concurrency group) and the other way round | a dispatch has its own group per `modules` / `expect` input; pushes still supersede older pushes |
| A planned "fails-before" proof was a red run (= an e-mail) | `-f expect=fail`: the run is **green** when exactly the announced tests failed, red otherwise. Refused on main and integrate/** (there a failed test always makes the run red) |
| A Maven Central 429 failed the job; the fix was "rerun" (= "Attempt #2" e-mail) | `scripts/ui/gradle-retry.sh` retries inside the job (4 attempts, 60/120/180 s, Google's Maven Central mirror from attempt 2) on every Gradle build step, and never on a real failure |
| Nothing stopped a new workflow from adding a push trigger again | job `ci-hygiene` (every build run): `scripts/ci/check_triggers.py` + the self-tests of the CI tools |
| "Is X green?" = reading run lists by hand | `python3 scripts/ci/green.py <sha>` |

Unchanged: build.yml's triggers (push main + integrate/**, pull_request, workflow_dispatch), every job, test task,
emulator API level, gate and artifact name; every workflow is still dispatchable by its file name with its old
inputs (`gh workflow run engine.yml --ref <b>`, `ime.yml -f modes=.. -f ids=..`, the heavy suites with theirs);
pull requests run build only, as before. Heavy suites (matrix, stress, real-user, perf, web-roundtrip, release) stay
dispatch-only. store-graphics stays its own push(main)+PR workflow for `store/graphics/**` only (its gate tests assert
its own workflow path), so a push touching store graphics gives 2 runs.

What an expect=fail proof checks (scripts/ci/expect_fail.py): the announced tests failed for the announced reason, no
other test failed, no announced test passed, and nothing failed differently. A Gradle step tests and lints every module
of settings.gradle.kts, so a proof keeps Gradle's log (`GRADLE_RETRY_KEEP_LOG`) and uploads every module's test
results and reports (engine.yml: artifact `engine-proof-reports`; build.yml: `checks-reports`): a failed lint,
compile or resolve task in any module, a unit-test task that died without failing tests, or an unannounced failed
test of any module makes the proof red. engine.yml's APK gate also runs in a proof after the failed test step.
Live on 8d33f8f + a throw-away seed: proof 47700951486 (`ExpectFailProofTest#seededFailure` failing in :app) ended
green with 832 passed tests read from app, ui, editor-chrome, files and scan (the earlier proof 47693186390 read 32,
:app only) and the APK gate run; proof 47704223217 (the same announced failure + an unannounced failing :ui test + an
announced test that passes) ended red, its verdict naming all three.

Not solved here, stated as limits:

- the e-mails of section 0 that do not come from main / integrate pushes or from 429s;
- every branch without this layout keeps its own workflow copies: a branch last based on a main from before Land
  (7 Dec 2026), e.g. integrate/rc1-rc3, fix/*, proof/*, feat/*, test/*, until it merges origin/main. Its build.yml has
  a bare `workflow_dispatch:`, so `-f modules=...` or `-f expect=...` there answers HTTP 422, and its module workflows
  start on a push to main only (with paths), never on a push to integrate/** (section 3 says how agents work there).
  The push triggers of perf-fix.yml (fix/perf) and rtl-tables.yml (fix/rtl-tables, integrate/**) still fire on those
  old branches (on integrate/rc3 up to 47fad63 every push started 2 runs: build + rtl-tables, e.g. 47702082105 +
  47702082077 at 6 Dec 21:09Z); on main both are converted (crash.yml and rtl-tables.yml are build modules,
  perf-fix.yml is dispatch-only);
- every heavy-suite dispatch is its own run by design;
- **a run superseded by a newer push to the same ref ends "cancelled"** (`cancel-in-progress: true` kept for push).
  GitHub's notification settings cover cancelled runs too, so with "Email" for all runs every superseded push is one
  e-mail; with "Only notify for failed workflows" it is undocumented. It is now 1 cancelled run per superseded push
  instead of up to 10. Ending a superseded run green instead would mean no push concurrency group (every push runs to
  the end: twice the runner time per superseded push, while the RC suites already queue for runners); not done. Only
  the owner's setting removes this one;
- the files API 29 hang still ends in a job timeout.

store/graphics/check_graphics.py accepts as a capture / `verified_by` run only a run whose workflow file is ui.yml or
qa-gates-selftest.yml (CAPTURE_WORKFLOWS / CLAIM_WORKFLOWS): start those by name (`gh workflow run ui.yml`); a build
run that called them does not qualify.

## 3. Rules for agents (integrators, fix agents, suite runners)

**First, which layout does the branch have?** The integrator paragraph "new layout" and rules 2, 4 and 7 work only on
a branch whose build.yml has this branch's `modules` input (and calls every module workflow). Check before using them:

    git fetch origin && git show origin/<branch>:.github/workflows/build.yml | grep -q '^      modules:' && echo new || echo old

**Since Land (7 Dec 2026) main answers new**, and so does every branch cut from main or merged with origin/main since
then. A branch last based on an older main answers **old** (on 7 Dec: integrate/rc1-rc3 - rc3 at 47fad63 is the last
pre-Land main -, fix/*, proof/*, feat/*, test/*, docs/*). There build.yml has a bare `workflow_dispatch:`
(`-f modules=...` and `-f expect=...` answer HTTP 422), and the module workflows (engine, ui, files, ime,
editor-chrome, scan, webview-gate, qa-gates-selftest, crash) start on a push to main only, never on a push to
integrate/**. **First choice: merge origin/main into such a branch**: it then has the new layout (a conflict in
.github/workflows: keep main's triggers and both sides' steps; a workflow the branch adds with a push trigger on main /
integrate/** is converted by rule 7, or ci-hygiene turns build red).

**Integrators, old layout (a branch that has not merged main since Land; the RC branches until 7 Dec):** keep
dispatching every module workflow by its file name on the integration branch, **once per module per integration
round**, after the round's last push:
`gh workflow run engine.yml --ref integrate/rcN`, and the same for ui, files, ime, editor-chrome, scan, webview-gate,
qa-gates-selftest and (where it exists) crash. A push to integrate/** runs build only there (plus rtl-tables on
integrate/rc3). Without those dispatches the modules do not run before main is fast-forwarded: on integrate/rc3
0e83f0d only build, rtl-tables, crash and web-roundtrip ran, and `green.py 0e83f0d` answers NO-EVIDENCE for
editor-chrome, engine, files, ime, qa-gates-selftest, scan, ui and webview-gate. Only rules 1, 3 and 5 apply here.
(green.py, rule 6, can read an old-layout commit too - it then looks for the push runs and the dispatches by name of
build and of every workflow whose push could fire on main at that commit; it is on main since Land.)

**Integrators, new layout (main and every branch based on it since Land - the current layout):** push the
integration branch; its single `build` run includes every module as `<module> / <job>` jobs. Do not dispatch module
workflows separately there. Check a commit with
`python3 scripts/ci/green.py <sha>` (section 4), not with `gh run list --workflow <module>.yml`.

1. **One push = one run (old layout: one push = build + the module workflows its paths start on main).** Push to
   main / integrate/** only when the step needs CI; batch commits into one push. Never push a branch just to start
   CI - dispatch instead.
2. **New layout only - one iteration = one dispatch.** To test a branch:
   `gh workflow run build.yml --ref <branch> -f modules=all` (or `-f modules=engine,ui`), not one dispatch per
   workflow. Without `-f modules` build runs alone (as before). On an old-layout branch this answers HTTP 422: there
   dispatch each module workflow by name, once per round.
3. **No rerun loops.** New layout: never rerun a run for a 429 (Maven Central / plugin portal); every Gradle step
   retries inside the job (scripts/ui/gradle-retry.sh, 4 attempts). If all four failed, dispatch once more later.
   Old layout: only some Gradle steps retry in the job (gradle-retry.sh on main and integrate/rc3: 3 tries, in build,
   ui, files, part of editor-chrome, and crash on rc3; engine, ime, scan, webview-gate and qa-gates-selftest call
   `./gradlew` directly), so a 429 failure may be re-run once, as the RC rules allow - never a second time. Never loop
   `gh run rerun`.
4. **New layout only - planned failures are proofs, not red runs** (an old-layout workflow has no `expect` input:
   HTTP 422):
   `gh workflow run engine.yml --ref <b> -f expect=fail -f expect_failing='EngineSpikeTest#g' -f expect_reason='rotation'`
   (also build.yml, without `modules`). Green = exactly those tests failed for that reason and nothing else failed or
   failed differently (a build, lint, install or download failure in any module is "failed differently" = red). The
   run title says `EXPECTED-FAIL proof`; green.py never counts such a run as evidence of green. Refused (red) on main
   and integrate/**: run a proof on its own branch (proof/*, fix/*, ci/*).
   engine.yml only: `-f suites='gate cold'` runs only those engine suites in the proof (scripts/engine/run-engine-tests.sh
   `XR_ENGINE_SUITES`; check_engine.py `--subset`), so a proof of one cold-open test is not made red by another
   suite's known flake. Refused on a normal run (a narrowed run is never evidence of green).
   engine.yml only: in a proof, the checks of `scripts/engine/bridge_js_test.js` (the bridge's JS half, run by node)
   are also written as JUnit XML (`XR_JUNIT`, classname `scripts.engine.bridge_js_test`, name = the check's text up to
   its measured values) into the proof's reports, and a failed check no longer stops the job: name them like any test,
   e.g. `-f expect_failing='bridge_js_test#inWindow: asked once'`. A normal run still fails on any failed check.
5. Never cancel or rerun runs you did not start; no `gh run watch`; poll at most every 10 minutes; download only the
   logs you need (`gh run view --log-failed`, the jobs API).
6. **"Is commit X green?"** = `python3 scripts/ci/green.py X` (below), not a hand-read `gh run list`.
7. **Adding or changing a workflow:** follow the recipe that `check_triggers.py` prints:
   1. a workflow that must run on every push to main / integrate/**: replace `push:` with `workflow_call:`, keep
      `workflow_dispatch` and its inputs;
   2. give it the module concurrency group
      `${{ github.workflow == '<name>' && format('<prefix>-{0}', github.ref) || format('<prefix>-{0}-in-{1}-{2}', github.ref, github.workflow, github.run_id) }}`;
   3. add `<stem>` to `ALL` in build.yml's `modules` job and the call job
      `<stem>: {needs: modules, if: contains(needs.modules.outputs.list, ' <stem> '), uses: ./.github/workflows/<stem>.yml}`
      (no `name:`, id = file stem; a module that needs more than `contents: read` gets `permissions:` on its call job);
   4. a `pull_request: paths:` trigger may stay only for files in `PR_PATHS_ALLOW` (scripts/ci/check_triggers.py);
   5. a heavy harness started by hand goes into `DISPATCH_ONLY` (scripts/ci/check_triggers.py) with its reason.

   **scripts/ci/tests need no edits for steps 1-5**: they read `ALL`, the job names and the matrix legs from the
   workflow files (checked: integrate/rc3 merged + crash.yml converted, and rtl-tables.yml converted, pass every
   self-test with no test edit). Then run `python3 scripts/ci/check_triggers.py && python3 -m unittest discover -s
   scripts/ci/tests`. When crash.yml (integrate/rc3) or rtl-tables.yml reach a branch that has this layout with a push
   trigger on main / integrate/**, ci-hygiene turns build red until they are converted this way (section 6).

## 4. Is commit X green?

    python3 scripts/ci/green.py <sha> [--modules all|engine,ui] [--allow-gate-only] [--json out.json]

Read-only; 1 API call for the runs of the commit + 1 per candidate run (the jobs of its latest attempt). For build and
every module of that commit's `ALL` list it looks for a run on exactly that sha - the build run of a push, a build
dispatch whose jobs include the module (`-f modules=...`), or a standalone dispatch of the module - in which every
expected leg (job names with the matrix expanded from the workflow file at that sha) concluded `success` in the
latest attempt, none of the target's jobs concluded `failure`, the expect-verdict job is absent or skipped, and the
title is not an EXPECTED-FAIL proof. Pull-request runs never count (they test a merge commit). Statuses: GREEN, RED (a
leg failed or is missing), NOT-CALLED (the call job was skipped: dispatch without that module), PARTIAL (webview-gate
`[gate-only]` push: scan / chromium / verdict skipped; accepted with `--allow-gate-only`), NO-EVIDENCE. Exit 0 only
when build and every requested module are GREEN; it prints the run id, attempt, event and every job id it relied on.
For a commit from before this layout (e.g. 8c1ffaa) it checks build + the workflows whose push could fire on main at
that commit; `--modules` names others.

Release checks are unchanged: `scripts/android/sign-aab.ps1` (`Assert-FromMain`: GitHub's compare `main...<sha>` must
be identical or behind) and the self-test in release.yml (`-CiCheckCommit`) read no workflow runs.

## 5. E-mails per push to main / integrate/** (how it was counted)

Counting: GitHub sends at most one Actions e-mail per completed run attempt to the person who started it (with "Only
notify for failed workflows": only for a failed one), so e-mails per push <= runs started by that push
(`gh api "repos/xrero01/xrero-office-android/actions/runs?head_sha=<sha>"`, event push). This table is about pushes to
main / integrate/** only; section 0 has every source.

| | runs per push to main | runs per push to integrate/** | worst case e-mails per such push ("Email" + only failed) | with section 1 |
|---|---|---|---|---|
| before (a21af5e, 6 Dec 18:51Z) | 10 (11 once crash.yml lands) | 1 + about 10 dispatches per integration round | 10-11 | 0 |
| now (main since Land, 7 Dec 2026) | 1 (2 when store/graphics/** changes) | 1 (all modules inside) | 1 | 0 |

## 6. Landing this branch on main (checklist)

**Done on 7 Dec 2026**, exactly as below: pre-flight on ci/quiet-notifications (main 47fad63 merged in, crash.yml and
rtl-tables.yml converted, one `build -f modules=all` dispatch green by green.py on the tested commit T), then one land
commit S with T's tree and the then main as its only parent, pushed as a fast-forward. S's message names T and the
green build run (`git log --grep 'one push = one run' origin/main`); undo = 3.4 with that S. The checklist stays as the
recipe for the next change of this kind.

Every push to main and to integrate/** then runs all modules (63 jobs, one of them the skipped expect-verdict, in run
47693177460: 19:43Z-20:30Z; crash's 4 legs and rtl-tables' 1 more after step 2.2), and module results live in the build
run instead of runs named after the module. The RC's own rule ("push main only after the full CI on the exact commit
is green") holds for Land in this form: main moves only to the exact tree that ran green, and the run is checked
before the push, not after it. The converted crash.yml and rtl-tables.yml have never run as called modules (every
CI run of this branch so far, e.g. 47693177460 and 47700892870, covers the 8 original modules), so they run first on
ci/quiet-notifications (step 2), never first on main.

1. **Land only after the release-candidate workflow has ended.** There is no earlier option: its branches have the old
   layout (section 3), its integrators check "every module workflow green on the exact commit" by workflow name and
   dispatch about 10 module workflows per round. During the RC, Land would double the runner demand per round and
   e-mail one module failure twice (once in build, once in the dispatch). Waiting also keeps the pre-flight run below
   from competing with the RC's suites for runners.
2. **Pre-flight on ci/quiet-notifications** (main is not touched in this step):
   1. Bring main in: `git fetch origin && git checkout ci/quiet-notifications && git merge origin/main` (conflicts:
      keep both sides' behaviour).
   2. Conversion commit on top: every workflow that reached main with a push trigger that can fire on main /
      integrate/** becomes a module by the recipe (section 3.7). Expected: crash.yml (integrate/rc3: push [main] +
      paths) and rtl-tables.yml (integrate/rc3: push [main, "integrate/**"], no paths; fix/rtl-tables: push
      [fix/rtl-tables, integrate/**]); perf-fix.yml is dispatch-only on integrate/rc3 fc4222a and listed in
      DISPATCH_ONLY. Then, on that tree, `python3 scripts/ci/check_triggers.py` = 0 errors,
      `python3 -m unittest discover -s scripts/ci/tests` = all pass, and no workflow's push trigger fires on this
      branch (the next push must start no run):

          python3 - <<'EOF'
          import pathlib, sys
          sys.path.insert(0, 'scripts/ci'); import wflib
          bad = []
          for p in sorted(pathlib.Path('.github/workflows').glob('*.y*ml')):
              push = wflib.triggers(wflib.load(p.read_text(encoding='utf-8'))).get('push', 'absent')
              if push != 'absent' and wflib.branch_selected(push or {}, 'ci/quiet-notifications'):
                  bad.append(p.name)
          print('push fires on ci/quiet-notifications:', bad or 'none')
          sys.exit(1 if bad else 0)
          EOF

      Rehearsed locally on 6 Dec 22:33-22:36Z (local branch sim/preflight-r2 3d8f4c6 in clone-quiet, nothing
      pushed): this branch merged with integrate/rc3 fc4222a gives 2 errors (crash.yml, rtl-tables.yml) and 1 failed
      self-test; with the conversion kit a2fa7d7 cherry-picked unchanged (build.yml: ALL + 2 call jobs; crash.yml and
      rtl-tables.yml: push -> workflow_call + the module concurrency group) 0 errors, 0 warnings, 57/57 tests, no test
      edited, and only build.yml (main, integrate/**) and store-graphics.yml (main) have a push trigger.
   3. Push the branch: `git push origin ci/quiet-notifications`. It must start **0** runs:
      `gh api "repos/xrero01/xrero-office-android/actions/runs?head_sha=$(git rev-parse HEAD)" --jq .total_count` = 0.
   4. One run of everything: `T=$(git rev-parse HEAD)`, then
      `gh workflow run build.yml --ref ci/quiet-notifications -f modules=all` (it calls the same module list as a
      push to main; expect stays pass). Poll at most every 10 minutes.
   5. `python3 scripts/ci/green.py $T` must exit 0: GREEN for build and for every module of ALL, crash and rtl-tables
      included. A red leg is fixed on ci/quiet-notifications (a new commit, back to 2.2), never on main. A leg that is
      red for a reason older than this branch (e.g. the API 36 tablet leg, red on main's own push run 47687764437
      too) is still red: dispatch once more later (rule 3); never land on red.
3. **Land exactly the tested tree, as one commit** (so one `git revert` undoes it):
   1. `git fetch origin && git merge-base --is-ancestor origin/main $T` must succeed: main has not moved since 2.1.
      If it moved: back to 2.1 and test again.
   2. Make the land commit with the tested tree and origin/main as its only parent, citing the run of 2.4:

          S=$(git commit-tree "$T^{tree}" -p origin/main \
                -m "ci: one push = one run - ci/quiet-notifications $T, green in build run <id> (green.py)" \
                -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>")
          [ "$(git rev-parse "$S^{tree}")" = "$(git rev-parse "$T^{tree}")" ] && \
          [ "$(git rev-parse "$S^1")" = "$(git rev-parse origin/main)" ] && echo "S = the tested tree on main"

      (Rehearsed on sim/preflight-r2: S has 1 commit over the simulated main and the tree of T.)
   3. `git push origin "$S:main"`: a fast-forward. If main moved meanwhile GitHub refuses it; never force: back to 2.1.
   4. Undo, ready before 3.3: `git checkout --detach origin/main && git revert --no-edit $S && git push origin HEAD:main`
      (one commit; main then runs CI as before Land). Pushing $T itself instead of S is also a fast-forward, but main
      would then carry every commit of this branch, the two throw-away proof seeds (abc7ea2, 085eff4) included, and
      the undo would take several reverts.
4. **After the push of S:**
   `gh api "repos/xrero01/xrero-office-android/actions/runs?head_sha=$S&event=push" --jq .total_count` must be 1 (2
   when store/graphics/** changed), and `python3 scripts/ci/green.py $S` must answer GREEN. The tree is the one that
   was green in 2.5, so a red leg there is a flake or a runner difference: dispatch once more later (rule 3); revert
   (3.4) only if a leg that was green in 2.5 fails again. Then update docs/qa/INTEGRATION-GUIDE.md section 2 if
   anything differs.
