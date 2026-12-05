#!/bin/bash
# gradlew-retry.sh <gradle args...> - ./gradlew for the perf CI, robust against Maven Central's HTTP 429.
#
# Maven Central answers the shared GitHub runners with 429 "Too Many Requests" at times: run 47578623920 (branch/2gb,
# compose-group-mapping-2.4.21.pom -> 429, then "Plugin org.jetbrains.kotlin.plugin.compose 2.4.21 was not found"),
# run 47580586928 (branch/2gb: 429 on four whole-build attempts over 12 minutes), and the lost rows of runs
# 47565819843, 47569582631, 47575792959. Same answer as feat/ui (.github/workflows/ui.yml, scripts/ui/gradle-retry.sh):
#  - every download is retried by Gradle itself, more often and slower (org.gradle.internal.repository.*);
#  - the whole build runs again (up to 4 times, 2 / 4 / 6 minutes apart) ONLY when the failure was a 429 or the plugin
#    lookup it causes; any other failure (compile error, lint, test) fails at once.
set -u
PROPS="-Dorg.gradle.internal.repository.max.retries=8 -Dorg.gradle.internal.repository.initial.backoff=3000"
LOG="${RUNNER_TEMP:-/tmp}/gradlew-retry.log"
for attempt in 1 2 3 4; do
  # shellcheck disable=SC2086
  ./gradlew --no-daemon --stacktrace $PROPS "$@" 2>&1 | tee "$LOG"
  rc=${PIPESTATUS[0]}
  [ "$rc" -eq 0 ] && exit 0
  if ! grep -qE "status code 429|Too Many Requests|was not found in any of the following sources" "$LOG"; then
    exit "$rc"
  fi
  [ "$attempt" = 4 ] && break
  wait_s=$((120 * attempt))
  echo "::warning::Maven Central answered 429 (attempt $attempt of 4); running the build again in ${wait_s} s"
  sleep "$wait_s"
done
exit 1
