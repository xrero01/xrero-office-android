#!/bin/bash
# gradle-retry.sh <gradle args...>
# ./gradlew with the given arguments, run again (up to 3 times, 90 s apart) only when the failure was the network:
# Maven Central answering 429 Too Many Requests to the shared runner, or a plugin / dependency download that could not
# be fetched (seen on main's CI: several jobs starting at once with a cold Gradle cache -> "could not resolve plugin
# artifact" for a plugin the next job resolves fine). Any other failure (a test, lint, a compile error) fails at once.
set -u
for try in 1 2 3; do
  ./gradlew "$@" 2>&1 | tee /tmp/gradle-retry.log
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && exit 0
  if ! grep -qE "status code 429|could not resolve plugin artifact|Could not (GET|HEAD) 'https://|Read timed out|Connection reset|Remote host terminated the handshake" /tmp/gradle-retry.log; then exit "$rc"; fi
  echo "::warning::a download failed (Maven Central / plugin portal; try $try of 3); waiting 90 s and running again"
  sleep 90
done
exit 1
