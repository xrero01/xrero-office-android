# CI notifications: one push = one run = at most one e-mail

GitHub e-mails the person who started a workflow run when the run ends (with "Only notify for failed workflows":
when it fails). Every push and every `gh workflow run` of this repository's agents uses the owner's account, so every
red run was an e-mail to the owner. Between 5 Dec 18:29Z and 6 Dec 19:04Z there were 418 runs: 183 failed,
70 were cancelled and 30 reached "Attempt #2" or more. This page says what changed, the rules agents follow, and
how to tell whether a commit is green.

## 1. The owner's setting (the only switch that silences everything at once)

GitHub -> Settings -> Notifications -> System -> **Actions**: choose **On GitHub** only (untick **Email**) and tick
**Only notify for failed workflows**. Failures still show in the bell on github.com; no Actions e-mail is sent, also
not from agents whose prompts cannot change any more. Arabic, for the owner:

> افتح GitHub ← Settings ← Notifications ← قسم System ← **Actions**: اختر **On GitHub** فقط وألغِ **Email**، وفعّل
> **Only notify for failed workflows**. بعدها لا تصل رسائل بريد من GitHub Actions، وتبقى الأعطال ظاهرة في جرس
> الإشعارات داخل GitHub.

Whether GitHub counts a *cancelled* run as "failed" for that filter is not documented; with Email off it does not
matter.

## 2. What changed in CI (branch ci/quiet-notifications)

| Before | Now |
|---|---|
| A push to main started up to 10 runs (build + every module whose paths matched; 11 with crash.yml) | **1 run**: `build`. Its job `modules` calls every module workflow inside the same run; their jobs show as `engine / Engine spike API 36`, `ui / ...`, ... |
| A push to integrate/** ran build only | build **and every module**, in the same one run (no path filter: nothing is skipped) |
| Modules ran on main only when their paths changed | every module on every push to main / integrate/** (a superset) |
| A dispatch of build on a ref cancelled the push run of that ref (same concurrency group) and the other way round | a dispatch has its own group per `modules` / `expect` input; pushes still supersede older pushes |
| A planned "fails-before" proof was a red run (= an e-mail) | `-f expect=fail`: the run is **green** when exactly the announced tests failed, red otherwise |
| A Maven Central 429 failed the job; the fix was "rerun" (= "Attempt #2" e-mail) | `scripts/ui/gradle-retry.sh` retries inside the job (4 attempts, 60/120/180 s, Google's Maven Central mirror from attempt 2) on every Gradle build step, and never on a real failure |
| Nothing stopped a new workflow from adding a push trigger again | job `ci-hygiene` (every build run): `scripts/ci/check_triggers.py` + the self-tests of the CI tools |
| "Is X green?" = reading run lists by hand | `python3 scripts/ci/green.py <sha>` |

Unchanged: build.yml's triggers (push main + integrate/**, pull_request, workflow_dispatch), every job, test task,
emulator API level, gate and artifact name; every workflow is still dispatchable by its file name with its old
inputs (`gh workflow run engine.yml --ref <b>`, `ime.yml -f modes=.. -f ids=..`, the heavy suites with theirs);
pull requests run build only, as before. Heavy suites (matrix, stress, real-user, perf, web-roundtrip, release) stay
dispatch-only. store-graphics stays its own push(main)+PR workflow for `store/graphics/**` only (its gate tests assert
its own workflow path), so a push touching store graphics gives 2 runs.

Not solved here, stated as limits: branches that are not merged yet keep their own workflow copies (fix/* and proof/*
have no `modules` / `expect` inputs - `-f expect` there answers HTTP 422; the push triggers of crash.yml, perf-fix.yml,
rtl-tables.yml fire on their own branches until they are merged and converted); every heavy-suite dispatch is its own
run by design; a run superseded by a newer push to the same ref is cancelled (as before); the files API 29 hang still
ends in a job timeout. store/graphics/check_graphics.py accepts as a capture / `verified_by` run only a run whose
workflow file is ui.yml or qa-gates-selftest.yml: start those by name (`gh workflow run ui.yml`), a build run that
called them does not qualify.

## 3. Rules for agents (integrators, fix agents, suite runners)

1. **One push = one run.** Push to main / integrate/** only when the step needs CI; batch commits into one push.
   Never push a branch just to start CI - dispatch instead.
2. **One iteration = one dispatch.** To test a branch: `gh workflow run build.yml --ref <branch> -f modules=all`
   (or `-f modules=engine,ui`), not one dispatch per workflow. Without `-f modules` build runs alone (as before).
3. **Never rerun a run for a 429** (Maven Central / plugin portal). The retry is inside the job now. If all four
   attempts failed, dispatch once more later; never loop `gh run rerun`.
4. **Planned failures are proofs, not red runs:**
   `gh workflow run engine.yml --ref <b> -f expect=fail -f expect_failing='EngineSpikeTest#g' -f expect_reason='rotation'`
   (also build.yml, without `modules`). Green = exactly those tests failed for that reason and nothing else failed or
   failed differently (a build, lint, install or download failure is "failed differently" = red). The run title says
   `EXPECTED-FAIL proof`; green.py never counts such a run as evidence of green.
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
   When crash.yml (integrate/rc3) or rtl-tables.yml reach main with a push trigger on main / integrate/**, ci-hygiene
   turns build red until they are converted this way.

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

## 5. E-mails per push (how it was counted)

Counting: GitHub sends at most one Actions e-mail per completed run to the person who started it (with "Only notify
for failed workflows": only for a failed run), so e-mails per push <= runs started by that push
(`gh api "repos/xrero01/xrero-office-android/actions/runs?head_sha=<sha>"`, event push).

| | runs per push to main | runs per push to integrate/** | worst case e-mails per push ("Email" + only failed) | with section 1 |
|---|---|---|---|---|
| before (a21af5e, 6 Dec 18:51Z) | 10 (11 once crash.yml lands) | 1 + about 10 dispatches per integration round | 10-11 | 0 |
| now | 1 (2 when store/graphics/** changes) | 1 (all modules inside) | 1 | 0 |
