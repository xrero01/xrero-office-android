# Architecture

Xrero Office for Android is a native Android host (Kotlin, Jetpack Compose, Material 3) around **the same**
ONLYOFFICE 21.0 web editors and **the same** x2t WebAssembly converter that the iPhone/iPad app ships. Everything
runs on the device in one Android System WebView: no document server and no native code of Xrero's own. The only
`.so` in the APK is Compose's small `androidx.graphics:graphics-path` helper, which the APK gate allows by name and
checks for 16 KB page-size readiness.

```
Android app (Kotlin, Compose, Material 3)
  AccountWall · Home · Templates · Settings/About · Scan · DocumentsProvider
  EditorActivity: native top bar, sheets, menus, snackbars (Compose)
     |
     v  WebView (Chromium, updated by Play)
  https://appassets.androidplatform.net/app/editors/web-apps/apps/api/documents/
       xr-editor.html?doctype=word|cell|slide|pdf&lang=en|ar&theme&layout=compact|regular&platform=android
  |- WebViewAssetLoader path handlers (replace the iOS xrero:// scheme handler)
  |     /app/**                      -> assets/web/** (the "editors" asset pack)
  |     /app/fonts/<id>, /app/__fontsprite -> assets/web/fonts-gen
  |     /media/<name>                -> pictures of the open document (in memory)
  |     /xr-io/open/<token>          -> bytes of the opened file, streamed from its content:// URI
  |- addDocumentStartJavaScript (all frames) -> web-android/xr-bridge-android.js = JS half of window.XreroHost
  |- addWebMessageListener("xr")    -> replies by message id (replaces WKScriptMessageHandlerWithReply)
  `- web/xr-host.js (shared with iOS) -> window.AscDesktopEditor stand-in -> sdkjs / web-apps 21.0
       x2t/x2t-worker.js + x2t.wasm (single-threaded Web Worker, no SharedArrayBuffer)
```

Rules that follow from targeting API 36 (edge-to-edge always on, predictive back, large-screen resizability, no
WebView reload on configuration changes, feature checks for `WEB_MESSAGE_LISTENER`, `DOCUMENT_START_SCRIPT` and
`WEB_MESSAGE_ARRAY_BUFFER` at start) are part of the build plan and land with the milestone that owns each part.

## Repository layout

| Path | What | Since |
|---|---|---|
| `app/` | The application module, package `com.xrero.office`: `MainActivity` + placeholder Home, theme stub (`design/`) | M0 |
| `app/src/main/java/com/xrero/office/{account,home,files,templates,editor,bridge,design,settings,scan}/` | Feature packages (plan section 7.1) | M1-M7 |
| `app/src/test/` | JVM unit tests (identity values today; Roborazzi screenshot tests from M3) | M0 |
| `app/src/androidTest/` | Compose + UiAutomator + Espresso-Web tests, composition replay | M1+ |
| `editors/` | Install-time asset pack `editors`. `src/main/assets/web/` is filled by `scripts/assemble_web.sh` in CI and never committed | M0 |
| `web/` | Shared web layer, byte-identical to the iOS repo (`xr-host.js`, `xr-editor.html`, `xr-contract.json`, `x2t-worker.js`, `templates/`) | M0 |
| `web-android/` | Android-only JavaScript (`xr-bridge-android.js`) | M1 |
| `vendor/x2t-wasm/` | x2t WebAssembly (CryptPad build, sha512 recorded) | M0 |
| `fonts-gen/`, `fonts-src/*.md|*.txt`, `licenses/` | The editors' font set and every licence text shown in About | M0 |
| `scripts/` | `sync_from_ios.py` (provenance), `assemble_web.sh`, `check_contract.py`, `check_saved.py`, template generators, `editors.lock`, `gates/` | M0 |
| `harness/`, `tests/` | Desktop-browser harness and test documents (shared with iOS) | M0 |
| `docs/` | This file, `PROVENANCE.md` + `provenance.json`; later `SIGNING.md` (public fingerprint only), `QA-MATRIX.md` | M0 |
| `store/` | Listing text, Data safety / rating / app-access answer sheets, screenshot composer | M8 |
| `.github/workflows/` | `build.yml` (M0); emulator UI tests and store screenshots later | M0 |

## Asset layout

`scripts/assemble_web.sh <editors zip>` writes one folder, `editors/src/main/assets/web/`:

| Folder | Content |
|---|---|
| `editors/web-apps/`, `editors/sdkjs/` | ONLYOFFICE 21.0 web editors (Xrero payload subset; `xr-editor.html` added under `web-apps/apps/api/documents/`) |
| `x2t/` | `x2t-worker.js`, `x2t.js`, `x2t.wasm` (only the uncompressed `.wasm` ships) |
| `fonts-gen/` | `AllFonts.js`, `font_selection.bin`, the fonts, picker sprites, `LICENSES.md` |
| `templates/` | packaged EN blanks, Xrero's Arabic right-to-left blanks, the template gallery (EN + AR) and `gallery.json` |
| `xr-host.js`, `xr-contract.json` | the editor host and its engine contract |

Release bundles deliver this folder in the install-time asset pack `editors`; Android installs it with the app and
`AssetManager` reads it like the app's own assets. Debug APKs carry the same folder directly (see
`app/build.gradle.kts`), so the paths are identical in both. The editors package itself (110 MB) is not committed:
CI downloads the iOS release asset pinned in `scripts/editors.lock` and checks its size and full SHA-256.

The unpacked copy (never the package) gets three build patches, each idempotent and failing loudly when its anchor is
not found exactly once: `patch_amd_deps.py` (web-apps load order), `patch_field_ap_ios.py` (PDF form-field glyphs) and
`patch_rtl_tables.py` (F-005 part 1: right-to-left Word tables keep their direction through save - each table is
saved with its effective direction, table styles without the flag, new tables by the pending owner decision; part 2,
drawing them right-to-left, is open; `--verify` is a build.yml gate, `rtl-tables.yml` proves it with the web round
trip and `table_direction.py`, `RtlTablesTest` on the emulator; note for iOS: `docs/ios/RTL-TABLES-FIX-FOR-IOS.md`).

## iOS to Android map

iOS paths are relative to the iOS repo (`xrero01/xrero-office-ios`, pinned commit in `docs/PROVENANCE.md`).
"Shared" means the file is in this repo byte for byte; everything else is re-implemented in Kotlin with the same
behaviour and the same EN/AR copy.

### Engine host and editor (`app/XreroOffice/Editor/`)

| iOS | Android | Milestone |
|---|---|---|
| `WebResources.swift` (`xrero://` scheme handler) | `bridge/AssetRoutes.kt`: `WebViewAssetLoader` with custom `PathHandler`s on `appassets.androidplatform.net`. Never `file://`, never `setAllowFileAccessFromFileURLs` / `UniversalAccess` | M1 |
| `EditorWebView.swift` (`bridgeScript()` WKUserScript + `WKScriptMessageHandlerWithReply`) | `web-android/xr-bridge-android.js` injected by `WebViewCompat.addDocumentStartJavaScript` into all frames (origin rule: the asset host only) + `WebViewCompat.addWebMessageListener("xr")`, replies by message id | M1 |
| base64 file bytes in JSON messages | Open: `fetch('/xr-io/open/<token>')` streamed from the content URI. Save: `ArrayBuffer` web message (`WEB_MESSAGE_ARRAY_BUFFER`), fallback 4 MB base64 chunks | M1 |
| `EditorController.call(js)` into the editor iframe | `EditorBridge.call(js)`: `evaluateJavascript` on a top-frame helper that forwards to the iframe's `window.__xrApi` (`__xrUndo`, `__xrToggle`, `__xrPaste`, `__xrSaveAs`, `__xrFind`, `__xrPresent`, `__xrReadMode`, `__xrEndComposition`, ...) | M1 |
| `EditorState.swift` (coalesced state diff, one per frame / 250 ms) | Same JavaScript; Kotlin side `StateFlow<EditorState>` | M1 |
| `EditorRecovery.swift` (web content process ended) | `WebViewClient.onRenderProcessGone` returns `true`, recreate the WebView, reload the last saved file, snackbar; 2 kills in 1 min -> "too large" screen with Share/Back; 40 s ready watchdog, at most 2 reloads; `setRendererPriorityPolicy(IMPORTANT, waivedWhenNotVisible = true)` | M1 / M4 |
| `EditorScreen.swift` (one open document, title menu Rename / Duplicate / Move) | `editor/EditorActivity.kt` (declares `configChanges` so rotation, folding, resizing and dark mode never recreate the WebView) | M4 |
| `EditorTopBar.swift` | `editor/ui/EditorTopBar.kt`: Back (auto-mirrored), file name + Edited/Saving/Saved, Undo (Redo at >= 600 dp), Aa, Edit/Done, `⋮` | M4 |
| `DocumentMenu.swift` | `editor/ui/DocumentMenu.kt`: Find, Save, Share, Export (docx/dotx/odt/ott/rtf, xlsx/xltx, pptx/potx/ppsx/odp/otp only), Document info, Language, Account, About, All tools | M4 |
| `EditMenu.swift` (`UIEditMenuInteraction`) | WebView's own ActionMode suppressed on the hidden input; floating M3 toolbar (Cut, Copy, Paste, Select all, Bold, Italic) at the selection rect from the bridge; clipboard via `ClipboardManager` | M4 |
| `FormatSheet.swift` (Aa) | `editor/ui/FormatSheet.kt`: `ModalBottomSheet` (partial ~320 dp / expanded), anchored 375 dp popover on tablets | M5 |
| `KeyboardBar.swift` | Formatting row above the IME (`WindowInsets.ime`) | M5 |
| `KeyboardDirection.swift` (C1: empty paragraph follows the keyboard direction) | Same rule from the IME subtype / input locale | M5 |
| `SheetControls.swift` | Sum capsule, A1 chip, 44 dp formula bar, formula key row | M5 |
| `SlidesChrome.swift` | Slide strip 84 dp + Present (immersive full screen) | M5 |
| `PDFToolBar.swift` | Bottom tool bar 56 dp, segmented Annotate / Fill & Sign | M5 |
| `ReadingView.swift` | Reading view: chrome hidden, page capsule (fades after 1.5 s), Go to page, Edit in the top bar | M5 |
| `AutotestScreen.swift` (Autotest configuration) | `ciTest` build variant with the debug-only test session (`XR_TEST_SESSION`), compiled out of release (gate G-testsession) | M1 / M2 |

### App (`app/XreroOffice/App/`)

| iOS | Android | Milestone |
|---|---|---|
| `XreroOfficeApp.swift` (scenes, menu bar) | `MainActivity` + navigation; hardware-keyboard shortcuts come from the desktop editors themselves | M0 / M3 |
| `XreroAccount.swift` (Keychain token, `/office/api/*`) | `account/`: same endpoints (`login`, `signup`, `validate`, `delete`); token encrypted with an AES-GCM key in Android Keystore, stored in DataStore, excluded from cloud backup and device transfer (`dataExtractionRules`) | M2 |
| `AccountView.swift` (wall + account sheet + delete) | `account/AccountWall.kt`, account `ModalBottomSheet`, delete dialog; copy ported word for word EN/AR | M2 |
| `HomeScene.swift` | `home/HomeScreen.kt`: `LargeTopAppBar`, New tiles, Open rows, Recent with thumbnails, search; two panes at >= 840 dp | M2 / M3 |
| `DocumentOpener.swift` + security-scoped bookmarks | Storage Access Framework: `ACTION_OPEN_DOCUMENT` + `takePersistableUriPermission`; write back in place with `openFileDescriptor("rwt")` + verify read; read-only providers -> copy on first edit + notice | M3 |
| `Documents.swift` ("On My iPhone > Xrero Office") | App-internal `files/Documents` exposed by our own `DocumentsProvider` root "Xrero Office" (system Files app and every picker) | M3 |
| `IncomingFiles.swift` (Open in) | `intent-filter`s `ACTION_VIEW` + `ACTION_SEND` for docx/xlsx/pptx/pdf/odt/odp/rtf, queued behind the account wall | M3 |
| `OfficeDocument.swift` (editors and save formats) | `files/OfficeDocument.kt`, same table | M1 / M3 |
| `ThumbnailCache.swift` (QuickLook) | PDF: `PdfRenderer`; docx/xlsx/pptx: first-page PNG captured from the editor canvas on save/close; fallback kind icon | M7 |
| `TemplateGallery.swift` | `templates/TemplateGallery.kt`: full-screen dialog (phone) / large dialog (tablet), category chips, EN/ع switch, the 5 UAE templates | M3 |
| `ScanToPDF.swift` (VisionKit) | ML Kit Document Scanner (Google Play services, no camera permission) -> one PDF in "Xrero Office"; ships only if its Data-safety declaration stays as planned | M7 |
| `QuickActions.swift` | App shortcuts (`shortcuts.xml`): New document / spreadsheet / presentation, Scan | M7 |
| `AboutView.swift` | `settings/About.kt`: version, link to the exact source tag (licence notice), ONLYOFFICE text attribution, licences (`licenses/`, `fonts-src/`), privacy promise | M3 |
| `Accessibility.swift` | TalkBack labels EN/AR on every native control | M6 |
| `Color+Xrero.swift` + `Assets.xcassets/*.colorset` | `design/Colors.kt` + `design/Theme.kt` (plan section 9.2 tokens; stub in M0) | M0 / M3 |
| `Assets.xcassets` (kind icons, logo, app icon) | WebP kind icons 48-192 px; adaptive launcher icon (background, foreground, monochrome); Play icon 512 | M3 |

### Platform files, tests and build

| iOS | Android | Milestone |
|---|---|---|
| `Info.plist`, `ar.lproj` / `en.lproj` `InfoPlist.strings` | `AndroidManifest.xml`; `res/values/strings.xml` + `res/values-ar/strings.xml` (no inline strings) | M0 |
| `PrivacyInfo.xcprivacy` | Play Data safety answers (`store/data-safety.md`) | M8 |
| `Settings.bundle` (language, licences) | In-app Settings screen; per-app language (`AppCompatDelegate.setApplicationLocales`, generated locale config) | M3 |
| `project.yml` (XcodeGen) | `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `editors/build.gradle.kts`, `gradle/libs.versions.toml` | M0 |
| `XreroOfficeUITests/AccountWallUITests.swift` | `androidTest/.../AccountWallTest.kt` (CI test session: no production account is ever created) | M2 |
| `XreroOfficeUITests/EditorUITests.swift` | Editor tests per doctype + typing-safety gate + composition replay | M1 / M4 |
| `XreroOfficeUITests/OpenInUITests.swift` | `adb shell am start -a android.intent.action.VIEW -t <mime> -d content://...` | M3 |
| `XreroOfficeUITests/TemplateGalleryUITests.swift`, `ScanQuickActionUITests.swift` | Ported 1:1 to Compose / UiAutomator | M3 / M7 |
| `.github/workflows/build-ios.yml` | `.github/workflows/build.yml` (this repo) | M0 |
| `.github/workflows/store-shots.yml`, `appstore-ios.yml` | Emulator screenshot capture; upload stays a manual Play Console step | M8 |
| `web/xr-host.js`, `web/xr-editor.html`, `web/xr-contract.json`, `web/x2t-worker.js`, `web/templates/**` | Shared (byte-identical; Android branches will be marked `/*XR-ANDROID*/` and recorded as adapted) | M0 |
| `vendor/x2t-wasm/**`, `fonts-gen/**`, `licenses/**`, `LICENSE`, `harness/**`, `tests/**` | Shared | M0 |
| `scripts/assemble_web.sh` | Adapted: output = the asset pack folder, `unzip`, `web-android/*.js`, `patch_rtl_tables.py` (F-005) | M0 |
| `scripts/check_contract.py`, `check_saved.py`, `patch_amd_deps.py`, `patch_field_ap_ios.py`, `make_*_templates.py`, `make_reading_fixtures.py`, `make_editors_zip.py` | Shared | M0 |
| `scripts/pick_sim.py`, `make_settings_bundle.py`, `ExportOptions.plist` | Not needed (iOS simulator, Settings.bundle, App Store export) | - |

## Account enforcement

The account is required, as in iOS 21.0.1: without a stored token the account wall replaces Home and covers an
open editor. Enforcement is on the client (the locally stored token), the same as on Mac and iOS. This is accepted:
the documents never leave the device, and the server only knows the account's name and email.

## CI at M0 (`.github/workflows/build.yml`)

Runs on pushes to `main`, on pull requests and on demand. Two jobs, no secrets, debug builds only:

1. **checks**: provenance (every shared file re-hashed and compared with the iOS commit's tree), the Arabic blanks,
   template gallery and reading fixtures re-generated and compared, `./gradlew testDebugUnitTest lint`.
2. **apk**: download the pinned editors package from the iOS release and check its size and SHA-256, assemble the
   web folder, the engine-contract gate (`check_contract.py`), `./gradlew assembleDebug`, then
   `scripts/gates/apk_report.py`: every assembled file is in the APK, native libraries only from the allow-list and
   16 KB-ready on 64-bit ABIs, the launcher activity is in the code, and the APK stays within the 190 MB download budget (size report in the job summary). The debug APK
   is uploaded as an artifact.

Gates still to come with their milestones: G-size on the release bundle (bundletool), G-perms, G-native on the AAB,
G-testsession, G-strings, G-promise, G-signing, the typing-safety gate and the emulator matrix.
