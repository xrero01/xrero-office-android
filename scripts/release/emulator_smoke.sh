#!/bin/bash
# emulator_smoke.sh <universal.apk> [log dir] - release-build start-up smoke (run inside android-emulator-runner).
# Installs the R8-shrunk release build (signed with the CI job's throw-away key, never published), launches it from
# the launcher and fails when it crashes or is not running 20 s later. Writes logcat to <log dir>/logcat.txt.
set -uo pipefail
APK="$1"; LOG="${2:-smoke}"
PKG=com.xrero.office
mkdir -p "$LOG"
adb install -r "$APK" || { echo "::error::adb install failed"; exit 1; }
adb logcat -c
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null
sleep 20
adb logcat -d > "$LOG/logcat.txt"
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
echo "pid of $PKG: ${PID:-none}"
adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -3
if grep -E "FATAL EXCEPTION|Process: $PKG" "$LOG/logcat.txt" | grep -q .; then
  grep -E -A 30 "FATAL EXCEPTION" "$LOG/logcat.txt" | head -60
  echo "::error::the release build crashed at start (see logcat artifact)"
  exit 1
fi
if [ -z "$PID" ]; then
  echo "::error::$PKG is not running 20 s after launch"
  exit 1
fi
echo "SMOKE: PASS (release build installed, launched, running, no crash)"
