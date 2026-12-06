#!/bin/bash
# emulator-suite.sh <app-debug.apk> <app-debug-androidTest.apk> <out dir>
# Every instrumented test of the app on the running emulator (main's build.yml, API 36 + 29), one after the other on
# the same emulator:
#   1. the engine (scripts/engine/run-engine-tests.sh): WebView gate, cold opens, open + save, typing safety EN / AR
#      through the test keyboard, renderer loss -> recovery -> too large, ON_STOP save   -> <out>/engine
#   2. the native screens + wiring (scripts/ui/run-device-tests.sh): the account wall with no way past, the test
#      session -> Home -> a real blank in the REAL editor, Open with and a Home screen shortcut held behind the wall
#      until the sign-in, the untouched new file removed, sign out, Delete account dialog          -> <out>/ui
# Both run (XR_UI_SUITE=0: the engine suite only, with XR_ENGINE_SUITES picking its runs - build.yml's API 33
# clipboard job, scripts/ci/emulator-run.sh clipboard); the exit code is 1 when either failed.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
mkdir -p "$OUT"
RC=0
echo "=== engine suite"
bash "$ROOT/scripts/engine/run-engine-tests.sh" "$APP" "$TEST" "$OUT/engine" || { echo "engine suite: FAIL"; RC=1; }
if [ "${XR_UI_SUITE:-1}" = "0" ]; then
  echo "=== UI + wiring suite: not on this job (XR_UI_SUITE=0)"
else
  echo "=== UI + wiring suite"
  adb shell am force-stop com.xrero.office || true
  bash "$ROOT/scripts/ui/run-device-tests.sh" "$APP" "$TEST" "$OUT/ui" || { echo "UI suite: FAIL"; RC=1; }
fi
exit $RC
