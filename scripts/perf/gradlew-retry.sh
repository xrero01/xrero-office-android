#!/bin/bash
# gradlew-retry.sh <gradle args...> - ./gradlew for the perf CI, retried when it fails: 4 attempts, 2, 4 and 6 minutes
# apart. Maven Central answers GitHub runners with HTTP 429 "Too Many Requests" at times (run 47578623920, branch/2gb:
# compose-group-mapping-2.4.21.pom -> 429, then "Plugin org.jetbrains.kotlin.plugin.compose 2.4.21 was not found";
# the same failure lost rows in runs 47565819843, 47569582631 and 47575792959). A rate limit needs time, not more
# requests, so the retries do NOT use --refresh-dependencies (it re-downloads everything and drew the 429 again
# within seconds in 47578623920). A real build error fails every attempt the same way.
set -uo pipefail
for attempt in 1 2 3 4; do
  ./gradlew --no-daemon --stacktrace "$@" && exit 0
  [ "$attempt" = 4 ] && break
  wait_s=$((120 * attempt))
  echo "::warning::Gradle failed (attempt $attempt of 4), retrying in ${wait_s} s"
  sleep "$wait_s"
done
exit 1
