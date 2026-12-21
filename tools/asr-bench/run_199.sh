#!/usr/bin/env bash
# run_199.sh — #199's accuracy runs (Cohere Transcribe 2.0 and 2.0 Nano) through run_166.sh's game-gated,
# memory-capped queue:
#
#   WORK=$WORK PHASE='ladder gguf auto today disfl' [RES=results-199] [P=4] [MEM_BUDGET=17] \
#     [COHERE2_SERVE=<build>/bin/cohere2_serve] taskset -c <cores> nice -n 19 choom -n 500 -- \
#     tools/asr-bench/run_199.sh
#
# ladder  the six ONNX engines (2B and Nano; fp32, 8-bit, 4-bit) on the 14 FLEURS sets and LibriSpeech
#         clean/other, hinted with the set's language
# gguf    transcribe.cpp's Q8_0 and Q4_K_M GGUFs of both models on the same sets (needs COHERE2_SERVE)
# auto    fp32, 8-bit and 4-bit of both models on the 14 FLEURS sets with no language (`<|unklang|>`)
# today   the app's recommended engine per language on the same sets (EngineRecommender on a phone that fits
#         it): Parakeet Ultra (en es fr de it pt pl, LibriSpeech; nl and el too, its pick on smaller phones),
#         Nemotron 3.5 1120 ms (ar vi), Parakeet ja (ja; the harness id parakeet-ja-ctc, the same files),
#         Qwen3-ASR 0.6B (zh ko). Canary 1B v2 (nl el) is not rerun: report_199 reads #117's run of the
#         shipped v14 files (results-117, @kvq4), whose harness gave Ultra the same texts as today's
# disfl   both 8-bit models in verbatim and clean mode, and Parakeet Ultra, on DisfluencySpeech and AMI
#
# Several phases share one queue, so P and MEM_BUDGET cap them together (job_mem in run_166.sh counts the 2B's
# fp32 files as 9.5 GB, so two never run at once). Results: $WORK/$RES/<engine>/<set>[@auto|@clean].jsonl; logs:
# $WORK/logs-199/<phases joined by +>/. Every job resumes, so a stopped phase is simply started again.
# Score with asrbench.report_199.
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-199}
NAME=${PHASE// /+}
JOBS=$WORK/logs-199/jobs-$NAME.txt
mkdir -p "$WORK/logs-199"
: > "$JOBS"
# Sets in three groups of about 600 clips, one job each.
GROUPS_HINTED=("fleurs-en ls-clean ls-other"
               "fleurs-es fleurs-fr fleurs-de fleurs-it fleurs-pt fleurs-nl fleurs-pl fleurs-el"
               "fleurs-ar fleurs-ja fleurs-ko fleurs-vi fleurs-zh")
GROUPS_AUTO=("fleurs-en fleurs-es fleurs-fr fleurs-de fleurs-it" "fleurs-pt fleurs-nl fleurs-pl fleurs-el"
             "fleurs-ar fleurs-ja fleurs-ko fleurs-vi fleurs-zh")
ONNX="cohere-transcribe-2-0-fp32 cohere-transcribe-2-0-int8 cohere-transcribe-2-0-int4
      cohere-transcribe-2-0-nano-fp32 cohere-transcribe-2-0-nano-int8 cohere-transcribe-2-0-nano-int4"
GGUF="cohere-transcribe-2-0-gguf-q8_0 cohere-transcribe-2-0-gguf-q4_k_m
      cohere-transcribe-2-0-nano-gguf-q8_0 cohere-transcribe-2-0-nano-gguf-q4_k_m"
for ph in $PHASE; do
case "$ph" in
  ladder) for e in $ONNX; do for g in "${GROUPS_HINTED[@]}"; do echo "--engine $e $g"; done; done >> "$JOBS" ;;
  gguf)
    : "${COHERE2_SERVE:?set COHERE2_SERVE to the cohere2_serve binary from tools/cohere2/ggml/build.sh}"
    for e in $GGUF; do for g in "${GROUPS_HINTED[@]}"; do echo "--engine $e $g"; done; done >> "$JOBS" ;;
  auto) for e in $ONNX; do for g in "${GROUPS_AUTO[@]}"; do echo "--engine $e --auto $g"; done; done >> "$JOBS" ;;
  today)
    {
      echo "--engine parakeet-ultra fleurs-en ls-clean ls-other"
      echo "--engine parakeet-ultra fleurs-es fleurs-fr fleurs-de fleurs-it fleurs-pt fleurs-nl fleurs-pl fleurs-el"
      echo "--engine nemotron-3-5-streaming-1120ms fleurs-ar fleurs-vi"
      echo "--engine parakeet-ja-ctc fleurs-ja"
      echo "--engine qwen3-asr-0-6b fleurs-zh fleurs-ko"
    } >> "$JOBS" ;;
  disfl)
    {
      for e in cohere-transcribe-2-0-int8 cohere-transcribe-2-0-nano-int8; do
        echo "--engine $e disfl ami-ihm"
        echo "--engine $e --transcript-mode clean disfl ami-ihm"
      done
      echo "--engine parakeet-ultra disfl ami-ihm"
    } >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
# The 2B fp32 jobs (one at a time) are spread through the queue: it starts jobs in order and stops at the first
# one over MEM_BUDGET, so two of them in a row would hold everything after them back.
grep -e "-2-0-fp32 " "$JOBS" > "$JOBS.big" || true
grep -v -e "-2-0-fp32 " "$JOBS" > "$JOBS.rest" || true
nbig=$(wc -l < "$JOBS.big")
every=$(( nbig > 0 ? ($(wc -l < "$JOBS.rest") + nbig - 1) / nbig : 1 ))
awk -v every="$every" -v bigfile="$JOBS.big" 'BEGIN { while ((getline line < bigfile) > 0) big[++nb] = line }
  (NR - 1) % every == 0 && b < nb { print big[++b] } { print }
  END { while (b < nb) print big[++b] }' "$JOBS.rest" > "$JOBS"
rm -f "$JOBS.big" "$JOBS.rest"
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$WORK/logs-199/$NAME MOD=asrbench.queued_run P=${P:-4} \
  MEM_BUDGET=${MEM_BUDGET:-17} "$HERE/run_166.sh"
grep -q ", 0 failed" "$WORK/logs-199/$NAME/run_166.done"
