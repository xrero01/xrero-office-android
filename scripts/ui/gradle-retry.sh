#!/bin/bash
# gradle-retry.sh <gradle args...>
# ./gradlew with the given arguments, run again INSIDE the same job when - and only when - the failure was the network,
# so a Maven Central 429 never needs a rerun of the whole workflow run (each rerun is one more "Attempt #N" email to
# whoever started the run; docs/qa/CI-NOTIFICATIONS.md).
#  - every attempt: Gradle's own download retries, more and slower (org.gradle.internal.repository.*);
#  - up to 4 attempts, waiting 60 / 120 / 180 s between them (GRADLE_RETRY_WAIT_SCALE multiplies the waits: the
#    self-test in scripts/ci/tests sets it to 0);
#  - a retry happens only when the log shows a network failure (NET below) AND no real failure (REAL below: a failed
#    test, lint error or compile error). A network retry must never re-run - and so hide - a flaky test;
#  - attempts 2-4 add scripts/perf/central-mirror.gradle when it exists (Maven Central through Google's mirror of it,
#    then Maven Central itself): waiting alone did not help in runs 47580586928 / 47583326999, the mirror rescued
#    perf run 47586653466. Losses this replaces: 47628218973, 47632433472, 47633723292, 47586005408, 47669673057.
#  - 'Could not find <group>:<name>:<version>.' is a network failure too: Maven Central answered 404 for a pom that is
#    there (org.robolectric:robolectric:4.18.1 in runs 49195437204 / 49200498605, HTTP 200 when re-checked); a version
#    that really does not exist fails all four attempts the same way.
# Any other failure (a test, lint, a compile error) fails at once with Gradle's exit code.
set -u
PROPS="-Dorg.gradle.internal.repository.max.retries=8 -Dorg.gradle.internal.repository.initial.backoff=3000"
NET='status code (429|403|50[0-9])|Too Many Requests|could not resolve plugin artifact|was not found in any of the following sources|Could not find [A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[0-9][A-Za-z0-9_.-]*\.|Could not (GET|HEAD) .https://|Read timed out|connect timed out|Connection reset|Remote host terminated the handshake'
REAL='There were failing tests|tests completed, [0-9]+ failed|Lint found [0-9]+ errors?|Lint found errors|^e: |: error: |Compilation failed'
LOG="${RUNNER_TEMP:-/tmp}/gradle-retry.$$.log"
# GRADLE_RETRY_KEEP_LOG=<file> (set by expect=fail proofs only): when this script ends, the output of its LAST attempt
# is appended to <file>, so scripts/ci/expect_fail.py can see which Gradle tasks failed in every module (an earlier
# attempt that failed on the network and was retried is left out: it is not a failure of the step)
KEEP="${GRADLE_RETRY_KEEP_LOG:-}"
[ -n "$KEEP" ] && trap 'cat "$LOG" >> "$KEEP" 2>/dev/null || true' EXIT
SCALE="${GRADLE_RETRY_WAIT_SCALE:-1}"
MIRROR="$(cd "$(dirname "$0")/../.." && pwd)/scripts/perf/central-mirror.gradle"
EXTRA=()
rc=1
for try in 1 2 3 4; do
  # shellcheck disable=SC2086
  ./gradlew $PROPS ${EXTRA[@]+"${EXTRA[@]}"} "$@" 2>&1 | tee "$LOG"
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && { [ "$try" -gt 1 ] && echo "gradle-retry: attempt $try of 4 passed (the earlier failure was the network)"; exit 0; }
  if ! grep -qE "$NET" "$LOG"; then
    echo "gradle-retry: attempt $try failed (exit $rc), not a network failure: no retry"
    exit "$rc"
  fi
  if grep -qE "$REAL" "$LOG"; then
    echo "gradle-retry: attempt $try failed (exit $rc) with a real failure (test / lint / compile) next to a network error: no retry"
    exit "$rc"
  fi
  [ "$try" -eq 4 ] && break
  wait_s=$((60 * try * SCALE))
  echo "::warning::gradle-retry: a download failed ($(grep -m1 -oE "$NET" "$LOG")); attempt $try of 4 - waiting ${wait_s} s, then again in this job (through the Maven Central mirror when scripts/perf/central-mirror.gradle exists)"
  [ -f "$MIRROR" ] && EXTRA=(--init-script "$MIRROR")
  sleep "$wait_s"
done
echo "gradle-retry: 4 attempts failed on the network (last exit $rc)"
exit "$rc"
