# Engine host (M1 engine spike)

The editor screen hosts the ONLYOFFICE 21.0 web editors (the iOS app's editors package, byte for byte) in one
Android System WebView, with the shared `web/xr-host.js` unchanged. This file maps the Android code to the iOS code it
replaces and says how the spike is tested. Results of the CI runs are in the run summaries (`engine` workflow).

## Code

| Android | Replaces (iOS, `app/XreroOffice/Editor/`) | What it does |
|---|---|---|
| `app/.../bridge/AssetRoutes.kt` | `WebResources.swift` | `WebViewAssetLoader` path handlers on `https://appassets.androidplatform.net`: `/app/<path>` = assets `web/<path>`; `/app/fonts/<id>`, `/app/__fontsprite?s=`, `/app/editors/sdkjs/common/AllFonts.js` = `fonts-gen`; `/media/<name>` = the open document's pictures (memory); `/xr-io/open/<token>` and `/xr-io/pick/<token>` = bytes the app hands to the page, streamed. The iOS MIME table (`x2t.wasm` as `application/wasm`, the plain `.wasm`, no `Content-Encoding`). 404 for anything else on the host, 403 for every other host: the page reaches nothing outside the app. Never `file://`. |
| `web-android/xr-bridge-android.js` | `EditorWebView.bridgeScript()` | The JavaScript half of `window.XreroHost`, injected at document start into every frame of the app origin (`WebViewCompat.addDocumentStartJavaScript`) with a one-line config, before `xr-host.js`. Same members as iOS (`openFile`, `saveFile`, `exportFile`, `putMedia`, `mediaUrl`, `x2tBase`, `fontUrl`, `fontsSprite`, `pickFile`, `command`, `log`, `lang`, `theme`, `title`, `editMenu`, `read`) + `platform: 'android'`. Blocks service-worker registration (as the browser harness does). |
| `app/.../bridge/HostBridge.kt` | `WKScriptMessageHandlerWithReply` "xr" | `WebViewCompat.addWebMessageListener` (`window.xrNative`, origin rule = the asset host). Commands `save`, `export`, `media`, `pick`, `ui`, `log`; answers by message id to the frame that asked. Bytes up: one ArrayBuffer message `XRB1` + u32 header length + JSON header + bytes (`WEB_MESSAGE_ARRAY_BUFFER`), else base64 chunks of 4 MB. Bytes down: `fetch` of `/xr-io/...` (no base64). |
| `app/.../bridge/WebViewSupport.kt` | - | Start-up check: `WEB_MESSAGE_LISTENER` + `DOCUMENT_START_SCRIPT` required, `WEB_MESSAGE_ARRAY_BUFFER` optional, Chromium major >= 105 (CSS `:has()` in xr-host.js; `Object.hasOwn` in web-apps needs 93; optional chaining in x2t.js needs 80). Otherwise the screen says "Update Android System WebView" with a Play link. |
| `app/.../editor/EditorEngine.kt` | `EditorWebView.Coordinator` + `EditorController` | WebView settings (JavaScript, DOM storage, no file/content access, text zoom 100), the launcher URL `xr-editor.html?doctype&title&lang&theme&layout&platform=android` (layout `compact` under 600 dp window width, chosen at load, never reloaded on resize), `call(body)` into the editor iframe's realm, `requestSave`, the coalesced state diff (`state`), events, clipboard (copy fallback, paste on the user's tap), light / dark without a reload (`renderervars:changed`), 40 s ready watchdog (2 reloads at most). |
| `EditorEngine.rendererGone` | `EditorWebView.recoverFromTermination` + `EditorRecovery.swift` | `onRenderProcessGone` returns `true`; the dead WebView is destroyed, a new one reopens the last saved version (the document file), a notice says so; a second loss within 60 s while on screen -> "too large" screen (Share / Back), no loop. Renderer priority `IMPORTANT`, waived when not visible. |
| `app/.../editor/EditorActivity.kt`, `EditorScreens.kt` | `EditorScreen.swift` (spike subset) | One document (an app file, or a `content://` document). `configChanges` for everything that would recreate it. Save on `ON_STOP` (if modified) and on Back. Edge-to-edge; the page sits inside `WindowInsets.safeDrawing` (it shrinks above the keyboard). The native chrome is M4 (feat/editor-chrome). |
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
