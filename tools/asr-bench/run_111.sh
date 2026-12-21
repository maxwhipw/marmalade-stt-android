#!/usr/bin/env bash
# #111: Canary 180M Flash before and after sherpa-onnx patches 0008 (language backport) and 0009 (NeMo's
# decoder positions), on its 11 sets: LibriSpeech clean/other, AMI, FLEURS-en, VoxPopuli-en, and FLEURS and
# VoxPopuli in es/de/fr. @app is the app before #111 (patches 0001-0007), @fix the app after (0001-0009).
# report_111.py prints the tables.
#
# Two venvs, from a checkout with both patches:
#   mkdir -p $WORK/patches-111a/{sherpa-onnx,kaldi-native-fbank}
#   cp third_party/patches/sherpa-onnx/000[1-7]*.patch $WORK/patches-111a/sherpa-onnx/
#   cp third_party/patches/kaldi-native-fbank/*.patch $WORK/patches-111a/kaldi-native-fbank/
#   WORK=$WORK PATCH_ROOT=$WORK/patches-111a VENV=venv-111a tools/asr-bench/setup.sh
#   WORK=$WORK VENV=venv-111 tools/asr-bench/setup.sh            # the repo's patches
#
# Usage: cd $WORK/harness-111 && WORK=$WORK ./run_111.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
PARALLEL="${PARALLEL:-4}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-111}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

SETS="ls-clean ls-other ami-ihm fleurs-en vox-en fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr"

jobs() {
  for v in 111a:app 111:fix; do
    for s in $SETS; do
      echo "$WORK/venv-${v%%:*}/bin/python --engine canary-180m-flash --model-dir $WORK/models/canary-180m-flash --variant ${v#*:} $s"
    done
  done
}

mkdir -p "$WORK/logs"
cd "$HERE"
jobs | xargs -P "$PARALLEL" -I{} sh -c \
  'w=$0 res=$1 nice=$2 thr=$3; set -- {}; py=$1; shift
   nice -n "$nice" "$py" -m asrbench.run --work "$w" --results "$res" --threads "$thr" "$@" \
     >> "$w/logs/$res-$(echo "$*" | awk '"'"'{print $(NF-1) "-" $NF}'"'"').log" 2>&1' \
  "$WORK" "$RESULTS" "$NICE" "$THREADS"
