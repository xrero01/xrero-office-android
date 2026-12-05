# editor-chrome: the native editor chrome (Compose, Material 3)

The Android port of the iOS 21.0 editor UI (`app/XreroOffice/Editor/*.swift` in `xrero-office-ios`): the top bar,
the ⋮ document menu, the Aa format sheet, the spreadsheet Sum capsule / Sum sheet / formula keys, the slides strip,
layout picker and Present, the PDF Annotate | Fill & Sign bar with signatures, the reading view (Edit / Done, page
capsule, Go to page), Find, Rename / Duplicate / Move, Document info, Save As, export, the floating selection
toolbar (Cut / Copy / Paste / Select all / Bold / Italic) with the clipboard bridge, recovery notices.

It is a library module of its own (`:editor-chrome`, package `com.xrero.office.editor.chrome`). It never touches a
WebView: it drives the editor through one small interface, **`EditorBridge`**, which the engine (feat/engine)
implements, and it calls the SAME `web/xr-host.js` hooks iOS calls, built byte for byte the same way
(`EditorChromeControllerTest` pins every string).

No feature beyond iOS parity. Not offered, exactly as iOS: **Print, PDF export, TXT, CSV, ODS** (G-promise; see
`DocKind.exportFormats` and the tests).

## Using it (editor screen)

```kotlin
val session = rememberEditorChromeSession(
    bridge = engineBridge,                       // feat/engine's EditorBridge
    kind = DocKind.forExtension(ext)!!,
    fileName = "Offer letter.docx",
    lang = appLanguage,                          // "en" | "ar" - must match the activity's (per-app) locale
    reading = ReadingModel.forOpening(kind, isNew, settingOn = readingViewSetting, remembered = ReadingMemory(context).reading(uri)),
    fileId = uri.toString(),
)
EditorChrome(session, host = editorHost) { modifier ->
    EditorWebView(modifier)                      // feat/engine: lays out between the bars, insets already consumed
}
```

`EditorChromeHost` (all optional, main thread): `leave`, `shareDocument`, `openAccount`, `signOut`, `openAbout`,
`switchLanguage(lang)`, `onFirstEdit`, `shareExport(file)`, `fileOps` (Rename / Duplicate / Move on the file itself;
`null` = no title menu), `fileInfo()` (Document info), `arabicSignatureTypeface()` (Amiri from the editors' fonts for
typed Arabic signatures).

### Host duties for the editor page's own commands

The web editor's header (Share, EN / AR, account), its File ▸ Close / folder button and the engine's save / export
messages arrive as `EditorEvent`s; `EditorChromeSession.onEvent` routes them exactly as iOS `EditorScreen.handle`
(`app/XreroOffice/Editor/EditorScreen.swift`) to the host `EditorChrome` is drawn with:

| Page command | The chrome does | The host does |
|---|---|---|
| `close` | saves if changed (10 s at most), whatever `onBack` is | `leave()`: back to the documents |
| `xrero:share` | saves | `shareDocument()`: the share sheet for the file as saved |
| `xrero:lang:<code>` | `ar`, else `en`; nothing when it is the current language; saves, shows "Opening…" | `switchLanguage(lang)`: sets the per-app language and reloads the editor page (no question first, as iOS; the ⋮ menu's Language asks first) |
| `xrero:account`, `xrero:signin` | - | `openAccount()`: the account sheet; when no one is signed in the account wall already covers the editor, so nothing to open |
| `xrero:signout` | - | `signOut()`; then, as for any sign-out, cover the editor with the account wall after `bridge.hideKeyboard()` + `bridge.requestSave(onlyIfModified = true)` (iOS) |
| `modified` `1` | - | `onFirstEdit()`: keep an untouched new file, start the copy of an attachment opened from another app; comes again after each save, so O(1) and idempotent |
| `export` `<path>` | passes the canonical file only when it lies DIRECTLY in `cacheDir/xr-export` (where the engine writes Export / Save As copies); any other path is refused and logged - a script in the page can send any command | `shareExport(file)`: the share sheet for that copy |

The IME layer (feat/ime) calls `session.keyboardLanguageChanged(languageTag, composing)` once per keyboard switch
(plan C1: an EMPTY Word paragraph follows the keyboard's direction; on by default in Arabic).

## The `EditorBridge` contract (for feat/engine)

| Member | What the engine does |
|---|---|
| `call(body, done)` | Runs `body` - a JavaScript **function body** (ends in `return <value>` when it wants one) - in the **editor iframe's realm**, exactly as iOS `Coordinator.call`: `(function(){var f=document.querySelector('iframe');var w=f&&f.contentWindow;if(!w\|\|!w.Function)return {e:'no editor frame'};try{var v=(new w.Function(BODY)).call(w);return {v:(v===undefined?null:v)};}catch(e){return {e:'error: '+(e&&e.message\|\|e)};}})()` via `evaluateJavascript`; decode the JSON answer into `CallResult(value)` or `CallResult(null, error)`. `done` on the main thread. |
| `state: StateFlow<EditorState>` | On every `ui` message with `c == "state"`: `state.value = state.value.applyDiff(p)` (O(keys)). Reset to `EditorState()` when the page reloads. |
| `events: SharedFlow<EditorEvent>` | Every other `ui` command as `EditorEvent(c, p)` (`ready`, `saved`, `modified`, `exporting`, `export`, `export-failed`, `docinfo`, `saveas`, `paste-failed`, `pdf-placed`, `recovered`, `too-large`, `close`, `editmenu`, `copied`, `paste`, and the header's `xrero:share`, `xrero:lang:<code>`, `xrero:account`, `xrero:signin`, `xrero:signout`) and every `log` message as `EditorEvent("log", m)`. Buffered (`extraBufferCapacity` >= 64), main thread. The chrome handles `editmenu` (selection toolbar), `copied` (writes the plain text to the clipboard when the WebView could not) and `paste` (reads the clipboard on that tap, `__xrPaste`) itself - the engine only forwards them. The engine suppresses the WebView's own ActionMode. |
| `stagePick(name, bytes)` / `clearStagedPick()` | The answer to the editor's NEXT `pick` request (iOS `PDFStagedPick`): the PDF bar's signature / mark. Taken once; dropped after 10 s so a later Insert > Image shows the system photo picker. |
| `hideKeyboard()` / `focusEditor()` | IME down (the engine keeps its caret) / focus + IME back to the editor input (after the Aa sheet). |
| `requestSave(onlyIfModified, done)` | The shell's save entry point (iOS `requestSave`: `DesktopOfflineAppDocumentStartSave` / `AscDesktopEditor_Save`); `done` when the file is written, or at once when there was nothing to save or it failed. |
| `typeText(text)` | Types through the keyboard path (`InputConnection.commitText`), for a formula key pressed with no cell open. |

A `FakeEditorBridge` (`src/test`, package `…chrome.testing`) records calls and replays scripted answers; it is what
every test here uses, and it is never compiled into the library (CI checks the release AAR).

## Hooks used (all in `web/xr-host.js`, unchanged from iOS)

`__xrUndo`, `__xrToggle`, `__xrStyle`, `__xrEndComposition`, `__xrKbDirection`, `__xrEditMenu`, `__xrFind`,
`__xrAllTools`, `__xrExport`, `__xrDocInfo`, `__xrSaveAs`, `__xrRename`, `__xrReadMode`, `__xrReadGoTo`,
`__xrCellKey`, `__xrCellFunc`, `__xrSlideThumbs`, `__xrSlideLayouts`, `__xrSlideDo`, `__xrPresent`, `__xrPdfTool`,
`__xrPdfAdd`, `__xrPdfPlace`, `__xrPaste`, and the engine API through `window.__xrApi` for the Aa sheet (`put_TextPrBold`, …).

## Flags

| Flag | Default | Why |
|---|---|---|
| `formulaKeyRow` (spreadsheet keys above the keyboard) | **off** | Same as iOS (`xr.keyboardBar`): on only after its real-device gate. |
| Reading view on open | host setting "Open files in reading view" (default on) | iOS `xr.readingView`. |
| Paragraph direction follows keyboard | on in Arabic, off in English | iOS `xr.kbDirection`. |

## Not native (the editor's own fields, as on iOS)

The spreadsheet **A1 chip** (name box) and the **44 dp formula bar** are the editor's own fields restyled by
`xr-host.js` (`sheetTouch`), exactly as on iOS. The sheet tabs and status bar are the editor's too.

## QA alignment

Test tags are the iOS accessibility identifiers, and they match feat/qa's `docs/qa/controls.json`:
`tools/qa/check_tags.py --src editor-chrome/src/main` PASS (0 unknown tags) and `tools/release/check_strings.py
editor-chrome/src/main/res` PASS (no banned words, Arabic brand spelling, Western digits). `QA-CONTROLS.md` maps every
control to its hook and its JVM test.

The selection toolbar's place comes in web view CSS px; the chrome treats them as dp (the editor page runs at scale
1, viewport width = device width), relative to the editor area.

## Tests

`./gradlew :editor-chrome:testDebugUnitTest` (JVM, Robolectric + Roborazzi, no emulator):

- `EditorChromeControllerTest` - every hook string.
- `TopBarAndMenuTest`, `FormatSheetTest`, `KindChromeTest`, `EditorEventsTest` - each control sends its hook and
  reflects the state, with the fake bridge; `TopBarAndMenuTest` also sends each of the page's own commands above
  (`page_close_…`, `page_share_…`, `page_language_…`, `page_account_…`, `page_sign_out_…`, `first_edit_…`,
  `page_export_…`) and checks the host call.
- `AccessibilityRtlTest` - every clickable has a TalkBack label in EN and AR; 48 dp targets; Arabic mirrors.
- `AccessibilityGate` (`GateEnPhone` … `GateArTablet`) - the accessibility gate on 12 window classes (phone, 360 dp,
  font 130 % / 200 %, phone landscape, foldable, 600 dp, tablet; EN / AR): in every chrome state, each tappable node
  is >= 48 dp with a spoken label, no text is drawn cut (`drawnCut()`: taller or wider than its box, past its line
  limit), the file name and status line stay inside the 56 dp bar. Google's Accessibility Test Framework is not part
  of it: under Robolectric ATF sees only the Views, not the Compose nodes inside (a 20 dp unlabelled button passed it
  in CI run 47575575730), so its checks belong to the device run (feat/qa). `TalkBackDetailsTest`: the current
  language is "selected", the format sheet's section names are headings.
- `ArabicTextDirectionTest` - what an Arabic reader sees: formula keys never mirrored, a Latin file name keeps its
  ")" at the end, the language dialog in the target language's direction, size number-then-unit, "N cells selected"
  plurals (the dual, 11+ singular), tanween on the letter before alif.
- `ChromeContrastTest` - the colour each label was drawn in against its surface, light and dark (4.5:1): teal text
  is #046879 in light, a selected pill / toggle label is the darker on-tint shade (`ChromeColors.onTint`).
- `LargeFontTest`, `SelectionToolbarFitTest` - font size 200 %: the bar caps its own text at 115 % (as iOS caps the
  title at accessibility1), the format tabs stay whole; the selection toolbar keeps every action whole (overflow
  `xr-sel-more` at 360 dp / 200 %) and Back closes it first.
- `ChromeScreenshots` - 16 scenes × EN/AR × light/dark × phone/tablet, plus light font 130 % / 200 %, 360 dp,
  landscape and foldable, recorded to `editor-chrome/build/outputs/roborazzi/` (CI artifact
  `editor-chrome-screenshots`).

CI: `.github/workflows/editor-chrome.yml` - on every push to `main` that touches this module or the Gradle build,
and by hand (`workflow_dispatch`, any branch); main's `build.yml` also runs `testDebugUnitTest` + `lint` for every
module.
