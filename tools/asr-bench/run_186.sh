#!/usr/bin/env bash
# run_186.sh — #186's voice isolation bench: VoxLock's distilled students and Alkove Focus against today's
# pipeline, DF3 at 6 dB and VoxLock, on #166's cells, through run_166.sh's game-gated queue.
#
#   WORK=$WORK C=$C NOISE=$NOISE DF=<deep-filter 0.5.6> MODELS=<dir> ALKOVE_PY=<unpacked alkove wheel> \
#     ULTRA=<Parakeet Ultra's 4-bit files> [KRISP=<Krisp benchmark dir>] [PHASES="corpus prep refs run score"] \
#     choom -n 500 -- taskset -c <cores> nice -n 19 tools/asr-bench/run_186.sh
#
# MODELS holds voxlock/ (VoxLock's enroll.onnx + chunk_int8.onnx, HF 1df3074a), the students' folders
# x7-longcall-fd64x4-h256/ and x5-fd64x4-h128/ (enroll.onnx, chunk files and HOP from each student's onnx/
# folder, HF 5fe7d0f2) and alkove/ (the focus, cue and timbre .alk files). Phases: corpus (#166's seeded cells
# plus #170's AMI meetings and, with KRISP, the Krisp benchmark), prep (every candidate), refs (today's
# end-of-dictation run, which also writes the gate's references, alone so no two jobs write them), run (decode
# on Parakeet Ultra, 110M and Whisper turbo, and the other candidates' gate runs), score -> $C/tables.md. Every step
# resumes, so a stopped run is simply started again.
set -euo pipefail
: "${WORK:?}" "${C:?}" "${NOISE:?}" "${DF:?}" "${MODELS:?}" "${ALKOVE_PY:?}" "${ULTRA:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${PY:-$WORK/venv/bin/python}
PHASES=${PHASES:-corpus prep refs run score}
export PYTHONPATH=$ALKOVE_PY
mkdir -p "$C/jobs"

# Cells: #166's, without the 20 and 10 dB noise levels (road, TV, kitchen, fan) where every cleanup was
# within a point; the phantom cells; AMI meetings; Krisp if present.
CELLS='^(clean|quiet|road-5|road-0|tv-5|tv-0|kitchen-0|fan-0|talker-10|talker-5|talker-0|room|room-road10|fleurs|(de|es|fr|it)-(clean|road5)|svq-bg|svq-clean|meet-10|meet-20|phantom-.*|krisp-.*)$'
ISO="vl-live,vl-live+df3-al6,x7-live,x7-live+df3-al6,x7q-live,x5-live,alk-none,alk-none+df3-al6,alk-learn,alk-learn+df3-al6,alk-print,vl-sample,x7-sample"
CANDS="softagc,df3-al6,$ISO"
# 110M: the sample modes and x5 left out; turbo (slow on the host): seven candidates on ten cells
CANDS_110M="softagc,df3-al6,vl-live,vl-live+df3-al6,x7-live,x7-live+df3-al6,x7q-live,alk-none,alk-learn,alk-learn+df3-al6,alk-print"
CANDS_TURBO="softagc df3-al6 vl-live x7-live x7-live+df3-al6 alk-none alk-learn"
TURBO_CELLS=("^(clean|road-0|talker-5)\$" "^(talker-0|room|meet-10)\$" "^(fleurs|de-clean|fr-clean|es-road5)\$")
TURN_CANDS="df3-al6 vl-live vl-live+df3-al6 x7-live x7-live+df3-al6 x7q-live alk-none alk-learn alk-learn+df3-al6"
TURN_CELLS='^(clean|road-0|tv-5|fan-0|talker-10|talker-5|talker-0|room-road10|fleurs|phantom-(road|tv|kitchen|fan))$'

phase() {  # phase <name>; job lines in $C/jobs/<name>.txt
  rm -f "$C/logs/$1/run_166.done"
  WORK=$WORK C=$C JOBS="$C/jobs/$1.txt" LOGS="$C/logs/$1" MOD=asrbench.cleanup P=${2:-${P:-6}} "$HERE/run_166.sh"
  grep -q ", 0 failed" "$C/logs/$1/run_166.done" || { echo "phase $1 had failures: see $C/logs/$1" >&2; exit 1; }
}

for ph in $PHASES; do
  case $ph in
    corpus)
      echo "corpus --noise-root $NOISE --ami $WORK/raw/ami ${KRISP:+--krisp $KRISP}" > "$C/jobs/corpus.txt"
      phase corpus 1 ;;
    prep)
      echo "prep --workers 6 --deep-filter $DF --voxlock $MODELS/voxlock --students $MODELS --alkove $MODELS/alkove" \
        "--cands $CANDS --cells '$CELLS'" > "$C/jobs/prep.txt"
      phase prep 1 ;;
    refs)
      echo "turn --cands softagc --cells '$TURN_CELLS'" > "$C/jobs/refs.txt"
      phase refs 1 ;;
    run)
      {
        # small jobs first: run_166.sh stops starting jobs at the first that doesn't fit the memory budget;
        # each turbo job between two small ones, so turbo's long tail starts early
        small=()
        for c in $TURN_CANDS; do small+=("turn --cands $c --cells '$TURN_CELLS'"); done
        for c in ${CANDS_110M//,/ }; do small+=("decode --engine parakeet-tdt-110m-en --cands $c --cells '$CELLS'"); done
        for c in ${CANDS//,/ }; do small+=("decode --engine parakeet-ultra --model-dir $ULTRA --cands $c --cells '$CELLS'"); done
        turbo=()
        for c in $CANDS_TURBO; do for g in "${TURBO_CELLS[@]}"; do turbo+=("decode --engine whisper-turbo --cands $c --cells '$g'"); done; done
        i=0
        for t in "${turbo[@]}"; do
          echo "$t"
          for _ in 1 2; do [ $i -lt ${#small[@]} ] && echo "${small[$i]}"; i=$((i + 1)); done
        done
        while [ $i -lt ${#small[@]} ]; do echo "${small[$i]}"; i=$((i + 1)); done
      } > "$C/jobs/run.txt"
      phase run ;;
    score)
      (cd "$HERE" && "$PY" -m asrbench.cleanup score --work "$WORK" --out "$C" \
        --engines parakeet-ultra,parakeet-tdt-110m-en,whisper-turbo --cands "$CANDS") > "$C/tables.md"
      echo "scored: $C/tables.md" ;;
  esac
done
