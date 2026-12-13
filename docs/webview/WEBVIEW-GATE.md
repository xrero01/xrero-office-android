# The WebView gate: integration notes

Branch `fix/webview-gate`. The defect: on Android 10 devices whose Android System WebView was never updated (the
API 29 emulator image ships WebView 74), no document opens. The editors are the shared Xrero 21.0 web layer and
need a newer Chromium (`Object.hasOwn is not a function` in web-apps, optional chaining and `??=` in x2t.js, CSS
`:has()` in xr-host.js; measured in [WEBVIEW-MINIMUM.md](WEBVIEW-MINIMUM.md)).

The fix: before an editor activity creates anything, it checks the WebView. Below the minimum, or when no WebView is
usable, it shows "Update Android System WebView" (English and Arabic) with a button to the WebView's Google Play
page. It checks again when the user comes back and every 2 s while the screen is open, and it opens the editor by
itself once the WebView passes. No editor opens below the minimum.

## What is on this branch

| File | What |
|---|---|
| `app/src/main/java/com/xrero/office/webview/WebViewGate.kt` | `MIN_MAJOR` (= `docs/webview/webview-minimum.json`), the decision (`evaluate`, no Android), the device check (`check`), the store link (`storeUris`, `openStore`: `market://` first, then `https://play.google.com/...`), `holdEditor(activity)` (the one-line wiring) |
| `app/src/main/java/com/xrero/office/webview/WebViewUpdateScreen.kt` | the screen (Compose, Material 3, `XreroTheme`), test tags in `WebViewGateTags` |
| `app/src/main/res/values{,-ar}/strings_webview.xml` | English and Arabic copy (`xr_webview_*`) |
| `app/src/test/.../webview/WebViewGateTest.kt` | JVM tests: the decision, the store links, the re-check controller, EN/AR copy, `MIN_MAJOR` == the measured minimum |
| `app/src/debug/.../webview/WebViewGateProbeActivity.kt` + `app/src/debug/AndroidManifest.xml` | debug only: an activity shaped like the editor activity, with the wiring line, for the instrumented tests |
| `app/src/androidTestDebug/.../webview/*` | instrumented tests (below); debug test variant only, because they drive the debug probe activity (the ciRelease test APK of build.yml compiles `androidTest` against the R8 build, which has no probe) |
| `.github/workflows/webview-gate.yml`, `scripts/webview/*` | the measurement and the gate in CI |

Nothing outside `webview/` in `app/src/main` was changed. `app/build.gradle.kts` only gained the test runner and the
`androidTest` dependencies.

## Wiring (Integrate step)

### feat/engine `EditorActivity` - one line

```kotlin
override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    if (WebViewGate.holdEditor(this)) return          // <- add: before documentOf / EditorEngine / any WebView
    val doc = documentOf(intent)
    ...
```

If the editor activity puts the account wall around its content (feat/ui `AccountGate`, owner rule "account
REQUIRED"), pass it so the update screen sits behind the same wall:

```kotlin
if (WebViewGate.holdEditor(this, frame = { content -> AccountGate(services, language) { content() } })) return
```

Why this works with the rest of `EditorActivity`:
- `engine` stays `null` while the screen is shown, and `onStart` / `onStop` / `onDestroy` already use `engine?.`.
- When the WebView passes, the gate calls `activity.recreate()`. That recreates the activity even though the
  manifest declares `configChanges`. The same intent (file path, or `content://` URI with its grant) comes back,
  `holdEditor` returns false and the editor opens.
- Back on the screen finishes the activity (the save callback is never registered, because nothing was opened).
- The screen follows the activity's language and layout direction (feat/ui `AppLanguage.wrap` in
  `attachBaseContext`).

### feat/engine `WebViewSupport`

`WebViewSupport.MIN_MAJOR` is 105 on feat/engine. Make it one value: `const val MIN_MAJOR = WebViewGate.MIN_MAJOR`
(or drop its version test). After the gate, `EditorEngine.start()` returning false can only mean a missing bridge
feature. The gate already checks `WEB_MESSAGE_LISTENER` + `DOCUMENT_START_SCRIPT`.

**As integrated (integrate/rc1): one gate, one screen.** `EditorActivity.onCreate` calls
`WebViewGate.holdEditor(this, onBack = { leave() }, frame = { c -> XreroTheme { AccountGate(services, language) { c() } } })`
after it has read the intent and the saved state (language, new-file stamp, files session) and before it creates
the `EditorEngine`, so the recreated editor keeps the page language and Back from the screen removes an untouched new
blank and closes the session like the editor's Back. `WebViewSupport.MIN_MAJOR = WebViewGate.MIN_MAJOR`. feat/engine's
`UpdateWebViewScreen` and its `xr_editor_webview_*` strings are gone: if the engine still refuses the WebView after the
gate passed (it changed in between), the activity shows this `WebViewUpdateScreen` with
`WebViewSupport.gateStatus()` (the same `evaluate`). Tests: `BridgeUnitTest.theEngineFollowsTheWebViewGate` (JVM) and
the engine's `WebViewGateTest` through the real `EditorActivity` (API 29: no engine, the version and the minimum on the
screen).

### feat/ui `EditorLauncher` / `MainActivity` - no change

The gate lives in the editor activity, so it covers every way in: Home, "Open with", "Share to", recent files and a
restored task. Do not check in the launcher: a check there would miss open-with and share-in.

## What it does, step by step (and what CI saw)

1. `WebViewCompat.getCurrentWebViewPackage` gives the provider and version from the system's WebView update
   service. The on/off state comes from the package manager, which is current. The update service kept naming the
   provider after `pm disable-user` on the API 36 image. Nothing is loaded into the process yet.
2. No provider, or the provider is turned off: **not available** screen ("Open Google Play").
3. Version below `MIN_MAJOR`, or not readable: **update** screen. The WebView is never loaded on this path. That
   matters for two reasons. A process that has loaded a WebView keeps being told that version. Android also kills a
   process that loaded a WebView package when that package changes: CI saw `Killing <pid>:com.xrero.office ...:
   change com.google.android.webview` on API 36. On API 29, where nothing was loaded, the screen itself noticed the
   WebView coming back and changed its text.
4. New enough, but the provider changed while this process was watching (turned on again, updated): it is not
   loaded until it has stayed the same for 1.5 s (`SETTLE_MS`, `ProviderWatch`). The screen keeps what it showed and
   checks again 1.5 s later. In run [47576365046](https://github.com/xrero01/xrero-office-android/actions/runs/47576365046)
   on API 36, the re-check loaded the WebView 10 ms after `pm enable`, and Android killed the process 3 ms later for
   depending on a package that had just changed. The first provider a process sees is loaded at once, so a normal
   open is not delayed.
5. New enough and settled: the WebView is loaded through the platform first (`WebView.getWebViewClassLoader()`), and then
   `WEB_MESSAGE_LISTENER` and `DOCUMENT_START_SCRIPT` are checked. A failed platform load is retried at the next
   check. androidx.webkit, once its first load has failed, fails for the rest of the process: CI saw
   `NoClassDefFoundError: androidx.webkit.internal.ApiFeature$LAZY_HOLDER` on API 36. Load failure: **not
   available**. A feature is missing: **update**.
6. The screen checks again in `onResume` (back from Google Play) and every 2 s while it is in front. It stops in
   `onPause`. On a pass it calls `recreate()` exactly once (`GateController`, unit-tested).
7. Button: `market://details?id=<provider>`. That is the provider's own listing for Google's WebView and Chrome
   channels, and `com.google.android.webview` for anything else (OEM or AOSP WebViews that are not on Google Play).
   The fallback is `https://play.google.com/store/apps/details?id=...`, and then a toast if nothing can open either.

## Tests

| Test | Where | Proves |
|---|---|---|
| `WebViewGateTest` (JVM, 11 tests) | `android` job | the decision table, including that features are never asked below the minimum or with no provider; store links and fallbacks; the controller passes once; a provider that just changed is loaded only once it has settled; EN/AR keys, placeholders, Arabic first letter, no bidi controls, «إكسريرو أوفيس»; `MIN_MAJOR` == `docs/webview/webview-minimum.json` |
| `WebViewGateDeviceTest.thisDevicesWebViewDecides` | emulator, real WebView | API 29 (WebView 74): update screen, version and minimum in the text, no editor, button sends `market://details?id=com.google.android.webview`. API 36: the editor opens and no screen is shown |
| `...anUpdateDoneWhileAwayOpensTheEditorOnReturn` | emulator, scripted state | away (another app covers the screen: stopped, `moveToState(CREATED)`): no re-check. Back: the editor opens once. Not `moveToState(STARTED)`: androidx.test pauses with a see-through activity in the test APK's task, and when the previous scenario's opaque EmptyActivity finished late (API 36, build runs 47849436878 and 47935497244) the screen ended in the STARTED stage, which ActivityScenario cannot map (45 s wait, "Activity never becomes requested state [STARTED]"). `results-api<N>.json` `return.testActivitiesBeforeAway` lists androidx.test's activities alive at that moment |
| `...anUpdateFinishingWhileTheScreenIsOpenOpensTheEditor` | emulator, scripted state | old, then gone (being replaced), then new, with no tap and no lifecycle change: the editor opens once |
| `...noWebViewSaysNotAvailableAndStillLinksToGooglePlay` | emulator, scripted state | "not available" copy, Google Play link, the screen sits in the activity's frame |
| `...theScreenInArabic` | emulator, scripted state | Arabic copy, RTL layout, the brand |
| `WebViewGateDisableTest` | emulator, real WebView, own process first | `pm disable-user` on the real provider: not READY (asked at once), the screen is shown, no editor while the package manager says it is off. Back on: on API 36 the system's WebViewUpdateService turns the only provider back on by itself (0.2-2.5 s later) and the editor opens by itself; elsewhere the test turns it on with `pm default-state` after waiting up to 10 s for the system (never `pm enable` after the system did: that package change killed the test process in runs 47650363818, 47674625084 and 47715423676); on API 29 the screen turns into "update" (74 < minimum). If the system is back before the gate's first look, the test is skipped with that reason (the process has loaded the WebView). If the package manager does not show the provider to the app, the gate has to try loading it, and Android would kill the test process on a package change. In that case the test stops after the screen and `run-gate-tests.sh` turns the WebView back on (recorded as `gateTriedToLoadTheProvider`) |

**Red, then green.** Commit `3b532d2` takes the re-check out of `holdEditor`, so the screen is decided once in
`onCreate`, as feat/engine's `EditorActivity` does with `WebViewSupport` today. Its run,
[47575037823](https://github.com/xrero01/xrero-office-android/actions/runs/47575037823), failed on all four images
exactly where expected:
- `anUpdateDoneWhileAwayOpensTheEditorOnReturn` failed: no editor after resume;
- `anUpdateFinishingWhileTheScreenIsOpenOpensTheEditor` failed: the screen never changed;
- `WebViewGateDisableTest` failed on API 29, 30 and 36: the screen never noticed the WebView coming back;
- `thisDevicesWebViewDecides`, the scripted no-WebView test and the Arabic test passed.

On API 33 the disable test passed even without the re-check. Turning the WebView back on made Android relaunch the
activity by itself (the app's asset paths change), so on that image the test cannot tell the re-check from the
relaunch. On 29, 30 and 36 it can. The next commit restores the re-check: GREEN. Its run,
[47576365046](https://github.com/xrero01/xrero-office-android/actions/runs/47576365046), passed every test on API 29,
30 and 33, but on API 36 Android killed the process during the disable test (step 4 of "What it does, step by step"). With the settle fix
(`a45fead`), run [47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580) passed on all
four images: `OK (5 tests)` for the device tests and `OK (1 test)` for the disable test on each.

API 30 and 33 images run the same tests with `expect: measure`. They record what each image's stock WebView decides,
as evidence for the minSdk question.

Evidence per API: the `gate-api<N>` artifact holds the screenshots, `results-api<N>.json`, the instrumentation
output and logcat.

What these tests do NOT prove: they run the debug probe activity with the one wiring line, not feat/engine's
`EditorActivity`. That wiring is the Integrate step's job (the same line, plus the integration branch's own engine
tests). The "update while away" and "update finishing" cases use a scripted WebView state through the real decision
code. Only turning the provider off and on is done to the real WebView: an emulator cannot install a Google Play
update during a test.

## Findings of other tracks this affects

- **ime: "API 29 job is green while the editor never ran; the WebView claim contradicts the app's minimum".** The
  minimum is now measured: `MIN_MAJOR` = `min_major` in `webview-minimum.json`, kept equal by a unit test and
  re-measured in CI. The fix belongs on the IME branch: `summarize.py --allow-unavailable-below <MIN_MAJOR>`, and
  the doc sentence "Below WebView <MIN_MAJOR> the app shows Update Android System WebView (fix/webview-gate
  WebViewGateDeviceTest on the API 29 image); typing is tested on WebView 109 and 133 only."
- **qa: "pixel4a-api29 makes G-matrix impossible to pass".** API 29 covers the native screens and the update path
  only. On the real WebView 74, `thisDevicesWebViewDecides` shows the screen and taps the button. The update button
  carries the QA control's tag `xr-webview-update` (`editor_lifecycle.webview_update`, kind button), so the control
  can be REQUIRED on pixel4a-api29 with the real old WebView instead of the debug flag. Its label in controls.json
  ("Update Android System WebView") is this screen's title. The button reads "Update on Google Play" /
  «التحديث من Google Play». The controls.json / controls_lib change belongs on the QA branch.
