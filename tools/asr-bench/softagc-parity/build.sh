#!/usr/bin/env bash
# build.sh <out dir>: compile the app's SoftAgc.kt and SoftAgcRun.kt into <out dir> with the Kotlin
# compiler from the Gradle cache (any Gradle build of the app leaves one there), for
# `python -m asrbench.softagc_parity` (#170). Needs only a JDK; no Gradle run, no Android SDK.
set -euo pipefail
OUT=${1:?usage: build.sh <out dir>}
HERE=$(cd "$(dirname "$0")" && pwd)
SPEECH=$HERE/../../../app/src/main/java/app/marmalade/stt/speech
G=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
jar() {  # jar <group/artifact> [version]: the newest cached jar (or that version)
  local d=$G/$1
  local v=${2:-$(ls "$d" | sort -V | tail -1)}
  find "$d/$v" -name "${1##*/}-$v.jar" | head -1  # not -sources or the metadata-only -all.jar
}
KV=$(ls "$G/org.jetbrains.kotlin/kotlin-compiler-embeddable" | sort -V | tail -1)
CP=$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable "$KV"):$(jar org.jetbrains.kotlin/kotlin-stdlib "$KV")
CP=$CP:$(jar org.jetbrains.kotlin/kotlin-script-runtime "$KV"):$(jar org.jetbrains.kotlin/kotlin-reflect "$KV")
CP=$CP:$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable "$KV"):$(jar org.jetbrains.intellij.deps/trove4j)
CP=$CP:$(jar org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm):$(jar org.jetbrains/annotations)
mkdir -p "$OUT"
# MIC_SAMPLE_RATE lives in MicCapture.kt, which needs Android: take just the constant.
{ echo "package app.marmalade.stt.speech"; grep '^const val MIC_SAMPLE_RATE' "$SPEECH/MicCapture.kt"; } > "$OUT/MicRate.kt"
java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$(jar org.jetbrains.kotlin/kotlin-stdlib "$KV")" -d "$OUT" \
  "$OUT/MicRate.kt" "$SPEECH/SoftAgc.kt" "$HERE/SoftAgcRun.kt"
jar org.jetbrains.kotlin/kotlin-stdlib "$KV" > "$OUT/stdlib.txt"
echo "built SoftAgc.kt with Kotlin $KV into $OUT"
