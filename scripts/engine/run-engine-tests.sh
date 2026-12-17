#!/bin/bash
# run-engine-tests.sh <app apk> <androidTest apk> <out dir>
# The M1 engine spike on the connected emulator (.github/workflows/engine.yml):
#   1. WebViewGateTest            - the editor runs, or (old WebView) the "Update Android System WebView" screen shows
#   2. ColdOpenTest#word|cell|slide|pdf - each in its OWN `am instrument` call: a cold app process + renderer each
#   3. EngineSpikeTest            - fixtures + blanks open/save, typing-safety EN/AR through the test keyboard,
#                                   ArrayBuffer vs base64 saves, renderer kill -> recovery -> too large, ON_STOP save,
#                                   rotation / dark / resize keep the page, a failed save keeps the editor open with
#                                   its dialog, Back closes the page's window first, process death -> the copy back,
#                                   Back after a save that went to a copy shows the copy notice first, the keyboard
#                                   corpus's failing-at-baseline sequences typed into the shipped editor
#   4. EditorRtlTest              - Android 10-12: Arabic stays right-to-left after rotation and dark mode
#   5. ClipboardTest              - Copy / Cut / Paste through the system clipboard (read back with ClipboardManager):
#                                   Word, Excel, PowerPoint, PDF text, EN + AR; selection toolbar, ribbon, long press
#   6. RtlTablesTest              - F-005: the Arabic templates' right-to-left tables (w:bidiVisual) survive open ->
#                                   save -> reopen -> save (scripts/patch_rtl_tables.py in the packaged editors)
#   6b. RtlSheetTapTest           - F-042: in an Arabic (right-to-left) sheet a second tap on the selected cell keeps
#                                   that cell (handles on its corners, typed text in it); English = the control
#   7. LifecycleTest              - F-002: a snapshot of the unsaved edits when the screen loses the front (no save
#                                   there), the full save at ON_STOP, surviving the activity being re-created or
#                                   finished under it, a composing word, back from Overview at once, leaving again /
#                                   Back during a save, typing through rotate / fold, a keyboard's keys with no tap
#                                   first (F-011); #h (Gboard, F-011) in its own run
#   8. LifecycleKillTest          - the process SIGKILLed at a planned moment by the test itself (1.0 s after Home;
#                                   a Recents swipe 0.3 / 1 / 3 s after Overview opened; a spreadsheet and a
#                                   presentation killed 1.0 s after Home), one run each, then one
#                                   run of a new process: the reopened editor shows the text, a save puts it in the file
# XR_ENGINE_SUITES (space separated) picks the runs, default "gate cold spike rtl rtl-tables rtl-sheet clipboard lifecycle kill";
# "typing" = only the two typing-safety tests of EngineSpikeTest (build.yml's API 33 / WebView 109 clipboard job runs
# "gate typing clipboard"; its tablet job leaves out lifecycle and kill).
# then pulls engine-out/ (saved documents, editor logs, numbers, screenshots) for scripts/engine/check_engine.py.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all. When the EMULATOR's own
# system process crashes ("System has crashed"), that run is repeated once and the repeat is listed in retries.txt.
# Env:
#   ENGINE_ONLY=<class[#method]>  run only that (the keyboard jobs: EngineSpikeTest#l_..., the corpus's failing-at-
#                                 baseline sequences in the shipped editor), not steps 1-5
#   STRICT_SKIP=1                 a SKIPPED test (an assumption: the WebView cannot run the editor) fails the run, except
#                                 EditorRtlTest on Android 13+ (Android itself applies the per-app language there). For
#                                 every emulator whose WebView runs the editor (build.yml: API 33 and up); on API 29
#                                 (WebView 74 < 105) the editor cannot run and every editor test is SKIPPED by design.
set -uo pipefail
APP="$1"; TEST="$2"; OUT="$3"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
# the emulator is up: booted, the activity and package services answer, screen awake and unlocked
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
# the test keyboard is enabled (right after the install the system may not list the new input method yet)
ime_ready() {
  local i
  for i in $(seq 1 30); do
    if adb shell ime list -a -s 2>/dev/null | tr -d '\r' | grep -qx "$IME"; then
      adb shell ime enable "$IME" && return 0
    fi
    sleep 2
  done
  echo "test keyboard $IME not listed by the system after 60 s"
  return 1
}
IME=$PKG.test/com.xrero.office.engine.ScriptIme
device_ready
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
# tests that skip by design on this Android version (STRICT_SKIP): the RTL test is for Android 10-12 only
ALLOW_SKIP='^$'
[ "${SDK:-0}" -ge 33 ] && ALLOW_SKIP='EditorRtlTest'
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
# A system app's "isn't responding" dialog sat over the editor and took the tests' touches and clipboard reads (run
# 47631453135, API 33: "Injected event ... would be dispatched to window 'Application Not Responding: com.android.sy..'").
# With error dialogs hidden the system ends such an app instead. The app's own crash or ANR still ends its run
# ("Process crashed") and stays in logcat.
adb shell settings put global hide_error_dialogs 1 || true
{
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "webview provider: $(adb shell cmd webviewupdate getCurrentWebViewPackage 2>/dev/null | tr -d '\r')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  adb shell dumpsys package com.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.android.webview /'
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
} | tee "$OUT/device.txt"

echo "installing $(du -h "$APP" | cut -f1) app + $(du -h "$TEST" | cut -f1) test APK"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "test APK install failed"; exit 1; }
adb shell rm -rf /data/local/tmp/xr-fixtures
adb shell mkdir -p /data/local/tmp/xr-fixtures
for f in "$ROOT"/tests/*.docx "$ROOT"/tests/*.pdf; do adb push "$f" /data/local/tmp/xr-fixtures/ >/dev/null; done
adb shell chmod 644 '/data/local/tmp/xr-fixtures/*'
adb shell ls -l /data/local/tmp/xr-fixtures
ime_ready || true
adb shell ime list -s | tee "$OUT/ime-list.txt"
adb logcat -c || true

# the system killed the app because a Play services process it uses died (not the app's fault): ActivityManager
# "Killing <pid>:com.xrero.office/... depends on provider com.google.android.gms/.fonts.provider.FontsProvider in dying
# proc com.google.android.gms.persistent" under memory pressure (expect=fail proof 49170859766, API 33 clipboard leg,
# job 151265033538: the typing-safety run ended "Process crashed" with no crash of the app). The same rule as
# scripts/ci/run-crash-tests.sh: that run once more, the first output kept as instrument-<name>-envkill-1.txt
# (crash_guard.py does not count *-envkill-* files).
envkills() {
  adb logcat -d 2>/dev/null | grep -cE "Killing [0-9]+:$PKG/.*(depends on provider|in dying proc)" || true
}

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  device_ready
  local kills
  kills=$(envkills)
  timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  if grep -q "Process crashed" "$OUT/instrument-$name.txt" && [ "$(envkills)" -gt "$kills" ]; then
    mv "$OUT/instrument-$name.txt" "$OUT/instrument-$name-envkill-1.txt"
    echo "   the SYSTEM killed the app during '$name' (a Play services process it uses died: $(adb logcat -d 2>/dev/null | grep -m1 -oE "Killing [0-9]+:$PKG/.*(depends on provider|in dying proc)[^ ]*" | cut -c1-200)): '$name' once more (first output: instrument-$name-envkill-1.txt)" | tee -a "$OUT/retries.txt"
    sleep 20
    device_ready
    ime_ready || true
    adb shell am force-stop $PKG || true
    timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  fi
  # the emulator's own system process crashed under the run (not a test result): once more, and said in the report
  if grep -qE "INSTRUMENTATION_ABORTED: System has crashed|Failure calling service activity" "$OUT/instrument-$name.txt"; then
    mv "$OUT/instrument-$name.txt" "$OUT/instrument-$name.system-crash.txt"
    echo "   EMULATOR SYSTEM CRASH during '$name' ($(grep -m1 -oE 'INSTRUMENTATION_ABORTED: System has crashed|Failure calling service activity' "$OUT/instrument-$name.system-crash.txt")): waiting for the emulator, then '$name' once more (first output: instrument-$name.system-crash.txt)" | tee -a "$OUT/retries.txt"
    device_ready
    ime_ready || true
    adb shell am force-stop $PKG || true
    timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  fi
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  # per test: FAILED (status -2) or SKIPPED (-4: an assumption, the WebView cannot run the editor) + the reason
  awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS: test=/{t=substr($0, 30)}
       /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED  " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: -4/{print "  SKIPPED " t ": " r; r=""}
       /^INSTRUMENTATION_STATUS_CODE: (0|1)$/{r=""}' "$OUT/instrument-$name.txt" | cut -c1-400 | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
  # STRICT_SKIP: a skipped test is not a pass where the editor can run (the test that skipped is named above)
  if [ "${STRICT_SKIP:-0}" = "1" ]; then
    local skipped
    skipped=$(awk '/^INSTRUMENTATION_STATUS: class=/{c=substr($0, 31)} /^INSTRUMENTATION_STATUS_CODE: -4/{print c}' \
      "$OUT/instrument-$name.txt" | grep -vE "$ALLOW_SKIP" | sort -u | tr '\n' ' ')
    if [ -n "$skipped" ]; then echo "   SKIPPED counted as a failure here (STRICT_SKIP): $skipped"; BAD=1; fi
  fi
}

if [ -n "${ENGINE_ONLY:-}" ]; then
  adb shell am force-stop $PKG
  run only -e class "$ENGINE_ONLY"
else
  SUITES=" ${XR_ENGINE_SUITES:-gate cold spike rtl rtl-tables rtl-sheet clipboard lifecycle kill} "
  echo "engine runs:$SUITES" | tee "$OUT/suites.txt"
  has() { case "$SUITES" in *" $1 "*) return 0;; esac; return 1; }
  if has gate; then run gate -e class com.xrero.office.engine.WebViewGateTest; fi
  if has cold; then
    for k in word cell slide pdf; do
      adb shell am force-stop $PKG
      run cold-$k -e class com.xrero.office.engine.ColdOpenTest#$k
    done
  fi
  if has spike; then
    adb shell am force-stop $PKG
    run spike -e class com.xrero.office.engine.EngineSpikeTest
  fi
  if has rtl; then
    adb shell am force-stop $PKG
    run rtl -e class com.xrero.office.engine.EditorRtlTest
  fi
  if has rtl-tables; then
    adb shell am force-stop $PKG
    run rtl-tables -e class com.xrero.office.engine.RtlTablesTest
  fi
  if has rtl-sheet; then
    adb shell am force-stop $PKG
    run rtl-sheet -e class com.xrero.office.engine.RtlSheetTapTest
  fi
  if has typing; then
    adb shell am force-stop $PKG
    run typing -e class com.xrero.office.engine.EngineSpikeTest#b_typingSafetyEnglishBlank,com.xrero.office.engine.EngineSpikeTest#c_typingSafetyArabicBlank
  fi
  if has clipboard; then
    adb shell am force-stop $PKG
    run clipboard -e class com.xrero.office.engine.ClipboardTest
  fi
  if has lifecycle; then
    # lifecycle (F-002 / F-011): Home / Overview snapshots, re-created / finishing while a save runs, a composing word,
    # back from Overview at once, leaving again / Back during a save, typing while the screen rotates and folds
    L=com.xrero.office.engine.LifecycleTest
    adb shell am force-stop $PKG
    run lifecycle -e class $L -e notClass "$L#h_gboardKeyEventsThroughRotation"
    # F-011 with Gboard (LifecycleTest#h), GATING since fix/rotation-input: Gboard's key events with no tap on the page
    # first, through a rotate / fold storm. Its own instrumentation run, because its storm (`wm size`) can leave the
    # launcher's Taskbar over the app and drop the taps of a test after it. Until that fix a SPACE / ENTER key-up
    # reached the top bar's focused Back button (ClickableNode.onClickKeyUpEvent < EditorActivity.dispatchKeyEvent,
    # run 47647234783) and closed the editor.
    adb shell am force-stop $PKG
    run lifecycle-gboard -e class "$L#h_gboardKeyEventsThroughRotation"
  fi
  if has kill; then
    # F-002, end to end: each phase-1 case ends with the test SIGKILLing the app process at the planned moment, so its
    # instrumentation run ends in "Process crashed" BY DESIGN - the run counts only when the test's own results file
    # says it reached the kill ("killedAtMs", written just before it); a failure before the kill is an ordinary
    # FAILURES line. A run that reached its planned kill is kept as instrument-<case>.plannedkill.txt, which the crash
    # guard (scripts/ci/crash_guard.py) does not count; any other run keeps its name and the guard reads it.
    # Then one new process reopens every document (phase 2).
    kill_run() {
      local name="$1" method="$2"
      adb shell am force-stop $PKG
      echo "== am instrument $name (ends with a planned SIGKILL of the app process)"
      device_ready
      timeout 1200 adb shell am instrument -w -r -e class com.xrero.office.engine.LifecycleKillTest#$method $RUNNER \
        > "$OUT/instrument-$name.txt" 2>&1
      grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_CODE)|shortMsg" "$OUT/instrument-$name.txt" | head -8
      local res
      res="$(adb shell cat "/sdcard/Android/data/$PKG/files/engine-out/engine-results-lifecycle-$name.json" 2>/dev/null | tr -d '\r')"
      if echo "$res" | grep -q '"killedAtMs"' && ! grep -q "FAILURES!!!" "$OUT/instrument-$name.txt"; then
        echo "   killed as planned: $(echo "$res" | grep -oE '"killedAtMs": *[0-9]+')"
        mv "$OUT/instrument-$name.txt" "$OUT/instrument-$name.plannedkill.txt"
      elif grep -q "^INSTRUMENTATION_STATUS_CODE: -4" "$OUT/instrument-$name.txt" && \
           grep -q "editor needs" "$OUT/instrument-$name.txt" && ! grep -qE "FAILURES!!!|Process crashed" "$OUT/instrument-$name.txt"; then
        # skipped like every engine test where the device's WebView cannot run the editor (API 29: WebView 74 < 105) -
        # not a failure, as in the other runs; phase 2 skips the same way
        echo "   '$name' SKIPPED: the WebView cannot run the editor"
      else
        echo "   '$name' did not reach its planned kill"
        awk '/^INSTRUMENTATION_STATUS: stack=/{print "  " substr($0, 31)}' "$OUT/instrument-$name.txt" | cut -c1-400 | head -5
        BAD=1
      fi
    }
    if [ -n "${XR_KILL1S_REPEAT:-}" ]; then
      # DIAG (diag/f-002-r8-kill10, never merged): a1 + b1 only, XR_KILL1S_REPEAT times
      K=com.xrero.office.engine.LifecycleKillTest
      for i in $(seq 1 "$XR_KILL1S_REPEAT"); do
        kill_run kill-1s a1_kill1sAfterHome
        adb shell am force-stop $PKG
        run kill-after-$i -e class "$K#b1_kill1sTextIsBack"
        echo "DIAGKILL round $i: $(grep -cE '^OK \(1 test\)' "$OUT/instrument-kill-after-$i.txt" 2>/dev/null) pass; $(adb shell cat /sdcard/Android/data/$PKG/files/engine-out/engine-results-lifecycle-kill-1s.json 2>/dev/null | tr -d '\r\n' | grep -oE '"linesBeforeTheKill": *\[[^]]*\]')"
      done
    else
    kill_run kill-1s a1_kill1sAfterHome
    kill_run swipe-300 a2_swipe300msInOverview
    kill_run swipe-1000 a3_swipe1sInOverview
    kill_run swipe-3000 a4_swipe3sInOverview
    # F-002 part 2b (round 7): a spreadsheet and a presentation file, SIGKILL 1.0 s after Home
    kill_run kill-1s-cell a5_kill1sAfterHomeSpreadsheet
    kill_run kill-1s-slide a6_kill1sAfterHomePresentation
    adb shell am force-stop $PKG
    adb shell pidof $PKG || echo "   app process ended after phase 1"
    K=com.xrero.office.engine.LifecycleKillTest
    run kill-after -e class "$K#b1_kill1sTextIsBack,$K#b2_swipe300msTextIsBack,$K#b3_swipe1sTextIsBack,$K#b4_swipe3sTextIsBack,$K#b5_kill1sSpreadsheetIsBack,$K#b6_kill1sPresentationIsBack"
    fi
  fi
fi

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
ls -la "$OUT" "$OUT/engine-out" 2>/dev/null | head -80
exit $BAD
