#!/bin/bash
# run-claims.sh <profile> <classes> <out dir>
# The claim controls (qa-tests ClaimSteps, instrumentation argument xr_claims=1) on the emulator that is running now
# (started by the claims job of .github/workflows/qa-gates-selftest.yml as the profile's AVD):
#   1. the fixtures (qa-tests/fixtures + the store sample documents) pushed to /data/local/tmp/xr-qa;
#   2. :qa-tests:connectedDebugAndroidTest with only <classes> (Class#method,...); the APKs stay installed, so
#   3. the evidence the tests kept (<app external files>/qa: screenshots, notes, saved documents + host.jsonl) is
#      pulled to <out dir>/qa-device and checked on the host (tools/qa/claims_host_check.py -> <out dir>/evidence.jsonl).
# Exit status = the test run's.
set -u
PROFILE="$1"; CLASSES="$2"; OUT="$3"
PKG=com.xrero.office
mkdir -p "$OUT"
adb shell mkdir -p /data/local/tmp/xr-qa
for f in qa-tests/fixtures/* store/shots/samples/*; do adb push "$f" /data/local/tmp/xr-qa/ >/dev/null; done
adb shell ls -l /data/local/tmp/xr-qa
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
# the one-time "viewing full screen" notice of immersive mode would sit over the slide show
adb shell settings put secure immersive_mode_confirmations confirmed || true
adb logcat -c || true
bash scripts/ui/gradle-retry.sh --no-daemon --stacktrace :qa-tests:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=$CLASSES" \
  -Pandroid.testInstrumentationRunnerArguments.xr_claims=1 \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
RC=$?
echo "connectedDebugAndroidTest exit $RC"
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
adb pull "/sdcard/Android/data/$PKG/files/qa" "$OUT/qa-device" >/dev/null 2>&1 || echo "no qa folder on the device"
python3 tools/qa/claims_host_check.py --qa "$OUT/qa-device" --profile "$PROFILE" --out "$OUT/evidence.jsonl" || true
touch "$OUT/evidence.jsonl"
exit $RC
