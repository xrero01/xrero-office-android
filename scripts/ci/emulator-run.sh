#!/bin/bash
# emulator-run.sh <suite> <apks dir> <out dir> - one job of build.yml's emulator matrix on the running emulator:
#   app        - the engine + UI + wiring suites (scripts/ci/emulator-suite.sh) on the debug build
#   keyboard   - the keyboard corpus replay (scripts/ime/run-ime-replay.sh: 15 sequences x 5 keyboard models, the
#                Android input layer off = baseline, on = fix); the gate is applied by the next workflow step
#   ci-release - the R8 build (scripts/ci/ci-release-suite.sh)
set -uo pipefail
SUITE="$1"; DIR="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
pick() { find "$DIR" -name "$1" | head -1; }
case "$SUITE" in
  app) exec bash "$ROOT/scripts/ci/emulator-suite.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  keyboard) exec bash "$ROOT/scripts/ime/run-ime-replay.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  ci-release) exec bash "$ROOT/scripts/ci/ci-release-suite.sh" "$(pick ci-release.apks)" "$(pick app-ciRelease-androidTest.apk)" "$(pick bundletool.jar)" "$OUT" ;;
  *) echo "unknown suite $SUITE"; exit 2 ;;
esac
