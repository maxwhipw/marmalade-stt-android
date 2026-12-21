#!/usr/bin/env bash
# run_206.sh — #206's Chinese candidates against Cohere Nano and Qwen3-ASR 0.6B on fleurs-zh and aishell1,
# through run_166.sh's game-gated, memory-capped queue:
#
#   WORK=$WORK PHASE='base cand' [RES=results-206] [P=3] [MEM_BUDGET=8] \
#     taskset -c <cores> nice -n 19 choom -n 500 -- tools/asr-bench/run_206.sh
#
# base  today's options: Cohere Transcribe 2.0 Nano 8-bit (the app's v19 files) and Qwen3-ASR 0.6B
# cand  X-ASR-zh-en 960 ms (its fp32 files and our int8 copy, int8_206.py), k2-fsa's streaming Paraformer
#       int8, and FireRedASR2's CTC-only int8 export (the accuracy ceiling)
# extra any engine ids in EXTRA (the export candidates, once their files are in $WORK/models)
#
# Results: $WORK/$RES/<engine>/<set>.jsonl; logs: $WORK/logs-206/<phases>/. Every job resumes. Score with
# `python -m asrbench.score --results $RES` (CER for zh) and asrbench.paired for the pairwise intervals.
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-206}
NAME=${PHASE// /+}
JOBS=$WORK/logs-206/jobs-$NAME.txt
mkdir -p "$WORK/logs-206"
: > "$JOBS"
SETS="fleurs-zh aishell1"
for ph in $PHASE; do
case "$ph" in
  base) for e in cohere-transcribe-2-0-nano-int8 qwen3-asr-0-6b; do echo "--engine $e $SETS"; done >> "$JOBS" ;;
  cand) for e in fire-red-asr2-ctc-int8 xasr-zh-en-streaming-960ms xasr-zh-en-int8-streaming-960ms \
                 paraformer-zh-streaming-600ms; do echo "--engine $e $SETS"; done >> "$JOBS" ;;
  extra) for e in ${EXTRA:?}; do echo "--engine $e $SETS"; done >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$WORK/logs-206/$NAME MOD=asrbench.queued_run P=${P:-3} \
  MEM_BUDGET=${MEM_BUDGET:-8} "$HERE/run_166.sh"
grep -q ", 0 failed" "$WORK/logs-206/$NAME/run_166.done"
