#!/bin/bash
# emulator-run.sh <suite> <apks dir> <out dir> - one job of build.yml's emulator matrix on the running emulator:
#   app        - the engine + UI + wiring suites (scripts/ci/emulator-suite.sh) on the debug build
#   keyboard   - (1) the keyboard corpus replay (scripts/ime/run-ime-replay.sh: every corpus sequence x its keyboard models in the
#                test page, which runs the app's own bridge + focus guard; the Android input layer off = baseline, on =
#                fix); its gate is applied by the next workflow step -> <out>
#                (2) REQUIRED here: every corpus sequence that fails at baseline, typed into the SHIPPED editor
#                (EditorActivity, scripts/engine/run-engine-tests.sh ENGINE_ONLY=EngineSpikeTest#l_..., a skipped test
#                counts as a failure) -> <out>/real-editor; the exit code is this run's
#   clipboard  - WebView 109 (API 33): the engine suite's gate, typing safety EN / AR and ClipboardTest (Copy / Cut /
#                Paste read back from the system clipboard), no UI suite (scripts/ci/emulator-suite.sh XR_UI_SUITE=0)
#   ci-release - the R8 build (scripts/ci/ci-release-suite.sh)
set -uo pipefail
SUITE="$1"; DIR="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
pick() { find "$DIR" -name "$1" | head -1; }
case "$SUITE" in
  app) exec bash "$ROOT/scripts/ci/emulator-suite.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  keyboard)
    bash "$ROOT/scripts/ime/run-ime-replay.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT"
    echo "=== the corpus's failing-at-baseline sequences in the shipped editor (EngineSpikeTest#l)"
    adb shell am force-stop com.xrero.office || true
    ENGINE_ONLY=com.xrero.office.engine.EngineSpikeTest#l_keyboardRoundsThatFailWithoutTheLayerPassInTheShippedEditor \
      STRICT_SKIP=1 exec bash "$ROOT/scripts/engine/run-engine-tests.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT/real-editor" ;;
  clipboard)
    XR_UI_SUITE=0 XR_ENGINE_SUITES="gate typing clipboard" \
      exec bash "$ROOT/scripts/ci/emulator-suite.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  ci-release) exec bash "$ROOT/scripts/ci/ci-release-suite.sh" "$(pick ci-release.apks)" "$(pick app-ciRelease-androidTest.apk)" "$(pick bundletool.jar)" "$OUT" ;;
  *) echo "unknown suite $SUITE"; exit 2 ;;
esac
