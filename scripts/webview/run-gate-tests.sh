#!/bin/bash
# run-gate-tests.sh <app apk> <androidTest apk> <out dir> <expect: blocked|ready|measure>
# The WebView gate on the connected emulator (.github/workflows/webview-gate.yml):
#   1. WebViewGateDisableTest - in its OWN instrumentation process first (nothing has loaded the WebView yet): the
#      real provider turned off and on again under the gate screen;
#   2. WebViewGateDeviceTest  - this image's own WebView decides (-e xrExpect <expect>), then the scripted lifecycle
#      cases (update while away / while the screen is open, no WebView, Arabic).
# Pulls the screenshots + results-api<N>.json. Exit 1 when a run fails, crashes or ran no test.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"; EXPECT="$4"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
PROVIDER=$(adb shell dumpsys webviewupdate 2>/dev/null | tr -d '\r' | grep -m1 "Current WebView package")
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "webview provider: $PROVIDER"
  for p in com.google.android.webview com.android.webview com.android.chrome; do
    adb shell dumpsys package $p 2>/dev/null | grep -m2 -E "versionName|enabled=" | tr -d '\r' | sed "s/^ */$p /"
  done
} | tee "$OUT/device.txt"

adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb logcat -c || true

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  timeout 1800 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: 0$/{print "  passed  " t; r=""}
       /^INSTRUMENTATION_STATUS_CODE: 1$/{r=""}' "$OUT/instrument-$name.txt" | cut -c1-400 | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
}

run disable -e class com.xrero.office.webview.WebViewGateDisableTest
# whatever happened above: every WebView provider of the image is on again before the next run
for p in com.google.android.webview com.android.webview; do adb shell pm enable $p >/dev/null 2>&1 || true; done
adb shell dumpsys webviewupdate | tr -d '\r' | grep -m1 "Current WebView package" | sed 's/^ */after the disable run: /' \
  | tee -a "$OUT/device.txt"
adb shell am force-stop $PKG
run device -e class com.xrero.office.webview.WebViewGateDeviceTest -e xrExpect "$EXPECT"

# the evidence is in the app's internal files (GateKit.out; adb cannot read /sdcard/Android/data on every image):
# a debuggable app, so run-as can read it
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
adb exec-out run-as $PKG tar cf - -C files webview-gate > "$OUT/webview-gate.tar" 2>/dev/null || true
if tar xf "$OUT/webview-gate.tar" -C "$OUT" 2>/dev/null; then
  rm -f "$OUT/webview-gate.tar"
else
  echo "could not copy the evidence out of the app: $(head -c 200 "$OUT/webview-gate.tar" 2>/dev/null)"; BAD=1
fi
[ -s "$OUT/webview-gate/results-api$SDK.json" ] || { echo "no results-api$SDK.json"; BAD=1; }
# a skipped disable test, or a screen read after the system had turned the WebView back on (API 36 does it by itself
# 0.2-2.5 s after pm disable-user), is still a passing job: say what was NOT checked, so a green job is never read as
# "no editor while the WebView is off" when that was not looked at (never changes the exit code)
python3 - "$OUT/webview-gate/results-api$SDK.json" "$OUT/instrument-disable.txt" "$SDK" <<'PY' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}" || true
import json, sys
res, inst, sdk = sys.argv[1:4]
try:
    d = json.load(open(res, encoding='utf-8')).get('disable', {})
except Exception:
    d = {}
try:
    skipped = 'INSTRUMENTATION_STATUS_CODE: -4' in open(inst, encoding='utf-8', errors='replace').read()
except OSError:
    skipped = False
notes = []
if skipped:
    notes.append('WebViewGateDisableTest was SKIPPED (%s)' % (d.get('afterOn') or 'see instrument-disable.txt'))
elif d.get('packageManagerAtScreen') == 'enabled':
    notes.append("the system had turned the WebView back on before the screen was read: 'no editor while the WebView "
                 "is off' was not checked on screen (gate verdict while off: %s)" % d.get('statusWhileOff', '?'))
for n in notes:
    print('NOT VERIFIED on API %s: %s' % (sdk, n))
PY
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrWebViewGate|WebViewFactory|AndroidRuntime|webviewupdate|WebViewUpdate" "$OUT/logcat.txt" > "$OUT/logcat-gate.txt" || true
ls -la "$OUT" "$OUT/webview-gate" 2>/dev/null | head -60
exit $BAD
