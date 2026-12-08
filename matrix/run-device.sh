#!/bin/bash
# run-device.sh <app apk> <matrix test apk> <out dir> <job id> <sub-cells> <kinds> <keyboard suite: true|false>
# Runs the matrix cells of ONE emulator (one API level x one device profile) inside reactivecircus/android-emulator-runner.
#   sub-cells: comma list of <lang>-<theme>-<font>, e.g. "en-light-1.0,ar-dark-1.0,en-dark-2.0,ar-light-2.0"
#   kinds:     comma list of editors, e.g. "word,cell,slide"
# Per sub-cell: clear the app's data (signed out, no files) -> MatrixSetup (phone language list, dark theme, font
# size, Gboard layouts) -> MatrixCellTest (wall, Home, New + type + bold + save + reopen per editor) -> for the
# font-1.0 sub-cells MatrixKeyboardTest (real Gboard typing cases) -> pull results, screenshots, logcat.
# Everything a cell produced is in <out>/<job>-<sub-cell>/. Never fails the step itself: verdicts come from the
# result files (matrix/summarize.py), so one broken cell does not hide the others.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"; JOB="$4"; SUBCELLS="$5"; KINDS="${6:-word,cell,slide}"; KB="${7:-true}"
PKG=com.xrero.office
RUNNER=com.xrero.office.matrix/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
log() { echo "[$(date +%H:%M:%S)] $*"; }

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
log "booted: $(adb shell getprop ro.build.fingerprint | tr -d '\r')"
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put global hidden_api_policy 1                 # LocalePicker (MatrixSetup) is a non-SDK API
adb shell settings put secure show_ime_with_hard_keyboard 1       # the on-screen keyboard even if a hardware one is declared
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true || true
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell input keyevent 82 || true
# Play services and the Play Store update and restart themselves for the first minutes after a cold boot, and the
# system kills apps bound to a dying Play services process: let the image settle before the first cell
log "letting the system settle (150 s)"
sleep 150

{
  echo "fingerprint: $(adb shell getprop ro.build.fingerprint | tr -d '\r')"
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "wm size: $(adb shell wm size | tr -d '\r' | tr '\n' ' ')"
  echo "wm density: $(adb shell wm density | tr -d '\r' | tr '\n' ' ')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */webview: /'
  adb shell dumpsys package com.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */webview (aosp): /'
  adb shell dumpsys package com.google.android.inputmethod.latin 2>/dev/null | grep -m1 versionName | sed 's/^ */gboard: /'
  echo "ime list:"; adb shell ime list -s
  echo "default ime: $(adb shell settings get secure default_input_method | tr -d '\r')"
} | tee "$OUT/$JOB-device.txt"

log "installing $(du -h "$APP" | cut -f1) app + $(du -h "$TEST" | cut -f1) matrix APK"
adb install -r -t "$APP" || { echo "app install failed" | tee "$OUT/$JOB-install-failed.txt"; exit 0; }
adb install -r -t "$TEST" || { echo "matrix APK install failed" | tee "$OUT/$JOB-install-failed.txt"; exit 0; }

pull_cell() {  # <cell id> <dest>
  local remote="/sdcard/Android/data/$PKG/files/matrix-out/$1"
  mkdir -p "$2"
  adb pull "$remote/." "$2/" >/dev/null 2>&1 || \
    adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files/matrix-out/$1 && tar cf - ." | tar xf - -C "$2" || true
}

envkills() {  # how many times the system killed the app because a Play services process it uses died (not the app's fault)
  adb logcat -d 2>/dev/null | grep -cE "Killing [0-9]+:$PKG/.*(depends on provider|in dying proc)" || true
}

system_up() {  # the activity and package managers answer again after a system_server restart
  local i
  for i in $(seq 1 120); do
    if adb shell service check activity 2>/dev/null | grep -q ": found" &&        adb shell pm path $PKG >/dev/null 2>&1 &&        [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
      sleep 30   # launcher, Gboard and Play services come back too
      return 0
    fi
    sleep 5
  done
  return 1
}

instrument() {  # <cell id> <dest> <name> <class> <timeout s> [extra -e args...]
  local id="$1" dest="$2" name="$3" cls="$4" limit="$5"; shift 5
  local try rc before
  for try in 1 2; do
    log "$id: $name (at most ${limit}s, try $try)"
    before=$(envkills)
    timeout "$limit" adb shell am instrument -w -r -e class "com.xrero.office.matrix.$cls" -e cell "$id" "$@" $RUNNER       > "$dest/instrument-$name.txt" 2>&1
    rc=$?
    echo "exit=$rc" >> "$dest/instrument-$name.txt"
    if [ "$rc" = "124" ]; then   # out of time: the instrumentation keeps running on the device until the app stops
      echo "TIMEOUT after ${limit}s" >> "$dest/instrument-$name.txt"
      adb shell am force-stop $PKG || true
    fi
    if grep -q "Process crashed" "$dest/instrument-$name.txt" && [ "$(envkills)" -gt "$before" ]; then
      # emulator start-up churn: Play services restarted and the system killed its clients, the app included.
      # Kept as evidence, then the suite runs once more.
      mv "$dest/instrument-$name.txt" "$dest/instrument-$name-envkill-$try.txt"
      adb logcat -d | grep -E "Killing [0-9]+:$PKG/|has died" | tail -5 >> "$dest/instrument-$name-envkill-$try.txt"
      log "$id: $name - the system killed the app (a Play services process it uses died): run again"
      adb shell am force-stop $PKG || true
      sleep 20
      continue
    fi
    if grep -qE "System has crashed|IActivityManager.*null object|Can't find service: activity" "$dest/instrument-$name.txt"; then
      # the emulator's system_server restarted (seen: its watchdog killing a hung GNSS HAL): not the app. Kept as
      # evidence; wait until the system answers again, then the suite runs once more.
      mv "$dest/instrument-$name.txt" "$dest/instrument-$name-syscrash-$try.txt"
      adb logcat -d 2>/dev/null | grep -E "Watchdog: \*\*\*|GOODBYE|system_server" | tail -5 >> "$dest/instrument-$name-syscrash-$try.txt"
      log "$id: $name - the emulator's system restarted: waiting for it, then run again"
      system_up || log "$id: the system did not come back"
      continue
    fi
    break
  done
  if grep -qE "Process crashed|INSTRUMENTATION_FAILED|shortMsg=" "$dest/instrument-$name.txt"; then
    log "$id: $name - instrumentation reports a crash / failure"; grep -E "shortMsg|longMsg|Process crashed" "$dest/instrument-$name.txt" | head -5
  fi
  tail -n 3 "$dest/instrument-$name.txt"
  # results after every suite, so a job that runs out of time still has everything up to here
  pull_cell "$id" "$dest"
}

# foldable jobs: MatrixCellTest folds the device with the typed document open and opens it again. The fold comes
# from the emulator console (adb emu fold / unfold, host side only): the test writes "<id> fold|unfold" into the app's
# files and this loop runs it; the test checks the effect itself (its screen size changes, the editor stays).
FOLD=false
case "$JOB" in *foldable*) FOLD=true ;; esac
fold_server() {
  local last="" req what
  while sleep 1; do
    req=$(adb exec-out run-as $PKG cat files/xr-fold-request.txt 2>/dev/null | tr -d '\r')
    if [ -z "$req" ] || [ "$req" = "$last" ]; then continue; fi
    last="$req"
    what="${req#* }"
    case "$what" in fold|unfold) ;; *) continue ;; esac
    echo "[$(date +%H:%M:%S)] $req -> $(adb emu "$what" 2>&1 | tr '\r\n' '  ')" >> "$OUT/$JOB-fold.log"
  done
}
if [ "$FOLD" = "true" ]; then
  fold_server &
  FOLD_PID=$!
  trap 'kill $FOLD_PID 2>/dev/null || true' EXIT
  log "foldable: fold server up (pid $FOLD_PID)"
fi

IFS=',' read -ra CELLS <<< "$SUBCELLS"
for sc in "${CELLS[@]}"; do
  IFS="-" read -r CLANG THEME FONT <<< "$sc"
  ID="$JOB-$sc"
  DEST="$OUT/$ID"
  mkdir -p "$DEST"
  if [ "$CLANG" = "ar" ]; then LOCALES="ar-AE,en-US"; else LOCALES="en-US,ar-AE"; fi
  if [ "$THEME" = "dark" ]; then NIGHT=yes; else NIGHT=no; fi
  log "=== $ID: phone languages $LOCALES, night=$NIGHT, font_scale=$FONT"
  if [ "$FOLD" = "true" ]; then  # every sub-cell starts unfolded at the panel's own size
    adb emu unfold >/dev/null 2>&1 || true
    adb shell wm size reset >/dev/null 2>&1 || true
  fi
  adb shell pm clear $PKG >/dev/null 2>&1
  adb shell appops set $PKG WRITE_SETTINGS allow || true
  # TEST ONLY (matrix.yml input gboard_reset -> XR_GBOARD_RESET=true): Gboard starts again from its own defaults (only
  # the language it picks itself, before MatrixSetup adds ar-AE to the phone), so MatrixSetup has to add Arabic in
  # Gboard's "Add keyboard" list - the path of the list race (setup.json info addArabic says which way it went)
  if [ "${XR_GBOARD_RESET:-false}" = "true" ]; then
    log "$ID: TEST ONLY - Gboard's data cleared: $(adb shell pm clear com.google.android.inputmethod.latin 2>&1 | tr -d '\r')"
    sleep 3
  fi
  adb logcat -c || true
  instrument "$ID" "$DEST" setup MatrixSetup 900 -e locales "$LOCALES" -e night "$NIGHT" -e font "$FONT"
  adb shell am force-stop $PKG
  # TEST ONLY (matrix.yml input anr -> XR_SCRIPTED_ANR, e.g. "word"): a scripted "Matrix ANR probe isn't responding"
  # dialog over those editors' keyboard steps (CellFlow.scriptedAnr) - the live path of another app's ANR on demand
  ANR_ARGS=()
  if [ -n "${XR_SCRIPTED_ANR:-}" ]; then ANR_ARGS=(-e anr "$XR_SCRIPTED_ANR"); log "$ID: scripted foreign ANR in: $XR_SCRIPTED_ANR"; fi
  instrument "$ID" "$DEST" cell MatrixCellTest 2700 -e lang "$CLANG" -e kinds "$KINDS" -e fold "$FOLD" "${ANR_ARGS[@]}"
  if [ "$KB" = "true" ] && [ "$FONT" = "1.0" ]; then
    adb shell am force-stop $PKG
    instrument "$ID" "$DEST" kb MatrixKeyboardTest 1800 -e lang "$CLANG"
  fi
  adb shell am force-stop $PKG
  adb logcat -d -v threadtime > "$DEST/logcat-all.txt" 2>/dev/null || true
  grep -nE "FATAL EXCEPTION|ANR in $PKG|Process: $PKG|XrMatrix|XrEditor|chromium.*(Uncaught|Error)" "$DEST/logcat-all.txt" \
    > "$DEST/logcat-matrix.txt" 2>/dev/null || true
  ls "$DEST" | head -80
done

# back to the device defaults (the emulator is thrown away, this only keeps the last screenshot honest)
adb shell cmd uimode night no >/dev/null 2>&1 || true
adb shell settings put system font_scale 1.0 >/dev/null 2>&1 || true
log "done: $(find "$OUT" -name '*.json' | wc -l) result files, $(find "$OUT" -name '*.jpg' | wc -l) screenshots"
exit 0
