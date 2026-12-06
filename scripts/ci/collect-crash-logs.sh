#!/bin/bash
# collect-crash-logs.sh <out dir> [suffix]
# What scripts/ci/crash_guard.py reads, from the connected emulator, into <out dir>:
#   logcat<suffix>.txt        the main + system log (-v threadtime)
#   crash-buffer<suffix>.txt  the crash buffer (FATAL EXCEPTION / native crash summaries: kept apart from the busy
#                             main log, so a crash is still there when the main log has rotated past it)
#   dropbox<suffix>.txt       the system's dropbox entries of crashes, native crashes, ANRs and tombstones (they stay
#                             for the emulator's whole life, whatever `logcat -c` cleared)
# Never fails: a missing piece is an empty file.
set -uo pipefail
OUT="$1"; SFX="${2:-}"
mkdir -p "$OUT"
adb logcat -d -v threadtime > "$OUT/logcat$SFX.txt" 2>/dev/null || true
adb logcat -d -b crash -v threadtime > "$OUT/crash-buffer$SFX.txt" 2>/dev/null || true
: > "$OUT/dropbox$SFX.txt"
for tag in data_app_crash data_app_native_crash data_app_anr SYSTEM_TOMBSTONE; do
  adb shell dumpsys dropbox --print "$tag" >> "$OUT/dropbox$SFX.txt" 2>/dev/null || true
done
echo "crash logs: $(wc -l < "$OUT/logcat$SFX.txt") log lines, $(wc -l < "$OUT/crash-buffer$SFX.txt") crash-buffer lines," \
  "$(grep -cE '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9:]{8} ' "$OUT/dropbox$SFX.txt") dropbox entries"
exit 0
