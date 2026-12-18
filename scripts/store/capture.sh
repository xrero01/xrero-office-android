#!/bin/bash
# capture.sh <device: phone|tablet7|tablet10> <apks dir> <out dir>
# The raw Play store screenshots of ONE device (store-shots.yml, inside android-emulator-runner): the ciRelease APK set
# (the release build type: R8 + resource shrinking + the release keep rules and the CI keeps, debug-signed, with the CI
# test session; application id com.xrero.office.ci) installed the way Play installs it (bundletool install-apks), the
# demo documents of store/shots/samples pushed to /data/local/tmp/xr-store, then StoreShotsTest once per screen and
# interface language (each method a cold `am instrument`; app data cleared between the two languages, so each
# language's Recent list holds its own files only).
# Status bar: System UI demo mode (full signal and battery, no notifications, the clock = the device's time), the
# Dubai time zone, gesture navigation. Display: phone = the emulator's own; tablet7 = 1200 x 1920 at 320 dpi
# (a 7-inch tablet); tablet10 = the Pixel Tablet's own 2560 x 1600 at 320 dpi.
# Output: <out>/raw/<lang>/<screen id>.png (the raws), <out>/diag/<lang>/ (step screenshots, notes, logs).
# Exit 1 when a screen of either language has no raw.
set -uo pipefail
DEVICE="$1"; APKS="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office.ci
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
IME=$PKG.test/com.xrero.office.engine.ScriptIme
CLASS=com.xrero.office.store.StoreShotsTest
METHODS="s1_document s2_spreadsheet s3_presentation s4_pdf_forms s5_templates s6_dark_home"
IDS="01-arabic-document 02-spreadsheet 03-presentation 04-pdf-forms 05-templates 06-dark-home"
REMOTE=/sdcard/Android/data/$PKG/files/store-shots
mkdir -p "$OUT/raw" "$OUT/diag"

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

demo() {   # System UI demo mode: a clean status bar
  adb shell settings put global sysui_demo_allowed 1
  local hhmm; hhmm=$(adb shell date +%H%M | tr -d '\r')
  adb shell am broadcast -a com.android.systemui.demo -e command enter >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm "$hhmm" >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false -e powersave false >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e fully true >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 -e fully true >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false >/dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command status -e volume hide -e bluetooth hide -e location hide -e alarm hide -e mute hide -e speakerphone hide >/dev/null
  echo "demo mode on, clock $hhmm"
}

device_ready
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
case "$DEVICE" in
  tablet7) adb shell wm size 1200x1920; adb shell wm density 320 ;;
  tablet10|phone) ;;
  *) echo "unknown device $DEVICE"; exit 2 ;;
esac
sleep 3
# the Dubai time zone (the Recent rows show their time) and gesture navigation (a thin handle, no three buttons)
adb shell cmd alarm set-timezone Asia/Dubai >/dev/null 2>&1 || adb shell service call alarm 3 s16 Asia/Dubai >/dev/null 2>&1 || true
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null 2>&1 || true
adb shell settings put secure show_ime_with_hard_keyboard 1 >/dev/null 2>&1 || true
sleep 3
{
  echo "device $DEVICE: $(adb shell getprop ro.product.model | tr -d '\r') API $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  adb shell wm size; adb shell wm density
  echo "time zone $(adb shell getprop persist.sys.timezone | tr -d '\r'), now $(adb shell date | tr -d '\r')"
  echo "WebView: $(adb shell dumpsys webviewupdate 2>/dev/null | grep -m1 -E 'Current WebView package' | tr -d '\r')"
} | tee "$OUT/device.txt"

echo "installing the ciRelease APK set with bundletool"
java -jar "$APKS/bundletool.jar" install-apks --apks="$APKS/ci-release.apks" --adb="$(command -v adb)" 2>&1 | tail -3
adb shell pm path $PKG >/dev/null || { echo "install-apks failed"; exit 1; }
adb install -r -t "$APKS/app-ciRelease-androidTest.apk" >/dev/null || { echo "test APK install failed"; exit 1; }
adb shell dumpsys package $PKG | grep -m2 -E 'versionName|versionCode' | tee -a "$OUT/device.txt"

adb shell rm -rf /data/local/tmp/xr-store
adb shell mkdir -p /data/local/tmp/xr-store
for f in "$ROOT"/store/shots/samples/*; do adb push "$f" /data/local/tmp/xr-store/ >/dev/null; done
adb shell chmod 644 '/data/local/tmp/xr-store/*'
adb shell ls -la /data/local/tmp/xr-store | tee -a "$OUT/device.txt"

BAD=0
for LANG in en ar; do
  echo "==== $DEVICE / $LANG"
  adb shell am force-stop $PKG
  adb shell pm clear $PKG >/dev/null
  adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  adb shell cmd locale set-app-locales $PKG --locales "$LANG"
  adb shell cmd uimode night no >/dev/null
  for i in $(seq 1 30); do
    if adb shell ime list -a -s 2>/dev/null | tr -d '\r' | grep -qx "$IME"; then adb shell ime enable "$IME" >/dev/null; break; fi
    sleep 2
  done
  adb shell ime reset >/dev/null 2>&1 || true
  demo
  mkdir -p "$OUT/raw/$LANG" "$OUT/diag/$LANG"
  adb logcat -c || true
  for M in $METHODS; do
    device_ready
    # demo mode again before every screen: the clock follows the device's time, so it is never earlier than the
    # Recent rows' times on Home (review of run 50273816092: 2:23 in the bar, 2:25 on a row), and a System UI that
    # dropped demo mode gets it back (run 50341755195, tablet10 06: the emulator's own satellite + charging icons)
    demo >/dev/null
    echo "== $M ($LANG)"
    timeout 900 adb shell am instrument -w -r -e class "$CLASS#$M" -e xr_lang "$LANG" $RUNNER \
      > "$OUT/diag/$LANG/instrument-$M.txt" 2>&1
    grep -E "^(OK|FAILURES|Tests run)|INSTRUMENTATION_FAILED|Process crashed|shortMsg" "$OUT/diag/$LANG/instrument-$M.txt" | head -5
    awk '/^INSTRUMENTATION_STATUS: stack=/{print "  " substr($0, 31)}' "$OUT/diag/$LANG/instrument-$M.txt" | head -3 | cut -c1-400
  done
  adb shell cmd uimode night no >/dev/null
  adb pull "$REMOTE/." "$OUT/diag/$LANG/pulled" >/dev/null 2>&1 || true
  adb pull "/sdcard/Android/data/$PKG/files/engine-out/." "$OUT/diag/$LANG/engine-out" >/dev/null 2>&1 || true
  adb logcat -d -v time > "$OUT/diag/$LANG/logcat.txt" 2>/dev/null || true
  for ID in $IDS; do
    if [ -f "$OUT/diag/$LANG/pulled/$ID.png" ]; then
      mv "$OUT/diag/$LANG/pulled/$ID.png" "$OUT/raw/$LANG/$ID.png"
    else
      echo "::warning::$DEVICE/$LANG/$ID.png: no raw"; BAD=1
    fi
  done
done
adb shell am broadcast -a com.android.systemui.demo -e command exit >/dev/null 2>&1 || true
ls -la "$OUT/raw"/*
exit $BAD
