# Matrix results: integrate/review-fixes @ d71c852, and main @ d93e4c4

Everything below ran in GitHub Actions on Google Play emulator images with the real Gboard. It is what the result
files, logcats, saved documents and screenshots show; nothing is assumed.

| Run | Harness (test/matrix) | Subject | What |
|---|---|---|---|
| [47621133124](https://github.com/xrero01/xrero-office-android/actions/runs/47621133124) | f5e6358 | integrate/review-fixes d71c852 | **full matrix on the review fixes: 18 emulators, 72 cells, every job green, every artifact downloaded and summarized** |
| [47626667969](https://github.com/xrero01/xrero-office-android/actions/runs/47626667969) | b13104d | integrate/review-fixes d71c852 | re-run of the 3 emulators with an environment / harness keyboard miss in 47621133124 (api33-foldable, api34-tablet, api36-foldable): 12 / 12 PASS |
| [47597441806](https://github.com/xrero01/xrero-office-android/actions/runs/47597441806) | 2d2bb76 | main d93e4c4 | the final full matrix on main: 18 emulators, 72 cells (the main verdict table below) |
| [47590027980](https://github.com/xrero01/xrero-office-android/actions/runs/47590027980) | 3ec5e80 | main d93e4c4 | first full matrix on main: 18 emulators, 72 cells |
| [47595190978](https://github.com/xrero01/xrero-office-android/actions/runs/47595190978) | 98fff7c | main d93e4c4 | re-run of the 8 emulators whose results the first run lost to the harness |
| [47602505034](https://github.com/xrero01/xrero-office-android/actions/runs/47602505034) | f7ed050 | main d93e4c4 | 6-job check of the harness fixes from the final main run (API 33-36 phones, API 33 / 34 foldables) |
| [47585346209](https://github.com/xrero01/xrero-office-android/actions/runs/47585346209) | 436e8c3 | integration/dryrun-1 c5a7ed2 | the baseline before the integration: [RESULTS-dryrun1.md](RESULTS-dryrun1.md) |

- **Subjects:** the debug APK built in the run from the commit named (`subject.txt` in every artifact).
  - `integrate/review-fixes` @ `d71c852` = main d93e4c4 + feat/ime's Android keyboard layer (3f8e04e) + the review
    fixes (c0841e6, da1ae7b, 506344b, d71c852). Pinned by SHA in `scope.env`; that branch has moved since.
  - `main` @ `d93e4c4` (integrate/dev1, includes d87ab0d: Home > New opens the real editor).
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

## integrate/review-fixes @ d71c852: verdicts per cell

**Totals (47621133124, with the 12 cells of 47626667969 for its 3 emulators): 48 PASS, 24 BLOCKED, 0 FAIL, 0 CRASH.**

- The full run alone: 46 PASS, 2 FAIL, 24 BLOCKED, **0 CRASH** (main: 21 CRASH).
  - The 2 FAILs were the environment: Play services updated itself on the fresh image (`PackageManager: Update system
    package com.google.android.gms`, `Force stopping com.google.android.gms ... pkg removed`) and the system killed
    Gboard with it (`Process com.google.android.inputmethod.latin ... has died`). The keyboard vanished mid-word in
    Word (api34-tablet-en-light-1.0 `cell-06-word-type.jpg`: 'hello سلام', no keyboard) or before the caret check
    (api36-foldable-en-light-1.0 `cell-07-word-caret.jpg`: the full text and the caret, no keyboard).
  - The re-run of those emulators (harness b13104d: an attempt during which the system kills Gboard is set aside and
    run again) passed all 12 cells; no attempt needed setting aside there.
- **BLOCKED, 24 cells:** API 29 and 31, WebView 74 / 91 below the editors' minimum. The app shows its "Update Android
  System WebView" screen (PASS for that screen). The account wall and Home pass there in all 24 cells, RTL included
  (wall-rtl / home-rtl PASS in the 12 Arabic cells; review fix "RTL on API < 33"). API 29 refuses dark mode (theme
  BLOCKED in its 6 dark cells).
- **Editors on API 33-36 (48 cells):** Word 48 PASS, Excel 48 PASS, PowerPoint 48 PASS (full run: Word 46 + the 2
  environment FAILs, re-run PASS).
- **Android input layer:** `loaded=true` in all 144 editor opens of the 48 API 33-36 cells (`open` step).
- **Save after Back (D1):** no `RejectedExecutionException` at `EditorEngine` in any logcat; the late second save is
  now logged as `save: skipped, the editor has closed` (17 times in the full run, 8 in the re-run). The 4
  `RejectedExecutionException` lines in the full run's logs are the test runner's accessibility client shutting down
  (`AccessibilityService$IAccessibilityServiceClientWrapper.init`), not the app.
- Editor load times in the full run (312 `XrEditor: ready in` lines: 48 cells x 3 editors x open + reopen, and the 24
  keyboard suites): median 11.9 s, min 4.7 s, max 40.2 s on these emulators; no 40 s
  watchdog reload happened in this run (D10 is not fixed in the code, it was not triggered).

| Cell | Word | Excel | PowerPoint | App | Real-Gboard cases (PASS / run) | Verdict | Note |
|---|---|---|---|---|---|---|---|
| API 36 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: PASS; keyboard cases in the full run 21 / 23 |
| API 36 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 36 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 36 foldable EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: FAIL (Word: the system killed Gboard mid-typing while Play services updated itself) |
| API 36 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 36 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 36 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 36 phone EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 36 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 21 / 23 | **PASS** | |
| API 36 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 36 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 36 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** | |
| API 35 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 35 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 foldable EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 35 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 35 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 phone EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 35 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 21 / 23 | **PASS** | |
| API 35 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 35 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 21 / 23 | **PASS** | |
| API 34 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 34 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 34 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 34 foldable EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 34 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 34 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 34 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 34 phone EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 34 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: PASS |
| API 34 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 34 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 34 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: FAIL (Word: the system killed Gboard mid-typing while Play services updated itself) |
| API 33 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: PASS |
| API 33 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 33 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | re-run 47626667969; full run: PASS |
| API 33 foldable EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | re-run 47626667969; full run: PASS; keyboard cases in the full run 21 / 23 |
| API 33 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 33 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 33 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 33 phone EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 33 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 33 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 33 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** | |
| API 33 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 22 / 23 | **PASS** | |
| API 31 phone / tablet / foldable, 12 cells | BLOCKED | BLOCKED | BLOCKED | PASS | 0 / 1 (open BLOCKED) | **BLOCKED** | WebView 91 below the editors' minimum: the app's "Update Android System WebView" screen |
| API 29 phone / tablet / foldable, 12 cells | BLOCKED | BLOCKED | BLOCKED | PASS (light cells); theme BLOCKED in the 6 dark cells | 0 / 1 (open BLOCKED) | **BLOCKED** | WebView 74; the image refuses dark mode |

**Real-Gboard cases on review-fixes, the 24 font-1.0 cells on API 33-36** (Word editor; the 6 cells of the 3 re-run
emulators counted from 47626667969), against main (47597441806):

| Case | review-fixes (with the layer) | main (no layer) | Reading |
|---|---|---|---|
| open, keyboard-up, en-basic, en-backspace-composing, en-backspace-after-space, ar-basic, ar-backspace-after-space, mixed-line, switch-mid-word, enter-events, enter-keyevent, enter-lines-caret | 24 / 24 PASS | 23-24 / 24 | unchanged, all pass |
| en-double-space-period | **24 / 24 PASS** ('hi. ok') | 0 / 24 ('hi  ok') | **D4 fixed** by the layer |
| en-suggestion-then-comma | **24 / 24 PASS** ('hello, there') | 0 / 14 (+10 BLOCKED) | **D4 fixed** |
| ar-lamalef-backspace | **24 / 24 PASS** ('سل', API 35 Gboard 14.2 included) | 17 / 24 (all 6 API 35 FAIL) | **D7 fixed** |
| en-autocorrect | 0 / 24 ('teh ' / 'Teh ') | 0 / 24 | D5 (owner decision), unchanged |
| en-revert-autocorrect | INFO 24 | INFO 24 | nothing to revert |
| controls: native field Enter / lam-alef, textarea Enter / double-space / suggestion | 24 / 24 PASS | 24 / 24 | the keyboard itself |
| control: textarea autocorrect | 20 / 24 (FAIL on the API 35 / 36 tablets) | 20 / 24 | Gboard does not autocorrect a plain textarea on those tablets either |
| control: textarea lam-alef | 23 / 24 (api36-tablet-en-light-1.0: the control's keyboard did not come up, '' typed) | 24 / 24 | harness focus on the control, not the editor |

In the full run, two editor cases failed for reasons outside the app and passed in the re-run: k-en-basic on
api33-foldable-en-light-1.0 ('hello wor': Play services updated and Gboard died 2 s before, logcat 23:43:33-23:43:36)
and k-ar-lamalef-backspace on api36-foldable-ar-dark-1.0 (the harness's fixed tap point hit the page's header zone,
the editor showed its "تحرير الترويسة" / Edit header hint and no keyboard: `kb-11-kb-k-ar-lamalef-backspace.jpg`).
The harness now taps the caret's line (b13104d).

### Defect status on review-fixes d71c852

| Defect | Severity | On main d93e4c4 | On review-fixes d71c852 | Evidence |
|---|---|---|---|---|
| D1 crash after Back (second save after destroy) | blocker | 21 / 48 editor cells CRASH | **fixed: 0 CRASH in 60 editor-cell runs (48 + the 12 re-run)** | logcats: no `RejectedExecutionException` at EditorEngine; `save: skipped, the editor has closed` |
| D4 double-space period, punctuation after a suggestion | medium | every cell | **fixed** (24 / 24 both cases) | kb.json of every font-1.0 cell |
| D7 second backspace after lam-alef lost (Gboard 14.2) | medium | all API 35 cells | **fixed** (API 35 6 / 6; `kb-11-kb-k-ar-lamalef-backspace.jpg` 'سل') | api35-phone-ar-dark-1.0 screenshot looked at |
| D13 Arabic letter doubled | medium | 1 of 108 Word typings | not seen (60 Word typings: 59 saved exactly as typed, 1 cut short when the system killed Gboard on api34-tablet-en-light-1.0; no doubled letter) | Word type / saved-text steps |
| D6 Enter saved as a line break | low | dryrun-1 only | not seen (`lineBreaks=0` in all 48 Word saves) | saved-direction steps |
| D10 stale "ready" after the 40 s watchdog reload | major | 4 cells of 47590027980 | **open in the code** (no load generation in `EditorEngine.load` / `ui("ready")`); not triggered in this run (no reload) | `EditorEngine.kt` d71c852 lines 138-141, 225-263, 433-438 |
| D11 PowerPoint slide shrinks to 5-15 % on a landscape tablet with the keyboard up | medium | API 33-36 tablets | **open**: Zoom 15 % on api35-tablet-en-light-1.0 `cell-24-slide-type.jpg` | screenshot looked at |
| D12 folded outer screen keeps the large-screen design | low | every foldable | **open**: api35-foldable-en-light-1.0 `cell-10-word-fold.jpg`, ribbon + rails + tiny page at 337 dp | screenshot looked at |
| D8 avatar initials overflow at 200 % font | low | yes | **open**: api36-phone-en-dark-2.0 `cell-02-app-home.jpg` shows a clipped 'X' | screenshot looked at |
| D9 New tile names cut at 200 % font | low | yes | **open**: 'Docum…', 'Spread…', 'Present…' / 'عرض تقد…', 'جدول بيان..' | api36-phone en-dark / ar-light 2.0 screenshots |
| D5 no autocorrect in the editors | low (owner decision) | yes | unchanged (`inputType=0x200a1`, no AUTO_CORRECT flag) | k-en-autocorrect 0 / 24 |

### Screenshots looked at (review-fixes)

| Run | Cell / file | What it shows |
|---|---|---|
| 47621133124 | api35-phone-ar-dark-1.0 / kb-11-kb-k-ar-lamalef-backspace.jpg | Gboard 14.2 Arabic, dark: the document holds 'سل' after two backspaces from 'سلام' (D7 fixed); strip 'سل', 'سلام', 'سلبي' |
| 47621133124 | api35-tablet-en-light-1.0 / cell-24-slide-type.jpg | PowerPoint on the landscape tablet, Gboard's split Arabic keyboard: Zoom 15 %, 'Hello سلام' in the title, readable only in the thumbnail (D11 open) |
| 47621133124 | api35-foldable-en-light-1.0 / cell-10-word-fold.jpg | folded to 337 dp (wm size): ribbon, both rails and a tiny page with the typed text selected; 'All changes saved' (D12 open) |
| 47621133124 | api36-phone-ar-light-2.0 / cell-02-app-home.jpg | Home in Arabic at 2.0x: «إكسريرو أوفيس», mirrored; 'XT' fills the avatar circle; tile names 'عرض تقد…', 'جدول بيان..' cut (D9) |
| 47621133124 | api36-phone-en-dark-2.0 / cell-02-app-home.jpg | Home EN dark 2.0x: 'Docum…', 'Spread…', 'Present…' (D9); the avatar shows a clipped 'X' (D8) |
| 47621133124 | api34-tablet-en-light-1.0 / cell-06-word-type.jpg | Word on the tablet, 'hello سلام' and no keyboard: Gboard was killed by the system while Play services updated (environment) |
| 47621133124 | api36-foldable-en-light-1.0 / cell-07-word-caret.jpg | unfolded foldable, 'Hello سلام' and 'كتاب' after 5 Enters, caret visible, no keyboard (Gboard killed, environment) |
| 47621133124 | api36-foldable-ar-dark-1.0 / kb-11-kb-k-ar-lamalef-backspace.jpg | Arabic dark Word on the foldable: the editor's "تحرير الترويسة" (Edit header) hint where the harness's fixed point tapped, no keyboard (harness; fixed b13104d) |
| 47602505034 | api34-foldable-en-light-1.0 / setup-01-device-keyboard-field.jpg, cell-05-word-keyboard-up.jpg | "Pixel Launcher isn't responding" over the account wall and over the Word editor: why Gboard never came up in that main check (harness fixed f5e6358) |
| 47602505034 | api34-foldable-ar-dark-1.0 / cell-07-word-caret.jpg | main, Arabic dark Word: 'سلام hello' right-aligned, Cairo 12, the caret after 'end' above Gboard; this cell then crashed on Back (D1, logcat `EditorEngine.save(EditorEngine.kt:305)`) |

The rest of this file is the main d93e4c4 baseline (run 47597441806) with every defect's full write-up.

## main @ d93e4c4: verdicts per cell

The final full run, [47597441806](https://github.com/xrero01/xrero-office-android/actions/runs/47597441806) (harness
2d2bb76, main d93e4c4, 18 emulators, 72 cells, every job green, every artifact downloaded and summarized with
`matrix/summarize.py`). A cell's verdict covers the app rows and the three editors; the real-Gboard cases are counted
next to it and listed by case below (their FAILs are the keyboard defects D4, D5, D7).

**Totals:** 26 PASS, 21 CRASH, 1 FAIL, 24 BLOCKED.

- **CRASH, 21 cells:** all D1 (`RejectedExecutionException` at `EditorEngine.save` after Back; checked in every crashed
  cell's logcat). They are 21 of the 48 cells where the editors run (API 33-36).
- **FAIL, 1 cell:** api33-foldable-en-light-1.0, the environment (Gboard had no Arabic layout); see the table.
- **BLOCKED, 24 cells:** API 29 and 31, whose WebView 74 / 91 is below the editors' minimum.
- **Editors on API 33-36 (48 cells):**
  - Word: 46 PASS, 2 FAIL (D13; the no-Arabic-layout cell).
  - Excel: 47 PASS, 1 FAIL (the no-Arabic-layout cell).
  - PowerPoint: 37 PASS, 1 FAIL (the no-Arabic-layout cell), 10 not reached (D1 crashed the cell first).
- **The per-editor checks:** New, open, UI direction, keyboard up, typing Arabic + English (Word also 5 x Enter + a last
  word), caret above the keyboard, Bold, fold / unfold (foldables), save, saved text / order / bold / direction, reopen.
  Every check passed in every cell the editors reached, apart from the FAILs above.

| Cell | Word | Excel | PowerPoint | App | Real-Gboard cases (PASS / run) | Verdict | Why |
|---|---|---|---|---|---|---|---|
| API 36 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** |  |
| API 36 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 36 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 36 phone EN light 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 36 tablet AR dark 1.0x | PASS | PASS | - | PASS | 19 / 23 | **CRASH** | D1 |
| API 36 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 36 tablet EN dark 2.0x | PASS | PASS | - | PASS | - | **CRASH** | D1 |
| API 36 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 18 / 23 | **PASS** |  |
| API 36 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **CRASH** | D1 |
| API 36 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 36 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 36 foldable EN light 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 35 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 18 / 23 | **CRASH** | D1 |
| API 35 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 35 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 35 phone EN light 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 35 tablet AR dark 1.0x | PASS | PASS | - | PASS | 17 / 23 | **CRASH** | D1 |
| API 35 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 35 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 35 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 18 / 23 | **PASS** |  |
| API 35 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 18 / 23 | **CRASH** | D1 |
| API 35 foldable AR light 2.0x | PASS | PASS | - | PASS | - | **CRASH** | D1 |
| API 35 foldable EN dark 2.0x | PASS | PASS | - | PASS | - | **CRASH** | D1 |
| API 35 foldable EN light 1.0x | PASS | PASS | - | PASS | 19 / 23 | **CRASH** | D1 |
| API 34 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **CRASH** | D1 |
| API 34 phone AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 34 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 34 phone EN light 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 34 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** |  |
| API 34 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 34 tablet EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 34 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** |  |
| API 34 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 34 foldable AR light 2.0x | FAIL | PASS | - | PASS | - | **CRASH** | D1; Word FAIL: D13 ('سلاام') |
| API 34 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 34 foldable EN light 1.0x | PASS | PASS | - | PASS | 20 / 23 | **CRASH** | D1 |
| API 33 phone AR dark 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 33 phone AR light 2.0x | PASS | PASS | - | PASS | - | **CRASH** | D1 |
| API 33 phone EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 33 phone EN light 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **PASS** |  |
| API 33 tablet AR dark 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** |  |
| API 33 tablet AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 33 tablet EN dark 2.0x | PASS | PASS | - | PASS | - | **CRASH** | D1 |
| API 33 tablet EN light 1.0x | PASS | PASS | PASS | PASS | 20 / 23 | **PASS** |  |
| API 33 foldable AR dark 1.0x | PASS | PASS | PASS | PASS | 19 / 23 | **CRASH** | D1 |
| API 33 foldable AR light 2.0x | PASS | PASS | PASS | PASS | - | **CRASH** | D1 |
| API 33 foldable EN dark 2.0x | PASS | PASS | PASS | PASS | - | **PASS** |  |
| API 33 foldable EN light 1.0x | FAIL | FAIL | FAIL | FAIL | 13 / 23 | **FAIL** | environment: Gboard had no Arabic layout in this sub-cell (setup `gboard-layouts` FAIL), and the harness took the one-layout Emoji key for the language key; both fixed in the harness (f7ed050) |
| API 31 phone / tablet / foldable, 12 cells | BLOCKED | BLOCKED | BLOCKED | PASS | 0 / 1 (open BLOCKED) | **BLOCKED** | WebView 91, below the editors' minimum: the app shows its "Update Android System WebView" screen (PASS for that screen) |
| API 29 phone / tablet / foldable, 12 cells | BLOCKED | BLOCKED | BLOCKED | PASS (light cells); theme BLOCKED in the 6 dark cells | 0 / 1 (open BLOCKED) | **BLOCKED** | WebView 74; the image refuses dark mode |

**Real-Gboard cases, the 24 font-1.0 cells on API 33-36** (Word editor; the controls are outside the editor):

| Case | PASS | FAIL | BLOCKED | Reading |
|---|---|---|---|---|
| open, keyboard-up, en-basic, en-backspace-composing, en-backspace-after-space, enter-keyevent, enter-lines-caret, native-field Enter, textarea double-space, textarea lam-alef | 24 | 0 | 0 | - |
| ar-basic, ar-backspace-after-space, mixed-line, switch-mid-word, native-field lam-alef, textarea Enter | 23 | 1 | 0 | the FAIL is api33-foldable-en-light-1.0 (no Arabic layout, environment) |
| enter-events (probe) | 23 | 1 | 0 | api33-phone-en-light-1.0: the harness's scan of Gboard found no keys for a moment ("no enter key"); the Enter key is on the screenshot. Harness, not the app |
| en-autocorrect | 0 | 24 | 0 | D5 |
| en-double-space-period | 0 | 24 | 0 | D4 |
| en-suggestion-then-comma | 0 | 14 | 10 | D4 where a suggestion was picked ('hello , there'). BLOCKED: the harness read no suggestion (emoji candidates, fixed e84697a) |
| ar-lamalef-backspace | 17 | 7 | 0 | D7: the 6 API 35 cells; plus the no-Arabic-layout cell |
| textarea autocorrect (control) | 20 | 4 | 0 | the API 35 / 36 tablets' Gboard does not autocorrect a plain textarea either (D5 reading) |
| textarea suggestion-then-comma (control) | 13 | 1 | 10 | 'Hello, there' where a suggestion was read; the FAIL is 'th3re' (a key tap read as a long press); BLOCKED as above |
| en-revert-autocorrect | INFO 24 | | | nothing to revert |


## Defects

Severity: blocker / major / medium / low. "Cells" counts are from the main runs above unless marked dryrun-1.

### D1 - BLOCKER - the app crashes after Back (a second save after the editor is destroyed)

- **Owner:** feat/engine. `app/src/main/java/com/xrero/office/editor/EditorEngine.kt` (save line 303-305, export
  327-328, destroy 650-654), `EditorActivity.kt` (onStop 235-238, onDestroy 254-264).
- **Seen:** 21 of the 48 editor cells of the final run 47597441806 (every crash of that run), 11 cells of run
  47590027980 and 8 of the re-run 47595190978 (API 33, 34, 35, 36; phone, tablet, foldable), every time the same:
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
  - The watchdog also kills loads that are progressing. Final run, api34-phone-en-light-1.0, Excel:
    - 02:26:45 "load #1"; 02:27:25 "not ready after 40 s - reloading (1)".
    - Load #2 got as far as "xr-host ready in spreadsheeteditor" at 02:27:35, and was reloaded at 02:28:05 ("(2)").
    - Load #3, with no retry left, became ready after 70.9 s (02:29:16).
    - The user waited 151 s for a load that needs about 71 s on this emulator.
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
- **Seen:** every main cell reports "Android input layer loaded=false". Real Gboard in the editor:
  - Double-space gives 'Hi  ok' (want 'Hi. ok'): 24 of 24 cells of the final run.
  - A suggestion then a comma gives 'hello , there' (want 'hello, there'): every one of the 14 cells where the harness
    read and picked a suggestion. The plain `<textarea>` control in the same WebView gives 'Hi. Ok' and 'Hello, there' - Gboard does it; the
  editor's field, which sdkjs empties after every space, does not let it.
- **Repro:** new Word document, Gboard English: type `hi`, space, space, `ok`; or type `hel`, tap the suggestion
  'hello', type `,`.
- **Fix:** merge feat/ime's layer and load it as above; the IME track measured 93 / 93 with it (modelled keyboards).

### D7 - MEDIUM - Gboard 14.2 (API 35): the second backspace after lam-alef is lost

- **Owner:** feat/ime (`xr-android-input.js` fix 1 covers this path) + D4's integration.
- **Seen:** all 6 API 35 cells of the final run, all 6 of run 47590027980 and all 4 of dryrun-1. API 33, 34 and 36 pass. Type `سلام`, two
  backspaces: the document keeps 'سلا', Gboard's strip shows the word as 'سل' (`kb-11-kb-k-ar-lamalef-backspace.jpg`).
  The editor's events for the second backspace: `keydown 229`, `beforeinput deleteContentBackward`, `input`
  (`kb-k-ar-lamalef-events.json`) - Gboard 14.2 deletes with `deleteSurroundingText`, not by composing as Gboard 12.4
  and 15.1 do ('insertCompositionText سل'). The native field and the textarea controls give 'سل' on the same
  emulators: the loss is in the editor (sdkjs `onInput` history gate refusing a second delete in a row - the IME
  track's `raw-delete-run` row, 'abZ' without the layer, 'aZ' with it).
- **Repro:** API 35 image (Gboard 14.2.09), Word, Gboard Arabic: `س ل ا م`, backspace, backspace.
- **Fix:** D4's layer; then re-run this matrix (`MatrixKeyboardTest` k-ar-lamalef-backspace) on API 35.

### D13 - MEDIUM - an Arabic letter typed once came out twice (Gboard 12.4), and was saved so

- **Owner:** feat/ime (the editor's composition handling: `web-android/xr-android-input.js`), with D4's integration.
- **Seen:** once in the 108 Word typings of the three main runs: api34-foldable-ar-light-2.0 of the final run (API 34,
  Gboard 12.4, unfolded 674 dp, Arabic, font 2.0).
  - The harness tapped 4 keys for 'سلام': logcat has exactly four `UiDevice: Clicking on` between keyboard-up and the
    space.
  - The editor then held 'سلاام' (U+0633 U+0644 U+0627 U+0627 U+0645): the doubled letter is ا (`cell-06-word-type.jpg`).
  - The saved .docx has the same text, and so has the reopened editor.
  - Every other Word save of the three main runs kept the typed text. The only other wrong save in those runs, the
    PowerPoint 'h3llo', is a long-press artefact of the emulator.
- **Repro:** intermittent. API 34 image (Gboard 12.4, which composes with `setComposingText`), new Word document,
  Gboard Arabic: type س ل ا م, then space. Compare the document with the four letters.
- **Cause:** not established, because the step had no event trace. The keyboard's calls and the editor's handling
  cannot be told apart for this occurrence.
  - Candidate: sdkjs empties its hidden input field after each change, so Gboard 12.4's composing state and the
    document can disagree.
  - The IME track's closest row is `raw-recompose-region` (Gboard recomposing over that field). The corpus models its
    effect as a lost replacement ('hello' instead of 'help'), not as a doubled letter, so this case is not in the
    corpus yet.
- **Fix:**
  - Since f7ed050 the matrix attaches the editor's input events (`cell-word-type-events.json`) whenever the typed Word text
    is wrong, so the next occurrence carries the calls.
  - feat/ime turns that trace into a corpus row. The layer then makes a composition update replace the composed run in
    the document with the keyboard's composing text (`compositionupdate.data`), instead of applying it as a delta to
    what sdkjs already committed.

### D11 - MEDIUM - PowerPoint on a landscape tablet with the keyboard up: the slide shrinks to 5-15 %

- **Owner:** feat/engine: `web/xr-host.js` (the regular-layout CSS and keyboard handling, 72-221; the file is the
  iOS app's shared web layer, M0 5f60125, so the iPad build should be checked for the same).
- **Seen:** pixel_tablet landscape, PowerPoint, typing in the title: Zoom 5 % with Gboard 12.4's full-width keyboard
  (api33-tablet-en-light-1.0 `cell-24-slide-type.jpg`, caret 4 dp tall), Zoom 15 % with Gboard 14.2's split keyboard
  (api35-tablet-en-light-1.0 `cell-24-slide-type.jpg`), and Zoom 15 % with Gboard 15.1's split keyboard on API 36
  (final run, api36-tablet-en-light-1.0 `cell-24-slide-type.jpg`). The editor's ribbon (tabs + two toolbar rows), the notes
  pane, the status bar and the right panel keep their size and the slide is fitted into the 120-230 px left; the
  typed text can only be read in the thumbnail.
- **Repro:** tablet in landscape, New presentation, tap the title, type.
- **Fix:** while the IME is visible on the regular layout, collapse the ribbon to its tab row and hide the notes pane
  (as Word's compact toolbar does), and keep the zoom the user had (scroll the edited shape into view) instead of
  fitting the slide into the remaining height.

### D5 - LOW (owner decision) - no autocorrect in the editors

- **Owner:** owner decision; then feat/ime.
- **Seen:** the editor's field gives Gboard `inputType=0x200a1` (no `TYPE_TEXT_FLAG_AUTO_CORRECT`; ONLYOFFICE's
  `#area_id` has autocorrect off). Gboard shows 'the' in the strip but types 'teh ' (24 of 24 cells of the final run). The
  textarea control autocorrects ('The ') on the phones, the foldables and the API 33 / 34 tablets; on the API 35 / 36
  tablets it did not either.
- **Fix if wanted:** let the field ask for autocorrect and rely on the layer's recomposition handling
  (`raw-recompose-region`); otherwise nothing (iOS parity decides).

### D6 - LOW - Enter saved as a line break once (dryrun-1 only)

- **Owner:** feat/ime. **Seen:** 1 of 24 Word saves of dryrun-1 (api33-tablet-en-dark-2.0, the first Enter after an
  Arabic word became `<w:br/>`); 0 of the Word saves on main (`lineBreaks=0` in every saved-direction step). Gboard
  12.4 (API 33 / 34) sends Enter as one `commitText('<word>\n')` (native-field probe), so the editor gets composition
  text 'a\n' (`insertCompositionText` + `compositionend`), not a keydown Enter; Gboard 14.2 / 15.1 send
  `commitText('\n')`, which Chromium turns into `keydown 13`.
- **Fix:** in the layer, turn a composition commit that ends in '\n' into text + `keydown 13` (Chromium does this only
  for a commit that is exactly "\n").

### D8 - LOW - the account avatar's initials overflow the circle at 200 % font

- **Owner:** feat/ui, `ui/src/main/java/com/xrero/office/account/AccountSheet.kt` `Avatar` (168-182).
- **Seen:** Home at font scale 2.0: 'XT' spills out of the 32 dp circle (api34-phone-ar-light-2.0, en-dark-2.0
  `cell-02-app-home.jpg`; final run api36-phone-en-dark-2.0, only 'X' shows); fine at 1.0.
- **Fix:** the avatar is decorative: size its text from the circle, not the font scale
  (`fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }`), or `TextAutoSize`.

### D9 - LOW - New tile names cut at 200 % font

- **Owner:** feat/ui, `ui/src/main/java/com/xrero/office/home/HomeScreen.kt` (new tile name, `maxLines = 1`, 599-604).
- **Seen:** 'Docum…', 'Spread…', 'Present…' / 'عرض تقد…', 'جدول بيان…' at font 2.0 on a phone; the extension line
  and the icon still tell them apart, TalkBack reads the full label.
- **Fix:** `maxLines = 2` (or autosize down to a floor) for the tile name.

### D12 - LOW - folded to the outer screen, the editor keeps the large-screen design

- **Owner:** feat/engine: `web/xr-host.js` (the design is chosen once, from the window the editor opened in: "a window
  resized after opening only gets CSS-level adjustments", 72-94) and `EditorEngine.onConfigurationChanged`.
- **Seen:** the document typed on the unfolded 7.6-inch screen (674 dp, regular design), then folded to the 337 dp
  outer screen: the same editor stays up with its text (fold / unfold PASS), but keeps the ribbon, both side rails and
  the whole-page zoom, so the text is a few pixels high and the status bar is cut at the right edge
  (api35-foldable-en-light-1.0 `cell-10-word-fold.jpg`, run 47595190978; the same with the real hinge on API 33,
  api33-foldable-ar-dark-1.0 `cell-10-word-fold.jpg`, run 47590027980; final run api36-foldable-ar-dark-1.0
  `cell-10-word-fold.jpg`, Arabic, status bar 'تم حفظ كل التغيير' cut at the left edge). Unfolding gives the normal
  layout back. In the final run, fold and unfold kept the same editor and its text in all 16 foldable cells on API
  33-36: the real hinge on API 33, `wm size` on API 34-36. The steps PASS in 14 cells; in the other 2 they FAIL only
  because the typed text was already wrong before the fold (D13, and the no-Arabic-layout cell).
- **Repro:** foldable, open a document unfolded, fold.
- **Fix:** when the window crosses 600 dp, switch the design (`compact` / `regular`) in place - xr-host.js already has
  both - and fit the page width; or reload the editor in the new layout once the document is saved.

### Not defects (by design, checked)

- Excel and PowerPoint have no native Bold: the Aa format sheet is Word-only (`TopBarAndMenuTest.no_aa_for_sheets /
  slides`) and the selection toolbar's Bold is only for selected text after a long press. The matrix bolds them with
  the editor's own command and checks Bold in the saved file (PASS); the step is INFO.
- Word on a large screen: Aa opens a popover next to the bar's "Done" (which switches to reading view). Done in the
  popover is not exposed to accessibility as an id; the harness closes it with Back.

### Found on dryrun-1, gone on main

- **D3 (blocker on dryrun-1):** Home > New opened the placeholder `StubEditorActivity`. Main: New opens the editor in
  every cell where the editors run.
- **D2 (major on dryrun-1):** characters lost while typing (API 35 Word x3, keyboard en-basic x4, API 33 PowerPoint
  x1). Main: no typed character lost in any cell (Word text checked live, saved and reopened; Excel / PowerPoint in
  the saved files); en-basic passes in every cell. The API 33 PowerPoint loss was D10.

## Real Gboard vs the IME track (feat/ime)

The IME track (feat/ime, `docs/ime/KEYBOARD-CORPUS.md`, run 47588521021) replays MODELLED keyboard calls; this
matrix types on the real Gboard. Its rows, against what the real Gboard did in the editors:

**What the real Gboard sends** (the native-field probe: an `EditText` with the editor field's EditorInfo,
`inputType=0x200a1`, every InputConnection call logged; `kb-ctl-native-field-*-calls.txt`), and what reaches the editor
(`kb-enter-events.json`, `kb-k-ar-lamalef-events.json`):

| Gboard (image) | Letters | Enter after 'a' | Backspace x2 after 'سلام' |
|---|---|---|---|
| 12.4 (API 33, 34) | `setComposingText` (composes) | `commitText('a\n')`: one commit, word + newline. The editor sees `insertCompositionText 'a\n'` + `compositionend 'a\n'`, **no keydown 13** | `setComposingText('سلا')`, `setComposingText('سل')` |
| 14.2.09 (API 35) | `commitText` per letter | `commitText('\n')`: Chromium makes it `keydown 13` | `deleteSurroundingText(1,0)` twice |
| 15.1.08 (API 36) | `commitText` per letter | `commitText('\n')` -> `keydown 13` | `sendKeyEvent(KEYCODE_DEL)` twice |

The corpus models Gboard as LatinIME (composing; Enter as `commitText("\n")`; backspace with text before the caret as
`deleteSurroundingText`). Three real Gboards, three behaviours; the rows below compare the corpus's prediction for the
editor WITHOUT the layer (what main ships) and WITH it, against the real keyboards.

| Case | IME track, Gboard model: without / with the layer | Real Gboard, dryrun-1 (16 cells) | Real Gboard, main | Controls in the same app | Reading |
|---|---|---|---|---|---|
| en-basic | PASS / PASS | 12 / 16 PASS (4 lost a character, D2) | PASS in every cell | - | agrees on main |
| en-autocorrect ('teh ') | PASS / PASS | FAIL 16 / 16 ('teh ') | FAIL in every cell ('teh ' / 'Teh ') | textarea: 'The ' on phones and the foldable; 'Teh ' on the tablets | **model wrong for this field:** the editor's EditorInfo has no AUTO_CORRECT flag and Gboard honours it (D5) |
| en-revert-autocorrect | FAIL 'the x' / PASS* 'Teh x' | INFO | INFO | - | nothing to revert: no autocorrect happened |
| en-double-space-period | FAIL 'Hi  ok' / PASS 'Hi. ok' | FAIL 'Hi  ok' | FAIL 'Hi  ok' in every cell | textarea 'Hi. Ok' | **agrees:** the layer is needed (D4) |
| en-punct-after-pick | FAIL 'hello ,there' / PASS | FAIL 'hello , there' | FAIL 'hello , there' where a suggestion was picked | textarea 'Hello, there' | **agrees** (D4) |
| en-backspace-composing | PASS / PASS | PASS | PASS | - | agrees |
| en-backspace-after-space | PASS / PASS | PASS | PASS | - | agrees |
| ar-basic | PASS / PASS | PASS | PASS | - | agrees |
| ar-lamalef + backspace | PASS / PASS | FAIL on API 35 (4 / 4), PASS elsewhere | FAIL on API 35 (every cell), PASS on API 33, 34, 36 | native field and textarea 'سل' on API 35 | **model gap:** Gboard 14.2 deletes with `deleteSurroundingText`; the corpus's `raw-delete-run` (FAIL without the layer, PASS with it) is the matching row (D7) |
| ar-backspace-after-space | PASS / PASS | PASS | PASS | - | agrees |
| mixed-line | PASS / PASS | PASS | PASS | - | agrees |
| switch-mid-word (AR / EN layout switch inside a word) | - (not in the corpus) | PASS | PASS | - | - |
| en-enter-lines + typing-safety | PASS / PASS | PASS (1 Enter of 24 saves became `<w:br/>`, D6) | PASS (every Word save: paragraphs, no `<w:br/>`) | native field / textarea Enter: PASS | **model gap:** Gboard 12.4's `commitText('a\n')` is not modelled; it is the path of D6 |

Verdict for feat/ime: the real Gboard confirms the two layer fixes the corpus predicts for Gboard (double-space,
punctuation after a pick) and adds two cases to the corpus: Gboard 14.2's `deleteSurroundingText` backspaces (D7) and
Gboard 12.4's `commitText('<word>\n')` Enter (D6). The corpus's en-autocorrect expectation does not hold for the
editor's field. The layer itself is not on main, so "with the layer" could not be checked on the real Gboard (see the
limits).

## Screenshots looked at

Opened and looked at (artifact `matrix-<job>` of the run, then `<cell>/<file>`); what each shows:

| Run | Cell / file | What it shows |
|---|---|---|
| 47590027980 | api34-phone-ar-dark-1.0 / cell-07-word-caret.jpg | Word, Arabic RTL paragraph 'سلام hello' right-aligned, caret after 'end' above Gboard |
| 47590027980 | api34-phone-ar-dark-1.0 / cell-15-cell-type.jpg | Excel RTL sheet (A on the right), C6 'سلام hello' in logical order, formula bar the same |
| 47590027980 | api34-phone-ar-dark-1.0 / cell-24-slide-type.jpg | PowerPoint title 'سلام hello', RTL, caret visible above the keyboard |
| 47590027980 | api34-phone-en-light-1.0 / cell-02-app-home.jpg | Home EN 1.0x: New tiles, Templates, Browse, avatar 'XT' fits |
| 47590027980 | api34-phone-en-dark-2.0 / cell-02-app-home.jpg | Home dark 2.0x: tile names cut 'Docum…' (D9), avatar initial clipped (D8) |
| 47590027980 | api34-phone-ar-light-2.0 / cell-02-app-home.jpg | Home Arabic 2.0x: mirrored, «إكسريرو أوفيس», 'XT' spills out of the circle (D8), names cut (D9) |
| 47590027980 | api35-tablet-en-light-1.0 / cell-08-word-format-sheet.jpg, cell-09-word-bold.jpg | tablet Aa popover, B on, text bold; popover still open after the old harness's Done (harness fixed: Back) |
| 47590027980 | api35-tablet-en-light-1.0 / cell-24-slide-type.jpg | PowerPoint on the tablet with Gboard 14.2's split keyboard: Zoom 15 % (D11) |
| 47590027980 | api33-tablet-en-light-1.0 / cell-24-slide-type.jpg | PowerPoint on the tablet with Gboard 12.4: Zoom 5 %, slide invisible (D11); 'h3llo' in the thumbnail (a key tap read as a long press: harness / emulator) |
| 47590027980 | api35-phone-ar-dark-1.0 / kb-11-kb-k-ar-lamalef-backspace.jpg | document 'سلا' while Gboard's strip has the word as 'سل' (D7) |
| 47590027980 | api33-foldable-ar-dark-1.0 / cell-10-word-fold.jpg, cell-11-word-unfold.jpg | real hinge fold (adb emu fold worked on API 33): outer screen keeps the regular design, tiny page (D12); unfold back to 65 %, text and bold kept |
| 47590027980 | api33-foldable-en-light-1.0 / kb-02-kb-keyboard-up.jpg | the editor's loading skeleton while the app reports "ready" (D10) |
| 47590027980 | api34-tablet-ar-dark-1.0 / kb-21-kb-ctl-web-textarea-autocorrect.jpg | the control textarea's typing went into the document ('twoteh'): the tablet editor took the focus back (harness fixed: focus check) |
| 47590027980 | api35-phone-en-light-1.0 / cell-01-app-wall.jpg | "Pixel Launcher isn't responding" over the account wall (environment; harness now presses Wait) |
| 47595190978 | api35-phone-ar-dark-1.0 / kb-07-kb-k-en-suggestion-then-comma.jpg | 'Hel, there': the harness read no suggestion to tap although Gboard showed some (now BLOCKED + dump) |
| 47595190978 | api35-foldable-en-light-1.0 / cell-10-word-fold.jpg, cell-11-word-unfold.jpg | fold by wm size (headless API 35): same editor, text kept, large-screen design on 337 dp (D12); unfold normal |
| 47595190978 | api36-tablet-ar-dark-1.0 / cell-01-app-wall.jpg | account wall, Arabic, dark, tablet: RTL, «إكسريرو أوفيس», sign in / create account, eye icon mirrored |
| 47595190978 | api36-tablet-ar-dark-1.0 / cell-15-cell-type.jpg | Excel on the tablet, dark, RTL sheet, Cairo, H2 'سلام hello' with the keyboard up |
| 47597441806 | api36-phone-ar-light-2.0 / cell-08-word-format-sheet.jpg | Arabic 2.0x Word: the Aa sheet in Arabic (النص / الفقرة / إدراج, Cairo 12), B on; the page holds 'سلام hello' right-aligned with the selection handles |
| 47597441806 | api36-phone-en-light-1.0 / kb-07-kb-k-en-suggestion-then-comma.jpg | 'Hel, there' with the caret above the keyboard; the Gboard dump of that case (`kb-gboard-no-suggestions-1.txt`) has the strip 'hel', 'hello', '👋', '🤗': the emoji candidates the harness took for letter keys (fixed e84697a) |
| 47597441806 | api36-foldable-ar-dark-1.0 / cell-10-word-fold.jpg | folded to 337 dp (wm size), Arabic dark: ribbon, both rails and a tiny page; status bar 'تم حفظ كل التغيير' cut at the left edge (D12) |
| 47597441806 | api36-tablet-en-light-1.0 / cell-24-slide-type.jpg | PowerPoint on the tablet with Gboard 15.1's split Arabic keyboard: Zoom 15 %, 'Hello سلام' only readable in the thumbnail (D11) |
| 47597441806 | api36-phone-en-dark-2.0 / cell-02-app-home.jpg | Home dark 2.0x: 'Docum…', 'Spread…', 'Present…' (D9); the avatar shows only a clipped 'X' (D8) |
| 47597441806 | api35-phone-en-light-1.0 / cell-15-cell-type.jpg | Excel LTR sheet: C9 'hello سلام', the formula bar the same, the cell above Gboard's Arabic layout |
| 47597441806 | api34-foldable-ar-light-2.0 / cell-06-word-type.jpg | unfolded foldable, Arabic RTL Word, Cairo: the first line 'سلاام hello' (D13; at this size the doubled ا is easier to read in the editor's text and the saved file, U+0627 twice), 'end' on the sixth line, caret above Gboard |
| 47597441806 | api33-foldable-en-light-1.0 / setup-06-gboard-arabic-layouts.jpg | Gboard's list of Arabic regional variants (Algeria ... Gulf ... Oman) where the harness expected the layouts page and Done (harness fixed f7ed050) |
| 47597441806 | api33-foldable-en-light-1.0 / cell-06-word-type.jpg | Gboard's emoji search with 'end' typed into it (🔚 END); the document holds 'hello': the one-layout Emoji key taken for the language key (harness fixed f7ed050) |
| 47597441806 | api33-phone-en-light-1.0 / kb-15-kb-k-enter-events.jpg | 'ab' with Gboard's Enter key on screen, which the harness's scan missed at that moment ("no enter key"): harness, not the app |

## Not covered / limits

- **API 29 and 31:** the images ship WebView 74 / 91, below the editors' minimum (105). The app shows its own "Update
  Android System WebView" screen there (PASS for that screen); every editor step is BLOCKED. Real phones get WebView
  updates from Play, which these images cannot.
- **API 29 dark:** the image refuses dark mode (`cmd uimode night` and UiModeManager): theme BLOCKED.
- **Fold:** the hinge is driven from the emulator console (`adb emu fold`). It resized the display on API 33 only;
  on the headless API 34 / 35 / 36 emulators the console answers OK and nothing changes, so the harness makes the
  app-visible part of a fold with `wm size` (the AVD's folded region, 884 x 2208) and says so in the step. That covers
  the window / configuration change, not the hinge posture APIs (WindowManager `FoldingFeature`).
- **Font 2.0x** is checked on the account wall, Home and the editors' flows (screenshots); the keyboard cases run in
  the 1.0x sub-cells only.
- **Bold in Excel / PowerPoint** goes through the editor's command, not a native control (by design, see above).
- **The Android input layer (feat/ime) is not on main,** so the real-Gboard results "with the layer" are not measured;
  D4 / D7 must be re-run once it is integrated (`.github/workflows/matrix.yml`, workflow_dispatch).
- **Gboard suggestion taps:** in 10 of the 24 keyboard cells of the final run, the harness read no candidate after
  'hel' and the case is BLOCKED. Gboard's dump shows why: after 'Hel' the strip also holds emoji candidates (👋 🤗).
  They are one code point each, so the harness took them for letter keys and dropped every word. Fixed in e84697a;
  checked in run 47602505034.
- **Harness flakes in the final run, not counted against the app:**
  - api33-foldable-en-light-1.0: Gboard had only English in that sub-cell. Its "Emoji button" keeps the language key's
    id, so the harness opened the emoji picker. Gboard's settings listed Arabic's regional variants first, so the
    harness never added an Arabic layout. Both are fixed in f7ed050.
  - api33-phone-en-light-1.0: one Gboard scan returned no keys (`k-enter-events`).
- **Environment noise** seen and handled, not counted against the app: Play services restarting on a fresh image
  (the system kills the app; the suite runs again), Gboard's process dying during Play updates, "Pixel Launcher isn't
  responding", system_server restarts by the watchdog over a hung GNSS HAL (the suite waits and runs again), a Gboard
  key tap read as a long press on a loaded emulator ('h3llo'), Chromium's "Renderer process ... crash detected" lines
  logged after an editor closed.
- **Not run:** a real device; landscape phones; Samsung Keyboard / SwiftKey (Gboard only, as asked); TalkBack.
