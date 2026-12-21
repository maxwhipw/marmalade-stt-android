#!/usr/bin/env bash
# #102: TranscribePsy-250M-EU against Parakeet Ultra, Parakeet 110M and Canary 180M Flash.
# English: LibriSpeech clean/other, AMI, FLEURS-en, with both TranscribePsy encoders
# (adapters folded in, and the bare English trunk). Canary's other three languages on
# FLEURS and VoxPopuli; then FLEURS it/pt and ten more European languages Canary doesn't
# have, TranscribePsy (adapters) against Ultra. Then the decode-time and memory probes,
# one job at a time so nothing else runs beside them. Resumable like run_all.sh.
# Defaults: 3 jobs x 2 threads at nice 19 (the benchmark host is shared). #102 ran on
# marmalade with PARALLEL=2 THREADS=3 NICE=10. The lean memory column (memory.py --no-arena)
# was run by hand afterwards; report_102.py prints the report's tables.
#
# Needs: tools/transcribepsy/export.py's output in $WORK/models/transcribepsy-250m-eu{,-en}/,
# prepare_data for every set below. TP_FP32=<dir> adds an fp32 control on three sets: a
# directory with export.py's out/fp32 files under the int8 names. SUB=1 adds TranscribePsy-250M-EU-sub
# (export.py --model eu-sub) on its eight languages; PROBES=0 skips the speed and memory probes.
#
# Usage: cd $WORK/harness-102 && WORK=$WORK RESULTS=results-102 ./run_102.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
PARALLEL="${PARALLEL:-3}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-102}"
PY="${PY:-$WORK/venv/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

TP=transcribepsy-250m-eu
EN="ls-clean ls-other ami-ihm fleurs-en"
CANARY_ML="fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr"
OTHER_EU="fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl fleurs-sv fleurs-cs fleurs-uk fleurs-ru fleurs-fi fleurs-ro fleurs-el fleurs-hu"

jobs() {
  for s in $EN; do
    for e in $TP $TP-en parakeet-ultra parakeet-tdt-110m-en canary-180m-flash; do echo "--engine $e $s"; done
  done
  for s in $CANARY_ML; do
    for e in $TP parakeet-ultra canary-180m-flash; do echo "--engine $e $s"; done
  done
  for s in $OTHER_EU; do
    for e in $TP parakeet-ultra; do echo "--engine $e $s"; done
  done
  if [ "${SUB:-0}" = 1 ]; then
    for s in $EN $CANARY_ML fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl; do echo "--engine $TP-sub $s"; done
  fi
  if [ -n "${TP_FP32:-}" ]; then
    echo "--engine $TP --model-dir $TP_FP32 --variant fp32 ls-other fleurs-de fleurs-pl"
  fi
}

mkdir -p "$WORK/logs"
cd "$HERE"
jobs | xargs -P "$PARALLEL" -I{} sh -c \
  'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" $2 >> "$1/logs/$3-$(echo "$2" | tr " /" "__" | cut -c1-120).log" 2>&1' \
  "$PY" "$WORK" {} "$RESULTS" "$NICE" "$THREADS"
"$PY" -m asrbench.score --work "$WORK" --results "$RESULTS" > "$WORK/$RESULTS/score.log"
[ "${PROBES:-1}" = 1 ] || exit 0

# Speed and memory, alone. Ultra and TranscribePsy take turns piece by piece in one process.
for t in 2 4; do
  nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine parakeet-ultra --set ls-clean --threads "$t" \
    --lengths 5,10,20 --variant ultra --variant "tp=dir:$WORK/models/$TP" --tag "t$t" \
    --out "$WORK/$RESULTS/speed.jsonl" > "$WORK/$RESULTS/speed-ultra-tp-t$t.md"
  for e in parakeet-tdt-110m-en canary-180m-flash; do
    nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine "$e" --set ls-clean --threads "$t" \
      --lengths 5,10,20 --variant "$e" --tag "t$t" \
      --out "$WORK/$RESULTS/speed.jsonl" > "$WORK/$RESULTS/speed-$e-t$t.md"
  done
done
for e in parakeet-ultra $TP parakeet-tdt-110m-en canary-180m-flash; do
  nice -n "$NICE" "$PY" -m asrbench.memory --work "$WORK" --engine "$e" >> "$WORK/$RESULTS/memory.jsonl"
done
