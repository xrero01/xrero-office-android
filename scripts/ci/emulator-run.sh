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
# Another app's "isn't responding" dialog takes the tests' injected touches (main push run 49145293818, API 33: the
# launcher's dialog from 18:30:10, during the keyboard replay, before run-engine-tests.sh hid error dialogs; all 10
# shipped-editor rounds failed). Hide error dialogs for EVERY suite before it starts (the system then ends a hung
# app instead of asking) and close any system dialog already up.
adb wait-for-device || true
adb shell settings put global hide_error_dialogs 1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
# foreign_anr <logcat>: when another app's ANR dialog shows in that logcat, dismiss it (ending the app removes its
# dialog) and return 0 - the caller retries its round once; on a second such failure it prints an 'xr-infra:' line
# (scripts/ci/green.py: INFRA) and the leg stays red. The app's own ANR is never matched (a product failure).
foreign_anr() {
  local pkgs; pkgs=$(python3 "$ROOT/scripts/ci/foreign_anr.py" "$1") || return 1
  for p in $pkgs; do echo "dismissing the 'isn't responding' dialog of $p"; adb shell am force-stop "$p" || true; done
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
  FOREIGN="$pkgs"; return 0
}
case "$SUITE" in
  app) exec bash "$ROOT/scripts/ci/emulator-suite.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  keyboard)
    APP_APK="$(pick app-debug.apk)"; TEST_APK="$(pick app-debug-androidTest.apk)"
    bash "$ROOT/scripts/ime/run-ime-replay.sh" "$APP_APK" "$TEST_APK" "$OUT"
    if foreign_anr "$OUT/logcat.txt"; then
      echo "=== keyboard replay: another app's dialog took the input ($FOREIGN) - the replay once more"
      mkdir -p "$OUT/attempt-1" && mv "$OUT"/instrument.txt "$OUT"/logcat*.txt "$OUT/attempt-1/" 2>/dev/null
      [ -d "$OUT/ime-report" ] && mv "$OUT/ime-report" "$OUT/attempt-1/"
      bash "$ROOT/scripts/ime/run-ime-replay.sh" "$APP_APK" "$TEST_APK" "$OUT"
      if foreign_anr "$OUT/logcat.txt"; then echo "xr-infra: keyboard replay lost twice to the 'isn't responding' dialog of $FOREIGN"; fi
    fi
    echo "=== the corpus's failing-at-baseline sequences in the shipped editor (EngineSpikeTest#l)"
    run_l() {
      adb shell am force-stop com.xrero.office || true
      ENGINE_ONLY=com.xrero.office.engine.EngineSpikeTest#l_keyboardRoundsThatFailWithoutTheLayerPassInTheShippedEditor \
        STRICT_SKIP=1 bash "$ROOT/scripts/engine/run-engine-tests.sh" "$APP_APK" "$TEST_APK" "$OUT/real-editor"
    }
    run_l; RC=$?
    if [ "$RC" -ne 0 ] && foreign_anr "$OUT/real-editor/logcat.txt"; then
      echo "=== shipped-editor rounds: another app's dialog took the input ($FOREIGN) - the rounds once more"
      mv "$OUT/real-editor" "$OUT/real-editor-attempt-1"
      run_l; RC=$?
      if [ "$RC" -ne 0 ] && foreign_anr "$OUT/real-editor/logcat.txt"; then
        echo "xr-infra: shipped-editor keyboard rounds lost twice to the 'isn't responding' dialog of $FOREIGN"
      fi
    fi
    exit "$RC" ;;
  clipboard)
    XR_UI_SUITE=0 XR_ENGINE_SUITES="gate typing clipboard" \
      exec bash "$ROOT/scripts/ci/emulator-suite.sh" "$(pick app-debug.apk)" "$(pick app-debug-androidTest.apk)" "$OUT" ;;
  ci-release) exec bash "$ROOT/scripts/ci/ci-release-suite.sh" "$(pick ci-release.apks)" "$(pick app-ciRelease-androidTest.apk)" "$(pick bundletool.jar)" "$OUT" ;;
  *) echo "unknown suite $SUITE"; exit 2 ;;
esac
