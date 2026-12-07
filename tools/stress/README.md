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
- Typing: `adb shell input text` (key events through the input system) after a real tap on the page. Closing with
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
  lost the focus (each loss restarts the keyboard's input connection). Word checks count a word anywhere in the
  file: a focus tap puts the caret where it lands, so later words can sit before earlier ones.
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

Output per job: `out/api<N>-<suite>/results.json` (every check with PASS / FAIL / ERROR / BLOCKED / SKIP / INFO, details,
screenshots), `shots/*.png`, `logcat.txt` (main, system, crash, events), `logcat-crash.txt`, `dropbox.txt`,
`anr-tombstones.txt`, `fatal-lines.txt`, saved documents under `docs/`, monkey transcripts. The `report` job merges
all jobs into `stress-summary.md` + `stress-failures.json` (artifact `stress-report`).

Local run against a connected emulator (google_apis image): `python3 tools/stress/make_fixtures.py --subject <subject
checkout with the assembled web folder> --out fx` then
`python3 tools/stress/run_suite.py --suite lifecycle --api 36 --apk app-debug.apk --fixtures fx --out out/lc`.
