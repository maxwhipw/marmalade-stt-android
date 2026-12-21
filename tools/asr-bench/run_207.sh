#!/usr/bin/env bash
# run_207.sh — #207's decodes (GigaAM-v4 and GigaAM-Multilingual-v2 against the app's engines) through run_166.sh's
# game-gated, memory-capped queue:
#
#   WORK=$WORK PHASE='gigaam rivals' [RES=results-207] [P=3] [MEM_BUDGET=9] \
#     choom -n 500 -- taskset -c 0-7,16-23 nice -n 19 tools/asr-bench/run_207.sh
#
# gigaam  GigaAM-Multilingual-v2 on every FLEURS set of its languages the bench host has, hinted (the set's language,
#         as a user who picked it) and on its "auto" slot (@auto: the encoder as sherpa-onnx runs it unpatched);
#         GigaAM-v4 on Russian
# rivals  the app's engines on the same sets: Parakeet Ultra and Canary 1B v2 (ru ro pl de es), Cohere Transcribe
#         2.0 Nano (pl de es), Whisper turbo hinted where the app hints it (ru pl de es) and on auto-detect with the
#         spoken language's budget elsewhere (ro kk uz be tg az hy), Omnilingual ASR (kk ky uz be tg az hy ka)
# vox     the same European engines on VoxPopuli pl ro de es (prepare_data vox-<lang>), outside FLEURS
#
# Models: $WORK/models/gigaam-v4-rnnt and gigaam-multilingual-v2-rnnt (tools/gigaam/export.py's output).
# Results: $WORK/$RES/<engine>/<set>.jsonl; logs: $WORK/logs-207/<phases joined by +>/. Every job resumes.
# Score with asrbench.report_207.
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-207}
NAME=${PHASE// /+}
JOBS=$WORK/logs-207/jobs-$NAME.txt
mkdir -p "$WORK/logs-207"
: > "$JOBS"
ML_SETS="ru ro pl de es kk ky uz be tg az hy ka"
EU="ru ro pl de es"
TURBO_HINTED="ru pl de es"          # in WHISPER_TURBO_HINTS
TURBO_AUTO="ro kk uz be tg az hy"   # offered without a hint (ky and ka: turbo isn't offered)
OMNI="kk ky uz be tg az hy ka"
sets() { for l in "$@"; do printf 'fleurs-%s ' "$l"; done; }
for ph in $PHASE; do
case "$ph" in
  gigaam)
    {
      # One job per two or three sets (a job never shares a set with another).
      xargs -n 3 <<< "$(sets $ML_SETS)" | sed 's/^/--engine gigaam-multilingual-v2-rnnt /'
      xargs -n 3 <<< "$(sets $ML_SETS)" | sed 's/^/--engine gigaam-multilingual-v2-rnnt --auto /'
      echo "--engine gigaam-v4-rnnt fleurs-ru"
    } >> "$JOBS" ;;
  rivals)
    {
      echo "--engine parakeet-ultra $(sets $EU)"
      echo "--engine canary-1b-v2 $(sets $EU)"
      echo "--engine cohere-transcribe-2-0-nano-int8 $(sets pl de es)"
      xargs -n 2 <<< "$(sets $TURBO_HINTED)" | sed 's/^/--engine whisper-turbo /'
      xargs -n 2 <<< "$(sets $TURBO_AUTO)" | sed 's/^/--engine whisper-turbo --auto --spoken /'
      xargs -n 4 <<< "$(sets $OMNI)" | sed 's/^/--engine omnilingual-300m-ctc-v2 /'
    } >> "$JOBS" ;;
  vox)
    # VoxPopuli (CC0, parliament speech): a check outside FLEURS, whose train split GigaAM may have trained on.
    {
      echo "--engine gigaam-multilingual-v2-rnnt vox-pl vox-ro vox-de vox-es"
      echo "--engine gigaam-multilingual-v2-rnnt --auto vox-pl vox-ro vox-de vox-es"
      echo "--engine parakeet-ultra vox-pl vox-ro vox-de vox-es"
      echo "--engine canary-1b-v2 vox-pl vox-ro vox-de vox-es"
      echo "--engine cohere-transcribe-2-0-nano-int8 vox-pl vox-de vox-es"
      echo "--engine whisper-turbo vox-pl vox-de"
      echo "--engine whisper-turbo vox-es"
      echo "--engine whisper-turbo --auto --spoken vox-ro"
    } >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
# Whisper turbo jobs alternate with the others (run_180.sh): a run of ~3 GB jobs would hold the small ones back.
grep "whisper-turbo" "$JOBS" > "$JOBS.turbo" || true
grep -v "whisper-turbo" "$JOBS" > "$JOBS.rest" || true
paste -d '\n' "$JOBS.turbo" "$JOBS.rest" | grep -v '^$' > "$JOBS" || true
rm -f "$JOBS.turbo" "$JOBS.rest"
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$WORK/logs-207/$NAME MOD=asrbench.queued_run P=${P:-3} \
  MEM_BUDGET=${MEM_BUDGET:-9} "$HERE/run_166.sh"
grep -q ", 0 failed" "$WORK/logs-207/$NAME/run_166.done"
