#!/usr/bin/env bash
# run_196.sh — #196's bench: Inworld Voice Isolator v1 (offline and realtime, alone and before DF3 at 6 dB)
# against today's pipeline, DF3 at 6 dB and x7-longcall, on #186's voice and noise cells, Parakeet Ultra only,
# through run_166.sh's game-gated queue.
#
#   WORK=$WORK C=$C NOISE=$NOISE DF=<deep-filter 0.5.6> STUDENTS=<dir with x7-longcall-fd64x4-h256/> \
#     ULTRA=<Parakeet Ultra's 4-bit files> KRISP=<Krisp benchmark dir with phone_calls/> \
#     IVENV=<venv with inworld-voice-isolation 1.0.0 + torch> WEIGHTS=<dir with Inworld's two .safetensors> \
#     [W=4 T=2] [PHASES="corpus prep inworld chains run score"] \
#     choom -n 500 -- taskset -c <cores> nice -n 19 tools/asr-bench/run_196.sh
#
# Phases: corpus (#186's seeded cells; Krisp's telephone set), prep (softagc, DF3 6 dB, x7-longcall and
# x7-longcall + DF3 in the harness venv), inworld (`asrbench.inworld prep` in $IVENV: W shards of T torch
# threads per checkpoint, one cell at a time in ORDER, voice cells first), chains (DF3 6 dB on each Inworld
# output, for the cells that checkpoint finished), run (Parakeet Ultra decodes), score -> $C/tables.md (against
# today) and $C/tables-df3.md (against DF3 6 dB). Every step resumes. Inworld is slow on a CPU (#196: about
# 0.66 s of audio per second on 8 workers x 2 threads), so a run stopped part-way still leaves whole cells:
# rerun `chains run score` and the finished ones are scored.
set -euo pipefail
: "${WORK:?}" "${C:?}" "${NOISE:?}" "${DF:?}" "${STUDENTS:?}" "${ULTRA:?}" "${KRISP:?}" "${IVENV:?}" "${WEIGHTS:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${PY:-$WORK/venv/bin/python}
PHASES=${PHASES:-corpus prep inworld chains run score}
W=${W:-4}
T=${T:-2}
mkdir -p "$C/jobs"

# The issue's cells: clean dictation, road, fan, TV at 0 dB, a second talker at 0 dB, AMI colleagues 10 dB
# under, Krisp's telephone recordings.
CELLS=${CELLS:-'^(clean|road-5|road-0|fan-0|tv-0|talker-0|meet-10|krisp-phone_calls)$'}
BASE="softagc,df3-al6,x7-live,x7-live+df3-al6"
INW=${INW:-"inw-rt inw-off"}  # the realtime checkpoint first: a stop part-way leaves the live-path answer done
CHAINS=$(for c in $INW; do printf "%s+df3-al6," "$c"; done); CHAINS=${CHAINS%,}
ORDER=${ORDER:-"talker-0 meet-10 tv-0 clean krisp-phone_calls road-0 fan-0 road-5"}
CANDS="$BASE,${INW// /,},$CHAINS"

complete() {  # complete <cand> <cell>: every stream of the cell made (ids are <dir>/<name>; Krisp's dir is krisp)
  local d=$2; case $2 in krisp-*) d=krisp ;; esac
  local want have
  want=$(find "$C/prep/softagc/$d" -name '*.npy' 2>/dev/null | wc -l)
  have=$(find "$C/prep/$1/$d" -name '*.npy' 2>/dev/null | wc -l)
  [ "$want" -gt 0 ] && [ "$have" -eq "$want" ] || { echo "$1 $2: $have of $want streams, skipped" >&2; return 1; }
}

phase() {  # phase <name> [P] [python] [module]; job lines in $C/jobs/<name>.txt
  rm -f "$C/logs/$1/run_166.done"
  WORK=$WORK C=$C JOBS="$C/jobs/$1.txt" LOGS="$C/logs/$1" PY=${3:-$PY} MOD=${4:-asrbench.cleanup} P=${2:-6} \
    "$HERE/run_166.sh"
  grep -q ", 0 failed" "$C/logs/$1/run_166.done" || { echo "phase $1 had failures: see $C/logs/$1" >&2; exit 1; }
}

for ph in $PHASES; do
  case $ph in
    corpus)
      echo "corpus --noise-root $NOISE --ami $WORK/raw/ami --krisp $KRISP" > "$C/jobs/corpus.txt"
      phase corpus 1 ;;
    prep)
      echo "prep --workers 6 --deep-filter $DF --students $STUDENTS --cands $BASE --cells '$CELLS'" > "$C/jobs/prep.txt"
      phase prep 1 ;;
    inworld)
      for c in $INW; do for cell in $ORDER; do for k in $(seq 0 $((W - 1))); do
        echo "prep --weights $WEIGHTS --cands $c --cells '^$cell\$' --threads $T --shard $k/$W"
      done; done; done > "$C/jobs/inworld.txt"
      phase inworld "$W" "$IVENV/bin/python" asrbench.inworld ;;
    chains)
      for c in $INW; do for cell in $ORDER; do
        complete "$c" "$cell" && echo "prep --workers 6 --deep-filter $DF --cands $c+df3-al6 --cells '^$cell\$'"
      done; done > "$C/jobs/chains.txt"
      [ -s "$C/jobs/chains.txt" ] && phase chains 1 ;;
    run)
      for c in ${BASE//,/ }; do
        echo "decode --engine parakeet-ultra --model-dir $ULTRA --cands $c --cells '$CELLS'"
      done > "$C/jobs/run.txt"
      for c in $INW; do  # the Inworld candidates on the cells their checkpoint finished
        done_cells=$(for cell in $ORDER; do complete "$c" "$cell" && complete "$c+df3-al6" "$cell" && echo "$cell"; done | paste -sd'|')
        [ -n "$done_cells" ] && for x in "$c" "$c+df3-al6"; do
          echo "decode --engine parakeet-ultra --model-dir $ULTRA --cands $x --cells '^($done_cells)\$'"
        done >> "$C/jobs/run.txt"
      done
      phase run ;;
    score)
      (cd "$HERE" && "$PY" -m asrbench.cleanup score --work "$WORK" --out "$C" --engines parakeet-ultra \
        --cands "$CANDS") > "$C/tables.md"
      (cd "$HERE" && "$PY" -m asrbench.cleanup score --work "$WORK" --out "$C" --engines parakeet-ultra \
        --cands "$CANDS" --base df3-al6) > "$C/tables-df3.md"
      echo "scored: $C/tables.md $C/tables-df3.md" ;;
  esac
done
