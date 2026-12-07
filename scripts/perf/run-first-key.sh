#!/bin/bash
# run-first-key.sh <out dir> <rounds> <androidTest apk> <label> <app apk> [<label> <app apk> ...]
# F-014 round 3 (.github/workflows/perf-fix.yml, job first-key): FirstKeyTest#newDocument - the first tap and keys right
# after "ready" - on the connected emulator for each debug build given, alternately: every round installs each build
# afresh (the same androidTest APK: head's) and runs the test RUNS_PER_INSTALL times, each in its own `am instrument`
# call (a cold app process). Results: <out>/<label>-r<round>-<n>/ (instrument.txt, engine-out/engine-results-first-key.json,
# logcat-editor.txt); scripts/perf/first_key_report.py compares them. Exit 1 when a run fails or ran no test.
set -uo pipefail
OUT="$1"; ROUNDS="$2"; TEST="$3"; shift 3
PKG=com.xrero.office
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
RUNS_PER_INSTALL=${RUNS_PER_INSTALL:-2}
mkdir -p "$OUT"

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
device_ready
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell svc power stayon true || true
{
  echo "mode: first-key ($ROUNDS rounds x $RUNS_PER_INSTALL runs per install; builds: $(i=1; for a in "$@"; do [ $((i % 2)) = 1 ] && printf '%s ' "$a"; i=$((i + 1)); done))"
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "cpus: $(adb shell nproc | tr -d '\r')"
} | tee "$OUT/device.txt"

BUILDS=("$@")
FAIL=0
for r in $(seq 1 "$ROUNDS"); do
  # alternate the order: round 1 A B C, round 2 C B A, ...
  ORDER=()
  i=0
  while [ $i -lt ${#BUILDS[@]} ]; do ORDER+=("$i"); i=$((i + 2)); done
  if [ $((r % 2)) = 0 ]; then
    REV=(); for ((k=${#ORDER[@]}-1; k>=0; k--)); do REV+=("${ORDER[$k]}"); done; ORDER=("${REV[@]}")
  fi
  for i in "${ORDER[@]}"; do
    LABEL="${BUILDS[$i]}"; APP="${BUILDS[$((i + 1))]}"
    echo "== round $r: $LABEL ($(basename "$APP"))"
    adb uninstall $PKG.test >/dev/null 2>&1 || true
    adb uninstall $PKG >/dev/null 2>&1 || true
    if ! adb install -r -t "$APP" || ! adb install -r -t "$TEST"; then
      echo "   install failed"; FAIL=1; continue
    fi
    for n in $(seq 1 "$RUNS_PER_INSTALL"); do
      D="$OUT/$LABEL-r$r-$n"
      mkdir -p "$D"
      device_ready
      adb logcat -c || true
      timeout 900 adb shell am instrument -w -r -e class com.xrero.office.engine.FirstKeyTest#newDocument $RUNNER \
        > "$D/instrument.txt" 2>&1
      if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$D/instrument.txt" \
         || ! grep -qE "^OK \(1 test\)" "$D/instrument.txt"; then
        echo "   $LABEL r$r-$n: FAIL"
        awk '/^INSTRUMENTATION_STATUS: stack=/{r=substr($0, 31)} /^INSTRUMENTATION_STATUS_CODE: -2/{print "  FAILED: " r; r=""}' \
          "$D/instrument.txt" | cut -c1-600 | head -5
        echo FAIL > "$D/verdict.txt"; FAIL=1
      else
        echo PASS > "$D/verdict.txt"
      fi
      REMOTE=/sdcard/Android/data/$PKG/files/engine-out
      adb pull "$REMOTE" "$D/" >/dev/null 2>&1 || \
        adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files && tar cf - engine-out" | tar xf - -C "$D" || true
      adb shell rm -rf "$REMOTE" || true
      adb logcat -d -v time > "$D/logcat.txt" 2>/dev/null || true
      grep -E "XrEditor|XrEngineTest|AndroidRuntime" "$D/logcat.txt" > "$D/logcat-editor.txt" || true
      rm -f "$D/logcat.txt"
      python3 - "$D/engine-out/engine-results-first-key.json" "$LABEL r$r-$n" <<'EOF' || true
import json, sys
try:
    r = json.load(open(sys.argv[1]))
except Exception as e:
    print("   %s: no results (%s)" % (sys.argv[2], e)); sys.exit(0)
print("   %s: open %s ms, tap at +%s ms, focus %s ms, keys %s ms" % (sys.argv[2], r.get("openMs"), r.get("tapAtMs"),
      r.get("focusMs"), r.get("keyMs")))
EOF
    done
  done
done
exit $FAIL
