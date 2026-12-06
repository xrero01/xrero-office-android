# Matrix results: main @ d93e4c4 (the integrated app)

Everything below ran in GitHub Actions on Google Play emulator images with the real Gboard. It is what the result
files, logcats, saved documents and screenshots show; nothing is assumed.

| Run | Harness (test/matrix) | Subject | What |
|---|---|---|---|
| [47590027980](https://github.com/xrero01/xrero-office-android/actions/runs/47590027980) | 3ec5e80 | main d93e4c4 | full matrix: 18 emulators, 72 cells |
| [47595190978](https://github.com/xrero01/xrero-office-android/actions/runs/47595190978) | 98fff7c | main d93e4c4 | re-run of the 8 emulators whose results the first run lost to the harness (below) |
| [47585346209](https://github.com/xrero01/xrero-office-android/actions/runs/47585346209) | 436e8c3 | integration/dryrun-1 c5a7ed2 | the baseline before the integration: [RESULTS-dryrun1.md](RESULTS-dryrun1.md) |

- **Subject:** the debug APK built from `main` = `d93e4c4` (integrate/dev1, includes d87ab0d: Home > New opens the
  real editor). The run records it in `subject.txt` of every artifact.
- **Emulators:** API 29, 31, 33, 34, 35, 36, each as a phone (pixel_6, 411 dp), a 10.95-inch tablet (pixel_tablet,
  landscape 1280 dp) and a 7.6-inch foldable ("7.6in Foldable", 674 dp unfolded, 337 dp folded).
- **Cells:** every emulator runs 4 sub-cells, a half fraction of language x theme x font size that covers every pair:
  EN light 1.0x, AR dark 1.0x, EN dark 2.0x, AR light 2.0x. 18 x 4 = 72 cells.
- **Per cell** (`MatrixCellTest`): account wall (signed out), Home with the debug test session, then for Word, Excel
  and PowerPoint: Home > New, open, keyboard up, type Arabic + English on Gboard (Word also 5 x Enter and a last word),
  caret above the keyboard, Bold through the app's own control where it has one, Back (save), the saved file's
  text / order / bold / direction, reopen. Foldables also fold the device with the typed document open and unfold it.
  A screenshot is taken at every step. Crash / ANR are read from logcat.
- **Real Gboard** (`MatrixKeyboardTest`, font-1.0 sub-cells): 15 cases typed key by key on the real Gboard (Arabic
  and English layouts) into the Word editor, plus control fields that tell the keyboard's behaviour apart from the
  editor's: a native `EditText` with the editor's own EditorInfo (logs every InputConnection call) and a plain
  `<textarea>` in the app's WebView.
- **Gboard / WebView per image:** API 33: Gboard 12.4, WebView 109. API 34: Gboard 12.4, WebView 113. API 35:
  Gboard 14.2.09, WebView 124. API 36: Gboard 15.1.08, WebView 133. API 29 / 31: WebView 74 / 91, below the
  editors' minimum.

## Verdicts per cell

<!-- TABLE -->

## Defects

Severity: blocker / major / medium / low. "Cells" counts are from the main runs above unless marked dryrun-1.

### D1 - BLOCKER - the app crashes after Back (a second save after the editor is destroyed)

- **Owner:** feat/engine. `app/src/main/java/com/xrero/office/editor/EditorEngine.kt` (save line 303-305, export
  327-328, destroy 650-654), `EditorActivity.kt` (onStop 235-238, onDestroy 254-264).
- **Seen:** 11 cells of run 47590027980 (API 33, 34, 35, 36; phone, tablet, foldable), every time the same:
  `RejectedExecutionException ... rejected from ThreadPoolExecutor[Terminated]` at `EditorEngine.save
  (EditorEngine.kt:305)`. On API 33 / 34 the exception is thrown inside the WebView's JavaScript bridge callback, so
  Chromium aborts the process (`[FATAL:jni_android.cc] Please include Java exception stack`, SIGTRAP). The same crash
  hit 11 of the 32 editor cells of dryrun-1.
- **Repro:** open a document, type a word, press Back. Back saves (requestSave(onlyIfModified)) and the activity
  finishes; `onStop` calls `saveOnStop()`, which asks the editor for a second save; `onDestroy` -> `engine.destroy()`
  -> `io.shutdown()`; the second save's bytes arrive through the bridge 0.3-0.5 s later and `io.execute` throws. The
  logcat shows "saved to the document", then "save start" again, then the crash.
- **Fix:** (1) `onStop`: `if (!isFinishing) engine?.saveOnStop()` - the leaving path already saved; (2) `save` and
  `export`: `if (io.isShutdown) { done("closed"); return }` and catch `RejectedExecutionException` around
  `io.execute` (answer `done(...)`); (3) `HostBridge.onMessage`: catch `Throwable` so no bridge callback can take the
  process down through Chromium's JNI abort.

### D10 - MAJOR - after the 40 s watchdog reload, the old page's "ready" is taken for the new page

- **Owner:** feat/engine. `EditorEngine.kt`: `watchdog` (131-137), `load` (225-253), `ui("ready")` (406-413).
- **Seen:** the first document of a cold emulator often needs more than 40 s (first x2t load 17-23 s, convert, editor
  start). The watchdog then reloads: 4 cells of run 47590027980 (api33-phone, api33-foldable, api34-phone,
  api34-foldable, all the first sub-cell), 1 of dryrun-1 (api33-phone EN light). Twice the page being replaced still
  finished and sent "ready" right after the reload started, and the engine took it for the new load:
  - api33-foldable-en-light-1.0 (main): 20:30:23.645 "editor not ready after 40 s - reloading (1)", 20:30:23.649
    "load #2", 20:30:26.703 "ready in 3054 ms (load #2)", 20:30:32 / 20:30:37 "xr-host ready" of load #2's pages.
    The app reported the editor ready while the screen showed the editor's loading skeleton
    (`kb-02-kb-keyboard-up.jpg`); a tap on the page brought no keyboard.
  - api33-phone-en-light-1.0 (dryrun-1): "ready in 928 ms (load #2)" 5 s before load #2's page existed; the document
    was opened 26 s later. The first typed letter was lost ('ello سلام' saved in PowerPoint) - the one dryrun-1 loss on
    API 33 that was filed under D2.
  - The stale "ready" also cancels the watchdog of the new load, so a new load that hangs is never retried.
- **Repro:** a slow device or a cold emulator (API 33 / 34 images, first open after boot); open a new document and
  watch logcat `XrEditor`: "not ready after 40 s - reloading", then "ready in <5000 ms (load #2)" before
  "xr-host ready in api/documents/xr-editor.html".
- **Fix:** give every load a generation: `gen++` in `load()`, add `&gen=$gen` to the editor URL, have the bridge
  script send `gen` (from `top.location.search`) with every message, and drop "ready" (and any message) whose `gen` is
  not the current one. Make the watchdog progress-based: re-arm it when the document is requested (`ioOpen` "open")
  and when the conversion finishes, and reload only after 40 s with no progress.

### D4 - MEDIUM - the Android input layer is not in main (double-space period, punctuation after a suggestion)

- **Owner:** feat/ime (`web-android/xr-android-input.js`, ready on that branch) -> integration; feat/engine loads it
  (`EditorEngine.load`: `WebViewCompat.addDocumentStartJavaScript(w, asset("web/xr-android-input.js"), rules)` next to
  the bridge and host scripts).
- **Seen:** every main cell reports "Android input layer loaded=false". Real Gboard in the editor, 14 of 14 cells:
  double-space gives 'Hi  ok' (want 'Hi. ok'), a suggestion then a comma gives 'hello , there' (want 'hello,
  there'). The plain `<textarea>` control in the same WebView gives 'Hi. Ok' and 'Hello, there' - Gboard does it; the
  editor's field, which sdkjs empties after every space, does not let it.
- **Repro:** new Word document, Gboard English: type `hi`, space, space, `ok`; or type `hel`, tap the suggestion
  'hello', type `,`.
- **Fix:** merge feat/ime's layer and load it as above; the IME track measured 93 / 93 with it (modelled keyboards).

### D7 - MEDIUM - Gboard 14.2 (API 35): the second backspace after lam-alef is lost

- **Owner:** feat/ime (`xr-android-input.js` fix 1 covers this path) + D4's integration.
- **Seen:** all 6 API 35 cells of run 47590027980 and all 4 of dryrun-1; API 33, 34, 36 pass. Type `سلام`, two
  backspaces: the document keeps 'سلا', Gboard's strip shows the word as 'سل' (`kb-11-kb-k-ar-lamalef-backspace.jpg`).
  The editor's events for the second backspace: `keydown 229`, `beforeinput deleteContentBackward`, `input`
  (`kb-k-ar-lamalef-events.json`) - Gboard 14.2 deletes with `deleteSurroundingText`, not by composing as Gboard 12.4
  and 15.1 do ('insertCompositionText سل'). The native field and the textarea controls give 'سل' on the same
  emulators: the loss is in the editor (sdkjs `onInput` history gate refusing a second delete in a row - the IME
  track's `raw-delete-run` row, 'abZ' without the layer, 'aZ' with it).
- **Repro:** API 35 image (Gboard 14.2.09), Word, Gboard Arabic: `س ل ا م`, backspace, backspace.
- **Fix:** D4's layer; then re-run this matrix (`MatrixKeyboardTest` k-ar-lamalef-backspace) on API 35.

### D11 - MEDIUM - PowerPoint on a landscape tablet with the keyboard up: the slide shrinks to 5-15 %

- **Owner:** feat/engine: `web/xr-host.js` (the regular-layout CSS and keyboard handling, 72-221; the file is the
  iOS app's shared web layer, M0 5f60125, so the iPad build should be checked for the same).
- **Seen:** pixel_tablet landscape, PowerPoint, typing in the title: Zoom 5 % with Gboard 12.4's full-width keyboard
  (api33-tablet-en-light-1.0 `cell-24-slide-type.jpg`, caret 4 dp tall), Zoom 15 % with Gboard 14.2's split keyboard
  (api35-tablet-en-light-1.0 `cell-24-slide-type.jpg`). The editor's ribbon (tabs + two toolbar rows), the notes
  pane, the status bar and the right panel keep their size and the slide is fitted into the 120-230 px left; the
  typed text can only be read in the thumbnail.
- **Repro:** tablet in landscape, New presentation, tap the title, type.
- **Fix:** while the IME is visible on the regular layout, collapse the ribbon to its tab row and hide the notes pane
  (as Word's compact toolbar does), and keep the zoom the user had (scroll the edited shape into view) instead of
  fitting the slide into the remaining height.

### D5 - LOW (owner decision) - no autocorrect in the editors

- **Owner:** owner decision; then feat/ime.
- **Seen:** the editor's field gives Gboard `inputType=0x200a1` (no `TYPE_TEXT_FLAG_AUTO_CORRECT`; ONLYOFFICE's
  `#area_id` has autocorrect off). Gboard shows 'the' in the strip but types 'teh ' (14 of 14 editor cells). The
  textarea control autocorrects ('The ') on the phones and the foldable; on the tablets it did not either.
- **Fix if wanted:** let the field ask for autocorrect and rely on the layer's recomposition handling
  (`raw-recompose-region`); otherwise nothing (iOS parity decides).

### D6 - LOW - Enter saved as a line break once (dryrun-1 only)

- **Owner:** feat/ime. **Seen:** 1 of 24 Word saves of dryrun-1 (api33-tablet-en-dark-2.0, the first Enter after an
  Arabic word became `<w:br/>`); 0 of the Word saves on main (`lineBreaks=0` in every saved-direction step). Gboard's
  Enter reaches the editor as composition text 'a\n' (`compositionend`), not as a keydown Enter.
- **Fix:** in the layer, turn a composition commit that ends in '\n' into text + `keydown 13` (Chromium does this only
  for a commit that is exactly "\n").

### D8 - LOW - the account avatar's initials overflow the circle at 200 % font

- **Owner:** feat/ui, `ui/src/main/java/com/xrero/office/account/AccountSheet.kt` `Avatar` (168-182).
- **Seen:** Home at font scale 2.0: 'XT' spills out of the 32 dp circle (api34-phone-ar-light-2.0, en-dark-2.0
  `cell-02-app-home.jpg`); fine at 1.0.
- **Fix:** the avatar is decorative: size its text from the circle, not the font scale
  (`fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }`), or `TextAutoSize`.

### D9 - LOW - New tile names cut at 200 % font

- **Owner:** feat/ui, `ui/src/main/java/com/xrero/office/home/HomeScreen.kt` (new tile name, `maxLines = 1`, 599-604).
- **Seen:** 'Docum…', 'Spread…', 'Present…' / 'عرض تقد…', 'جدول بيان…' at font 2.0 on a phone; the extension line
  and the icon still tell them apart, TalkBack reads the full label.
- **Fix:** `maxLines = 2` (or autosize down to a floor) for the tile name.

### Found on dryrun-1, gone on main

- **D3 (blocker on dryrun-1):** Home > New opened the placeholder `StubEditorActivity`. Main: New opens the editor in
  every cell where the editors run.
- **D2 (major on dryrun-1):** characters lost while typing (API 35 Word x3, keyboard en-basic x4, API 33 PowerPoint
  x1). Main: no typed character lost in any cell (Word text checked live, saved and reopened; Excel / PowerPoint in
  the saved files); en-basic passes in every cell. The API 33 PowerPoint loss was D10.

## Real Gboard vs the IME track (feat/ime)

The IME track (feat/ime, `docs/ime/KEYBOARD-CORPUS.md`, run 47588521021) replays MODELLED keyboard calls; this
matrix types on the real Gboard. Its rows, against what the real Gboard did in the editors:

<!-- IME -->

## Screenshots looked at

<!-- SHOTS -->

## Not covered / limits

<!-- LIMITS -->
