#!/bin/bash
# avd-config.sh - runs after the emulator runner created the AVD, before it boots (pre-emulator-launch-script).
# A phone has no hardware keyboard: hw.keyboard = no, so the on-screen keyboard (Gboard) is what the user types on
# (run-device.sh also sets show_ime_with_hard_keyboard as a second guard). Prints the AVD's display settings.
set -uo pipefail
for d in "${ANDROID_AVD_HOME:-}" "$HOME/.android/avd" "$HOME/.config/.android/avd"; do
  [ -n "$d" ] || continue
  for f in "$d"/*.avd/config.ini; do
    [ -f "$f" ] || continue
    if grep -q '^hw.keyboard' "$f"; then sed -i 's/^hw.keyboard *=.*/hw.keyboard = no/' "$f"; else echo 'hw.keyboard = no' >> "$f"; fi
    echo "== $f"
    grep -E '^(hw.keyboard|hw.lcd|hw.device.name|hw.initialOrientation|hw.sensor.hinge|hw.displayRegion|skin|hw.ramSize|image.sysdir)' "$f" || true
  done
done
exit 0
