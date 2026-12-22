#!/usr/bin/env bash
# run_261.sh — #261's full accuracy rerun: every engine the app ships, on every set EngineQuality.SCORES rates it
# on, in one venv and one run, through run_166.sh's game-gated, memory-capped queue:
#
#   WORK=$WORK PHASE='en eu cjk world indic cis tr' [RES=results-261] [P=4] [MEM_BUDGET=10] \
#     choom -n 500 -- taskset -c <cores> nice -n 19 tools/asr-bench/run_261.sh
#
# en     the four English sets: every engine with an English row
# eu     FLEURS es de fr (seven engines), the other 21 of Parakeet Ultra's and Canary 1B v2's 25 languages (the
#        Cohere Nano in el it nl pl pt), and Russian (also turbo, GigaAM-v4 and GigaAM Multilingual)
# cjk    FLEURS ja, zh + AISHELL-1, ko + Zeroth-Korean
# world  FLEURS hi ar vi nb
# indic  Omnilingual ASR's languages (FLEURS, and SVQ for gu kn te ta) with Whisper turbo where SCORES rates it
# cis    GigaAM Multilingual's languages (kk ky uz be tg az hy ka) and Swahili: turbo, Omnilingual, GigaAM
# tr     FLEURS-tr's 400 clips (#245's set): turbo, Nemotron 3.5 and Qwen3-ASR (kulak: KULAK=1, once its engine is
#        in engines.py, #259)
# qwen3x Qwen3-ASR against Whisper turbo in yue th id fil fa ms mk (Max, 2026-12-20): new rows
# qwen3  #305: every Qwen3-ASR cell of the phases above, one job per set, and turbo's Thai to pair it with (the
#         first run decoded Qwen3 with sherpa's 128-token cap, which the app raises); score with report_305
# detect the Cohere Nano on auto-detect on FLEURS el en pl, against the same sets with the language told (eu, en)
# phrases #204's short Polish phrases (fleurs-pl-c0 c30 c40 v0 v30, quiet_sets.py --chunks), the Nano told and on
#        auto, through #204's --no-agc --soft-agc: run it with RES=results-261-pl and score with report_204
#
# Every engine runs as the app runs it: its shipped files (engines.py ENGINES, cohere2.APP_ENGINES,
# granite.APP_ENGINES), 2 threads, the set's language as the hint where the engine takes one. Whisper turbo is
# hinted where the app offers its hint (WHISPER_TURBO_HINTS) and on auto-detect with the spoken language's token
# budget elsewhere (--auto --spoken: ta hy sw kk uz be tg az, and yue th fil fa ms mk), as #184 and #207 ran it.
#
# Results: $WORK/$RES/<engine>/<set>[@auto@spoken].jsonl; logs: $LOGROOT/<phases joined by +>/ (LOGROOT
# defaults to $WORK/logs-261). Every job resumes. DRY=1 prints the job list.
# Score with asrbench.report_261 (after report_181's cleanup for the tr sets).
set -euo pipefail
: "${WORK:?}" "${PHASE:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
RES=${RES:-results-261}
NAME=${PHASE// /+}
LOGROOT=${LOGROOT:-$WORK/logs-261}
JOBS=$LOGROOT/jobs-$NAME.txt
mkdir -p "$LOGROOT"
: > "$JOBS"

TURBO=whisper-turbo C180=canary-180m-flash C1B=canary-1b-v2 NEMO=nemotron-3-5-streaming-1120ms QWEN=qwen3-asr-0-6b
P110=parakeet-tdt-110m-en ULTRA=parakeet-ultra NANO=cohere-transcribe-2-nano GRANITE=granite-speech-5-470m
PJA=parakeet-ja OMNI=omnilingual-300m-ctc-v2 GV4=gigaam-v4-rnnt GML=gigaam-multilingual-v2-rnnt
XASR=xasr-zh-en-int8-streaming-960ms
EN="ls-clean ls-other fleurs-en ami-ihm"
EU21="bg cs da el et fi hr hu it lt lv mt nl pl pt ro sk sl sv uk"
sets() { for l in "$@"; do printf 'fleurs-%s ' "$l"; done; }
job() { echo "--engine $*"; }

for ph in $PHASE; do
case "$ph" in
  en)
    {
      # turbo and Qwen3 are the slow ones: a job per set
      for s in $EN; do job $TURBO "$s"; job $QWEN "$s"; done
      for e in $C180 $C1B $NEMO $P110 $ULTRA $NANO $GRANITE; do job $e $EN; done
    } >> "$JOBS" ;;
  eu)
    {
      job $TURBO "$(sets es de fr)"; job $QWEN "$(sets es de fr)"
      for e in $C180 $NEMO $NANO; do job $e "$(sets es de fr)"; done
      # Ultra and Canary 1B v2 in all 25 but English: five jobs each
      xargs -n 5 <<< "$(sets es de fr ru $EU21)" | sed "s/^/--engine $ULTRA /"
      xargs -n 5 <<< "$(sets es de fr ru $EU21)" | sed "s/^/--engine $C1B /"
      job $NANO "$(sets el it nl pl pt)"
      job $TURBO fleurs-ru; job $GV4 fleurs-ru; job $GML fleurs-ru
    } >> "$JOBS" ;;
  cjk)
    {
      job $TURBO fleurs-ja; job $TURBO fleurs-zh aishell1; job $TURBO fleurs-ko zeroth-ko
      job $QWEN fleurs-ja; job $QWEN fleurs-zh aishell1; job $QWEN fleurs-ko zeroth-ko
      job $NEMO fleurs-ja fleurs-zh aishell1 fleurs-ko zeroth-ko
      job $NANO fleurs-ja fleurs-zh aishell1 fleurs-ko zeroth-ko
      job $PJA fleurs-ja; job $XASR fleurs-zh aishell1
    } >> "$JOBS" ;;
  world)
    {
      job $TURBO "$(sets hi ar)"; job $TURBO "$(sets vi nb)"
      job $QWEN "$(sets hi ar vi)"; job $NEMO "$(sets hi ar vi nb)"; job $NANO "$(sets ar vi)"
    } >> "$JOBS" ;;
  indic)
    {
      job $OMNI "$(sets gu kn te ta)" svq-gu svq-kn svq-te svq-ta
      job $OMNI "$(sets ml ne pa as sd am ka my km mr)"
      job $TURBO "$(sets gu kn te mr)"; job $TURBO svq-gu svq-kn svq-te
      job $TURBO --auto --spoken fleurs-ta svq-ta
    } >> "$JOBS" ;;
  cis)
    {
      job $OMNI "$(sets kk ky uz be tg az hy sw)"
      job $GML "$(sets kk ky uz be)"; job $GML "$(sets tg az hy ka)"
      job $TURBO --auto --spoken "$(sets kk uz be tg)"; job $TURBO --auto --spoken "$(sets az hy sw)"
    } >> "$JOBS" ;;
  tr)
    {
      job $TURBO fleurs-tr-400; job $QWEN fleurs-tr-400; job $NEMO fleurs-tr-400
      if [ -n "${KULAK:-}" ]; then job kulak-tdt fleurs-tr-400; fi
    } >> "$JOBS" ;;
  qwen3x)
    {
      job $QWEN "$(sets yue th id fil)"; job $QWEN "$(sets fa ms mk)"
      job $TURBO --auto --spoken "$(sets yue th fil)"; job $TURBO --auto --spoken "$(sets fa ms mk)"
      job $TURBO fleurs-id
    } >> "$JOBS" ;;
  qwen3)
    {
      for s in fleurs-th fleurs-hi fleurs-tr-400 $EN "$(sets es de fr)" fleurs-ja fleurs-zh aishell1 fleurs-ko zeroth-ko \
               $(sets ar vi yue id fil fa ms mk); do job $QWEN "$s"; done
      job $TURBO --auto --spoken fleurs-th
    } >> "$JOBS" ;;
  detect) job $NANO --auto fleurs-el fleurs-en fleurs-pl >> "$JOBS" ;;
  phrases)
    for a in "" "--auto "; do
      job $NANO "$a--no-agc --soft-agc fleurs-pl-c0 fleurs-pl-c30 fleurs-pl-c40 fleurs-pl-v0 fleurs-pl-v30"
    done >> "$JOBS" ;;
  *) echo "unknown phase $ph" >&2; exit 1 ;;
esac
done
# Whisper turbo and Qwen3 jobs (~3 GB) alternate with the others (run_180.sh), so the small ones aren't held back.
grep -E "$TURBO|$QWEN" "$JOBS" > "$JOBS.big" || true
grep -vE "$TURBO|$QWEN" "$JOBS" > "$JOBS.rest" || true
paste -d '\n' "$JOBS.big" "$JOBS.rest" | grep -v '^$' > "$JOBS" || true
rm -f "$JOBS.big" "$JOBS.rest"
[ -n "${DRY:-}" ] && { cat "$JOBS"; exit 0; }  # DRY=1: print the jobs only
WORK=$WORK C=$WORK/$RES JOBS=$JOBS LOGS=$LOGROOT/$NAME MOD=asrbench.queued_run P=${P:-4} \
  MEM_BUDGET=${MEM_BUDGET:-10} "$HERE/run_166.sh"
grep -q ", 0 failed" "$LOGROOT/$NAME/run_166.done"
