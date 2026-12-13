# Integration guide - Xrero Office for Android (5-6 Dec 2026)

How to bring the branches that are not in `main` yet into `main`, in which order, what conflicts, and what glue each
step needs. Written by the ledger keeper on `qa/findings` from:

- the integration dry-run branch `integration/dryrun-1` (c5a7ed2, throw-away) and its CI runs;
- trial merges re-run by the ledger keeper on 6 Dec 2026 at about 05:45 +04 with `git merge-tree --write-tree`
  (git 2.53; nothing pushed), first against `main` d93e4c4 and then chained in the order below;
- the merge notes in feat/perf `docs/perf/PERF.md` ("Merging with the other feature branches").

Defects found on the way are in `docs/qa/FINDINGS-LEDGER.md` (F-xxx). Measured numbers are in
`docs/qa/TEST-RESULTS-2026-12-05.md`.

## 1. Where main is

- `main` d93e4c4 = integrate/dev1: feat/engine a1ab77e, feat/ui f0078c2, feat/editor-chrome f12fb24, feat/files
  0ecf9f5 and feat/store e57a208, plus the dry-run's glue (`EngineEditorBridge`, a484890) and d87ab0d (Application
  class for Open with, `services.files.touch` on every open path, the editor chrome hosted in EditorActivity).
- CI on d93e4c4 is green: build [47586005408](https://github.com/xrero01/xrero-office-android/actions/runs/47586005408)
  (4 jobs, including the emulator wiring suites on API 29 and API 36), files
  [47586005354](https://github.com/xrero01/xrero-office-android/actions/runs/47586005354), editor-chrome
  [47586005437](https://github.com/xrero01/xrero-office-android/actions/runs/47586005437).

## 2. Merge order

Rule for every step: merge into an integration branch (never straight into `main`), push that branch, wait for
its `build` run to be green, then go on. A red step is fixed on the integration branch before the next merge. Owner
rule: no new features beyond iOS 21.0 parity.

CI on integrate/** and main (docs/qa/CI-NOTIFICATIONS.md section 3). First check the layout of the integration branch:
`git show origin/<branch>:.github/workflows/build.yml | grep -q '^      modules:'` succeeds on main since
ci/quiet-notifications landed (7 Dec 2026) and on every branch cut from main or merged with origin/main since then
(new layout, the current one). First choice for an old-layout integration branch: merge origin/main into it.

- **Old layout** (a branch last based on a main from before 7 Dec 2026 that has not merged origin/main since, e.g.
  integrate/rc3 up to 47fad63): a push to integrate/** runs `build` only (plus rtl-tables on integrate/rc3). After the
  round's last push, dispatch every module workflow by its file name on the integration branch, once per module per
  round (engine, ui, files, ime, editor-chrome, scan, webview-gate, qa-gates-selftest, and crash where it exists), and
  check that each is green on the exact commit before main is fast-forwarded. `-f modules` and `-f expect` do not exist
  there (HTTP 422).
- **New layout** (main since 7 Dec 2026, and every branch based on it): the push's single `build` run includes every
  module as `<module> / <job>` jobs (engine, ui, files, ime, editor-chrome, scan, webview-gate, qa-gates-selftest,
  crash, rtl-tables). Do not dispatch module workflows separately on integrate/**: that duplicates runs and red-run
  e-mails to the owner. Check the exact commit with `python3 scripts/ci/green.py <sha>` (exit 0 = build and every
  module green on that sha, with the run and job ids it relied on). Planned failing proofs: `-f expect=fail` on the
  proof's own branch, never on integrate/**.

| # | Branch @ head | What it brings | Trial merge (chained) | After the merge |
|---|---|---|---|---|
| 1 | integrate/review-fixes @ da1ae7b | feat/ime 26b4f93 (the Android keyboard layer, corpus, harness) on main, plus c0841e6 + da1ae7b: the layer injected in the real editor, save outcome + "Couldn't save" on Back, the page kept alive under a running save (30 s), process-death record, `__xrBack`, RTL below API 33, a `ciRelease` build type and an R8 engine suite | clean (0 behind main) | Its own build run [47593516023](https://github.com/xrero01/xrero-office-android/actions/runs/47593516023) is red. Fix first: lint `ImeInstrumentation.java:149` (use `ContextCompat.registerReceiver(app, rx, f, null, h, ContextCompat.RECEIVER_EXPORTED)`), then re-run the APK step (Compose plugin 2.4.21 not resolved in 3 tries; same version as main). See F-010. |
| 2 | fix/chrome-ux @ 562fb8f | Arabic reading order, Back, toolbar overflow, contrast, font 200 %, 48 dp drag handle, ATF device suite (F-018, F-019) | clean | Run the `editor-chrome` workflow on the integration branch. |
| 3 | fix/webview-gate @ d24651d | the WebView version gate and its probe | 2 conflicts (see 3.1) | Glue 4.1. |
| 4 | feat/perf @ 8d4467d | Macrobenchmark, Baseline Profile tooling, `PerfTrace`, the web-assets allow-list | clean | Glue 4.2 (trace contract). |
| 5 | feat/qa @ c5f4a1d | the control matrix, `docs/qa/controls.json`, `tools/qa/check_tags.py`, `:qa-tests` | 1 conflict (`settings.gradle.kts`) | Glue 4.3 (`xr-editor` control row). |
| 6 | feat/scan @ 5a1ac10 | the document scanner module `:scan` | 2 conflicts (`settings.gradle.kts`, `app/build.gradle.kts`) | Glue 4.4 (wiring). |
| 7 | feat/release @ 3268104 | version.properties, release.yml (pre-release from main only, ciRelease emulator smoke), sign-aab.ps1, owner upload guide | 4 conflicts (see 3.1) | Glue 4.5 and 4.6. Its guide must not reach the owner before F-001 is fixed. |
| 8 | feat/store-graphics @ 4350526 | Play listing graphics | clean | - |
| 9 | docs/owner-guide @ 4fba86c | the Arabic owner steps (round 2) | 1 conflict (`docs/play/OWNER-STEPS-AR.md`, add/add) | - |
| 10 | feat/web-roundtrip @ 45049e7, test/real-user @ 44250df, test/stress @ 0bcaf52, test/matrix @ 3ec5e80 | the test harness workflows | clean | Glue 4.7: point their default refs at `main`. A `workflow_dispatch`-only workflow can be started only once it is on the default branch. |

Never merge: `integration/dryrun-1` (throw-away dry-run) and `audit/web-probe` (evidence only).

Chained trial merge, 6 Dec about 05:45 +04: main -> 1 -> 2 -> 4 -> 8 -> the four harness branches is clean (tip
be6a122, not pushed). Against that tip, 3, 5, 6, 7 and 9 conflict only in the files listed in 3.1.

## 3. Conflicts and how to resolve them

### 3.1 Per step (against the chained tip be6a122)

| Step | File | Kind | Resolution |
|---|---|---|---|
| 3 fix/webview-gate | `app/build.gradle.kts` | content (2 comment hunks + 1 line) | Keep both comments in one line each. **Keep** `debugImplementation("androidx.compose.ui:ui-test-manifest")`: the gate branch only lacks it, it does not remove it on purpose, and the Compose device tests on main need it. |
| 3 fix/webview-gate | `app/src/debug/AndroidManifest.xml` | add/add | One `<application>` with both activities: `com.xrero.office.ime.ImeHarnessActivity` (from step 1, with its theme and `adjustResize`) and `.webview.WebViewGateProbeActivity`, both `exported="false"`. Keep both header comments. |
| 5 feat/qa | `settings.gradle.kts` | content, append-only | Keep every existing `include(...)` and add `include(":qa-tests")` with its comment. |
| 6 feat/scan | `settings.gradle.kts` | content, append-only | Keep every existing `include(...)` (now including `:qa-tests`) and add `include(":scan")`. |
| 6 feat/scan | `app/build.gradle.kts` | content, append-only | Keep `profileinstaller`, `baselineProfile(project(":benchmark"))`, `:ui`, `:editor-chrome`, `:files`, and add `implementation(project(":scan"))`. |
| 7 feat/release | `.github/workflows/build.yml` | content | feat/release changes only one thing in this file (84eed4b): the debug APK's `retention-days`. Keep the integration side entirely (main's gates, the emulator job, step 1's keyboard-corpus gate and ciRelease suite) and set `retention-days: 3` on `xrero-office-debug-apk` (F-027). |
| 7 feat/release | `app/build.gradle.kts` | content | Keep the integration side and add from feat/release: `xrVersionCode` / `xrVersionName` from `version.properties`; `signingConfig = null` and `isShrinkResources = true` on `release`; the web-assets allow-list with the `xrero.noDebugWebAssets` guard exactly as written in feat/perf `docs/perf/PERF.md` ("Merging with the other feature branches"). Keep `testInstrumentationRunner`, the `TEST_SESSION_ENABLED` buildConfigFields and `testBuildType = providers.gradleProperty("xr.testBuildType")...` (step 1). For `ciRelease` see 3.2. |
| 7 feat/release | `app/src/ciRelease/java/com/xrero/office/testsession/TestSession.kt` | add/add | The code below the `object` line is identical on both sides (checked with diff); only the header comment differs. Keep one file with a header that names both users (step 1's R8 engine suite and release.yml's emulator smoke). |
| 7 feat/release | `scripts/android/make-upload-key.ps1` | add/add | Take the integration side (main's, from feat/store: the superset with `-DryRun` / `-PrintFingerprints`). |
| 9 docs/owner-guide | `docs/play/OWNER-STEPS-AR.md` | add/add | Take docs/owner-guide's version (round 2, with gates P2 / P3). |

### 3.2 One `ciRelease` build type, not two

Step 1 and step 7 each add a `ciRelease` build type:

- integrate/review-fixes: `initWith(release)`, `TEST_SESSION_ENABLED` true, debug signing, `matchingFallbacks +=
  "release"`, `proguardFiles(..., "proguard-ci.pro")` (keeps what the instrumented tests call); used by build.yml with
  `-Pxr.testBuildType=ciRelease` and `scripts/ci/ci-release-suite.sh` (`PKG=com.xrero.office`, line 11).
- feat/release: `initWith(release)`, `applicationIdSuffix = ".ci"`, `versionNameSuffix = "-ci"`, debug signing,
  `TEST_SESSION_ENABLED` true, `matchingFallbacks += "release"`; used by release.yml's emulator smoke
  (`com.xrero.office.ci/com.xrero.office.MainActivity`).

Resolved block (the union; nothing else):

```kotlin
create("ciRelease") {
    initWith(getByName("release"))
    applicationIdSuffix = ".ci"
    versionNameSuffix = "-ci"
    signingConfig = signingConfigs.getByName("debug")
    buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
    matchingFallbacks += listOf("release")
    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "proguard-ci.pro")
}
```

and in `scripts/ci/ci-release-suite.sh:11` set `PKG=com.xrero.office.ci`. Check both users after the merge: the
build.yml ciRelease job (API 36) and release.yml with `emulator_smoke=true`.

## 4. Glue each step needs (code that is on no branch yet)

### 4.1 WebView gate (step 3) - fix/webview-gate `docs/webview/WEBVIEW-GATE.md`, "Wiring"

1. `EditorActivity.onCreate`, right after `super.onCreate(savedInstanceState)` and before `documentOf` / any WebView:
   `if (WebViewGate.holdEditor(this)) return`. The activity is behind the account wall, so use the `frame =` form the
   doc gives (`AccountGate(services, language) { content() }`).
2. `WebViewSupport.MIN_MAJOR` (main `app/src/main/java/com/xrero/office/bridge/WebViewSupport.kt:37`) becomes
   `const val MIN_MAJOR = WebViewGate.MIN_MAJOR`, so 105 lives in one place (`docs/webview/webview-minimum.json`).
3. Keep one update screen for the user. main already has `UpdateWebViewScreen` (EditorActivity, tag
   `xr-webview-update`); the gate adds `WebViewUpdateScreen`. The QA control row `editor_lifecycle.webview_update`
   expects the tag `xr-webview-update`, so whichever screen the user sees must carry it. The doc keeps feat/engine's
   screen as a second line of defence for a missing bridge feature; that is fine as long as both carry the same tag.
4. If F-021 is fixed here: the same gate treats `Build.SUPPORTED_64_BIT_ABIS.isEmpty()` as unsupported.

### 4.2 Perf trace contract (step 4) - feat/perf `docs/perf/PERF.md`, "Trace contract v1"

Four calls and one marker, with no behaviour change: `PerfTrace.editorCreated(this)` after `super.onCreate` in
EditorActivity; `PerfTrace.webView { WebView(activity) }` in `EditorEngine.createWebView`; `PerfTrace.pageLoad()`
before `w.loadUrl(...)` in `EditorEngine.load`; `PerfTrace.editorReady()` on the first `ready`; and
`<meta-data android:name="com.xrero.office.perf.TRACE_CONTRACT" android:value="1" />` in the app manifest.
`scripts/perf/check_trace_contract.py` fails a marker without the four calls. Do this together with F-017 (time
"ready" from the document being shown), or the editor-open numbers stay 5-8 s too low.

### 4.3 QA control matrix (step 5)

`tools/qa/check_tags.py` on main reports `T-UNKNOWN tag "xr-editor"` (`app/src/main/java/com/xrero/office/editor/EditorScreens.kt:41`,
the engine's page area); ui, editor-chrome and files PASS. Add a row to `docs/qa/controls.json` (for example key
`editor_lifecycle.page`, tag `xr-editor`, layer `native`, kind `display`, expected "the editor page fills the area
between the chrome's bars for word / cell / slide / pdf"). Run `check_tags.py` again after every later step: each
branch may add tags.

### 4.4 Scan (step 6) - feat/scan `docs/scan/DATA-SAFETY-SCAN.md` section 4

1. `XreroApplication.onCreate` (main `app/src/main/java/com/xrero/office/XreroApplication.kt:20-23`), next to
   `XreroFiles.install(...)`: `ScanStorage.install(object : DocumentsSink { ... })` with `XreroDocuments.root`,
   `freeFile` and `notifyChanged`, as the doc writes it.
2. MainActivity: `val scan = rememberScanController(gate = rememberScanWall(accountGate.signedIn), editor =
   EditorLauncher { pdf -> XreroFiles.openOwn(ctx, pdf) })` above the account-wall / Home switch; `ScanHomeEntry(scan)`
   and `ScanAlerts(scan)` in Home's "Open" section.
3. The ML Kit scanner is in the build only with `-Pxr.scan.mlkit=true`, after the owner's decision and the Data
   safety update. The dry-run built that flag successfully (run 47571358996, job "ML Kit flag build").

### 4.5 Release pipeline text (step 7)

`scripts/android/sign-aab.ps1:300` prints "Drag this file into Play Console > Test and release > Closed testing".
Change it to Internal testing, together with the owner guide fix in F-001.

### 4.6 CI hygiene (step 7)

`retention-days: 3` on the `xrero-office-debug-apk` artifact (F-027).

### 4.7 Test harness defaults (step 10)

Their defaults still point at the dry-run or the engine branch. Change each to `main`:

| Workflow | Input / variable | Default today |
|---|---|---|
| `.github/workflows/real-user.yml` (test/real-user) | input `app_ref` (:17-19) and `APP_REF` fallback (:32) | integration/dryrun-1 |
| `.github/workflows/stress.yml` (test/stress) | input `subject_ref` (:15-17) and `SUBJECT_REF` fallback (:45) | integration/dryrun-1 |
| `.github/workflows/web-roundtrip.yml` (feat/web-roundtrip) | input `bridge_ref` (:14-17) and `BRIDGE_REF` fallback (:35) | feat/engine |
| `.github/workflows/perf.yml` (feat/perf) | `ENGINE_REF` fallback (:34) | feat/engine (a no-op while feat/engine is in main) |

test/matrix also needs two harness fixes (F-029): the per-emulator "PASS / FAIL" step must fail the job when a cell
crashes, and `setup-gboard-?.txt` needs a file name without `?` (the api36-tablet artifact upload failed on it).

Done in integrate/rc2 (6 Dec 2026): every workflow above, plus stress, matrix and real-user, now tests the commit the
run was started on unless an input names another ref (`perf` lost its `engine` row and `ENGINE_REF`, `web-roundtrip`
lost `bridge_ref`: both pieces are in main). Heavy suites (perf, web-roundtrip, real-user, stress, matrix) run on
demand only; the module gates (engine, ui, ime, webview-gate, ...) run on demand and, since ci/quiet-notifications
landed on 7 Dec 2026, on every push to main / integrate/** inside that push's `build` run (before: on a push to main
that touched their paths). The file name was already fixed on test/matrix (`Kit.attach` + a rename in the workflow);
the job now fails on a CRASH or FAIL cell (`summarize.py --fail-on`, tested by `matrix/test_summarize.py` in build.yml).

## 5. What the dry-run learned (integration/dryrun-1, 5 Dec 2026)

The dry-run merged every feature branch into one throw-away branch and re-merged each one as it moved (commits
"dryrun-1: re-merge origin/<branch> @<sha> (moved during the dry-run)").

Conflicts it met, all resolved by keeping both sides:

- feat/engine vs feat/release: `versionCode` in `app/build.gradle.kts` (now: version.properties, see 3.1).
- feat/ime: the `app/src/androidTest/AndroidManifest.xml` union (gone: integrate/review-fixes is 0 behind main).
- feat/scan, feat/editor-chrome, feat/qa: `settings.gradle.kts` includes (append-only).
- feat/store vs feat/release: `scripts/android/make-upload-key.ps1` (took feat/store's superset).

Glue it wrote and that is now in main: `EngineEditorBridge` (a484890), which connects the engine to the editor chrome.

Its CI runs (workflow `integration-dryrun`) never went green:

| Run | Head | Result |
|---|---|---|
| [47563092223](https://github.com/xrero01/xrero-office-android/actions/runs/47563092223) | e3bc818 | failure |
| [47564317235](https://github.com/xrero01/xrero-office-android/actions/runs/47564317235) | 13d5b16 | failure |
| [47567346786](https://github.com/xrero01/xrero-office-android/actions/runs/47567346786) | 0c53615 | cancelled |
| [47567833498](https://github.com/xrero01/xrero-office-android/actions/runs/47567833498) | 354f980 | failure |
| [47569100714](https://github.com/xrero01/xrero-office-android/actions/runs/47569100714) | 8c2645e | failure |
| [47571330371](https://github.com/xrero01/xrero-office-android/actions/runs/47571330371) | ce19280 | failure |
| [47571358996](https://github.com/xrero01/xrero-office-android/actions/runs/47571358996) | c5a7ed2 | failure (last) |

The last run's failures were integration problems, not product defects, and each has an owner now:

- G-promise: `T-UNKNOWN` tags with no control row. Now: glue 4.3.
- feat/ui unit tests at e2ae72a: `AccessibilityTest` (Home) and `AccountWallUiTest` delete* (AppNotIdle). feat/ui is
  green since f0078c2 (run [47578795524](https://github.com/xrero01/xrero-office-android/actions/runs/47578795524)),
  and main's build is green (run 47586005408).
- Lint: `ImeInstrumentation.java` `registerReceiver`. **Still open:** the same error fails integrate/review-fixes
  da1ae7b (step 1, F-010).
- The ML Kit flag build (`-Pxr.scan.mlkit=true`) succeeded.

The stress, real-user, matrix and round-trip runs of 5 Dec used integration/dryrun-1 (or feat/engine) as the app under
test, not main. Their results are in `TEST-RESULTS-2026-12-05.md`; re-run them on main after step 10.

## 6. After the last step: checks on main

1. `python3 scripts/ci/green.py <main sha>` GREEN. New layout (main since 7 Dec 2026): main's push `build` run, with
   every module inside it as `<module> / <job>` jobs (files, editor-chrome, ime, webview-gate, crash, rtl-tables, ...;
   do not dispatch them separately). Old layout (a main sha from before 7 Dec 2026): build plus each module
   workflow's own run on that sha (its push run, or a dispatch by name where the push's paths did not start it). In both: `perf` (dispatch-only: `gh workflow run perf.yml --ref main`)
   green on that sha. See docs/qa/CI-NOTIFICATIONS.md sections 3 and 4.
2. `tools/qa/check_tags.py` PASS for app, ui, editor-chrome and files (and qa-tests).
3. `release.yml` with `emulator_smoke=true`: the ciRelease (R8) APK opens a blank document and the editor is on
   screen (F-013).
4. The four harnesses on main, defaults pointing at main:
   - stress `lifecycle`: scenario 2 (rotate / fold typing, F-011) and scenario 3 (`kill-1s`, `dka`, `dka-switch`,
     `recents-swipe`, F-002) show no data loss;
   - real-user: A (Open with + Recent, F-003 / F-008), B1.5 (Find, F-016), B3.4 (the page label in edit mode, F-015:
     XFAIL while it reproduces, FAIL "no longer reproduces" once fixed - B3.3 reads the reading view's capsule and does
     not test F-015), B4.0 and C (Find on the phone and Share, F-009);
   - matrix: no "Process crashed" cell (F-029) and the foldable rows run (pixel_fold profile fixed in 3ec5e80);
   - web-roundtrip: `rtl_table.docx` and `rw_template_minutes_ar.docx` keep `bidiVisual` once F-005 is fixed in sdkjs.
5. The debug APK's assets have no `C:/Users/` string (F-023).
6. Only then hand the owner any upload guide (F-001), and only after the website pages are live (F-006).
