#!/usr/bin/env bash
# #114: 4-bit repacks (tools/quant4) against the engines they come from, on every set the engine's languages
# have: English (LibriSpeech clean/other, AMI, FLEURS-en, VoxPopuli-en), Google SVQ with and without
# background speech, FLEURS in the other 24 European languages and VoxPopuli de/es/fr/it. Each variant is
# a directory with the base engine's file names (alias the 4-bit encoder as encoder.int8.onnx). The base
# engine runs too, so every comparison is paired within this run. report_114.py scores them.
#
# Usage: cd $WORK/harness-114 && WORK=$WORK ENGINE=parakeet-ultra VARIANTS="b32=/dir b64=/dir" ./run_114.sh
#   SETS overrides the set list; BASE=0 skips the base engine (already in $RESULTS).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
ENGINE="${ENGINE:?set ENGINE to the base engine id}"
PARALLEL="${PARALLEL:-4}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-114}"
# The harness venv (the repo's patches): #106 reproduced #114's Ultra results with it exactly.
PY="${PY:-$WORK/venv/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

SETS="${SETS:-ls-clean ls-other ami-ihm fleurs-en vox-en svq-bgspeech svq-clean \
fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl fleurs-sv \
fleurs-cs fleurs-uk fleurs-ru fleurs-fi fleurs-ro fleurs-el fleurs-hu fleurs-bg fleurs-hr fleurs-da fleurs-et \
fleurs-lv fleurs-lt fleurs-mt fleurs-sk fleurs-sl}"

jobs() {
  for s in $SETS; do
    [ "${BASE:-1}" = 0 ] || echo "--engine $ENGINE $s"
    for v in ${VARIANTS:-}; do echo "--engine $ENGINE --model-dir ${v#*=} --variant ${v%%=*} $s"; done
  done
}

mkdir -p "$WORK/logs"
cd "$HERE"
jobs | xargs -P "$PARALLEL" -I{} sh -c \
  'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" $2 >> "$1/logs/$3-$(echo "$2" | tr " /=" "___" | cut -c1-150).log" 2>&1' \
  "$PY" "$WORK" {} "$RESULTS" "$NICE" "$THREADS"
