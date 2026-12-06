#!/usr/bin/env bash
# Fast, serialized self-check for parallel coding agents: compiles and runs detekt (plus optional
# :core unit tests) with few workers, holding a lock so only one check runs at a time. The full gate
# (`./gradlew check assembleRelease`) stays with whoever coordinates releases.
#
#   scripts/dev-check.sh                 # :core + :app compile and detekt
#   scripts/dev-check.sh 'Rootless*'     # ... plus :core tests matching the filter
set -euo pipefail
cd "$(dirname "$0")/.."
# The wrapper itself needs a JDK: fall back to Homebrew's openjdk@21 when none is configured.
if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@21 ]]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
fi
mkdir -p build
lock=build/.dev-check.lock
exec 9>"$lock"
if command -v flock >/dev/null 2>&1; then
    flock 9
else
    # macOS has no flock(1): spin on an atomic mkdir instead.
    until mkdir "$lock.d" 2>/dev/null; do sleep 2; done
    trap 'rmdir "$lock.d"' EXIT
fi
tasks=(:core:compileKotlin :app:compileDebugKotlin :core:detekt :app:detekt)
if [[ $# -gt 0 ]]; then
    tasks+=(:core:test --tests "io.github.hyperprivacy.core.$1")
fi
./gradlew --max-workers=2 -q "${tasks[@]}"
