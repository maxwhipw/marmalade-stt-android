#!/usr/bin/env bash
# run_203.sh — #203: DF3 at 6 dB under Cohere Transcribe 2.0 Nano, one job per cell through run_166.sh's queue:
#
#   WORK=$WORK C=$C NOISE=$NOISE SVQ=<dir of SVQ parquets> DF=<deep-filter 0.5.6> [MORE="--more es-clean=400"] \
#     [P=4] [THREADS=4] [MEM_BUDGET=12] choom -n 500 -- taskset -c <cores> nice -n 19 tools/asr-bench/run_203.sh
#
# Corpus, the cells (asrbench/df3_nano.py: streams, decodes, gate, then the streams are deleted), score ->
# $C/tables.md. Every step resumes. A rerun: MORE with every earlier rerun's flags too. `touch $C/pause` stops the
# jobs as a game does, removing the file lets them carry on.
set -euo pipefail
: "${WORK:?}" "${C:?}" "${NOISE:?}" "${SVQ:?}" "${DF:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
export PY=${PY:-$WORK/venv/bin/python} ORT_DISABLE_TELEMETRY=1
mkdir -p "$C"
GAME=${GAME_CHECK:-$HOME/.local/bin/game-running}
printf '#!/bin/sh\n[ -e "%s/pause" ] && exit 0\nexec "%s"\n' "$C" "$GAME" > "$C/paused-or-game"
chmod +x "$C/paused-or-game"
cd "$HERE"
# shellcheck disable=SC2086
"$PY" -m asrbench.df3_nano corpus --work "$WORK" --out "$C" --noise-root "$NOISE" --svq "$SVQ" ${MORE:-}
"$PY" -m asrbench.df3_nano sizes --out "$C"
"$PY" -m asrbench.df3_nano jobs --out "$C" --deep-filter "$DF" --threads "${THREADS:-4}" > "$C/jobs.txt"
rm -f "$C/logs/run_166.done"
P=${P:-4} MEM_BUDGET=${MEM_BUDGET:-12} JOBS="$C/jobs.txt" MOD=asrbench.df3_nano GAME_CHECK="$C/paused-or-game" ./run_166.sh
grep -q ", 0 failed" "$C/logs/run_166.done"
"$PY" -m asrbench.df3_nano score --out "$C" > "$C/tables.md"
echo "scored: $C/tables.md"
