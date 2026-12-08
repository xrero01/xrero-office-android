# Device + keyboard matrix (track test-matrix)

The real app on real Android system images, typed on with the real system keyboard.

| Piece | Path |
|---|---|
| Workflow | `.github/workflows/matrix.yml` (`workflow_dispatch` only: heavy, no push starts it) |
| Test module (overlay) | `matrix/module` -> copied into the app under test as `:xr-matrix` by `matrix/apply-overlay.sh` |
| Device driver | `matrix/run-device.sh` (inside `reactivecircus/android-emulator-runner`), `matrix/avd-config.sh` |
| Plan / report | `matrix/plan.py`, `matrix/summarize.py` |

## What is under test

- **The app:** the debug APK of `subject_ref` (default: the commit the run was started on, so a run on main tests
  main's head; any branch, tag or SHA otherwise). The build job prints the exact commit in its summary and in `subject.txt`.
  Earlier runs (history in [RESULTS.md](RESULTS.md)) used integration/dryrun-1 c5a7ed2, main d93e4c4 and
  integrate/review-fixes d71c852.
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
| Device profile | phone `pixel_6`, 10-inch tablet `pixel_tablet`, foldable `7.6in Foldable` (the SDK's fold-in foldable; the runners have no `pixel_fold`) |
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
   - **Enter (Excel).** Gboard's Enter key must commit the cell and select the cell below (the Name box is read
     before and after). The typed cell is then selected again by name for Bold; if the cell is still being
     edited the harness closes the cell editor first (the Name box's Go to does nothing during an edit).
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

- **baseline**: the editors without `xr-android-input.js` (what `main` d93e4c4 loads).
- **with the layer** (what `integrate/review-fixes` d71c852 loads: `EditorEngine.load` adds the layer; every cell
  reports `Android input layer loaded=true|false` in its open step).

The real Gboard confirms or refutes the model.

| Case | Keys | Want |
|---|---|---|
| k-en-basic | hello world | `hello world` |
| k-en-autocorrect | teh + space | `the` |
| k-en-revert-autocorrect | teh, space, Backspace, space, x | `teh x` |
| k-en-double-space-period | hi, two quick taps on space (120 ms apart: Gboard only makes `. ` of a fast second space), ok | `hi. ok` |
| k-en-suggestion-then-comma | hel, tap a suggestion, `,`, space, there | `<word>, there` |
| k-en-backspace-composing | hellp, Backspace, o | `hello` |
| k-en-backspace-after-space | good, space, Backspace, s | `goods` |
| k-ar-basic | مرحبا بالعالم | `مرحبا بالعالم` |
| k-ar-lamalef-backspace | سلام, Backspace, Backspace (the editor's input events for each Backspace in `k-ar-lamalef-events.json`, and Gboard's suggestion strip after them: what Gboard believes the word is) | `سلا`, then `سل` |
| k-ar-backspace-after-space | قلم, space, Backspace | `قلم` |
| k-mixed-line | hello, then AR: مرحبا, then EN: world | `hello مرحبا world` |
| k-switch-mid-word | ab, then AR: مر, then EN: cd (no spaces) | `abمرcd` |
| k-enter-lines-caret | one, 5 x Enter, two | 6 paragraphs, caret above the keyboard |
| k-enter-events | a, Gboard Enter, b (the page's key / input / composition events recorded) | `a` + new paragraph + `b`; `enter-events.json` shows what Gboard's Enter delivered |
| k-enter-keyevent | a, `input keyevent KEYCODE_ENTER` (a hardware-style Enter), b | `a` + new paragraph + `b`: separates the editor's Enter handling from Gboard's |

A letter-case-only difference is accepted as the editor's sentence capital, and the step says so.

**Control** cases follow, on fields that are not the editor's. They say where a lost Enter, correction or deletion
is lost: in Gboard, in the WebView, or in the editor's own text field. A control that fails too clears the editor of
that case (the same keys fail outside it).

| Control | Field | Keys | Want |
|---|---|---|---|
| ctl-native-field-enter | a native `EditText` laid over the editor with the editor field's EditorInfo (`TEXT` + `WEB_EDIT_TEXT` + `MULTI_LINE`, `NO_EXTRACT_UI` + `NO_FULLSCREEN` + `ACTION_NONE`); its input connection is logged | a, Enter, b | `a⏎b`, and the exact calls Gboard makes for its Enter key (`*-calls.txt`) |
| ctl-native-field-lamalef | the same native field | سلام, Backspace, Backspace | `سل`, and Gboard's calls for each Backspace |
| ctl-web-textarea-enter | a plain `<textarea>` in the app's WebView (top page, outside the editor frame) | a, Enter, b | `a⏎b` (page events in `*-events.json`) |
| ctl-web-textarea-autocorrect | the same plain `<textarea>` | teh, space | `the ` (its EditorInfo is recorded) |
| ctl-web-textarea-double-space | the same plain `<textarea>` | hi, two quick spaces, ok | `hi. ok` |
| ctl-web-textarea-lamalef | the same plain `<textarea>` | سلام, Backspace, Backspace | `سل` |
| ctl-web-textarea-suggestion-then-comma | the same plain `<textarea>` | hel, tap a suggestion, `,`, space, there | `<word>, there` |

The control textarea gets a second tap, then `showSoftInput`, when one tap brings up no keyboard (tablets: removing
the previous control took the keyboard down).

The keyboard-up step of both suites also records the focused field's `EditorInfo` (`inputType`, `imeOptions`)
from `dumpsys input_method`; MatrixSetup records the native wall field's for comparison.

## How the harness reads the screen

- **The keyboard** is read from its own window only (`UiAutomation.getWindows()`, the `TYPE_INPUT_METHOD` window),
  not through UiAutomator `By` queries: those walk the editor WebView's whole accessibility tree and wait for idle,
  which made one scan take minutes. Gboard's keys are `key_pos_<row>_<col>` (letter in the content description),
  `key_pos_space`, `key_pos_del`, `key_pos_ime_action`, `key_pos_switch_to_next_language`.
- **The keyboard's top edge** is the top of its key rows. The input-method window root spans the whole screen, so
  nodes taller than half the screen are ignored.
- **Native views** (wall, Home, Bold button, system dialogs) are read from the app's own windows with WebView
  subtrees skipped. UiAutomator's idle wait is 300 ms.
- **Focus taps:** each editor has a few tap points (Word page, Excel cell, PowerPoint title box). Per point: one tap,
  a second tap, then a real double tap (two injected touch-screen down/up pairs, 80 ms apart). Needing the double
  tap in Word, or needing `showSoftInput` anywhere, is a FAIL of keyboard-up.
- **Excel:** after Gboard's Enter moves the cursor, the typed cell is selected again by name (`asc_findCell`), so Bold
  lands on the cell that was typed.
- **Bold** is set ON (`put_TextPrBold(true)`), not toggled, so an already bold placeholder is not un-bolded.
- **Saved files** are copied into the cell folder (`<editor>-saved.docx|xlsx|pptx`) for anyone to open.

## Run-time safeguards

- **Settle:** 150 s after boot before the first cell. Play services and the Play Store update and restart themselves
  on a fresh image, and the system kills the apps bound to a dying Play services process.
- **One retry on an environment kill:** if a suite ends in `Process crashed` and logcat shows the system killed the
  app because a Play services process died (`depends on provider` / `in dying proc`), the log is kept as
  `instrument-<suite>-envkill-<try>.txt` (INFO in the report) and the suite runs once more.
- **Time caps:** setup 15 min, editors 45 min, keyboard cases 30 min. A suite that runs out stops the app and is a
  FAIL (`TIMEOUT after`). Results are pulled after every suite.
- **System restart:** if the emulator's system_server restarts (seen: its watchdog killing a hung GNSS HAL), the
  suite's log is kept as `instrument-<suite>-syscrash-<try>.txt`, the job waits until the activity and package
  managers answer again, and the suite runs once more.
- **Other apps' dialogs:** a system "<app> isn't responding" dialog of ANOTHER app (seen: Pixel Launcher) is closed
  with its "Close app" button ("Wait" only when there is none, and always for System UI / the system process) and
  recorded (`other-app-anr`, INFO); the app's own crash / ANR dialogs are never touched and FAIL the cell through
  `crash-anr`. The check runs inside every wait (at most once a second), before every focus tap, before typing and in
  Gboard's settings: in run 47602505034 the launcher's dialog came back four times over the foldables' first sub-cell,
  and on api34-tablet (main 47fad63) pressing Wait 37 / 60 times per cell never got rid of it.
  A step that FAILS while such a dialog is up, or after the harness closed one since the previous step, is recorded
  **INFRA** (the dialog covered the app or Gboard; the step's own FAIL text is kept in its detail). An editor with such
  a step runs once more with a new document (the first attempt is kept under `retired`); if the dialog comes back in
  the second attempt, that attempt's FAIL steps recorded AT OR AFTER the dialog first came up are INFRA too - a FAIL
  before it stays the app's FAIL. The setup's keyboard read (`keyboard-field`) is done once more the same way.
  The ACTIVE KEYBOARD's (Gboard) and the WEBVIEW PROVIDER's own "isn't responding" dialogs are NOT another app's: the
  keyboard waits on the app's input connection, so the app can be what hangs it. The harness presses Wait on them so
  the run goes on (`keyboard-webview-anr`, INFO), and every step under or after them stays FAIL, with a note. The rules
  are in `module/.../Verdicts.kt` (plain Kotlin) and are tested on the JVM with a fake clock and fake dialogs:
  `bash matrix/jvm-test/run.sh` (build.yml, checks).
  The live path on demand (no run reproduces the launcher's dialog at will): `gh workflow run matrix.yml --ref <branch>
  -f anr=word ...` gives every attempt of the listed editors a real "Matrix ANR probe isn't responding" dialog (the
  matrix test package's `AnrProbe` blocks a foreground broadcast in its own process, `anr_show_background` on only until
  the dialog is up), left up until `keyboard-up` is recorded (step `scripted-anr`: INFO with the dialog's text; FAIL
  when no dialog came up, because then the run exercised nothing). `AnrProbe` is Java: its own process has no Kotlin
  standard library (the Kotlin probe died with NoClassDefFoundError in run 47928705571; `matrix/test_module.py` keeps
  every own-process component of the test module in Java). Expected:
  `keyboard-up` INFRA in both attempts, the first attempt under `retired`, `other-app-anr` lists the probe, and
  `crash-anr` stays PASS (the probe is `com.xrero.office.matrix:anrprobe`, never counted as the app). Test only: the
  probe is in the test APK, never in the app.
- **Gboard's "Add keyboard" list on demand:** a cached emulator image usually has Arabic in Gboard already, so
  `Gboard.addArabicInSettings` (waits for the list to load, scrolls the right-hand pane, falls back to the screen's
  search field) does not run. `gh workflow run matrix.yml --ref <branch> -f gboard_reset=true ...` clears Gboard's data
  before each sub-cell's setup (TEST ONLY), so Gboard starts with only the language it picks itself and MatrixSetup has
  to add Arabic there. `setup.json` `info.layoutsFirst` shows the start, `info.addArabic` the path taken, and the
  `gboard-layouts` step must PASS with `en` and `ar`.
- **Gboard killed by the system:** Play services updates itself on a fresh image and the system kills its clients,
  Gboard among them (`Process com.google.android.inputmethod.latin ... has died`). An editor attempt whose keyboard
  steps failed while that happened is set aside (kept in `cell.json` under `retired`, listed by the summary under
  "Editor attempts run again") and the editor runs once more with a new document; a keyboard case is typed once more.
  A second death makes the step BLOCKED, never PASS.
- **Keyboard cases' focus:** each case taps the caret's line of the emptied document (a fixed point hit the page's
  header zone on the foldable: the editor's "Edit header" hint, no keyboard); a case whose keyboard does not come up
  is BLOCKED with a screenshot (the keyboard itself is tested by `keyboard-up`).
- **File names:** attachments are written with file-system-safe names and the job renames any `? : * < > | "` before
  upload (one '?' lost a whole job's artifact once).
- **Gboard's own screens:** with one layout, Gboard's "Emoji button" keeps the language key's id, so it is never pressed as
  the language key. When Gboard's settings list Arabic's regional variants before the layouts page, the harness picks
  UAE, else Gulf. An emoji candidate on the suggestion strip is not taken for a letter key.
- **Typing evidence:** when the typed Word text comes out wrong, the editor's input events for each word are attached
  (`cell-word-type-events.json`).
- **Build check:** the test APK's classes come first in the app's process. The build job lists classes present in
  both APKs (`classes-in-both.txt`) and fails if `androidx.lifecycle` is among them (the probe run crashed at
  start-up that way).

## Results

- **Per emulator job:** the job summary has the tables. The artifact `matrix-api<NN>-<profile>` holds one folder per cell, with:
  - `setup.json`, `cell.json`, `kb.json`: every step's verdict, detail and screenshot name;
  - the screenshots;
  - Gboard's key dumps (`*-gboard-*.txt`);
  - `instrument-*.txt` and logcat.
- **Run:** the artifact `matrix-report` (`MATRIX-REPORT.md`, `matrix-results.json`) and the run summary.
- **Verdicts:**
  - A cell is **FAIL** if any step failed or an instrumentation crashed.
  - It is **INFRA** if nothing failed but a step failed under ANOTHER app's "isn't responding" dialog (see "Other
    apps' dialogs"): never a PASS, never the app's FAIL. The app's own crash / ANR is always FAIL.
  - It is **BLOCKED** if a step could not run for an environment reason (for example the emulator image's WebView is below the editors' minimum) and nothing failed.
  - Otherwise it is **PASS**.
  - INFO steps are evidence only.
  - An emulator job fails when any of its cells is FAIL or CRASH, or when its cells wrote no results
    (`summarize.py --fail-on CRASH,FAIL`, F-029); its artifact is uploaded either way.

- **Write-up:** [RESULTS.md](RESULTS.md) (integrate/review-fixes d71c852 and main d93e4c4, with the defects, the IME
  comparison and the screenshots looked at) and [RESULTS-dryrun1.md](RESULTS-dryrun1.md) (the integration/dryrun-1
  baseline).

## Re-run

- Actions › matrix › Run workflow (`subject_ref`, `apis`, `profiles`, `extra`, `subcells`, `kinds`, `keyboard`), or:

```
gh workflow run matrix.yml -R xrero01/xrero-office-android --ref main                                   # everything, main's head
gh workflow run matrix.yml -R xrero01/xrero-office-android --ref main -f apis=34,36 -f profiles=phone  # a part of it
```

## Limits (stated)

- **Emulators, not phones.**
  - Gboard is the version baked into each Play image. It is not updated: there is no Google account on CI.
  - System WebView is also the image's own. On old images it can be below the editors' minimum, and that is reported as BLOCKED.
- **Bold.** Word uses the app's own Bold (selection toolbar, else Aa > B). Excel and PowerPoint have no native Bold by design (Aa is Word-only), so the harness calls the editor's bold command and checks Bold in the saved file. The step says which path it took.
- **Foldable.** Word folds and unfolds with the typed document open (`adb emu fold` / `unfold` from the job's console). Only the API 33 emulator resizes for it; on the headless API 34-36 emulators the harness makes the window change with `wm size` (the AVD's folded region) and says so. Hinge-posture APIs are not exercised.
