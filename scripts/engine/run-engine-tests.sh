#!/bin/bash
# run-engine-tests.sh <app apk> <androidTest apk> <out dir>
# The M1 engine spike on the connected emulator (.github/workflows/engine.yml):
#   1. WebViewGateTest            - the editor runs, or (old WebView) the "Update Android System WebView" screen shows
#   2. ColdOpenTest#word|cell|slide|pdf - each in its OWN `am instrument` call: a cold app process + renderer each
#   3. EngineSpikeTest            - fixtures + blanks open/save, typing-safety EN/AR through the test keyboard,
#                                   ArrayBuffer vs base64 saves, renderer kill -> recovery -> too large, ON_STOP save
#   4. LifecycleTest              - the save starts at top-resumed lost / ON_PAUSE, survives the activity being
#                                   re-created or finished under it, composing word, typing through rotate / fold
#   5. LifecycleKillTest          - the process ended 1 s after Home (two runs): the file and the reopened editor
# then pulls engine-out/ (saved documents, editor logs, numbers, screenshots) for scripts/engine/check_engine.py.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all. When the EMULATOR's own
# system process crashes ("System has crashed"), that run is repeated once and the repeat is listed in retries.txt.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
# the emulator is up: booted, the activity and package services answer, screen awake and unlocked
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
# the test keyboard is enabled (right after the install the system may not list the new input method yet)
ime_ready() {
  local i
  for i in $(seq 1 30); do
    if adb shell ime list -a -s 2>/dev/null | tr -d '\r' | grep -qx "$IME"; then
      adb shell ime enable "$IME" && return 0
    fi
    sleep 2
  done
  echo "test keyboard $IME not listed by the system after 60 s"
  return 1
}
IME=$PKG.test/com.xrero.office.engine.ScriptIme
device_ready
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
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
ime_ready || true
adb shell ime list -s | tee "$OUT/ime-list.txt"
adb logcat -c || true

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  device_ready
  timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  # the emulator's own system process crashed under the run (not a test result): once more, and said in the report
  if grep -qE "INSTRUMENTATION_ABORTED: System has crashed|Failure calling service activity" "$OUT/instrument-$name.txt"; then
    mv "$OUT/instrument-$name.txt" "$OUT/instrument-$name.system-crash.txt"
    echo "   EMULATOR SYSTEM CRASH during '$name' ($(grep -m1 -oE 'INSTRUMENTATION_ABORTED: System has crashed|Failure calling service activity' "$OUT/instrument-$name.system-crash.txt")): waiting for the emulator, then '$name' once more (first output: instrument-$name.system-crash.txt)" | tee -a "$OUT/retries.txt"
    device_ready
    ime_ready || true
    adb shell am force-stop $PKG || true
    timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  fi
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
# lifecycle (F-002 / F-011): Home / Overview / re-created / finishing while a save runs, a composing word, typing
# while the screen rotates and folds
adb shell am force-stop $PKG
run lifecycle -e class com.xrero.office.engine.LifecycleTest
# F-002 "kill 1 s after Home", end to end: phase 1 returns 1 s after Home and the end of the instrumentation ends the
# app process (force-stopped once more here, in case); phase 2 is a new process that reads the file and reopens it
adb shell am force-stop $PKG
run kill-1s -e class com.xrero.office.engine.LifecycleKillTest#a_typeThenHomeThenTheProcessEnds
adb shell am force-stop $PKG
adb shell pidof $PKG || echo "   app process ended after phase 1"
run kill-1s-after -e class com.xrero.office.engine.LifecycleKillTest#b_afterTheProcessEndedTheTextIsBack

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
ls -la "$OUT" "$OUT/engine-out" 2>/dev/null | head -80
exit $BAD
