#!/bin/bash
# ci-release-suite.sh <apk set (.apks)> <ciRelease androidTest APK> <bundletool.jar> <out dir>
# The R8 build on an emulator (main's build.yml, review finding "release build"): the ciRelease bundle (the release's
# R8 code + resource shrinking and the editors asset pack, debug-signed, with the test session) installed the way Play
# installs it - bundletool build-apks --local-testing (apk job) + install-apks here - then the instrumented tests built
# against it (-Pxr.testBuildType=ciRelease): the WebView gate, a cold Word and a cold PDF open, one typing-safety round
# (English blank, the test keyboard). Exit 1 when a run failed, crashed or ran no test.
set -uo pipefail
APKS="$1"; TEST="$2"; BT="$3"; OUT="$4"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# the ciRelease build type's own application id (applicationIdSuffix ".ci"); its test APK is $PKG.test
PKG=com.xrero.office.ci
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
IME=$PKG.test/com.xrero.office.engine.ScriptIme
mkdir -p "$OUT"
device_ready() {
  adb wait-for-device
  local i
  for i in $(seq 1 90); do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] \
       && adb shell service check activity 2>/dev/null | grep -q ': found' \
       && adb shell pm path android 2>/dev/null | grep -q '^package:'; then break; fi
    sleep 2
  done
  adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
}
device_ready
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')" | tee "$OUT/device.txt"
echo "installing the ciRelease APK set ($(du -h "$APKS" | cut -f1)) with bundletool"
java -jar "$BT" install-apks --apks="$APKS" --adb="$(command -v adb)" 2>&1 | tee "$OUT/install-apks.txt"
[ "${PIPESTATUS[0]}" = "0" ] || { echo "install-apks failed"; exit 1; }
adb shell pm path $PKG | tee "$OUT/installed-splits.txt"
adb shell dumpsys package $PKG | grep -m3 -E 'versionName|flags=' | tee -a "$OUT/installed-splits.txt"
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb shell rm -rf /data/local/tmp/xr-fixtures
adb shell mkdir -p /data/local/tmp/xr-fixtures
for f in "$ROOT"/tests/*.docx "$ROOT"/tests/*.pdf; do adb push "$f" /data/local/tmp/xr-fixtures/ >/dev/null; done
adb shell chmod 644 '/data/local/tmp/xr-fixtures/*'
for i in $(seq 1 30); do
  if adb shell ime list -a -s 2>/dev/null | tr -d '\r' | grep -qx "$IME"; then adb shell ime enable "$IME"; break; fi
  sleep 2
done
adb logcat -c || true

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  device_ready
  adb shell am force-stop $PKG || true
  timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: (0|1)$/{r=""}' "$OUT/instrument-$name.txt" | cut -c1-600 | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
  # a skipped test is not a pass on the R8 build: the editor must run on this emulator's WebView
  if grep -qE "^INSTRUMENTATION_STATUS_CODE: -4" "$OUT/instrument-$name.txt"; then echo "   (skipped: counted as a failure here)"; BAD=1; fi
}

run gate -e class com.xrero.office.engine.WebViewGateTest
run cold-word -e class com.xrero.office.engine.ColdOpenTest#word
run cold-pdf -e class com.xrero.office.engine.ColdOpenTest#pdf
run typing -e class com.xrero.office.engine.EngineSpikeTest#b_typingSafetyEnglishBlank -e rounds 1

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
grep -E "FATAL EXCEPTION|ClassNotFoundException|NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError" -A4 "$OUT/logcat.txt" | head -60 || true
ls -la "$OUT" "$OUT/engine-out" 2>/dev/null | head -60
exit $BAD
