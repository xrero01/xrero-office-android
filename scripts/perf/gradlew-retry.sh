#!/bin/bash
# gradlew-retry.sh <gradle args...> - ./gradlew for the perf CI, retried when it fails (3 attempts, 90 s then 180 s
# apart, the later ones with --refresh-dependencies). Dependency resolution from Maven Central / the Gradle plugin
# portal flaked in runs 47565819843 ("compose-group-mapping:2.4.21"), 47569582631 and 47575792959
# ("org.jetbrains.kotlin.plugin.compose 2.4.21" not found - twice in a row 30 s apart in 47575792959), each time
# costing a whole bench row. A real build error fails all three attempts the same way.
set -uo pipefail
for attempt in 1 2 3; do
  if [ "$attempt" = 1 ]; then
    ./gradlew --no-daemon --stacktrace "$@" && exit 0
  else
    ./gradlew --no-daemon --stacktrace --refresh-dependencies "$@" && exit 0
  fi
  [ "$attempt" = 3 ] && break
  wait_s=$((90 * attempt))
  echo "::warning::Gradle failed (attempt $attempt of 3), retrying in ${wait_s} s"
  sleep "$wait_s"
done
exit 1
