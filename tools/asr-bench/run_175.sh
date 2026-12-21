#!/usr/bin/env bash
# run_175.sh — #175's decodes through run_166.sh's game-gated, memory-capped queue:
#
#   WORK=$WORK PHASE='tr|tr400|indic|omni|eu ...' [RES=results-175] [P=4] [MEM_BUDGET=12] \
#     choom -n 500 -- nice -n 19 tools/asr-bench/run_175.sh
#
# tr     the Turkish Zipformer (streaming 640 / 320 ms, full context) and Whisper turbo on FLEURS-tr
# tr400  the same on fleurs-tr-400 (FLEURS-tr's 100 are in it: copy their lines into fleurs-tr-400.jsonl first
#        and only the other 300 decode)
# indic  Shruti on each Indic FLEURS set; Whisper turbo where the app offers it (hinted, as a user who picked
#        the language), Nemotron 3.5 on Hindi (the app's Hindi engine)
# omni   Omnilingual ASR 300M CTC v2 on the Indic sets, the languages turbo can't write, and en/es/tr
# eu     Orukeet, Parakeet Ultra and Parakeet v3 on the 25 European FLEURS sets and the English/VoxPopuli sets
#
# Several phases (PHASE="indic omni eu") share one queue, so P and MEM_BUDGET cap them together.
# Results: $WORK/$RES/<engine>/<set>.jsonl; logs: $WORK/logs-175/<phases joined by +>/. Every job resumes, so a stopped
# phase is simply started again. Score with asrbench.report_175 (Indic, Turkish, Omnilingual) and
# asrbench.report_114 (European).
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-175}
NAME=${PHASE// /+}
JOBS=$WORK/logs-175/jobs-$NAME.txt
mkdir -p "$WORK/logs-175"
: > "$JOBS"
INDIC="as bn gu hi kn ml mr ne pa sd ta te ur"
TURBO_INDIC="gu hi kn mr ta te ur"  # SttEngineCatalog.WHISPER_TURBO_HINTS among them
EU="en es de fr it pt pl nl sv cs uk ru fi ro el hu bg hr da et lv lt mt sk sl"
for ph in $PHASE; do
case "$ph" in
  tr)
    {
      for e in zipformer-tr-streaming-640ms zipformer-tr-streaming-320ms zipformer-tr-offline; do
        echo "--engine $e fleurs-tr"
      done
      echo "--engine whisper-turbo fleurs-tr"
    } >> "$JOBS" ;;
  tr400)
    for e in zipformer-tr-streaming-640ms zipformer-tr-streaming-320ms zipformer-tr-offline whisper-turbo; do
      echo "--engine $e fleurs-tr-400"
    done >> "$JOBS" ;;
  indic)
    {
      for l in $INDIC; do echo "--engine shruti-$l fleurs-$l"; done
      for l in $TURBO_INDIC; do echo "--engine whisper-turbo fleurs-$l"; done
      echo "--engine nemotron-3-5-streaming-1120ms fleurs-hi"
    } >> "$JOBS" ;;
  omni)
    sets=$(for l in $INDIC am ka km lo my en es tr; do printf 'fleurs-%s ' "$l"; done)
    # one job per four sets (a job never shares a set with another)
    xargs -n 4 <<< "$sets" | sed 's/^/--engine omnilingual-300m-ctc-v2 /' >> "$JOBS" ;;
  eu)
    sets=$(for l in $EU; do printf 'fleurs-%s ' "$l"; done; echo ls-clean ls-other ami-ihm vox-en vox-de vox-es vox-fr vox-it)
    for e in orukeet parakeet-ultra parakeet-tdt-0-6b-v3; do
      xargs -n 11 <<< "$sets" | sed "s/^/--engine $e /"
    done >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
# Whisper turbo jobs alternate with the others: the queue starts jobs in order and stops at the first one over
# MEM_BUDGET, so a run of turbo jobs (~3 GB each) would hold the small ones back.
grep "whisper-turbo" "$JOBS" > "$JOBS.turbo" || true
grep -v "whisper-turbo" "$JOBS" > "$JOBS.rest" || true
paste -d '\n' "$JOBS.turbo" "$JOBS.rest" | grep -v '^$' > "$JOBS" || true
rm -f "$JOBS.turbo" "$JOBS.rest"
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$WORK/logs-175/$NAME MOD=asrbench.queued_run P=${P:-4} \
  MEM_BUDGET=${MEM_BUDGET:-12} "$HERE/run_166.sh"
grep -q ", 0 failed" "$WORK/logs-175/$NAME/run_166.done"
