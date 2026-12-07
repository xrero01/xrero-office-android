#!/bin/bash
# emulator-suite.sh <app-debug.apk> <app-debug-androidTest.apk> <out dir>
# Every instrumented test of the app on the running emulator (main's build.yml, API 36 + 29), one after the other on
# the same emulator:
#   1. the engine (scripts/engine/run-engine-tests.sh): WebView gate, cold opens, open + save, typing safety EN / AR
#      through the test keyboard, renderer loss -> recovery -> too large, ON_STOP save   -> <out>/engine
#   2. F-029 (scripts/ci/run-crash-tests.sh): what the page sends after the editor closed is answered and the save
#      written; 16 rounds of open -> change -> close the way Back does / finish while saving, the process alive
#      throughout (CloseCrashTest; it skips itself where the WebView cannot run the editor)              -> <out>/close
#   3. the native screens + wiring (scripts/ui/run-device-tests.sh): the account wall with no way past, the test
#      session -> Home -> a real blank in the REAL editor, Open with and a Home screen shortcut held behind the wall
#      until the sign-in, the untouched new file removed, sign out, Delete account dialog          -> <out>/ui
#   4. the crash / ANR guard (scripts/ci/crash_guard.py, F-029) over everything the emulator logged - logcat and its
#      crash buffer (collected after each suite, before the next one clears them), the system dropbox, every
#      instrumentation's output: ANY crash, native abort / tombstone or ANR of com.xrero.office fails the run, whatever
#      the tests reported (the device matrix stayed green while the app process died after Back)  -> <out>/crash-guard.md
# All always run (XR_UI_SUITE=0: the engine suite only, with XR_ENGINE_SUITES picking its runs, then the guard - build.yml's
# API 33 clipboard job, scripts/ci/emulator-run.sh clipboard); the exit code is 1 when any failed.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
mkdir -p "$OUT"
RC=0
echo "=== engine suite"
bash "$ROOT/scripts/engine/run-engine-tests.sh" "$APP" "$TEST" "$OUT/engine" || { echo "engine suite: FAIL"; RC=1; }
bash "$ROOT/scripts/ci/collect-crash-logs.sh" "$OUT/crash" -engine
if [ "${XR_UI_SUITE:-1}" = "0" ]; then
  echo "=== F-029 close suite + UI + wiring suite: not on this job (XR_UI_SUITE=0)"
else
  echo "=== F-029 close / late-save suite"
  adb shell am force-stop com.xrero.office || true
  SETTLE_S=0 bash "$ROOT/scripts/ci/run-crash-tests.sh" "$APP" "$TEST" "$OUT/close" || { echo "close suite: FAIL"; RC=1; }
  echo "=== UI + wiring suite"
  adb shell am force-stop com.xrero.office || true
  bash "$ROOT/scripts/ui/run-device-tests.sh" "$APP" "$TEST" "$OUT/ui" || { echo "UI suite: FAIL"; RC=1; }
  bash "$ROOT/scripts/ci/collect-crash-logs.sh" "$OUT/crash" -ui
fi
echo "=== crash / ANR guard"
python3 "$ROOT/scripts/ci/crash_guard.py" "$OUT" --title "App crash / ANR guard (emulator $(basename "$OUT"))" \
  --md "$OUT/crash-guard.md" --json "$OUT/crash-guard.json" || { echo "crash guard: FAIL"; RC=1; }
if [ -n "${GITHUB_STEP_SUMMARY:-}" ] && [ -f "$OUT/crash-guard.md" ]; then cat "$OUT/crash-guard.md" >> "$GITHUB_STEP_SUMMARY"; fi
exit $RC
