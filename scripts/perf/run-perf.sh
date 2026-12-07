#!/bin/bash
# run-perf.sh <profile|bench> <app apk> <benchmark apk> <out dir>
# The perf tests on the connected emulator (.github/workflows/perf.yml, docs/perf/PERF.md):
#   profile: BaselineProfileGenerator on the nonMinifiedRelease app -> the baseline profile (scripts/perf/collect_profile.py)
#   bench:   StartupBenchmark, EditorBenchmark, MemoryOpenTest on the benchmarkRelease app, each in its own
#            `am instrument` with its own output folder (macrobenchmark writes one benchmarkData.json per run)
# then pulls every result (benchmarkData.json, skip-*.json, memory-*.json, Perfetto traces, profiles) to <out>/device-out.
# Exit 1 when an instrumentation run reports a failure or a crash, or ran no test at all. A SKIPPED test (the build
# under test cannot be measured) is not a failure: scripts/perf/report.py prints its reason.
set -uo pipefail
MODE="$1"; APP="$2"; TEST="$3"; OUT="$4"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PKG=com.xrero.office
TPKG=com.xrero.office.benchmark
RUNNER=$TPKG/androidx.test.runner.AndroidJUnitRunner
DEV_OUT=/sdcard/Android/media/$TPKG/xr-perf
FIX=/data/local/tmp/xr-perf
mkdir -p "$OUT"

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'

# XR_LOW_RAM=1 (perf.yml, the 2gb rows): a 2 GB LOW-RAM device, not only 2 GB of RAM. The google_apis image leaves
# ro.config.low_ram unset; as root it can be set once, then the framework is restarted so system_server and every app
# read it (ActivityManager.isLowRamDevice, memory class, cached-process limits) and lmkd re-reads its tuning. Whether
# it took is printed below (ro.config.low_ram) and recorded by MemoryOpenTest (device.isLowRamDevice).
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
  echo "mode: $MODE"
  echo "sdk: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "device: $(adb shell getprop ro.product.model | tr -d '\r') ($(adb shell getprop ro.build.fingerprint | tr -d '\r'))"
  echo "build type: $(adb shell getprop ro.build.type | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "ro.config.low_ram: $(adb shell getprop ro.config.low_ram | tr -d '\r')"
  echo "cpus: $(adb shell nproc | tr -d '\r')"
  echo "webview provider: $(adb shell dumpsys webviewupdate 2>/dev/null | tr -d '\r' | grep -m1 'Current WebView package' | sed 's/^ *//')"
  adb shell dumpsys package com.google.android.webview 2>/dev/null | grep -m1 versionName | sed 's/^ */com.google.android.webview /'
  echo "su: $(adb shell su root id 2>&1 | tr -d '\r' | head -1)"
  echo "screen: $(adb shell wm size | tr -d '\r') $(adb shell wm density | tr -d '\r')"
} | tee "$OUT/device.txt"

echo "installing $(du -h "$APP" | cut -f1) app ($(basename "$APP")) + $(du -h "$TEST" | cut -f1) benchmark APK"
adb install -r -t "$APP" || { echo "app install failed"; exit 1; }
adb install -r -t "$TEST" || { echo "benchmark APK install failed"; exit 1; }
adb shell dumpsys package $PKG | grep -E "versionName|flags=|pkgFlags" | head -4 | tee -a "$OUT/device.txt"

# the documents the editor tests open (Env.stage copies them into the app's files/Documents)
adb shell rm -rf $FIX
adb shell mkdir -p $FIX
adb push "$ROOT/web/templates/ar/new.docx" $FIX/new_ar.docx >/dev/null
adb push "$ROOT/scripts/perf/fixtures/ar_reading_50p.docx" $FIX/ar_reading_50p.docx >/dev/null
adb shell chmod 644 "$FIX/*"
adb shell ls -l $FIX
adb shell rm -rf $DEV_OUT
adb logcat -c || true

BAD=0
# The device's CPU time from /proc/stat, "<idle+iowait> <total>" (clock ticks, all CPUs).
cpu_ticks() {
  adb shell cat /proc/stat 2>/dev/null | tr -d '\r' | awk '/^cpu /{t=0; for (i=2; i<=NF; i++) t+=$i; print $5+$6, t; exit}'
}
# quiet <name>: wait until the emulator has settled - its CPUs at least QUIET_IDLE % idle in two 5 s windows in a row,
# at most QUIET_MAX_S - before a cold-start / cold-open measurement. Right after the emulator booted and the ~300 MB
# app was installed, the system's own post-boot work (system_server, GMS, the launcher, messaging, settings,
# kcompactd ...) takes most of the 2 vCPUs for minutes: perf run 47776439248 (branch / normal) started the
# baseline-profile launches 84 s after the emulator was up, in that window (the F-014 investigation of its traces:
# other processes 3.0-5.4 s of CPU per launch, the device idle a median 30 ms), then the no-profile launches on a
# calmer device, and its gate compared the two (2377 vs 1620 ms) - the emulator's start-up, not the profile. The
# samples go to quiet-<name>.txt (report.py prints them with the row).
QUIET_IDLE="${QUIET_IDLE:-80}"; QUIET_MAX_S="${QUIET_MAX_S:-600}"; QUIET_STEP_S="${QUIET_STEP_S:-5}"
quiet() {
  local name="$1" t0 ok=0 a b idle samples=""
  t0=$(date +%s)
  a=$(cpu_ticks)
  while [ $(( $(date +%s) - t0 )) -lt "$QUIET_MAX_S" ]; do
    sleep "$QUIET_STEP_S"
    b=$(cpu_ticks)
    idle=$(echo "$a $b" | awk '{dt=$4-$2; print (dt > 0) ? int(100 * ($3-$1) / dt) : 0}')
    samples="$samples $idle"
    a="$b"
    if [ "$idle" -ge "$QUIET_IDLE" ]; then ok=$((ok + 1)); else ok=0; fi
    [ "$ok" -ge 2 ] && break
  done
  if [ "$ok" -ge 2 ]; then
    echo "quiet before $name: yes after $(( $(date +%s) - t0 )) s (idle % per 5 s:$samples)" | tee "$OUT/quiet-$name.txt"
  else
    echo "quiet before $name: NO - not $QUIET_IDLE % idle within $QUIET_MAX_S s (idle % per 5 s:$samples); measured anyway" | tee "$OUT/quiet-$name.txt"
  fi
}
run() {
  local name="$1"; shift
  local c0 c1
  c0=$(cpu_ticks)
  echo "== am instrument $name ($*)"
  # created by the shell first, as the Android Gradle plugin does for additionalTestOutputDir
  adb shell mkdir -p $DEV_OUT/$name
  timeout 5400 adb shell am instrument -w -r \
    -e additionalTestOutputDir $DEV_OUT/$name \
    -e androidx.benchmark.suppressErrors EMULATOR \
    "$@" $RUNNER > "$OUT/instrument-$name.txt" 2>&1
  grep -E "^(OK|FAILURES|Tests run|INSTRUMENTATION_RESULT|INSTRUMENTATION_FAILED|INSTRUMENTATION_CODE)|Process crashed|shortMsg" \
    "$OUT/instrument-$name.txt" | head -20
  # skipped tests (assumption) and failing tests: name + first line of the reason
  awk '/INSTRUMENTATION_STATUS: test=/{t=$0} /INSTRUMENTATION_STATUS: stack=/{print "  " t; getline; print "   " $0}' \
    "$OUT/instrument-$name.txt" | head -40
  if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=" "$OUT/instrument-$name.txt"; then BAD=1; fi
  if ! grep -qE "^OK \(|^Tests run:" "$OUT/instrument-$name.txt"; then echo "   (no test result line)"; BAD=1; fi
  c1=$(cpu_ticks)
  echo "$c0 $c1" | awk -v n="$name" '{dt=$4-$2; if (dt > 0) printf "device idle during %s: %d %% (app included)\n", n, 100 * ($3-$1) / dt}' \
    | tee -a "$OUT/quiet-$name.txt"
}

if [ "$MODE" = profile ]; then
  run profile -e androidx.benchmark.enabledRules BaselineProfile -e class $TPKG.BaselineProfileGenerator
else
  # one compilation state per run, each on a settled device (quiet, above); after the baseline-profile run, what ART
  # compiled the app with (report.py: "speed-profile" = the profile was applied)
  quiet startup-bp
  run startup-bp -e androidx.benchmark.enabledRules Macrobenchmark -e class $TPKG.StartupBenchmark#coldStartToHomeBaselineProfile
  adb shell dumpsys package dexopt 2>/dev/null | tr -d '\r' | grep -A6 "^ *\[$PKG\]" > "$OUT/dexopt-startup-bp.txt" || true
  head -8 "$OUT/dexopt-startup-bp.txt"
  quiet startup-none
  run startup-none -e androidx.benchmark.enabledRules Macrobenchmark -e class $TPKG.StartupBenchmark#coldStartToHomeNoProfile
  quiet editor
  run editor -e androidx.benchmark.enabledRules Macrobenchmark -e class $TPKG.EditorBenchmark
  adb shell am force-stop $PKG
  run memory -e class $TPKG.MemoryOpenTest
fi

# results, one run folder at a time, retried, with adb's own error printed (CI run 47565819843, 2gb row: the single
# whole-folder pull failed silently, lost the startup + editor results, and the logcat dump came back empty)
adb wait-for-device
mkdir -p "$OUT/device-out"
RUNS=$(adb shell ls $DEV_OUT 2>/dev/null | tr -d '\r')
[ -n "$RUNS" ] || { echo "nothing to pull from $DEV_OUT"; adb shell ls -la /sdcard/Android/media/$TPKG 2>&1 | head -5; }
for d in $RUNS; do
  ok=0
  for try in 1 2 3; do
    if adb pull "$DEV_OUT/$d" "$OUT/device-out/" > "$OUT/pull-$d.log" 2>&1; then ok=1; break; fi
    echo "pull $DEV_OUT/$d failed (try $try): $(tail -2 "$OUT/pull-$d.log" | tr '\n' ' ')"
    adb shell df -h /sdcard 2>&1 | tail -1
    adb wait-for-device; sleep 5
  done
  [ $ok = 1 ] || { echo "results of '$d' NOT pulled"; BAD=1; }
done
adb logcat -d -v time > "$OUT/logcat.txt" 2> "$OUT/logcat.err" || echo "logcat dump failed: $(head -2 "$OUT/logcat.err")"
[ -s "$OUT/logcat.txt" ] || echo "logcat dump is empty: $(head -2 "$OUT/logcat.err" 2>/dev/null)"
grep -E "XrPerf|ActivityTaskManager: (Displayed|Fully drawn)|Benchmark|lowmemorykiller|lmkd|AndroidRuntime|chromium" \
  "$OUT/logcat.txt" > "$OUT/logcat-perf.txt" || true
adb shell dumpsys activity exit-info $PKG > "$OUT/exit-info.txt" 2>/dev/null || true
find "$OUT/device-out" -type f 2>/dev/null | sed "s#^$OUT/##" | head -80
exit $BAD
