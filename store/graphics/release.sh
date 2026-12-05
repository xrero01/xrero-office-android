#!/usr/bin/env bash
# release.sh - the release check of real store screenshots (store-graphics.yml job "release"; plan M8).
#
#   bash store/graphics/release.sh CAPTURE_RUN DEST [COPY_JSON] [RAW_ARTIFACT] [MATRIX_ARTIFACT]
#
# 1. fetch_release_inputs.py: GitHub's record of the capture run and of the verified_by run, the capture run's
#    store-raw artifact and the verified_by run's control-matrix-report artifact, each zip checked against GitHub's
#    artifact digest;
# 2. build.py --raw: every graphic rendered again here from those raws (the screenshots are composed in this job,
#    not taken from anyone's folder);
# 3. check_graphics.py --release on that render, with the fetched raws, run records and matrix report.
# DEST/out is the upload set (the job uploads it as store-graphics-release only when step 3 passes).
# Needs GH_TOKEN (actions: read), Python with Pillow + numpy, Google Chrome, and the XR_* shared sources.
# RAW_ARTIFACT_ID / MATRIX_ARTIFACT_ID (optional env): read those artifact ids instead of listing the runs; the same
# name, run and digest checks apply (the rehearsal passes the ids its own upload steps report).
# The push-run rehearsal in store-graphics.yml runs this same script on synthetic captures recorded in that run.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
run="$1"
dest="$2"
copy="${3:-$here/copy.json}"
raw_artifact="${4:-store-raw}"
matrix_artifact="${5:-control-matrix-report}"
[[ "$run" =~ ^[0-9]+$ ]] || { echo "capture run id must be digits, got '$run'" >&2; exit 2; }

ids=()
if [ -n "${RAW_ARTIFACT_ID:-}" ]; then ids+=(--raw-artifact-id "$RAW_ARTIFACT_ID"); fi
if [ -n "${MATRIX_ARTIFACT_ID:-}" ]; then ids+=(--matrix-artifact-id "$MATRIX_ARTIFACT_ID"); fi
python "$here/fetch_release_inputs.py" --capture-run "$run" --dest "$dest" --copy "$copy" \
  --raw-artifact "$raw_artifact" --matrix-artifact "$matrix_artifact" ${ids[@]+"${ids[@]}"}
python "$here/build.py" --copy "$copy" --raw "$dest/raw" --out "$dest/out" --work "$dest/work"
gate=(--copy "$copy" --out "$dest/out" --release --raw "$dest/raw" --run-facts "$dest/facts")
if [ -f "$dest/matrix-report.json" ]; then gate+=(--matrix-report "$dest/matrix-report.json"); fi
python "$here/check_graphics.py" "${gate[@]}"
