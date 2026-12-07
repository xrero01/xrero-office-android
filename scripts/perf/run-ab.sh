#!/bin/bash
# run-ab.sh <out dir> <benchmark apk> <label> <app apk> <label> <app apk> [rounds]
# Before/after on ONE emulator (.github/workflows/perf-fix.yml): two benchmarkRelease builds of the app (e.g. "base" =
# fix(F-017) only, "head" = the branch) measured alternately - round 1: A then B, round 2: B then A, ... - each run from
# a fresh install of that build: EditorBenchmark (new document + 50-page Arabic document, 5 cold opens each, trace
# contract v2; and the same two documents opened from Home after 8 s on it - the pre-warmed editor, F-014 round 2),
# then what Chromium's code cache holds (scripts/perf/codecache.sh -> codecache-<label>-r<round>.txt) and, in the first
# round, MemoryOpenTest (PSS after opening the 50-page document, renderer / LMK kills).
# XR_LOW_RAM=1: a 2 GB low-RAM device (as scripts/perf/run-perf.sh). Results: <out>/device-out/<label>-r<round>-<test>/,
# instrument-*.txt, logcat-*.txt, device.txt; scripts/perf/ab_report.py compares them.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all.
set -uo pipefail
OUT="$1"; TEST="$2"; LA="$3"; AA="$4"; LB="$5"; AB="$6"; ROUNDS="${7:-2}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
TPKG=com.xrero.office.benchmark
RUNNER=$TPKG/androidx.test.runner.AndroidJUnitRunner
DEV_OUT=/sdcard/Android/media/$TPKG/xr-perf
FIX=/data/local/tmp/xr-perf
mkdir -p "$OUT/device-out"

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
if [ "${XR_LOW_RAM:-0}" = 1 ]; then
  echo "low-RAM profile: setprop ro.config.low_ram true + framework restart"
  adb shell su root setprop ro.config.low_ram true || echo "setprop ro.config.low_ram failed"
  adb shell su root setprop sys.boot_completed 0
  adb shell su root stop
  sleep 3
  adb shell su root start
  adb wait-for-device
  timeout 600 adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done' \
    || echo "framework restart: sys.boot_completed not back within 600 s"
  adb shell su root setprop lmkd.reinit 1 || true
  sleep 10
fi
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell svc power stayon true || true
{
  echo "mode: ab ($LA vs $LB, $ROUNDS rounds)"
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "ro.config.low_ram: $(adb shell getprop ro.config.low_ram | tr -d '\r')"
  echo "cpus: $(adb shell nproc | tr -d '\r')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
} | tee "$OUT/device.txt"

adb install -r -t "$TEST" || { echo "benchmark APK install failed"; exit 1; }
adb push "$ROOT/scripts/perf/codecache.sh" /data/local/tmp/xr-codecache.sh >/dev/null
adb shell chmod 755 /data/local/tmp/xr-codecache.sh
adb shell rm -rf $FIX
adb shell mkdir -p $FIX
adb push "$ROOT/web/templates/ar/new.docx" $FIX/new_ar.docx >/dev/null
adb push "$ROOT/scripts/perf/fixtures/ar_reading_50p.docx" $FIX/ar_reading_50p.docx >/dev/null
adb shell chmod 644 "$FIX/*"
adb shell rm -rf $DEV_OUT

BAD=0
run() {
  local name="$1"; shift
  echo "== am instrument $name ($*)"
  adb shell mkdir -p $DEV_OUT/$name
  adb logcat -c || true
  timeout 5400 adb shell am instrument -w -r \
    -e additionalTestOutputDir $DEV_OUT/$name \
    -e androidx.benchmark.suppressErrors EMULATOR \
    "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  awk '/INSTRUMENTATION_STATUS: test=/{t=$0} /INSTRUMENTATION_STATUS: stack=/{print "  " t; getline; print "   " $0}' \
    "$OUT/instrument-$name.txt" | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
  adb logcat -d -v time 2>/dev/null | grep -E "XrEditor|XrPerf|ActivityTaskManager: (Displayed|Fully drawn)|lowmemorykiller|lmkd|AndroidRuntime" \
    > "$OUT/logcat-$name.txt" || true
}
install_app() {
  adb shell am force-stop $PKG >/dev/null 2>&1 || true
  adb uninstall $PKG >/dev/null 2>&1 || true
  adb install -r -t "$1" || { echo "app install failed: $1"; BAD=1; return 1; }
}

for r in $(seq 1 "$ROUNDS"); do
  if [ $((r % 2)) = 1 ]; then ORDER="$LA:$AA $LB:$AB"; else ORDER="$LB:$AB $LA:$AA"; fi
  for pair in $ORDER; do
    L="${pair%%:*}"; A="${pair#*:}"
    echo "######## round $r: $L ($(basename "$A"))"
    install_app "$A" || continue
    run "$L-r$r-editor" -e androidx.benchmark.enabledRules Macrobenchmark -e class $TPKG.EditorBenchmark \
      -e xr.profile optional -e xr.settleMs 3500 -e xr.homeMs 8000
    # F-014 lever 2: did Chromium keep a code cache for the editors' scripts / x2t.wasm (served by the app)?
    adb shell su root sh /data/local/tmp/xr-codecache.sh $PKG > "$OUT/codecache-$L-r$r.txt" 2>&1 || true
    head -8 "$OUT/codecache-$L-r$r.txt"
    if [ "$r" = 1 ]; then
      adb shell am force-stop $PKG
      run "$L-r$r-memory" -e class $TPKG.MemoryOpenTest
    fi
  done
done

adb wait-for-device
# One file at a time: on the 2 GB emulator a whole-folder pull (~107 MB, 25 files) stopped mid-file with no error
# text, 3 tries in a row, in both attempts of run 47661788535 (head-r2-editor) - the tests had passed and their
# numbers were lost. The result JSONs come first (ab_report.py reads only them); of the Perfetto traces only the first
# iteration's is kept, so only those are pulled, and a trace that does not come is reported, not fatal.
pull1() {  # pull1 <device file> <local dir>: 0 when it arrived
  local try
  for try in 1 2 3; do
    if adb pull "$1" "$2/" > "$OUT/pull-last.log" 2>&1; then return 0; fi
    echo "pull $1 failed (try $try): $(tr '\r' '\n' < "$OUT/pull-last.log" | grep -v '^ *$' | tail -1)"
    adb wait-for-device; sleep 3
  done
  return 1
}
for d in $(adb shell ls $DEV_OUT 2>/dev/null | tr -d '\r'); do
  mkdir -p "$OUT/device-out/$d"
  files=$(adb shell ls "$DEV_OUT/$d" 2>/dev/null | tr -d '\r')
  [ -n "$files" ] || { echo "results of '$d': nothing to pull"; BAD=1; continue; }
  n=0
  for f in $(echo "$files" | grep -v '\.perfetto-trace$'); do
    if pull1 "$DEV_OUT/$d/$f" "$OUT/device-out/$d"; then n=$((n + 1)); else echo "results of '$d': $f NOT pulled"; BAD=1; fi
  done
  for f in $(echo "$files" | grep '\.perfetto-trace$' | grep 'iter000'); do
    pull1 "$DEV_OUT/$d/$f" "$OUT/device-out/$d" || echo "trace $d/$f not pulled (diagnostics only, the numbers are in the JSON)"
  done
  echo "pulled $d: $n result files + the first iteration's traces" | tee "$OUT/pull-$d.log"
done
adb shell dumpsys activity exit-info $PKG > "$OUT/exit-info.txt" 2>/dev/null || true
find "$OUT/device-out" -type f 2>/dev/null | sed "s#^$OUT/##" | head -80
exit $BAD
