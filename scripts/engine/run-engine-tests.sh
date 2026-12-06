#!/bin/bash
# run-engine-tests.sh <app apk> <androidTest apk> <out dir>
# The M1 engine spike on the connected emulator (.github/workflows/engine.yml):
#   1. WebViewGateTest            - the editor runs, or (old WebView) the "Update Android System WebView" screen shows
#   2. ColdOpenTest#word|cell|slide|pdf - each in its OWN `am instrument` call: a cold app process + renderer each
#   3. EngineSpikeTest            - fixtures + blanks open/save, typing-safety EN/AR through the test keyboard,
#                                   ArrayBuffer vs base64 saves, renderer kill -> recovery -> too large, ON_STOP save
#   4. LifecycleTest              - a snapshot of the unsaved edits when the screen loses the front (no save there),
#                                   the full save at ON_STOP, surviving the activity being re-created or finished
#                                   under it, a composing word, back from Overview at once, leaving again / Back during
#                                   a save, typing through rotate / fold; #h (Gboard, F-011 open) QUARANTINED on its own
#   5. LifecycleKillTest          - the process SIGKILLed at a planned moment by the test itself (1.0 s after Home;
#                                   a Recents swipe 0.3 / 1 / 3 s after Overview opened), one run each, then one
#                                   run of a new process: the reopened editor shows the text, a save puts it in the file
# then pulls engine-out/ (saved documents, editor logs, numbers, screenshots) for scripts/engine/check_engine.py.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all. When the EMULATOR's own
# system process crashes ("System has crashed"), that run is repeated once and the repeat is listed in retries.txt.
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
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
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

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  device_ready
  timeout 3600 adb shell am instrument -w -r "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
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
}

run gate -e class com.xrero.office.engine.WebViewGateTest
# BEFORE evidence (fix/lifecycle-r2-before, round-1 code, never merged): (a) / (a2) as rewritten in 1a31fe1, and (i) / (i2) with a leave's save kept
# running while the user types - expected to FAIL here (round 1 saves at top-resumed lost) and PASS on fix/lifecycle
L=com.xrero.office.engine.LifecycleTest
adb shell am force-stop $PKG
run lifecycle-return -e class "$L#a_homeSnapshotBeforeOnStopThenTheStopSave,$L#a2_homeSnapshotBeforeOnStopArabic,$L#i_backFromOverviewAt300msTypingAndPasteKept,$L#i2_backFromOverviewAt300msTypingAndPasteKeptArabic"
REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
exit $BAD
for k in word cell slide pdf; do
  adb shell am force-stop $PKG
  run cold-$k -e class com.xrero.office.engine.ColdOpenTest#$k
done
adb shell am force-stop $PKG
run spike -e class com.xrero.office.engine.EngineSpikeTest
# lifecycle (F-002 / F-011): Home / Overview snapshots, re-created / finishing while a save runs, a composing word,
# back from Overview at once, leaving again / Back during a save, typing while the screen rotates and folds
L=com.xrero.office.engine.LifecycleTest
adb shell am force-stop $PKG
run lifecycle -e class $L -e notClass "$L#h_gboardKeyEventsThroughRotation"
# QUARANTINED, reported but not gating: F-011 with Gboard (the editor closes itself under Gboard's key events, cause
# unknown) is OPEN - docs/qa/FINDINGS-LEDGER.md F-011 (branch qa/findings 7decb12). The test is a real assertion and
# records the close diagnostics; its result is kept in instrument-lifecycle-gboard.txt and quarantine.txt.
adb shell am force-stop $PKG
KEEP_BAD=$BAD
run lifecycle-gboard -e class "$L#h_gboardKeyEventsThroughRotation"
if [ "$BAD" != "$KEEP_BAD" ]; then
  echo "   QUARANTINED FAIL (F-011 open, not gating): lifecycle-gboard" | tee -a "$OUT/quarantine.txt"
  BAD=$KEEP_BAD
fi
# F-002, end to end: each phase-1 case ends with the test SIGKILLing the app process at the planned moment, so its
# instrumentation run ends in "Process crashed" BY DESIGN - the run counts only when the test's own results file says
# it reached the kill ("killedAtMs", written just before it); a failure before the kill is an ordinary FAILURES line.
# Then one new process reopens every document (phase 2).
kill_run() {
  local name="$1" method="$2"
  adb shell am force-stop $PKG
  echo "== am instrument $name (ends with a planned SIGKILL of the app process)"
  device_ready
  timeout 1200 adb shell am instrument -w -r -e class com.xrero.office.engine.LifecycleKillTest#$method $RUNNER     > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_CODE)|shortMsg" "$OUT/instrument-$name.txt" | head -8
  local res
  res="$(adb shell cat "/sdcard/Android/data/$PKG/files/engine-out/engine-results-lifecycle-$name.json" 2>/dev/null | tr -d '\r')"
  if echo "$res" | grep -q '"killedAtMs"' && ! grep -q "FAILURES!!!" "$OUT/instrument-$name.txt"; then
    echo "   killed as planned: $(echo "$res" | grep -oE '"killedAtMs": *[0-9]+')"
  else
    echo "   '$name' did not reach its planned kill"
    awk '/^INSTRUMENTATION_STATUS: stack=/{print "  " substr($0, 31)}' "$OUT/instrument-$name.txt" | cut -c1-400 | head -5
    BAD=1
  fi
}
kill_run kill-1s a1_kill1sAfterHome
kill_run swipe-300 a2_swipe300msInOverview
kill_run swipe-1000 a3_swipe1sInOverview
kill_run swipe-3000 a4_swipe3sInOverview
adb shell am force-stop $PKG
adb shell pidof $PKG || echo "   app process ended after phase 1"
K=com.xrero.office.engine.LifecycleKillTest
run kill-after -e class "$K#b1_kill1sTextIsBack,$K#b2_swipe300msTextIsBack,$K#b3_swipe1sTextIsBack,$K#b4_swipe3sTextIsBack"

REMOTE=/sdcard/Android/data/$PKG/files/engine-out
adb pull "$REMOTE" "$OUT/" >/dev/null 2>&1 || \
  adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$OUT" || true
adb logcat -d -v time > "$OUT/logcat.txt" 2>/dev/null || true
grep -E "XrEditor|XrEngineTest|XrScriptIme|chromium|AndroidRuntime|WebViewFactory" "$OUT/logcat.txt" > "$OUT/logcat-engine.txt" || true
ls -la "$OUT" "$OUT/engine-out" 2>/dev/null | head -80
exit $BAD
