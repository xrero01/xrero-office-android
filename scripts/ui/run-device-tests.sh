#!/bin/bash
# run-device-tests.sh <app-debug.apk> <app-debug-androidTest.apk> <out dir>
# The UI instrumented tests (app/src/androidTest/.../ui) on the running emulator: install, run, keep the output,
# logcat and the screenshots the tests took. Fails when any test fails (am instrument itself always exits 0).
set -uo pipefail
APK="$1"; TEST="$2"; OUT="$3"
mkdir -p "$OUT"
adb install -r -t "$APK" || exit 1
adb install -r -t "$TEST" || exit 1
adb logcat -c || true
adb shell am instrument -w -e package com.xrero.office.ui \
  com.xrero.office.test/androidx.test.runner.AndroidJUnitRunner > "$OUT/instrument.txt" 2>&1
adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true
adb pull /sdcard/Android/data/com.xrero.office/files/xr-shots "$OUT/" > /dev/null 2>&1 || true
tail -60 "$OUT/instrument.txt"
if grep -q "^OK (" "$OUT/instrument.txt" && ! grep -q "FAILURES!!!" "$OUT/instrument.txt"; then
  echo "UI instrumented tests: PASS"
  exit 0
fi
echo "UI instrumented tests: FAIL"
exit 1
