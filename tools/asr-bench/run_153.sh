#!/usr/bin/env bash
# #153: the app's three main English engines over the spoken-command clips (cmd-miss, from
# `asrbench.commands prepare`) and eight real-speech sets, for `asrbench.commands misses` and
# `falsefires`. Parakeet Ultra runs its shipped 4-bit encoder (#119) from ULTRA, tagged @q4.
#
# Usage: cd $WORK/harness-153 && WORK=$WORK ULTRA=<dir with encoder.q4.onnx and v1's decoder, joiner, tokens> ./run_153.sh
set -euo pipefail

WORK="${WORK:?set WORK to the scratch directory}"
ULTRA="${ULTRA:?set ULTRA to the directory holding the shipped Parakeet Ultra files}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-153}"
PY="${PY:-$WORK/venv-117/bin/python}"
SETS="cmd-miss ls-clean ls-other fleurs-en ami-ihm ami-long vox-en svq-clean disfl"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

run() { nice -n "$NICE" "$PY" -m asrbench.run --work "$WORK" --results "$RESULTS" --threads "$THREADS" "$@"; }
mkdir -p "$WORK/logs-153"
run --engine parakeet-ultra --model-dir "$ULTRA" --variant q4 $SETS >"$WORK/logs-153/parakeet-ultra.log" 2>&1 &
run --engine parakeet-tdt-110m-en $SETS >"$WORK/logs-153/parakeet-tdt-110m-en.log" 2>&1 &
run --engine whisper-turbo $SETS >"$WORK/logs-153/whisper-turbo.log" 2>&1 &
wait
