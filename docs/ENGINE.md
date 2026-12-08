# Engine host (M1 engine spike)

The editor screen hosts the ONLYOFFICE 21.0 web editors (the iOS app's editors package, byte for byte) in one
Android System WebView, with the shared `web/xr-host.js` unchanged. This file maps the Android code to the iOS code it
replaces and says how the spike is tested. Results of the CI runs are in the run summaries (`engine` workflow).

## Code

| Android | Replaces (iOS, `app/XreroOffice/Editor/`) | What it does |
|---|---|---|
| `app/.../bridge/AssetRoutes.kt` | `WebResources.swift` | `WebViewAssetLoader` path handlers on `https://appassets.androidplatform.net`: `/app/<path>` = assets `web/<path>`; `/app/fonts/<id>`, `/app/__fontsprite?s=`, `/app/editors/sdkjs/common/AllFonts.js` = `fonts-gen`; `/media/<name>` = the open document's pictures (memory); `/xr-io/open/<token>` and `/xr-io/pick/<token>` = bytes the app hands to the page, streamed. The iOS MIME table (`x2t.wasm` as `application/wasm`, the plain `.wasm`, no `Content-Encoding`). 404 for anything else on the host, 403 for every other host: the page reaches nothing outside the app. Never `file://`. |
| `web-android/xr-bridge-android.js` | `EditorWebView.bridgeScript()` | The JavaScript half of `window.XreroHost`, injected at document start into every frame of the app origin (`WebViewCompat.addDocumentStartJavaScript`) with a one-line config, before `xr-host.js`. Same members as iOS (`openFile`, `saveFile`, `exportFile`, `putMedia`, `mediaUrl`, `x2tBase`, `fontUrl`, `fontsSprite`, `pickFile`, `command`, `log`, `lang`, `theme`, `title`, `editMenu`, `read`) + `platform: 'android'`. Blocks service-worker registration (as the browser harness does). Focus guard: skips web-apps' `#editor_sdk.focus()` while the editors' hidden text field `#area_id` has the focus (see "Typing: the input restart" below). |
| `web-android/xr-android-input.js` | - (Android only) | The keyboard (IME) layer for the Word editor's hidden text field (feat/ime, `docs/ime/`): Backspace / corrections outside a composition, re-opened compositions, and the words before the caret refilled after each space so Samsung Keyboard / AOSP / SwiftKey can delete and correct. Injected by `EditorEngine.load()` as the THIRD document-start script, after `xr-host.js`, with the same origin rule; it installs itself in the editor frames only. CI: `cmp` against the packaged copy (apk job) and the keyboard corpus as a required gate (every corpus sequence x its Gboard / Samsung / Samsung without prediction / AOSP / SwiftKey models, API 36 + 33, layer on; layer off reported only). Save end: `window.DesktopOfflineAppDocumentEndSave` is wrapped by `xr-bridge-android.js`, so every save's end code reaches the app (`ui` `save-end`). Back: `window.__xrBack()` closes the page's open menu or top window first. |
| `app/.../bridge/HostBridge.kt` | `WKScriptMessageHandlerWithReply` "xr" | `WebViewCompat.addWebMessageListener` (`window.xrNative`, origin rule = the asset host). Commands `save`, `export`, `media`, `pick`, `ui`, `log`, `clip` (Android only: Copy / Cut text + HTML for `ClipboardManager`); answers by message id to the frame that asked. Bytes up: one ArrayBuffer message `XRB1` + u32 header length + JSON header + bytes (`WEB_MESSAGE_ARRAY_BUFFER`), else base64 chunks of 4 MB. Bytes down: `fetch` of `/xr-io/...` (no base64). |
| `app/.../bridge/WebViewSupport.kt` | - | Start-up check: `WEB_MESSAGE_LISTENER` + `DOCUMENT_START_SCRIPT` required, `WEB_MESSAGE_ARRAY_BUFFER` optional, Chromium major >= 105 (CSS `:has()` in xr-host.js; `Object.hasOwn` in web-apps needs 93; optional chaining in x2t.js needs 80). Otherwise the screen says "Update Android System WebView" with a Play link. |
| `app/.../editor/EditorEngine.kt` | `EditorWebView.Coordinator` + `EditorController` | WebView settings (JavaScript, DOM storage, no file/content access, text zoom 100), the launcher URL `xr-editor.html?doctype&title&lang&theme&layout&platform=android` (layout `compact` under 600 dp window width, chosen at load, never reloaded on resize), `call(body)` into the editor iframe's realm, `requestSave`, the coalesced state diff (`state`), events, clipboard (copy fallback, paste on the user's tap), light / dark without a reload (`renderervars:changed`), ready watchdog: reload after 40 s without progress of the load (no request of the page, none being answered) or 3 min after its start, 2 reloads at most (`LoadWatchdog`, M3). |
| `EditorEngine.rendererGone` | `EditorWebView.recoverFromTermination` + `EditorRecovery.swift` | `onRenderProcessGone` returns `true`; the dead WebView is destroyed, a new one reopens the last saved version (the document file), a notice says so; a second loss within 60 s while on screen -> "too large" screen (Share / Back), no loop. Renderer priority `IMPORTANT`, waived when not visible. |
| `app/.../editor/EditorActivity.kt`, `EditorScreens.kt` | `EditorScreen.swift` (spike subset) | One document (an app file, or a `content://` document). `configChanges` for everything that would recreate it. Save on `ON_STOP` (if modified) and on Back; Back leaves only once the save ended well (`SaveOutcome` Saved / Unmodified), else "Couldn't save" (Try again / Share a copy / Leave without saving); a save still running keeps the WebView until it ends. Background work through `ActivityWork` (nothing new starts after `onDestroy`). After process death the files-layer session comes back from its record (`SessionMemory`: the copy once one was made) under the same token. The keyboard's language (IME subtype, read while the keyboard is up) drives the empty paragraph's direction (C1). Edge-to-edge; the page sits inside `WindowInsets.safeDrawing` (it shrinks above the keyboard). The native chrome is M4 (feat/editor-chrome). |
| `app/.../editor/EditorDocument.kt` | `OfficeDocument.swift`, `DocumentOpener.swift` (writes) | docx / xlsx / pptx / pdf (the iOS four). Writes are verified: app files via a temporary file renamed over the old one, `content://` via `openFileDescriptor("rwt")`; then read back, size + SHA-256 must match. EN/AR blanks from `web/templates/<lang>/new.<ext>`. |

Formats: open + save of docx, xlsx, pptx and PDF exactly as on iOS (x2t WebAssembly in a Web Worker; PDFs saved by
the PDF editor's own changes + x2t). Save As / Export formats stay the iOS list in `xr-host.js` (`SAVE_AS`); until
the M4 format list exists, an editor "Save As" is answered "cancelled".

## Tests (`.github/workflows/engine.yml`)

- **Build job:** `scripts/engine/bridge_js_test.js` (the bridge JavaScript in Node with a fake `xrNative`),
  `make_typing_corpus.py --verify`, assemble + engine contract, JVM unit tests (`BridgeUnitTest`), lint, debug APK
  gate (size, assets complete), unsigned release bundle size per module (`aab_size.py`, an estimate of the download).
- **Emulator jobs (API 36 and 29, `google_apis` x86_64, Pixel 6 profile):** `scripts/engine/run-engine-tests.sh`
  - `WebViewGateTest`: the editor runs, or the update screen shows (API 29 image: WebView 74 -> update screen);
  - `ColdOpenTest#word|cell|slide|pdf`, each in its own `am instrument` (cold process + renderer): open time, PSS;
    F-014: each fails if its page went on screen only by the 10 s fallback ("on screen: the engine had no document");
    `#offScreenUntilLoaded`: the editor WebView of a cold open stays off the window until the engine has the document,
    and joins it at the size it was laid out at off the window (the engine's "on screen:" line, read before the attach);
  - `EngineSpikeTest`: the 7 iOS test documents + EN/AR blanks open and save; typing-safety EN and AR; ArrayBuffer vs
    base64 save; renderer kill -> last save reopens -> second kill -> too large; `ON_STOP` saves.
- **Typing goes through the real keyboard path:** the test keyboard `ScriptIme` (androidTest, an input method in the
  test APK, selected with `ime set`) replays `assets/engine/typing-gboard.json` - InputConnection calls recorded as
  data, generated by `scripts/engine/make_typing_corpus.py` from the AOSP LatinIME rules Gboard descends from
  (per key `setComposingText(word so far)`, word + separator committed in one batch edit, Enter = `commitText("\n")`,
  `finishComposingText` when the keyboard leaves). It is a **model**: the real-device recording (owner phone, plan
  M1/Q5) replaces it.
- **Independent check:** `scripts/engine/check_engine.py` reads the pulled files with Python (exact paragraphs, bold
  run, `w:bidi` + Cairo + `ar-AE` through `check_saved.arabic_blank_docx`, PDF page counts, xlsx/pptx right-to-left)
  and fails on any `missing AscDesktopEditor.*` line in an editor log, as `check_saved.py` does on iOS.
- **Typing runs 3 rounds per language** (EN blank, AR blank; 6 documents per run). The test keyboard records the
  framework's own callbacks next to its calls (`@startInput`, `@finishInput`, `@sel` = `onUpdateSelection`), and
  `EngineSpikeTest.TRACE_JS` records the editor's side (hidden field focus / blur with the calling code, engine
  actions, web-apps' focus calls), so a lost or doubled character can be traced to its cause.

## Typing: the input restart (found and fixed in the spike)

Before the fix, 5 to 6 of the 6 typing rounds per CI run doubled part of one English word ("dogdog", "ddog",
"qquick", "brownbrown", "TThe"); the Arabic text was never affected. The traces showed one chain every time:

1. web-apps hands the focus back to its document area (`DocumentHolder.focus()` -> `$('#editor_sdk').focus()`,
   deferred 50 ms; its two callers are `onEditComplete` and `onGrabFocus` in the document editor's `Main.js`);
2. the editors' hidden text field `#area_id`, which holds the keyboard's composition, blurs (related target
   `editor_sdk`); sdkjs's document focus listener ends the composition and puts the focus back on `#area_id`
   within a millisecond;
3. Chromium restarts the keyboard's input connection in the middle of the word (`@startInput restarting=true`);
4. the test keyboard, which replays Gboard's calls without reacting, sends the word so far again, so the part
   already committed by step 2 appears twice.

On a desktop the round trip is invisible; on Android it is a real input-connection restart mid-word. Each real
keyboard handles such a restart its own way, so how often real Gboard / Samsung Keyboard would lose or double
characters is not measured here; the restart itself is the defect. Fix, Android only
(`web-android/xr-bridge-android.js`; `xr-host.js` unchanged): `#editor_sdk.focus()` is skipped while `#area_id`
already has the focus, because the round trip would end where it started. Any other focus is untouched (checked in
`bridge_js_test.js`).

After the fix (run 47573621148): all 6 rounds saved exactly what was typed (61 characters each, Bold run bold,
Select All complete), zero `@startInput` in all 21 keyboard replays (typing, `ON_STOP`, recovery), zero blur of the
hidden field while typing, and in every round the trace shows web-apps' 2 focus calls on `#editor_sdk` arriving while
`#area_id` had the focus (skipped). The caller before `_.defer` is not visible in the stack.

## Clipboard: Copy / Cut reach the system clipboard (F-004, F-012)

`xr-host.js` (shared with iOS) runs every Copy / Cut - the ribbon's, the context menu's, the native selection
toolbar's `__xrEditMenu` - through sdkjs' browser copy with the desktop shell hidden. With `navigator.clipboard` present
that is sdkjs' `Copy_New`: it fills its own copy (`LastCopyBinary`), hands `text/plain` + `text/html` to
`navigator.clipboard.write` and ignores the promise; a Cut then deletes the selection. Android System WebView rejects
that write without a user activation (the selection toolbar's actions come through `evaluateJavascript`: never one)
and WebView 105-109 rejects it even inside a tap ("Write permission denied"; web-probe run 47569266457 on API 33 /
WebView 109 and API 36 / WebView 133). Nothing reached the clipboard, the copy still counted as done (`ok`), and a Cut
lost the text.

Fix (Android only, `xr-host.js` unchanged): in the app's frames `xr-bridge-android.js` replaces
`navigator.clipboard.write` / `writeText` with a `clip` command; `EditorEngine.clip` writes `ClipboardManager`
(text + HTML when both fit in one binder transaction, `ClipboardPlan`, else the text alone; empty writes leave the
clipboard alone). When sdkjs did not copy through that path (`copied` ok=false), the bridge adds sdkjs' own copy of that
Copy (plain + HTML: a range of cells has no `asc_GetSelectedText`) and the app writes it. Paste is unchanged (the app
reads the clipboard on the user's Paste, then `__xrPaste`: Xrero's own copy goes back with full formatting).

Tests: `ClipboardTest` (emulator: `build.yml`'s API 36 phone + tablet app jobs and the API 33 / WebView 109 job
"clipboard + typing", which also runs typing safety EN / AR) reads the clipboard back after the toolbar's Copy / Cut,
the ribbon's Copy (a real tap), the Paste of Xrero's own copy and of another app's text, in Word, Excel, PowerPoint
and PDF text, EN + AR, and a Word long press -> selection toolbar -> Copy; `bridge_js_test.js` covers the bridge half
(`BRIDGE_JS=<main's bridge>`: RESULT FAIL (11)), `ClipboardPlanTest` the size rule.

Before / after (build.yml on fix/clipboard): with main's app code under these tests (runs 47628218973, 47634662764,
47637586069) the toolbar's Copy / Cut leave the clipboard as it was on API 36 and API 33 in Word, Excel, PowerPoint
and PDF text, EN + AR, while the editor logs "clipboard written by the editor"; Paste then inserts the other app's
text instead of Xrero's copy, a Cut loses the text (the saved .docx / .pptx no longer hold it), and a Word long press
opens the desktop right-click menu. The ribbon's Copy by a real tap writes the clipboard on WebView 133 (API 36) and
does not on WebView 109 (API 33, run 47637586069: the same tap point, clipboard unchanged in all 8 cases). With the
fix (run 47631453135, API 36; run 47640074819, API 33; run 47642880392 on the rebased head, API 33 + API 36 phone
and tablet) every Copy / Cut of the 10 cases reaches the clipboard: it holds exactly sdkjs' own copy (text + HTML),
Paste returns `internal`, the saved files hold the text twice plus the other app's text, and long press -> toolbar ->
Copy fills the clipboard; typing safety EN / AR passes (3 rounds each). On API 33 (WebView 109) the first ribbon tap
reached no handler at all twice, both in PowerPoint (run 47640074819: slide_en; run 47642880392: slide_ar; no "copy:"
line in the editor log): `ribbonCopy` taps once more when the first tap reached nothing, says so in the results, and
`check_engine.py` counts it ("the ribbon's Copy needed a second tap ... in N of 8 cases"). The taps are injected
(`Instrumentation.sendPointerSync`); whether a real finger loses that first tap too is not known.

Not fixed here - Arabic PDF text, ledger **F-031** (shared sdkjs, the same file in iOS 21.0): what reaches the
clipboard is sdkjs' own copy, and for Arabic PDF text that copy is wrong. `tests/ar_letter.pdf` (ONLYOFFICE 9.4, no
ActualText or marked content) draws its first line as the glyphs ، م ا ر ك ل ا ... from x = 405.8 to the right: visual
order, as almost every PDF producer writes Arabic. sdkjs' PDF copy (`PDFEditorApi.asc_CheckCopy` -> `viewer.Copy` ->
`CFile.copy` -> `CFile.copySelection`, `pdf/src/file.js`) appends one code point per glyph in that drawing order:
(1) no bidi reordering (PDFium, pdf.js and Acrobat reorder); (2) a glyph whose ToUnicode entry is two code points keeps
only the first, so the lam-alef ligatures «لا» «لأ» «لإ» lose their alef. The first line «السادة أولياء الأمور الكرام،»
reaches the clipboard as «،ماركلا روملا ءايلوأ ةداسلا» (run 47642880392, API 33 and API 36). main's sdkjs copy was the
same in run 47637586069, so this is not a regression. Rebuilding the copy from the PDF's content stream and ToUnicode
with those two rules gives the recorded clipboard lines character for character. `ClipboardTest` checks the reading
order of PDF text (`menuCopyReading` / `ribbonCopyReading`: the clipboard holds the first line as a reader has it;
English «Quarterly Performance Report» is the control) and records the Arabic step as a known failure of F-031:
`check_engine.py` re-reads the recorded clipboard, reports the step as XFAIL (never as a pass) and fails when it is not
recorded or starts passing (then close F-031 and make it a normal check). The letter check alone (an Arabic letter
is on the clipboard) cannot tell reversed text from correct text.

Selection toolbar: `editMenu` is `"1"` (`EditorEngine.bridgeScript`), as iOS (`xr.editMenu`, default on): in Word a
long press on touch selects the word and shows the native toolbar (Cut, Copy, Paste, Select all, Bold, Italic) instead
of the editors' desktop right-click menu; pointer input keeps the desktop menu (`xr-host.js` editMenu). It was held at
`"0"` until its Copy / Cut reached the clipboard (F-004).

## Results (API 36, run 47573621148, `google_apis` x86_64 emulator, WebView 133)

| What | Result |
|---|---|
| 7 iOS test documents + EN/AR blanks (docx, xlsx, pptx) open and save | all PASS; PDFs keep their page count; Arabic xlsx / pptx stay right-to-left |
| Typing (EN + AR, 3 rounds each, IME path) | 6/6 exact: zero lost or doubled characters |
| `missing AscDesktopEditor.*` in 24 editor logs | none |
| ArrayBuffer vs base64 save of reading_6p.docx | same text; 3.1 s / 3.2 s request -> written + read back |
| `ON_STOP` save | typed text saved |
| Renderer kill | last saved version back on screen in 6.3 s; second kill within a minute -> "too large" screen |
| Cold open (own process + renderer) | Word 25.6 s, Cell 25.0 s, Slides 15.0 s, PDF 10.2 s (CI emulator, KVM, software GPU `swiftshader_indirect`: not phone numbers) |
| Warm open | 5.2 to 10.3 s |
| Memory | app 120 to 163 MB PSS; renderer 296 to 827 MB; peak app + renderer 976 MB |
| Debug APK | 176.6 MB (budget 190 MB) |
| Release bundle (unsigned, R8) | 133.5 MB: `editors` asset pack 130.8 MB, base 0.8 MB |

API 29 (`google_apis`, stock WebView 74): the update screen shows; the editor tests are SKIPPED there, not passed.
**Android 10-12 editor behaviour (typing, saving, rotation, RTL in the editor) is therefore UNVERIFIED in CI**: what
runs on API 29 is the update screen (`WebViewGateTest`) and the native screens + wiring (UI suite). The API 29 job's
summary says so on every run. Closing the gap needs an API 29-32 image whose WebView is 105 or newer, or a pinned,
hash-checked current WebView installed on one; then a SKIPPED test fails that job too. On every job whose WebView
runs the editor (API 33 and up) a SKIPPED engine test already fails the job (`STRICT_SKIP`, run-engine-tests.sh);
Android 13+ skips only `EditorRtlTest`, which is for Android 10-12.

The keyboard corpus (docs/ime) runs in a test page; its sequences that fail there without the Android input layer are
also typed into the SHIPPED editor (`EngineSpikeTest#l`, the keyboard jobs on API 36 + 33, required): Samsung's
backspace after a space and backspace run (with and without prediction), the paragraph join, the double-space period,
Arabic backspace after a space, and the raw delete runs - generated by `scripts/engine/make_typing_corpus.py`
(`keyboardRounds`), with one step computed on the device (`recompose`: the keyboard puts the composition back on the
word the cursor touches, from what the editor's field reports).

Open points seen in these runs:

- Renderer memory grows across documents opened one after another in one test process (about 370 MB after the
  first, 800 MB+ after 12). Each document gets a new editor screen and WebView, but the app's WebViews share one
  renderer process; the cause is not investigated. To watch on 4 GB phones (the emulator has 4 GB).
- Every editor page logs `TypeError: child.setAttribute is not a function` once: web-apps
  `common/main/lib/util/htmlutils.js` inlining an SVG sprite whose fetched text is not an element. No visible effect
  in the tests (the native chrome of M4 replaces the toolbar); not investigated further in the spike.
- The editors load the unminified `sdk-all.js` (as on iOS).
- The emulator has a hardware keyboard, so no soft keyboard is shown: window insets above a keyboard are not tested.
- The keyboard calls are a model of Gboard, not a recording (plan M1/Q5).
