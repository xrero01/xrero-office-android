# Matrix results: integration/dryrun-1 @ c5a7ed2 (run 47585346209)

The first full run, made before main was integrated:
https://github.com/xrero01/xrero-office-android/actions/runs/47585346209

- **Harness:** test/matrix @ 436e8c3.
- **Subject:** `integration/dryrun-1` = `c5a7ed2` (debug APK).
- **Emulators:** 12, Google Play images with Gboard. API 29, 31, 33, 34, 35 and 36, each as a phone (pixel_6) and a 10.95-inch tablet (pixel_tablet). Each emulator ran 4 sub-cells, 48 cells in all.
- **Foldable:** the 6 foldable jobs did not run, because the runners have no `pixel_fold` device profile. The harness now uses "7.6in Foldable"; see the main run in RESULTS.md.

For the main run (the integrated app), see [RESULTS.md](RESULTS.md). This page is kept as the baseline that main is compared with.

## Totals

- **Cells:** 37 FAIL, 11 CRASH.
- **Home > New:** opened the placeholder `StubEditorActivity` in every cell (defect D3, fixed on main).
- **Rest of the flow:** the harness then opened the same blank directly in `EditorActivity`. Apart from New, most editor flows passed: type, caret, Enter, Bold, save, saved text / bold / direction, reopen. The table below shows this as "FAIL (New only; rest PASS)".
- **Crashes:** all 11 are the same crash, `RejectedExecutionException` at `EditorEngine.save` after Back (D1). They hit 11 of the 32 cells where the editors open (API 33-36).
- **API 29 / 31:** these images ship WebView 74 / 91, below the editors' minimum. The app showed its "Update Android System WebView" screen, so these editors are BLOCKED.

## Per cell

| Cell | Word | Excel | PowerPoint | App | Keyboard cases (PASS / run) | Verdict |
|---|---|---|---|---|---|---|
| API 36 phone AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | 15 / 20 | **FAIL** |
| API 36 phone AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | - | **CRASH** |
| API 36 phone EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | - | **FAIL** |
| API 36 phone EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | 16 / 20 | **FAIL** |
| API 36 tablet AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | 15 / 20 | **CRASH** |
| API 36 tablet AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **CRASH** |
| API 36 tablet EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | - | **CRASH** |
| API 36 tablet EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | 15 / 20 | **CRASH** |
| API 35 phone AR dark 1.0x | FAIL | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | 15 / 20 | **FAIL** |
| API 35 phone AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **CRASH** |
| API 35 phone EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | - | **FAIL** |
| API 35 phone EN light 1.0x | FAIL (New only; rest PASS) | FAIL | FAIL (New only; rest PASS) | FAIL* | 15 / 20 | **FAIL** |
| API 35 tablet AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | 14 / 20 | **FAIL** |
| API 35 tablet AR light 2.0x | FAIL | FAIL (New only; rest PASS) | - | PASS | - | **CRASH** |
| API 35 tablet EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | - | **CRASH** |
| API 35 tablet EN light 1.0x | FAIL | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL* | 13 / 20 | **FAIL** |
| API 34 phone AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 15 / 20 | **FAIL** |
| API 34 phone AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 34 phone EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 34 phone EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 15 / 20 | **FAIL** |
| API 34 tablet AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 15 / 20 | **FAIL** |
| API 34 tablet AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 34 tablet EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 34 tablet EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 15 / 20 | **FAIL** |
| API 33 phone AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 16 / 20 | **FAIL** |
| API 33 phone AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 33 phone EN dark 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **FAIL** |
| API 33 phone EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL | PASS | 17 / 20 | **FAIL** |
| API 33 tablet AR dark 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | 15 / 20 | **FAIL** |
| API 33 tablet AR light 2.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | PASS | - | **CRASH** |
| API 33 tablet EN dark 2.0x | FAIL | FAIL (New only; rest PASS) | - | PASS | - | **CRASH** |
| API 33 tablet EN light 1.0x | FAIL (New only; rest PASS) | FAIL (New only; rest PASS) | - | PASS | 15 / 20 | **CRASH** |
| API 31 phone / tablet, 8 cells | FAIL (New only; rest BLOCKED) | same | same | PASS | 0 / 1 (open BLOCKED) | **FAIL** |
| API 29 phone / tablet, 8 cells | FAIL (New only; rest BLOCKED) | same | same | PASS, FAIL* in the 4 dark cells | 0 / 1 (open BLOCKED) | **FAIL** |

On a CRASH row, an editor marked "-" never ran: the app crashed in the editor before it.

\* The App FAILs were both harness verdicts, and both checks were corrected before the main run:

| Where | What the harness recorded | Correction |
|---|---|---|
| API 35 / 36 | `crash-anr`: counted Chromium's "Renderer process ... crash detected (code -1)", which is logged after an editor's WebView is destroyed. The app never logged "web renderer ended". | Now noted, not a failure. |
| API 29 dark cells | `theme`: the image refuses `cmd uimode night`. | Now a UiModeManager fallback, else BLOCKED. |

## The non-New FAILs

**Word, characters lost (D2):**
- api35-phone-ar-dark-1.0: 'سلا hello' (lost م).
- api35-tablet-ar-light-2.0: 'سلام ello' (lost h).
- api35-tablet-en-light-1.0: 'Hello لام' (lost س).
- In each, the typed text, the saved file and the reopened editor all agree on the loss.

**PowerPoint (api33-phone-en-light-1.0):**
- Saved 'ello سلام' (D2).
- keyboard-up needed `showSoftInput`: a tap on the slide did not bring up the keyboard.

**Word Enter saved as a line break (D6):** in api33-tablet-en-dark-2.0, the first of the 5 Enters was saved as `<w:br/>` inside paragraph 1 ('hello سلام[BR]'). The live editor and the reopened file both showed 5 line breaks.

**Excel, api35-phone-en-light-1.0:** typing ran with no keyboard on screen ("0 keys"). Gboard's process died while Play services updated on the fresh image. This is environment, not the app; the harness now notices and brings the keyboard back.

**Real-Gboard keyboard cases, 16 cells where the editor opens:**

| Case | Result | Cause |
|---|---|---|
| en-autocorrect | FAIL in 16 of 16 | D5 |
| double-space-period | FAIL in 16 of 16 | D4; the control was timing-dependent in this run |
| suggestion-then-comma ('hello , there') | FAIL in 16 of 16 | D4 |
| en-basic | FAIL in 4 | D2 |
| lam-alef backspace | FAIL in the 4 API 35 cells | D7 |

The other 11 cases passed in all 16 cells: backspace-composing, backspace-after-space, ar-basic, ar-backspace-after-space, mixed-line, switch-mid-word, the 3 Enter cases, and the native-field and textarea Enter controls.
