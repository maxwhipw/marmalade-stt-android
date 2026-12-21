#!/usr/bin/env bash
# #117: both Canary engines with the cross-attention keys and values computed once per utterance in the
# encoder (tools/canary-1b-v2/cross_kv.py: @kv) and also the int8 output projection (--logits int8: @kv8),
# paired against the shipped files (@base) in the same venv: the repo's patches, 0011 included (sherpa
# feeds the decoder from the encoder outputs by name, so it runs all three). Canary 180M on #111's 11 sets,
# Canary 1B v2 on #112's 33 (@kv on
# the 11). report_117.py prints the tables. Round 2 (Max: Canary 1B v2 ships 4-bit): @kvq4 is #114's
# calibrated 4-bit encoder through the same script, on the 33 sets and SVQ (the old files run on SVQ too);
# report_114.py's pooled groups score it (see the 2026-10-canary-decoder-speed report).
# A variant directory holds its files under the engine's names in engines.py (link them if they differ).
#
#   WORK=$WORK VENV=venv-117 tools/asr-bench/setup.sh
#   python tools/canary-1b-v2/cross_kv.py $C180/encoder.int8.onnx $C180/decoder.int8.onnx $OUT/c180m-kv
#   python tools/canary-1b-v2/cross_kv.py $C180/encoder.int8.onnx $C180/decoder.int8.onnx $OUT/c180m-kv8 --logits int8
#   (the same for Canary 1B v2's shipped files into $OUT/c1b-kv and $OUT/c1b-kv8)
#   python tools/canary-1b-v2/cross_kv.py <#114 encoder.q4.onnx> $C1B/decoder.int8.onnx $OUT/c1b-kvq4 --logits int8
#
# Usage: cd $WORK/harness-117 && WORK=$WORK OUT=<dir with the variants> C1B=<shipped 1B v2 files> ./run_117.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
OUT="${OUT:?set OUT to the directory holding c180m-kv, c180m-kv8, c1b-kv, c1b-kv8 and c1b-kvq4}"
C1B="${C1B:?set C1B to the directory holding the shipped Canary 1B v2 files}"
PARALLEL="${PARALLEL:-4}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-117}"
PY="${PY:-$WORK/venv-117/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

SETS_180M="ls-clean ls-other ami-ihm fleurs-en vox-en fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr"
SETS_1B="$SETS_180M fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl fleurs-sv fleurs-cs fleurs-uk fleurs-ru \
fleurs-fi fleurs-ro fleurs-el fleurs-hu fleurs-bg fleurs-hr fleurs-da fleurs-et fleurs-lv fleurs-lt fleurs-mt \
fleurs-sk fleurs-sl"

jobs() {
  # @base runs as the engines' pre-#117 ids, whose file names are the shipped files' (engines.py).
  for s in $SETS_180M; do echo "canary-180m-flash-v4 $WORK/models/canary-180m-flash base $s"; done
  for v in kv:$OUT/c180m-kv kv8:$OUT/c180m-kv8; do
    for s in $SETS_180M; do echo "canary-180m-flash ${v#*:} ${v%%:*} $s"; done
  done
  for s in $SETS_1B svq-bgspeech svq-clean; do echo "canary-1b-v2-v12 $C1B base $s"; done
  for s in $SETS_1B svq-bgspeech svq-clean; do echo "canary-1b-v2 $OUT/c1b-kvq4 kvq4 $s"; done
  for s in $SETS_1B; do echo "canary-1b-v2 $OUT/c1b-kv8 kv8 $s"; done
  # @kv is exact on the host (cross_kv.py's check), so 1B v2's runs it on the 11 sets 180M has.
  for s in $SETS_180M; do echo "canary-1b-v2 $OUT/c1b-kv kv $s"; done
}

mkdir -p "$WORK/logs"
cd "$HERE"
# A set already decoded is skipped, so a stopped run resumes.
jobs | while read -r e d v s; do [ -s "$WORK/$RESULTS/$e/$s@$v.meta.json" ] || echo "$e $d $v $s"; done | xargs -P "$PARALLEL" -L1 sh -c \
  'py=$0 w=$1 res=$2 nice=$3 thr=$4; shift 4
   nice -n "$nice" "$py" -m asrbench.run --work "$w" --results "$res" --threads "$thr" \
     --engine "$1" --model-dir "$2" --variant "$3" "$4" >> "$w/logs/$res-$1-$3-$4.log" 2>&1' \
  "$PY" "$WORK" "$RESULTS" "$NICE" "$THREADS"
