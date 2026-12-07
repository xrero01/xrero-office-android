#!/bin/bash
# realuser/jvm-test/run.sh - the real-user known-failure rows (realuser/androidTest/.../Known.kt, plain Kotlin) tested on the JVM:
# kotlinc + java only (the ubuntu-24.04 runner ships Kotlin; no Gradle, no Android). build.yml runs it in "checks".
# Exit 0 = every test passed (KnownTest.kt prints one line per test).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$here/../androidTest/java/com/xrero/office/realuser/Known.kt"
out="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/xr-realuser-jvm-test"
KOTLINC="$(command -v kotlinc || true)"
if [ -z "$KOTLINC" ] && [ -x /usr/share/kotlinc/bin/kotlinc ]; then KOTLINC=/usr/share/kotlinc/bin/kotlinc; fi
if [ -z "$KOTLINC" ]; then
  echo "::error::kotlinc not found on this runner (ubuntu-24.04 lists Kotlin among its tools)"
  exit 1
fi
rm -rf "$out"
mkdir -p "$out"
"$KOTLINC" -version 2>&1 || true
"$KOTLINC" -nowarn "$src" "$here/KnownTest.kt" -include-runtime -d "$out/known-test.jar"
java -cp "$out/known-test.jar" com.xrero.office.realuser.KnownTestKt
