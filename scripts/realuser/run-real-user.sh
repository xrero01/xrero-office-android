#!/bin/bash
# run-real-user.sh <app apk> <androidTest apk> <fixtures dir> <out dir>
# The Tier-3 real-user flow on the connected emulator (.github/workflows/real-user.yml):
#   1. the documents go where a user's downloads go: adb push to /sdcard/Download (+ a media scan), the 200-page
#      report a second time as report-60s.docx for the 60-second flow; then MediaProvider's boot scan must be over
#      (its end reloads the Files app's listing and drops a selection: A2.2)
#   2. RealUserFlowTest, one `am instrument` per test (a cold app process each):
#        a  Open with from the system Files app (docx, xlsx, pptx) + Home's Recent
#        b  the 200-page flow (open, scroll every page, find, edit p.50, bold p.75, table p.100, save, Back, reopen)
#        c  the 60-second flow (open, read, fix a typo, bold, save, share)
#        d  the 30-sheet workbook     e  the 60-slide deck
#   3. pulls realuser-out/ (step tables, screenshots, saved files, gfxinfo, editor logs) + logcat
# Exit 1 when any test failed or crashed (each test fails when one of its steps did).
set -uo pipefail
APP="$1"; TEST="$2"; FX="$3"; OUT="$4"
GPU="${XR_EMULATOR_GPU:-swiftshader_indirect}"   # the emulator's -gpu mode (software: jank is reported, not judged)
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
# MediaProvider's log from boot on (a background logcat): the tests wait for its boot scan below
adb logcat -v time -s MediaProvider:I > "$OUT/mediaprovider.txt" 2>/dev/null &
MPLOG=$!
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell settings put system screen_off_timeout 1800000 || true
adb shell svc power stayon true || true
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "webview provider: $(adb shell cmd webviewupdate getCurrentWebViewPackage 2>/dev/null | tr -d '\r')"
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "files app: $(adb shell cmd package resolve-activity --brief -c android.intent.category.APP_FILES -a android.intent.action.MAIN 2>/dev/null | tail -1 | tr -d '\r')"
} | tee "$OUT/device.txt"

echo "installing $(du -h "$APP" | cut -f1) app + $(du -h "$TEST" | cut -f1) test APK"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }

# the documents in Downloads, as a browser or a mail app leaves them
for f in real-200p.docx real-30sheets.xlsx real-60slides.pptx; do
  adb push "$FX/$f" "/sdcard/Download/$f" > /dev/null || { echo "push $f failed"; exit 1; }
done
adb push "$FX/real-200p.docx" /sdcard/Download/report-60s.docx > /dev/null
for f in real-200p.docx report-60s.docx real-30sheets.xlsx real-60slides.pptx; do
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Download/$f" > /dev/null 2>&1 || true
done
sleep 3
adb shell ls -l /sdcard/Download | tee "$OUT/downloads.txt"
adb shell content query --uri content://media/external/file --projection _display_name:relative_path:_size \
  --where "_display_name LIKE 'real-%' OR _display_name LIKE 'report-%'" 2>&1 | tee "$OUT/mediastore.txt" || true

# calibration for the frame numbers: the same finger swipes on the system Settings list of this emulator
SIZE=$(adb shell wm size | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1)
SW=${SIZE%x*}; SH=${SIZE#*x}
adb shell am start -W -a android.settings.SETTINGS > /dev/null 2>&1 || true
sleep 3
adb shell dumpsys gfxinfo com.android.settings reset > /dev/null 2>&1 || true
for i in $(seq 1 10); do
  adb shell input swipe $((SW / 2)) $((SH * 3 / 4)) $((SW / 2)) $((SH * 7 / 20)) 300
  adb shell input swipe $((SW / 2)) $((SH * 7 / 20)) $((SW / 2)) $((SH * 3 / 4)) 300
done
adb shell "dumpsys gfxinfo com.android.settings > /data/local/tmp/xr-calib-gfx.txt" || true
adb shell cat /data/local/tmp/xr-calib-gfx.txt > "$OUT/calibration-gfxinfo-settings.txt" 2>/dev/null || true
grep -E "Total frames|Janky frames|50th|90th" "$OUT/calibration-gfxinfo-settings.txt" | head -4
adb shell input keyevent KEYCODE_HOME || true

# MediaProvider's boot-time scan of the shared storage: when it ends ("Scanned external_primary due to
# REASON_MOUNTED") the Files app reloads its Downloads listing, and a reload drops a selection. Real-user run
# 47776416885 (API 36 phone): the scan ended 0.35 s after A2.2's long-press (the internal scan before it took 85 s),
# the selection was gone and the menu had no "Open with". The tests start after that line (at most 300 s).
T0=$(date +%s)
until grep -q "Scanned external_primary due to REASON_MOUNTED" "$OUT/mediaprovider.txt" 2>/dev/null; do
  if [ $(( $(date +%s) - T0 )) -ge 300 ]; then
    echo "::warning title=real-user::MediaProvider's boot scan of external_primary not seen in 300 s: the Files app may reload its listing during the tests"
    break
  fi
  sleep 5
done
grep "due to REASON_MOUNTED" "$OUT/mediaprovider.txt" | head -4
echo "waited $(( $(date +%s) - T0 )) s for MediaProvider's boot scan"
kill "$MPLOG" 2>/dev/null || true

adb shell ime enable $PKG.test/com.xrero.office.engine.ScriptIme || true
adb shell ime list -s | tee "$OUT/ime-list.txt"
adb logcat -c || true

BAD=0
run() {
  local name="$1"
  adb shell am force-stop $PKG
  echo "== $name"
  timeout 3600 adb shell am instrument -w -r -e gpu "$GPU" -e class "com.xrero.office.realuser.RealUserFlowTest#$name" $RUNNER \
    > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -10
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: (0|1)$/{r=""}' "$OUT/instrument-$name.txt" | cut -c1-600 | head -20
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
}
run a_openWithFromTheFilesApp
run b_twoHundredPages
run c_sixtySecondFlow
run d_workbook30Sheets
run e_deck60Slides

REMOTE=/sdcard/Android/data/$PKG/files/realuser-out
adb pull "$REMOTE" "$OUT/" > /dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - realuser-out" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrRealUser|XrEditor|XrEngineTest|XrScriptIme|XR files|AndroidRuntime|chromium" "$OUT/logcat.txt" > "$OUT/logcat-realuser.txt" || true
ls -la "$OUT" "$OUT/realuser-out" 2>/dev/null | head -150
exit $BAD
