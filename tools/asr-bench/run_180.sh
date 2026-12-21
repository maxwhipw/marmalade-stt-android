#!/usr/bin/env bash
# run_180.sh — #180's decodes (Omnilingual ASR 300M CTC v2 against Whisper turbo) through run_166.sh's game-gated,
# memory-capped queue:
#
#   WORK=$WORK PHASE='turbo omni svq pairs' [RES=results-180] [P=4] [MEM_BUDGET=12] \
#     choom -n 500 -- nice -n 19 tools/asr-bench/run_180.sh
#
# turbo  Whisper turbo on every FLEURS set of a language it is the recommended engine for (and Hindi): hinted
#        with the set's language, and on auto-detect with the set's language as the spoken one (@auto@spoken,
#        how the app runs the languages it offers no hint for: fa sw th hy ta)
# omni   Omnilingual ASR on the same sets, the nine languages no engine covers, and en/es
# svq    both engines on SVQ's clean recordings (svq-<lang>, prepare_data), outside FLEURS, whose train split
#        Omnilingual ASR trained on: turbo hinted (and on auto for Tamil), Nemotron 3.5 on Hindi
# pairs  the bilingual users' runs (hi+en, ta+en, es+en, ur+en): turbo on auto-detect and turbo hinted with the
#        other language on FLEURS English, Nemotron 3.5 hinted and on auto on Hindi and English, Parakeet Ultra
#        on English and Spanish
#
# Several phases share one queue, so P and MEM_BUDGET cap them together. Results: $WORK/$RES/<engine>/<set>.jsonl;
# logs: $WORK/logs-180/<phases joined by +>/. Every job resumes, so a stopped phase is simply started again.
# Score with asrbench.report_175 (per language) and asrbench.report_180 (the language pairs).
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-180}
NAME=${PHASE// /+}
JOBS=$WORK/logs-180/jobs-$NAME.txt
mkdir -p "$WORK/logs-180"
: > "$JOBS"
# Languages Whisper turbo is recommended for (EngineRecommender) that have a FLEURS set on the bench host.
TURBO="tr nb he ur fa sw th hy ta te kn gu mr"
TURBO_AUTO="fa sw th hy ta"   # in WHISPER_TURBO_LANGUAGES but not WHISPER_TURBO_HINTS: the app detects them
MISSING="ml ne pa as sd am ka my km"   # EngineLanguages.WHISPER_TURBO_UNUSABLE without bn and lo
SVQ="gu kn ta te ur hi id"   # prepare_data's SVQ_LOCALES
for ph in $PHASE; do
case "$ph" in
  turbo)
    {
      for l in $TURBO hi; do
        [[ " $TURBO_AUTO " == *" $l "* ]] || echo "--engine whisper-turbo fleurs-$l"
      done
      for l in $TURBO_AUTO; do echo "--engine whisper-turbo --auto --spoken fleurs-$l"; done
    } >> "$JOBS" ;;
  omni)
    sets=$(for l in $TURBO hi en es $MISSING; do printf 'fleurs-%s ' "$l"; done)
    # one job per four sets (a job never shares a set with another)
    xargs -n 4 <<< "$sets" | sed 's/^/--engine omnilingual-300m-ctc-v2 /' >> "$JOBS" ;;
  svq)
    {
      for l in $SVQ; do echo "--engine whisper-turbo svq-$l"; done
      echo "--engine whisper-turbo --auto --spoken svq-ta"
      echo "--engine nemotron-3-5-streaming-1120ms svq-hi"
      xargs -n 4 <<< "$(for l in $SVQ; do printf 'svq-%s ' "$l"; done)" | sed 's/^/--engine omnilingual-300m-ctc-v2 /'
    } >> "$JOBS" ;;
  pairs)
    {
      echo "--engine whisper-turbo --auto --spoken fleurs-hi"
      echo "--engine whisper-turbo --auto --spoken fleurs-ur"
      echo "--engine whisper-turbo --auto fleurs-en"
      echo "--engine whisper-turbo --auto fleurs-es"
      echo "--engine whisper-turbo --hint hi fleurs-en"
      echo "--engine whisper-turbo --hint ur fleurs-en"
      echo "--engine nemotron-3-5-streaming-1120ms fleurs-hi"
      echo "--engine nemotron-3-5-streaming-1120ms --auto fleurs-hi fleurs-en"
      echo "--engine nemotron-3-5-streaming-1120ms --hint hi fleurs-en"
      echo "--engine parakeet-ultra fleurs-en fleurs-es"
    } >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
# Whisper turbo jobs alternate with the others: the queue starts jobs in order and stops at the first one over
# MEM_BUDGET, so a run of turbo jobs (~3 GB each) would hold the small ones back.
grep "whisper-turbo" "$JOBS" > "$JOBS.turbo" || true
grep -v "whisper-turbo" "$JOBS" > "$JOBS.rest" || true
paste -d '\n' "$JOBS.turbo" "$JOBS.rest" | grep -v '^$' > "$JOBS" || true
rm -f "$JOBS.turbo" "$JOBS.rest"
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$WORK/logs-180/$NAME MOD=asrbench.queued_run P=${P:-4} \
  MEM_BUDGET=${MEM_BUDGET:-12} "$HERE/run_166.sh"
grep -q ", 0 failed" "$WORK/logs-180/$NAME/run_166.done"
