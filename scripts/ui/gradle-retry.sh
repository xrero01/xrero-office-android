#!/bin/bash
# gradle-retry.sh <gradle args...>
# ./gradlew with the given arguments, run again (up to 3 times, 90 s apart) only when the failure was Maven Central
# answering 429 Too Many Requests to the shared runner. Any other failure (a test, lint, a compile error) fails at once.
set -u
for try in 1 2 3; do
  ./gradlew "$@" 2>&1 | tee /tmp/gradle-retry.log
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && exit 0
  if ! grep -q "status code 429" /tmp/gradle-retry.log; then exit "$rc"; fi
  echo "::warning::Maven Central answered 429 (try $try of 3); waiting 90 s and running again"
  sleep 90
done
exit 1
