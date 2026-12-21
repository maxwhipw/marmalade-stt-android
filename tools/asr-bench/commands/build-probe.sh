#!/usr/bin/env bash
# Builds probe.jar (#153): :textproc's sources plus Probe.kt and Clean.kt (#181), compiled with the Kotlin
# compiler the Gradle build already downloaded (same version as build.gradle.kts), so no Gradle run is needed.
#   tools/asr-bench/commands/build-probe.sh OUT_DIR
#   java -cp OUT_DIR/probe.jar:OUT_DIR/kotlin-stdlib.jar app.marmalade.stt.textproc.ProbeKt < in.tsv > out.tsv
# (python -m asrbench.commands probe does this; asrbench.report_181 runs CleanKt.)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
out=${1:?usage: build-probe.sh OUT_DIR}
mkdir -p "$out"
ver=$(grep -oP 'org.jetbrains.kotlin.jvm"\) version "\K[^"]+' "$repo/build.gradle.kts")
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
jar() { find "$cache/$1" -name "*.jar" ! -name "*-sources.jar" | sort | tail -1; }
cp=$(jar "org.jetbrains.kotlin/kotlin-compiler-embeddable/$ver")
for a in "org.jetbrains.kotlin/kotlin-stdlib/$ver" "org.jetbrains.kotlin/kotlin-script-runtime/$ver" \
         "org.jetbrains.kotlin/kotlin-reflect/$ver" "org.jetbrains.kotlin/kotlin-daemon-embeddable/$ver" \
         org.jetbrains.intellij.deps/trove4j org.jetbrains/annotations org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm; do
  j=$(jar "$a"); [ -n "$j" ] || { echo "missing $a in $cache: run any Gradle build once" >&2; exit 1; }
  cp="$cp:$j"
done
stdlib=$(jar "org.jetbrains.kotlin/kotlin-stdlib/$ver")
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -classpath "$stdlib" -no-reflect -jvm-target 17 \
  -module-name textproc -d "$out/probe.jar" "$repo/textproc/src/main/kotlin" "$here/Probe.kt" "$here/Clean.kt"
cp "$stdlib" "$out/kotlin-stdlib.jar"
echo "$out/probe.jar"
