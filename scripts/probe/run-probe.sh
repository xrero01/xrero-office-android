#!/bin/bash
# run-probe.sh <app apk> <androidTest apk> <out dir> - audit/web-probe on the connected emulator: WebProbeTest only.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
PKG=com.xrero.office
mkdir -p "$OUT"
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "abi: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
  echo "webview provider: $(adb shell cmd webviewupdate getCurrentWebViewPackage 2>/dev/null | tr -d '\r')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  adb shell dumpsys package com.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.android.webview /'
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
} | tee "$OUT/device.txt"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb logcat -c || true
timeout 2400 adb shell am instrument -w -r -e class com.xrero.office.probe.WebProbeTest \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner > "$OUT/instrument.txt" 2>&1
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrProbe|chromium|AndroidRuntime" "$OUT/logcat.txt" > "$OUT/logcat-probe.txt" || true
grep -o "XrProbe .*" "$OUT/instrument.txt" | sed 's/\n$//' > "$OUT/probe.txt" || true
cat "$OUT/probe.txt"
grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_FAILED)|Process crashed|shortMsg" "$OUT/instrument.txt" | head
grep -qE "^OK \(" "$OUT/instrument.txt"
