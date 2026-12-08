#!/bin/bash
# matrix/jvm-test/run.sh - the matrix's verdict rules (matrix/module/.../Verdicts.kt, plain Kotlin) tested on the JVM:
# kotlinc + java only (the ubuntu-24.04 runner ships Kotlin; no Gradle, no Android). build.yml runs it in "checks".
# Exit 0 = every test passed (VerdictsTest.kt prints one line per test).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$here/../module/src/main/java/com/xrero/office/matrix/Verdicts.kt"
out="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/xr-matrix-jvm-test"
KOTLINC="$(command -v kotlinc || true)"
if [ -z "$KOTLINC" ] && [ -x /usr/share/kotlinc/bin/kotlinc ]; then KOTLINC=/usr/share/kotlinc/bin/kotlinc; fi
if [ -z "$KOTLINC" ]; then
  echo "::error::kotlinc not found on this runner (ubuntu-24.04 lists Kotlin among its tools)"
  exit 1
fi
rm -rf "$out"
mkdir -p "$out"
"$KOTLINC" -version 2>&1 || true
"$KOTLINC" -nowarn "$src" "$here/VerdictsTest.kt" -include-runtime -d "$out/verdicts-test.jar"
java -cp "$out/verdicts-test.jar" com.xrero.office.matrix.VerdictsTestKt
