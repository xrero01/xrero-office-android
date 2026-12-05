#!/usr/bin/env bash
# feat/files instrumented tests on a running emulator (called by .github/workflows/files.yml inside
# reactivecircus/android-emulator-runner, one line, because the runner executes each script line on its own).
#
#  1. installs the :files test APK and the :files-fixtures app ("another app" that hands documents over);
#  2. runs every test class except the reboot pair, then PersistedPermissionPhaseATest alone (it writes a marker);
#  3. waits for the system to write persisted URI grants to disk, reboots the emulator, waits for boot;
#  4. runs PersistedPermissionPhaseBTest with -e xrRequireReboot true (it checks the boot count went up).
# Not gradle connectedAndroidTest: that uninstalls the APKs at the end, and with them every grant.
set -uo pipefail

OUT=${OUT:-out/files-device}
mkdir -p "$OUT"
TEST_APK=files/build/outputs/apk/androidTest/debug/files-debug-androidTest.apk
FIX_APK=files-fixtures/build/outputs/apk/debug/files-fixtures-debug.apk
PKG=com.xrero.office.files.test
RUNNER=$PKG/androidx.test.runner.AndroidJUnitRunner

wait_boot() {
  adb wait-for-device
  for _ in $(seq 1 150); do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then return 0; fi
    sleep 2
  done
  return 1
}

instrument() {
  local name=$1
  shift
  adb shell am instrument -w -r "$@" "$RUNNER" > "$OUT/$name.txt" 2>&1
  # the readable summary of the raw output
  grep -E "INSTRUMENTATION_STATUS: (class|test)=|INSTRUMENTATION_STATUS_CODE: -[234]|^OK \(|FAILURES!!!|Tests run:|INSTRUMENTATION_FAILED|Process crashed" "$OUT/$name.txt" | tail -n 400
  grep -q "^OK (" "$OUT/$name.txt" && ! grep -q "FAILURES!!!\|INSTRUMENTATION_FAILED\|Process crashed" "$OUT/$name.txt"
}

wait_boot || { echo "emulator not booted"; exit 1; }
adb shell getprop ro.build.version.sdk
adb install -r -t "$FIX_APK" || exit 1
adb install -r -t "$TEST_APK" || exit 1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
echo "boot count before: $(adb shell settings get global boot_count | tr -d '\r')"

adb logcat -c
# every class but the reboot pair first: their clean-slate steps release grants phase A must keep
instrument suite -e notClass com.xrero.office.files.PersistedPermissionPhaseATest,com.xrero.office.files.PersistedPermissionPhaseBTest
S=$?
adb logcat -d > "$OUT/logcat-suite.txt"
echo "suite rc=$S"

adb logcat -c
instrument phase-a -e class com.xrero.office.files.PersistedPermissionPhaseATest
A=$?
adb logcat -d > "$OUT/logcat-phase-a.txt"
echo "phase A rc=$A"

# persisted URI grants reach /data/system/urigrants.xml about 10 s after they change
sleep 20
adb shell sync
adb reboot
sleep 5
if ! wait_boot; then
  echo "the emulator did not come back after the reboot"
  exit 1
fi
sleep 15
echo "boot count after: $(adb shell settings get global boot_count | tr -d '\r')"

adb logcat -c
instrument phase-b -e class com.xrero.office.files.PersistedPermissionPhaseBTest -e xrRequireReboot true
B=$?
adb logcat -d > "$OUT/logcat-phase-b.txt"
echo "phase B rc=$B"

[ "$S" -eq 0 ] && [ "$A" -eq 0 ] && [ "$B" -eq 0 ]
