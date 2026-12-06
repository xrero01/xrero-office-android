#!/bin/bash
# apply-overlay.sh <checkout of the app under test> <checkout of the matrix harness (this repo at the run's commit)>
# Adds the matrix test module to the app's tree as :xr-matrix (a com.android.test module targeting :app). Nothing of
# the app changes: no source, no build file of :app, no androidTest source; settings.gradle.kts gets one include line.
set -euo pipefail
SUBJECT="$1"; HARNESS="$2"
test -f "$SUBJECT/settings.gradle.kts" || { echo "no settings.gradle.kts in $SUBJECT"; exit 1; }
test -d "$SUBJECT/app" || { echo "no :app module in $SUBJECT"; exit 1; }
rm -rf "$SUBJECT/xr-matrix"
cp -R "$HARNESS/matrix/module" "$SUBJECT/xr-matrix"
if ! grep -q 'include(":xr-matrix")' "$SUBJECT/settings.gradle.kts"; then
  printf '\n// matrix overlay (CI only, never committed to the app): the device + keyboard matrix tests\ninclude(":xr-matrix")\n' \
    >> "$SUBJECT/settings.gradle.kts"
fi
echo "overlay: $(find "$SUBJECT/xr-matrix" -type f | wc -l) files in $SUBJECT/xr-matrix"
git -C "$SUBJECT" status --short | head -20
