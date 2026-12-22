#!/usr/bin/env bash
# run_166.sh — run the #165/#166 cleanup bench's decode and turn jobs, a few at a time, only while no
# game is running on the bench machine.
#
#   WORK=$WORK C=$C JOBS=jobs.txt [P=6] GAME_CHECK=~/.local/bin/game-running tools/asr-bench/run_166.sh
#
# JOBS: one `python -m $MOD ...` argument list per line (MOD defaults to asrbench.cleanup),
# e.g. `decode --engine parakeet-ultra --cands softagc --cells '^(clean|quiet)$'`. Lines go through
# the shell, so quote regexes. --work and --out are added. Every job is resumable (each writes one
# line per clip), so a job stopped part-way is simply started again. A job reads which clips are done
# when it starts a cell: never give two jobs the same cell, and split a slow engine's cells across jobs.
#
# GAME_CHECK: a command that exits 1 when no game is running (anything else, or a missing command,
# counts as a game). A job starts only after two clean checks MIN_GAP seconds apart; while jobs run
# it is checked every 30 s, and on a game every running job is killed by its process group and goes
# back on the queue. Logs: $LOGS/job-<n>.log (LOGS defaults to $C/logs); $LOGS/run_166.done when the
# queue is empty.
#
# Memory (#172, after a bench helped run the machine out of memory): P caps the jobs, MEM_BUDGET caps the
# sum of their estimated sizes in GB (see job_mem: turbo, Canary 1B and Qwen3 ~3, Inworld ~2, Ultra ~1.5, the Cohere
# Transcribe 2B in fp32 ~9.5), and a job
# starts only while MemAvailable is at least MIN_AVAIL GB. If nothing runs and memory stays short for
# GIVE_UP seconds, the runner stops with a "low memory" line in run_166.done; started again, it carries on.
# Start it with a raised OOM score, so the OOM killer takes the bench before the desktop (jobs started
# over ssh can inherit a score that protects them):  choom -n 500 -- taskset -c ... nice -n 19 run_166.sh
set -uo pipefail
: "${WORK:?}" "${C:?}" "${JOBS:?}"
P=${P:-6}
MEM_BUDGET=${MEM_BUDGET:-12}
MIN_AVAIL=${MIN_AVAIL:-20}
GIVE_UP=${GIVE_UP:-1800}
TICK=${TICK:-30}             # seconds between checks (the test shortens it)
MEMINFO=${MEMINFO:-/proc/meminfo}
MIN_GAP=${MIN_GAP:-180}
GAME_CHECK=${GAME_CHECK:-$HOME/.local/bin/game-running}
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${PY:-$WORK/venv/bin/python}
MOD=${MOD:-asrbench.cleanup}  # #172 runs asrbench.df3_langs's refs through the same queue
LOGS=${LOGS:-$C/logs}
mkdir -p "$LOGS"
mapfile -t queue < <(grep -v '^\s*\(#\|$\)' "$JOBS")
declare -A running=()   # pgid -> job index
declare -a status=()    # job index -> "" | running | done | failed
declare -a pids=()      # job index -> pid (for its exit status)
for i in "${!queue[@]}"; do status[$i]=""; done

game() { [ ! -x "$GAME_CHECK" ] && return 0; "$GAME_CHECK" >/dev/null 2>&1; [ $? -ne 1 ]; }

# job_mem <job line>: its estimated peak size in tenths of a GB.
job_mem() {
  case "$1" in
    *cohere-transcribe-2-0-fp32*) echo 95 ;;  # #199: the 2B's fp32 ONNX files, ~9 GB resident
    *cohere-transcribe-2-0-int[48]*|*cohere-transcribe-2-0-gguf-q8_0*|*cohere-transcribe-2-0-nano-fp32*) echo 35 ;;
    *cohere-transcribe-2-0-gguf-q4_k_m*) echo 20 ;;
    *cohere-transcribe*) echo 15 ;;
    cell\ *) echo 20 ;;  # #203: a df3_nano cell (the Nano, its cleanup workers)
    *whisper-turbo*|*canary-1b*|*qwen3*|*fire-red*) echo 30 ;;  # #206: FireRedASR2 CTC int8, 0.78 GB file
    *gigaam-multilingual*) echo 25 ;;  # #207: the 776M encoder in int8 (~0.8 GB) and its activations
    *--weights*) echo 20 ;;  # #196: an asrbench.inworld prep worker (one 58-64M-parameter fp32 model in torch)
    *parakeet*|*nemotron*) echo 15 ;;
    *canary-180m*) echo 10 ;;
    turn*) echo 5 ;;
    *) echo 10 ;;
  esac
}
avail_gb() { awk '/^MemAvailable:/ { print int($2 / 1048576) }' "$MEMINFO"; }

wait_clear() {
  local first=""
  while :; do
    if game; then first=""; echo "$(date +%T) game running: waiting"; sleep 60; continue; fi
    [ -z "$first" ] && { first=$(date +%s); sleep "$TICK"; continue; }
    [ $(( $(date +%s) - first )) -ge "$MIN_GAP" ] && return 0
    sleep "$TICK"
  done
}

stop_all() {
  for g in "${!running[@]}"; do
    kill -TERM -- "-$g" 2>/dev/null
    status[${running[$g]}]=""
    unset "running[$g]"
  done
  sleep 5
}

start() {
  local i=$1
  # shellcheck disable=SC2086
  (cd "$HERE" && eval exec setsid env ORT_DISABLE_TELEMETRY=1 OMP_NUM_THREADS=1 nice -n 19 \
     "$PY" -m "$MOD" ${queue[$i]} --work "$WORK" --out "$C") >> "$LOGS/job-$i.log" 2>&1 &
  local pid=$!
  sleep 1
  running[$(ps -o pgid= -p $pid 2>/dev/null | tr -d ' ' || echo $pid)]=$i
  pids[$i]=$pid
  status[$i]=running
  echo "$(date +%T) start job $i: ${queue[$i]}"
}

wait_clear
while :; do
  # reap finished jobs
  for g in "${!running[@]}"; do
    if ! kill -0 -- "-$g" 2>/dev/null; then
      i=${running[$g]}
      unset "running[$g]"
      wait "${pids[$i]}" 2>/dev/null
      rc=$?  # a SystemExit with a message leaves no Traceback (#172's first corpus run)
      if [ "$rc" -ne 0 ] || grep -q "Traceback" "$LOGS/job-$i.log"; then status[$i]=failed; echo "$(date +%T) job $i FAILED ($rc)"
      else status[$i]=done; echo "$(date +%T) job $i done"; fi
    fi
  done
  if game; then echo "$(date +%T) game started: stopping ${#running[@]} jobs"; stop_all; wait_clear; short=""; continue; fi
  pending=()
  for i in "${!queue[@]}"; do [ -z "${status[$i]}" ] && pending+=("$i"); done
  if [ ${#pending[@]} -eq 0 ] && [ ${#running[@]} -eq 0 ]; then break; fi
  used=0
  for g in "${!running[@]}"; do used=$(( used + $(job_mem "${queue[${running[$g]}]}") )); done
  if [ ${#pending[@]} -gt 0 ] && [ "$(avail_gb)" -lt "$MIN_AVAIL" ]; then
    echo "$(date +%T) $(avail_gb) GB available (< $MIN_AVAIL): not starting jobs"
    if [ ${#running[@]} -eq 0 ]; then
      short=${short:-$(date +%s)}
      if [ $(( $(date +%s) - short )) -ge "$GIVE_UP" ]; then
        echo "$(date +%T) low memory for $GIVE_UP s with nothing running: stopping, ${#pending[@]} jobs left" \
          | tee "$LOGS/run_166.done"
        exit 2
      fi
    fi
    sleep "$TICK"; continue
  fi
  short=""
  for i in "${pending[@]}"; do
    [ ${#running[@]} -ge "$P" ] && break
    m=$(job_mem "${queue[$i]}")
    # the first job always fits, so one bigger than the budget still runs (alone)
    [ ${#running[@]} -gt 0 ] && [ $(( used + m )) -gt $(( MEM_BUDGET * 10 )) ] && break
    start "$i"
    used=$(( used + m ))
  done
  sleep "$TICK"
done
failed=0
for i in "${!queue[@]}"; do [ "${status[$i]}" = failed ] && failed=$((failed + 1)); done
echo "$(date +%T) queue empty, $failed failed" | tee "$LOGS/run_166.done"
