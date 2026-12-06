#!/bin/bash
# emulator_smoke_ci.sh <ciRelease universal.apk> [log dir] - run inside android-emulator-runner, after emulator_smoke.sh.
# The R8-shrunk RELEASE code with the test session compiled in (build type ciRelease, com.xrero.office.ci, signed
# with release.yml's throw-away key, never uploaded):
#   1. install; launch MainActivity with --ez XR_TEST_SESSION true (the account wall's local test session);
#      no crash, process alive, MainActivity resumed
#   2. CiSmokeActivity copies the packaged blank document (web/templates/ar/new.docx, install-time asset pack) and
#      starts com.xrero.office.editor.EditorActivity with it
#   3. WebView DevTools (on in this build type only): the editor page reports a laid-out page
#      (scripts/release/editor_ready.js via cdp_eval.py) within XR_EDITOR_TIMEOUT seconds (default 180); no crash
#
# Steps 2-3 need the editor (feat/engine). A build without it (the M0 placeholder app) makes CiSmokeActivity report
# "no-editor": the script prints EDITOR-OPEN: NOT RUN and passes, unless XR_REQUIRE_EDITOR=1 (release.yml sets it
# whenever the run publishes a pre-release), where that is a failure.
# (No "cmd | grep -q" below: with pipefail, grep -q stopping early can make a MATCH look like a failure.)
set -uo pipefail
APK="$1"; LOG="${2:-smoke}"
PKG=com.xrero.office.ci
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$LOG"

save_log() { adb logcat -d > "$LOG/logcat-ci.txt" 2>/dev/null || true; }
fail() { echo "::error::$*"; save_log; exit 1; }
crashed() {  # a FATAL EXCEPTION of this package since the last "logcat -c"
  save_log
  grep -A 30 "FATAL EXCEPTION" "$LOG/logcat-ci.txt" > "$LOG/fatal-ci.txt" || true
  if grep -q "Process: $PKG," "$LOG/fatal-ci.txt"; then head -60 "$LOG/fatal-ci.txt"; return 0; fi
  return 1
}
top_activity() { adb shell dumpsys activity activities 2>/dev/null | tr -d '\r' | grep -m1 "topResumedActivity" || true; }

# the release smoke's install is not needed any more: give the emulator's /data its space back
adb uninstall com.xrero.office > /dev/null 2>&1 || true

# ---- 1. the release code starts, with the test session
adb install -r "$APK" || fail "adb install of the ciRelease APK failed"
adb logcat -c
adb shell am start -W -n "$PKG/com.xrero.office.MainActivity" --ez XR_TEST_SESSION true
sleep 10
crashed && fail "the ciRelease build crashed at start (see logcat-ci.txt)"
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
echo "pid of $PKG: ${PID:-none}"
[ -n "$PID" ] || fail "$PKG is not running 10 s after launch"
TOP="$(top_activity)"
echo "$TOP"
case "$TOP" in
  *"$PKG/com.xrero.office.MainActivity"*) ;;
  *) fail "MainActivity of $PKG is not the resumed activity" ;;
esac
adb exec-out screencap -p > "$LOG/ci-1-start.png" || true
echo "STEP 1: PASS (release code with the test session: launched, running, MainActivity resumed, no crash)"

# ---- 2. open a blank document in the editor
adb shell am start -W -n "$PKG/com.xrero.office.cismoke.CiSmokeActivity" --es lang ar
RESULT=""
for _ in $(seq 1 30); do
  RESULT="$(adb logcat -d -s XrCiSmoke:I 2>/dev/null | tr -d '\r' | grep -o 'XR_CI_SMOKE .*' | tail -1)"
  [ -n "$RESULT" ] && break
  sleep 1
done
echo "CiSmokeActivity: ${RESULT:-no result line}"
case "$RESULT" in
  "XR_CI_SMOKE no-editor")
    if [ "${XR_REQUIRE_EDITOR:-0}" = "1" ]; then
      fail "this build has no editor (com.xrero.office.editor.EditorActivity), and this run publishes a pre-release"
    fi
    crashed && fail "the ciRelease build crashed (see logcat-ci.txt)"
    echo "EDITOR-OPEN: NOT RUN - this build has no com.xrero.office.editor.EditorActivity (the M0 placeholder app)."
    echo "             Proven here: CiSmokeActivity ran in the R8 build and read web/templates/ar/new.docx from the"
    echo "             install-time asset pack. The editor-ready check itself is proven against Chrome (job controls)."
    echo "SMOKE-CI: PASS (step 1; steps 2-3 need the editor)"
    exit 0 ;;
  "XR_CI_SMOKE editor-started "*) ;;
  *) fail "CiSmokeActivity did not start the editor: ${RESULT:-no XR_CI_SMOKE line in logcat}" ;;
esac

# ---- 3. the editor page has the document on screen (asked over the WebView's DevTools socket)
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
[ -n "$PID" ] || fail "$PKG is not running after the editor was started"
SOCK="webview_devtools_remote_$PID"
for _ in $(seq 1 60); do
  N="$(adb shell cat /proc/net/unix 2>/dev/null | tr -d '\r' | grep -c "@$SOCK" || true)"
  [ "${N:-0}" -gt 0 ] && break
  sleep 1
done
echo "devtools socket @$SOCK: ${N:-0} entries in /proc/net/unix (cdp_eval.py retries until the timeout either way)"
adb forward tcp:9223 "localabstract:$SOCK" || fail "adb forward to $SOCK failed"
python3 "$HERE/cdp_eval.py" --port 9223 --expr-file "$HERE/editor_ready.js" --until '^ready pages=[1-9]' \
  --timeout "${XR_EDITOR_TIMEOUT:-180}" --interval 2 > "$LOG/ci-editor-ready.txt" 2>&1
CDP=$?
cat "$LOG/ci-editor-ready.txt"
if [ "$CDP" -ne 0 ]; then
  adb exec-out screencap -p > "$LOG/ci-3-editor-timeout.png" || true
  fail "the editor did not get the blank document on screen (see ci-editor-ready.txt, logcat-ci.txt)"
fi
adb forward --remove tcp:9223 || true
sleep 2
crashed && fail "the ciRelease build crashed in the editor (see logcat-ci.txt)"
top_activity
adb exec-out screencap -p > "$LOG/ci-3-editor.png" || true
save_log
echo "SMOKE-CI: PASS (release code + R8: test session, blank document opened in the editor, editor ready, no crash)"
