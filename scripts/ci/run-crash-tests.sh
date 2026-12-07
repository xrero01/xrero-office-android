#!/bin/bash
# run-crash-tests.sh <app-debug.apk> <app-debug-androidTest.apk> <out dir>
# F-029 on the running emulator (.github/workflows/crash.yml): CloseCrashTest, each method in its own `am instrument`
# (a process death in one does not hide the other), then scripts/ci/crash_guard.py over everything the emulator
# logged - logcat (main + crash buffer) and the system's dropbox (data_app_crash / data_app_native_crash /
# data_app_anr / SYSTEM_TOMBSTONE): any crash, native abort or ANR of com.xrero.office fails the run, whatever the
# tests reported. Exit 1 on a failed / crashed / missing test result or on any guard finding.
# A run the SYSTEM ended (the app killed because a Play services process it was bound to died during the image's
# first minutes - seen in the device matrix) is kept as instrument-<name>-envkill-1.txt and run once more.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
CLS=com.xrero.office.engine.CloseCrashTest
mkdir -p "$OUT"
log() { echo "[$(date +%H:%M:%S)] $*"; }

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true || true
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
# a Play image updates Play services in its first minutes, and the system kills the clients of a dying Play services
# process (the device matrix's "envkill"): let it settle first (SETTLE_S=0 on an image without Play, emulator-suite.sh)
log "letting the system settle (${SETTLE_S:-120} s)"
sleep "${SETTLE_S:-120}"
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "fingerprint: $(adb shell getprop ro.build.fingerprint | tr -d '\r')"
  echo "webview provider: $(adb shell cmd webviewupdate getCurrentWebViewPackage 2>/dev/null | tr -d '\r')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
} | tee "$OUT/device.txt"
# the editor needs WebView 105+ (WebViewSupport.MIN_MAJOR): below that CloseCrashTest skips itself, and that is not a
# failure (main's API 29 image has WebView 74); a skip where the editor can run is (unknown version = can run)
WV_MAJOR=$(grep -m1 -oE 'versionName=[0-9]+' "$OUT/device.txt" | cut -d= -f2)
WV_MAJOR=${WV_MAJOR:-999}

log "installing $(du -h "$APP" | cut -f1) app + $(du -h "$TEST" | cut -f1) test APK"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb logcat -c || true
adb logcat -G 16M >/dev/null 2>&1 || true

envkills() {  # the system killed the app because a Play services process it uses died (not the app's fault)
  adb logcat -d 2>/dev/null | grep -cE "Killing [0-9]+:$PKG/.*(depends on provider|in dying proc)" || true
}

BAD=0
run() {  # <name> <test method>
  local name="$1" method="$2" try before
  for try in 1 2; do
    log "== $name: $CLS#$method (try $try)"
    before=$(envkills)
    adb shell am force-stop $PKG || true
    timeout 1800 adb shell am instrument -w -r -e class "$CLS#$method" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
    echo "exit=$?" >> "$OUT/instrument-$name.txt"
    if grep -q "Process crashed" "$OUT/instrument-$name.txt" && [ "$(envkills)" -gt "$before" ]; then
      mv "$OUT/instrument-$name.txt" "$OUT/instrument-$name-envkill-$try.txt"
      log "$name: the SYSTEM killed the app (a Play services process it uses died): kept as evidence, run again"
      sleep 20
      continue
    fi
    break
  done
  grep -E "^(OK|FAILURES|Tests run)|INSTRUMENTATION_RESULT|Process crashed|shortMsg" "$OUT/instrument-$name.txt" | head -8
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}' "$OUT/instrument-$name.txt" | cut -c1-600 | head -10
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
  if grep -q "^OK (0 tests)" "$OUT/instrument-$name.txt" || grep -q "INSTRUMENTATION_STATUS_CODE: -4" "$OUT/instrument-$name.txt"; then
    if [ "$WV_MAJOR" -ge 105 ]; then
      echo "   SKIPPED although this WebView ($WV_MAJOR) runs the editor - not a pass"; BAD=1
    else
      echo "   SKIPPED: WebView $WV_MAJOR < 105, the editor cannot run on this image (not counted, not passed)"
    fi
  fi
}

run late a_whatThePageSendsAfterTheEditorClosedIsAnsweredNotThrown
run rounds b_closingWhileASaveIsOnItsWayNeverEndsTheProcess

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$OUT" || true
bash "$ROOT/scripts/ci/collect-crash-logs.sh" "$OUT"
python3 "$ROOT/scripts/ci/crash_guard.py" "$OUT" --title "App crash / ANR guard ($(basename "$OUT"))" \
  --md "$OUT/crash-guard.md" --json "$OUT/crash-guard.json" || BAD=1
grep -E "XrEngineTest|XrEditor: (save start|saved to|native save|editor closed|bridge)" "$OUT/logcat.txt" | tail -80 || true
exit $BAD
