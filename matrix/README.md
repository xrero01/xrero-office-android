# Device + keyboard matrix (track test-matrix)

The real app on real Android system images, typed on with the real system keyboard.

| Piece | Path |
|---|---|
| Workflow | `.github/workflows/matrix.yml` (push to `test/matrix` = `matrix/scope.env`; `workflow_dispatch` once on main) |
| Test module (overlay) | `matrix/module` -> copied into the app under test as `:xr-matrix` by `matrix/apply-overlay.sh` |
| Device driver | `matrix/run-device.sh` (inside `reactivecircus/android-emulator-runner`), `matrix/avd-config.sh` |
| Plan / report | `matrix/plan.py`, `matrix/summarize.py` |

## What is under test

- **The app:** the debug APK of `subject_ref` (default `main`; push runs use `SUBJECT_REF` in `scope.env`, now
  `integration/dryrun-1`). The build job prints the exact commit in its summary and in `subject.txt`.
- The web editors come from the app's own `scripts/editors.lock` package (SHA-256 checked) and its own
  `scripts/assemble_web.sh`, the same way the app's CI builds it.
- **The harness changes nothing in the app.**
  - It is a separate `com.android.test` module that targets `:app`. `settings.gradle.kts` gets one `include` line in the CI checkout only.
  - Its instrumentation runs inside the app's process. That is how it can open the app's non-exported `EditorActivity` the way the app does.
  - Everything a user touches is driven with real touches through UiAutomator: the account wall, Home's New tiles, the editor page, Gboard's keys, Back.

## The matrix

| Factor | Values |
|---|---|
| System image | `google_apis_playstore` x86_64: Gboard + Play services, as on a phone |
| API level | 29, 31, 33, 34, 35, 36 |
| Device profile | phone `pixel_6`, 10-inch tablet `pixel_tablet`, foldable `pixel_fold` |
| Phone language | Arabic (`ar-AE,en-US`) / English (`en-US,ar-AE`), set as the system language list |
| Theme | light / dark (`cmd uimode night`) |
| Font size | 1.0 / 2.0 (`settings put system font_scale`) |

- One emulator job = one API level x one profile (18 jobs).
- Each job runs four sub-cells in turn: `en-light-1.0`, `ar-dark-1.0`, `en-dark-2.0`, `ar-light-2.0`. These are the half fraction of language x theme x font. Every pair of those three settings is covered on every emulator: 18 x 4 = 72 cells.
- `workflow_dispatch` accepts any other list, for example all 8 combinations.

## One cell (MatrixCellTest)

1. **Clean start.**
   - `pm clear` (signed out, no files).
   - Then MatrixSetup:
     - the language list, through `LocalePicker.updateLocales` with the shell's `CHANGE_CONFIGURATION` borrowed via `adoptShellPermissionIdentity`, plus `hidden_api_policy 1`; no root;
     - theme and font size;
     - Gboard as default IME;
     - Gboard's layouts, cycled with its language key in the wall's Full name field.
   - If Arabic is missing, it is added in Gboard's own settings with real touches.
2. **Launch.** The **account wall** must show, and Home must not. Layout direction and labels are checked (RTL + Arabic for `ar`).
3. **Test session** (`--ez XR_TEST_SESSION true`, debug builds only, no xrero.com account). **Home** must show. Direction is checked again.
4. For **Word, Excel, PowerPoint**:
   - **New.** Tap `xr-home-new-<kind>`. The screen that opens must be the editor (`EditorActivity`).
     - If Home opens the placeholder `StubEditorActivity`, that is a FAIL.
     - The harness then opens the blank Home made in `EditorActivity` directly, so the editor is still tested.
   - **Open.** The editor must be ready within 240 s.
     - The app's "Update Android System WebView" screen counts as BLOCKED, with the WebView version.
     - The editor interface direction must match the phone language.
   - **Keyboard.** Tap the page, a cell, or the title box. Gboard must come up from a tap.
     - A second tap is allowed.
     - Needing a double tap or `showSoftInput` is a FAIL.
   - **Type on Gboard.**
     - First the cell's language word (`سلام` / `hello`), a space, then Gboard's language key, the other word and a space.
     - In Word, also 5 x Enter and a last line (the typing-safety gate).
     - Every character is a touch on Gboard's key. Composition, autocorrect and the language switch are Gboard's own.
     - Word's text is read live from the document (runs, code points) and compared.
   - **Caret.** The editor's caret element is mapped to screen pixels and must lie above Gboard's top edge.
   - **Bold.** Select all (Word, PowerPoint) or the cell (Excel), then Bold.
     - It uses the editor's own Bold button if one is on screen.
     - Otherwise it uses the editor's bold command, which the native chrome calls; the step says which.
   - **Back.** Back must close the editor and rewrite the file.
   - **Saved file**, read from the `.docx`, `.xlsx` or `.pptx` XML:
     - **text and logical order**;
     - **bold**;
     - for Arabic in Word, `w:bCs` as well (Word draws Arabic bold only with it);
     - **direction**: `w:bidi`, `rightToLeft`, `rtl`.
   - **Reopen.** The editor must be ready again, and Word must hold the same text.
5. **Crash / ANR.**
   - The app process carries the instrumentation, so a crash ends the run, and `run-device.sh` reports `Process crashed`.
   - logcat is also scanned for `FATAL EXCEPTION` (`Process: com.xrero.office`), `ANR in com.xrero.office` and WebView renderer deaths.

A screenshot is taken at every step: `cell-NN-<editor>-<step>.jpg`, the whole screen including the keyboard.

## Real-keyboard cases (MatrixKeyboardTest, font-1.0 sub-cells)

These cases run in the app's Word editor. Each one names the IME track's corpus sequence it mirrors (`feat/ime`, `docs/ime/KEYBOARD-CORPUS.md` §6). It also gives what that track's Gboard *model* predicted:

- **baseline**: the editors without `xr-android-input.js`. This is what the app's `EditorEngine` loads today.
- **with the layer**.

The real Gboard confirms or refutes the model.

| Case | Keys | Want |
|---|---|---|
| k-en-basic | hello world | `hello world` |
| k-en-autocorrect | teh + space | `the` |
| k-en-revert-autocorrect | teh, space, Backspace, space, x | `teh x` |
| k-en-double-space-period | hi, space, space, ok | `hi. ok` |
| k-en-suggestion-then-comma | hel, tap a suggestion, `,`, space, there | `<word>, there` |
| k-en-backspace-composing | hellp, Backspace, o | `hello` |
| k-en-backspace-after-space | good, space, Backspace, s | `goods` |
| k-ar-basic | مرحبا بالعالم | `مرحبا بالعالم` |
| k-ar-lamalef-backspace | سلام, Backspace, Backspace | `سلا`, then `سل` |
| k-ar-backspace-after-space | قلم, space, Backspace | `قلم` |
| k-mixed-line | hello, then AR: مرحبا, then EN: world | `hello مرحبا world` |
| k-switch-mid-word | ab, then AR: مر, then EN: cd (no spaces) | `abمرcd` |
| k-enter-lines-caret | one, 5 x Enter, two | 6 paragraphs, caret above the keyboard |

A letter-case-only difference is accepted as the editor's sentence capital, and the step says so.

## Results

- **Per emulator job:** the job summary has the tables. The artifact `matrix-api<NN>-<profile>` holds one folder per cell, with:
  - `setup.json`, `cell.json`, `kb.json`: every step's verdict, detail and screenshot name;
  - the screenshots;
  - Gboard's key dumps (`*-gboard-*.txt`);
  - `instrument-*.txt` and logcat.
- **Run:** the artifact `matrix-report` (`MATRIX-REPORT.md`, `matrix-results.json`) and the run summary.
- **Verdicts:**
  - A cell is **FAIL** if any step failed or an instrumentation crashed.
  - It is **BLOCKED** if a step could not run for an environment reason (for example the emulator image's WebView is below the editors' minimum) and nothing failed.
  - Otherwise it is **PASS**.
  - INFO steps are evidence only.

## Re-run

- **From test/matrix:** edit `matrix/scope.env` and push.
- **From main (once merged):** Actions › matrix › Run workflow (`subject_ref`, `apis`, `profiles`, `subcells`, `kinds`, `keyboard`), or:

```
gh workflow run matrix.yml -R xrero01/xrero-office-android -f subject_ref=main -f apis=34,36 -f profiles=phone
```

## Limits (stated)

- **Emulators, not phones.**
  - Gboard is the version baked into each Play image. It is not updated: there is no Google account on CI.
  - System WebView is also the image's own. On old images it can be below the editors' minimum, and that is reported as BLOCKED.
- **Bold.** Builds without the native editor chrome have no on-screen Bold for the harness to find, so it calls the editor's bold command, the same one the native chrome calls. The step says which path it took.
- **Foldable.** The foldable profile runs in its default posture. Folding and unfolding during an edit is not driven.
