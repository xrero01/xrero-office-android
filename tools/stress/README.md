# Stress + lifecycle track (`tools/stress`)

Real-app stress tests of the **debug APK** of the commit under test (default: the commit the run was started on, so
`gh workflow run stress.yml --ref main` tests main's head; `subject_ref` picks another branch, tag or SHA) on
`google_apis` emulators **API 36 and API 29**, run by `.github/workflows/stress.yml` on demand only (*Run workflow*
with `subject_ref`, `suites`, `apis`, ...; it is heavy, so no push starts it).
Test harness only: the subject is built exactly as it is.

| Suite | Scenario | What must hold |
|---|---|---|
| `monkey` | 1. `adb monkey`, 20 000 events over a seed list, editor open, `--pct-syskeys 0 --pct-appswitch 0`, no `--ignore-*` flag | no crash / ANR / abort per seed; the monkey-edited document still saves as a valid .docx and reopens |
| `lifecycle` | 2. rotate / fold (window size 1840x2208) / dark mode switched every 1-1.5 s while typing, while saving and while Back closes the editor | every typed word is in the document and in the saved file; no editor reload |
| `lifecycle` | 3. Home -> `am kill`; Home -> SIGKILL after 1 s; Don't keep activities; Don't keep activities + another app -> return | no data loss: the typed text is in the saved file or back on screen |
| `lifecycle` | 4. WebView renderer SIGKILL / SIGSEGV / DevTools `Page.crash`, in the background, during a save, twice in 60 s | the app survives, reopens the last saved version (or the too-large screen on the second loss), the file stays valid, typing + save work after the recovery |
| `lowram` | 5. 2 GB emulator (256 MB VM heap): generated 200- and 800-page .docx (11 / 22 MB, tables, pictures, Arabic) and the 50-page Arabic fixture | opens, scrolls, survives `onTrimMemory(RUNNING_CRITICAL)`, Back saves every original paragraph + the typed words |
| `leaks` | 6. 200 open/close cycles (docx, xlsx, pptx, pdf) | no failure or restart; Activities / WebViews / DevTools pages back to the Home baseline; PSS slope < 150 KB per cycle |
| `network` | 7. airplane mode, TCP reset, dropped packets (25 s timeout), rotation mid-request, airplane mid-request, privacy link offline, signed-in offline editing, one made-up sign-in online as the control | a message (not a hang, not a crash) within the limits; signed-in work goes on offline |

How the harness drives the app:
- `adb root` (google_apis images) - the editor screen (`EditorActivity`, not exported) is started as root with the
  app's own file extra; documents are copied into `files/Documents` with `run-as`; processes are killed the way the
  low-memory killer does (SIGKILL).
- Home starts with the debug-only `XR_TEST_SESSION` extra (no xrero.com account). That session lives in memory only, so
  after a process kill the Home under the editor shows the account wall: expected in debug, not a product defect.
- Typing: `adb shell input keyevent <code> ...` (key events through the input system, each stamped when it is sent, as
  a hardware keyboard stamps a key when it is pressed) after a real tap on the page. Not `input text`: one call gives
  all its key events ONE time, and Android drops a key event older than 10 s as stale ("Dropped event because it is
  stale", InputDispatcher) before any app sees it - with Gboard rebuilding its keyboard at every rotation that cut the
  tails of 6-word calls (F-011, run 47776422829). Scenario 2 counts those stale drops per phase. Closing with
  Back: with the soft keyboard up, Android's first Back only takes the keyboard down; the harness sends a second Back
  when the editor did not log its save request.
- Don't keep activities is switched through Developer options on the Settings screen (the switch calls
  `ActivityManager.setAlwaysFinish`; `settings put global always_finish_activities` alone is only read at boot -
  the first run's DKA checks never destroyed the activity); the scenario records a FAIL of the harness when no
  `EditorActivity.onDestroy` follows Home. Recents: the card swipe is retried until the task is gone.
- Scenario 2 types through one switch kind at a time (rotation, window size, dark mode) to attribute a loss: with the
  soft keyboard up, then rotation / window size again with feat/engine a66cd65's focus guard injected into the
  editor frame through DevTools (A/B on the same build; removed afterwards), then with no input method enabled. Each
  phase logs how many times web-apps called `#editor_sdk.focus()` and how often sdkjs' hidden text field `#area_id`
  lost the focus (each loss restarts the keyboard's input connection). After every focusing tap the caret is put at
  the document's end through the page (sdkjs `MoveCursorToEndPos`, test setup): a tap leaves it where it lands, and in
  run 47887590715 'nkr000' went in after the 'c' of 'cfd045' ('cnkr000'), which the old exact-word check called lost.
  Word checks now say how each typed word arrived: as typed, inside a longer token (next to text that was already
  there - the caret was elsewhere, reported apart and failed as a harness defect - or glued to another typed word: a
  SPACE key lost, counted as a loss), with a key typed twice ('cff004' as 'cff0044': its own failed check, 'no key
  typed twice', with the phase's keyboard and page-input-layer counters) or not at all (lost). Every typing phase
  waits for at least 2 switches per 6 words (16 in all): without an input method the keys go in at once and run
  47914165196's 'no input method' phases saw only 1 and 3 switches.
- The 'no input method' phases disable every input method AND the package of any input method Android makes current
  again (it re-enables the system's default keyboard when none is left: in run 47887590715 Gboard was back 0.2 s after
  `ime disable` and decoded those phases' keys); `pm enable` + `ime enable` + `ime set` restore it. Such a phase is
  INVALID (never PASS; the job fails) when an input method was current and running before or after it or decoded a
  key in it.
- The input method's side of every typing phase is logged from logcat: edits the keyboard made on an input connection
  the app had already replaced (Android drops them: `RemoteInputConnectionImpl: commitText on inactive
  InputConnection` - text lost before it reached the page), system configuration changes vs the keyboard's resets
  for them (how far behind it is), its 500 ms waits on the editor's answers and Android's 2500 ms 'Timeout waiting for
  IME' fallbacks (the key then reaches the page AND later the keyboard commits it too: a doubled key).
  `dumpsys input_method` is kept under `ime/` at the taps and after saving; its StartInput history says when and why
  (reason=...) the system started a new input connection for the editor.
- Right after the longest switching phase the keyboard is furthest behind; 'a tap right after the switching' then taps
  the page and types 12 words at once (stress 47887590715 phase B lost sav0a / sav0b that way; run 47914165196 lost
  all 12: the tap made the WebView restart the input connection, StartInput APP_CALLED_RESTART_INPUT_API, while the
  keyboard was 6 configuration changes behind). The step records the page's events on the tap (pointer / touch /
  mouse / click / focus / blur / composition, whether each default was prevented, every focus() / blur() call with
  its caller, the hidden field's readonly flips), the StartInput entries after the tap and whether the keyboard is
  shown. Run 47922753733 tried the fix as an A/B injected through DevTools (a touch tap's compatibility mousedown
  moved the focus from `#area_id` to `#editor_sdk` - its default was not prevented - and sdkjs moved it back: that
  round trip is the restart): with its default prevented the keyboard still came up and no connection started. The
  fix is now the product's (xr-bridge-android.js, the tap guard; engine test LifecycleTest#h3), and the step checks
  it: 'a tap on the focused page' - once with the keyboard up, once with it hidden by Back - must leave the keyboard
  up and start no StartInput APP_CALLED_RESTART_INPUT_API; then, after 45 s of fold switching, the lag tap again
  ('lg2' words).
- Saving while switching reads every save's file back; after Back, every word typed in B and C (sav*, fin*) must be in
  the saved file (before, only the words that were on screen were checked).
- The account wall has no Back handler (by design: Back leaves the app), so the wall attempts never press Back; they
  submit with the keyboard's Go key and record the app's own log line of the answer next to the message shown.
- Checks read the editor through its DevTools page (debug WebView): the document's paragraphs, the input focus,
  modified. The DevTools page is also used to trigger a save (the same function the app calls on Back / ON_STOP) and
  `Page.crash`. Saved files are pulled with `run-as` and read as .docx XML.
- The API 29 emulator image ships Android System WebView 74 (the app needs 105+): the app's WebView gate logs
  `XrWebViewGate: ... TOO_OLD` and shows its "Update Android System WebView" screen instead of the editor. The harness
  reads that gate line (`xr.GATE_TOO_OLD_RX`; the editor itself never starts there, so there is no `XrEditor` line to
  wait for), checks that the update screen is really on top (title + Google Play button: PASS / FAIL) and records the
  editor scenario **BLOCKED** (as the device matrix does); the monkey and the open/close cycles do not run on the update
  screen. Non-editor checks (the update screen under rotation, return after a kill, the account wall offline) still
  run. BLOCKED and SKIP are never a pass.
- The install is checked: `adb install` must answer `Success` and `pm path` must name the APK (3 tries). Otherwise the
  suite stops at once with a FAIL row and a `::error` line, instead of every scenario dying on
  `run-as: unknown package` (run 47776422829: `Broken pipe (32)` from `adb install` went unnoticed).
- A seed whose `adb shell monkey` timed out leaves the device-side monkey running; it is killed before the next seed.

Output per job: `out/api<N>-<suite>/results.json` (every check with PASS / FAIL / ERROR / INVALID / BLOCKED / SKIP / INFO, details,
screenshots), `shots/*.png`, `logcat.txt` (main, system, crash, events), `logcat-crash.txt`, `dropbox.txt`,
`anr-tombstones.txt`, `fatal-lines.txt`, saved documents under `docs/`, `ime/*.txt` (`dumpsys input_method`), monkey
transcripts. The `report` job merges
all jobs into `stress-summary.md` + `stress-failures.json` (artifact `stress-report`).

Local run against a connected emulator (google_apis image): `python3 tools/stress/make_fixtures.py --subject <subject
checkout with the assembled web folder> --out fx` then
`python3 tools/stress/run_suite.py --suite lifecycle --api 36 --apk app-debug.apk --fixtures fx --out out/lc`.
