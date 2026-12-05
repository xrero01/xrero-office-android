#!/bin/bash
# run-engine-tests.sh <app apk> <androidTest apk> <out dir>
# The M1 engine spike on the connected emulator (.github/workflows/engine.yml):
#   1. WebViewGateTest            - the editor runs, or (old WebView) the "Update Android System WebView" screen shows
#   2. ColdOpenTest#word|cell|slide|pdf - each in its OWN `am instrument` call: a cold app process + renderer each
#   3. EngineSpikeTest            - fixtures + blanks open/save, typing-safety EN/AR through the test keyboard,
#                                   ArrayBuffer vs base64 saves, renderer kill -> recovery -> too large, ON_STOP save
# then pulls engine-out/ (saved documents, editor logs, numbers, screenshots) for scripts/engine/check_engine.py.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "webview provider: $(adb shell cmd webviewupdate getCurrentWebViewPackage 2>/dev/null | tr -d '\r')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  adb shell dumpsys package com.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.android.webview /'
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
} | tee "$OUT/device.txt"

echo "installing $(du -h "$APP" | cut -f1) app + $(du -h "$TEST" | cut -f1) test APK"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb shell rm -rf /data/local/tmp/xr-fixtures
adb shell mkdir -p /data/local/tmp/xr-fixtures
for f in "$ROOT"/tests/*.docx "$ROOT"/tests/*.pdf; do adb push "$f" /data/local/tmp/xr-fixtures/ >/dev/null; done
adb shell chmod 644 '/data/local/tmp/xr-fixtures/*'
adb shell ls -l /data/local/tmp/xr-fixtures
adb shell ime enable $PKG.test/com.xrero.office.engine.ScriptIme || true
adb shell ime list -s | tee "$OUT/ime-list.txt"
adb logcat -c || true

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  # per test: FAILED (status -2) or SKIPPED (-4: an assumption, the WebView cannot run the editor) + the reason
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: (0|1)$/{r=""}' "$OUT/instrument-$name.txt" | cut -c1-400 | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
}

run gate -e class com.xrero.office.engine.WebViewGateTest
for k in word cell slide pdf; do
  adb shell am force-stop $PKG
  run cold-$k -e class com.xrero.office.engine.ColdOpenTest#$k
done
adb shell am force-stop $PKG
run spike -e class com.xrero.office.engine.EngineSpikeTest

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
ls -la "$OUT" "$OUT/engine-out" 2>/dev/null | head -80
exit $BAD
