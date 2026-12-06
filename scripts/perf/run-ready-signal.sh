#!/bin/bash
# run-ready-signal.sh <out dir> <label> <app apk> <androidTest apk> [<label> <app apk> <androidTest apk> ...]
# F-017 (fix/perf): ReadySignalTest on the connected emulator for each build given, one after the other, each from a
# clean install (.github/workflows/perf-fix.yml: "pre-fix" = the commit before fix(F-017), "head" = the branch).
# Documents: tests/*.docx + scripts/perf/fixtures/ar_reading_50p.docx + a 200-page one generated here (make_arabic_50p.py).
# Writes <out>/<label>/ (instrument output, engine-out/ results + screenshots, logcat) and <out>/<label>/verdict.txt
# (PASS / FAIL). Exit 1 when the LAST build given fails (the branch under test); the others are reported only.
set -uo pipefail
OUT="$1"; shift
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
FIX=/data/local/tmp/xr-fixtures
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
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "cpus: $(adb shell nproc | tr -d '\r')"
} | tee "$OUT/device.txt"

python3 "$ROOT/scripts/perf/make_arabic_50p.py" --pages 200 --out "$OUT/ar_reading_200p.docx"
adb shell rm -rf $FIX
adb shell mkdir -p $FIX
for f in "$ROOT"/tests/*.docx "$ROOT/scripts/perf/fixtures/ar_reading_50p.docx" "$OUT/ar_reading_200p.docx"; do
  adb push "$f" $FIX/ >/dev/null
done
adb shell chmod 644 "$FIX/*"
adb shell ls -l $FIX

LAST=1
while [ $# -ge 3 ]; do
  LABEL="$1"; APP="$2"; TEST="$3"; shift 3
  D="$OUT/$LABEL"
  mkdir -p "$D"
  echo "== $LABEL: $(basename "$APP") + $(basename "$TEST")"
  adb uninstall $PKG.test >/dev/null 2>&1 || true
  adb uninstall $PKG >/dev/null 2>&1 || true
  adb install -r -t "$APP" || { echo "app install failed"; echo FAIL > "$D/verdict.txt"; LAST=1; continue; }
  adb install -r -t "$TEST" || { echo "test APK install failed"; echo FAIL > "$D/verdict.txt"; LAST=1; continue; }
  adb logcat -c || true
  device_ready
  timeout 1800 adb shell am instrument -w -r -e class com.xrero.office.engine.ReadySignalTest $RUNNER \
    > "$D/instrument.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$D/instrument.txt" | head -20
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: (0|1)$/{r=""}' "$D/instrument.txt" | cut -c1-600 | head -20
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$D/instrument.txt" \
     || ! grep -qE "^OK \(" "$D/instrument.txt"; then
    echo FAIL > "$D/verdict.txt"; LAST=1
  else
    echo PASS > "$D/verdict.txt"; LAST=0
  fi
  REMOTE=/sdcard/Android/data/$PKG/files/engine-out
  adb pull "$REMOTE" "$D/" >/dev/null 2>&1 || \
    adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$D" || true
  adb logcat -d -v time > "$D/logcat.txt" 2>/dev/null || true
  grep -E "XrEditor|XrEngineTest|AndroidRuntime" "$D/logcat.txt" > "$D/logcat-editor.txt" || true
  echo "   $LABEL: $(cat "$D/verdict.txt")"
done
exit $LAST
