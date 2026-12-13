#!/bin/bash
# run-ime-replay.sh <app apk> <androidTest apk> <out dir>
# Runs the keyboard corpus replay (ImeInstrumentation) on the connected emulator and pulls its report.
# Env: IME_MODES (default baseline,fix), IME_IDS (optional comma list of sequence ids), IME_DELAY (optional ms).
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
mkdir -p "$OUT"
adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m2 -E 'versionName' | sed 's/^ */webview: /' | tee "$OUT/webview.txt"
adb shell dumpsys package com.android.webview 2>/dev/null | grep -m2 -E 'versionName' | sed 's/^ */webview (aosp): /' | tee -a "$OUT/webview.txt"
adb shell getprop ro.build.version.sdk | sed 's/^/sdk: /' | tee -a "$OUT/webview.txt"
adb shell df -h /data | tee -a "$OUT/webview.txt"
echo "installing $(du -h "$APP" | cut -f1) app + test APKs"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
# the system lists a newly installed keyboard a little later; run 47584752061 (API 33) started before it did and
# "ime enable" found nothing ("the test keyboard never connected to the control field")
for i in $(seq 1 30); do
  adb shell ime list -a -s | grep -q 'com.xrero.office.test/' && break
  sleep 2
done
adb shell ime list -a -s | tee "$OUT/ime-list.txt"
# another app's "isn't responding" dialog would take the replay's injected touches (main push run 49145293818, API 33:
# the launcher's, from 18:30:10): the system ends a hung app instead of asking, and a dialog already up is closed
adb shell settings put global hide_error_dialogs 1 || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
adb logcat -c || true
ARGS=(-e modes "${IME_MODES:-baseline,fix}")
[ -n "${IME_IDS:-}" ] && ARGS+=(-e ids "$IME_IDS")
[ -n "${IME_DELAY:-}" ] && ARGS+=(-e delay "$IME_DELAY")
timeout 4800 adb shell am instrument -w -r "${ARGS[@]}" com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation \
  | tee "$OUT/instrument.txt"
REMOTE=/sdcard/Android/data/com.xrero.office/files/ime-report
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as com.xrero.office sh -c "cd /sdcard/Android/data/com.xrero.office/files && tar cf - ime-report" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E 'XrImeReplay|XrReplayIme|XrImeHarness|chromium|AndroidRuntime' "$OUT/logcat.txt" > "$OUT/logcat-ime.txt" || true
ls -la "$OUT" "$OUT/ime-report" 2>/dev/null || true
exit 0
