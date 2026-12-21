#!/usr/bin/env bash
# #112: the Canary 1B v2 files the app ships (export.py --matmul-only: the encoder's MatMul nodes int8, its
# Conv layers fp32) on #109's sets: English (LibriSpeech clean/other, AMI, FLEURS-en, VoxPopuli-en), FLEURS
# and VoxPopuli in es/de/fr, and FLEURS in the other 21 languages plus VoxPopuli it. #109 ran the k2-fsa
# recipe's files on these sets and the MatMul-only ones on three; Ultra and turbo come from #109's results.
# The venv is the repo's patches (0001-0009), as run_111.sh's venv-111. report_112.py prints the rows for
# EngineQuality.SCORES.
#
# Usage: cd $WORK/harness-112 && WORK=$WORK C1B_MM=<dir with the shipped files> ./run_112.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
C1B_MM="${C1B_MM:?set C1B_MM to the directory holding the MatMul-only files}"
PARALLEL="${PARALLEL:-4}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-112}"
PY="${PY:-$WORK/venv-111/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

SETS="ls-clean ls-other ami-ihm fleurs-en vox-en fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr \
fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl fleurs-sv fleurs-cs fleurs-uk fleurs-ru fleurs-fi fleurs-ro \
fleurs-el fleurs-hu fleurs-bg fleurs-hr fleurs-da fleurs-et fleurs-lv fleurs-lt fleurs-mt fleurs-sk fleurs-sl"

mkdir -p "$WORK/logs"
cd "$HERE"
for s in $SETS; do echo "$s"; done | xargs -P "$PARALLEL" -I{} sh -c \
  'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" \
     --engine canary-1b-v2 --model-dir "$2" --variant encmm {} >> "$1/logs/$3-{}.log" 2>&1' \
  "$PY" "$WORK" "$C1B_MM" "$RESULTS" "$NICE" "$THREADS"
