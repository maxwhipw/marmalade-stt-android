#!/bin/bash
# The #167 cleanup-tagger run on the benchmark host: build injected data, fine-tune from the #33 formatter,
# export, and run the dev and gold sets.
#   WORK=<asr-bench scratch dir with format-33/> OUT=<run dir> tools/cleanup-tagger/run_167.sh [data|train|export|eval]...
# r1: the defaults. r2: DATA_ARGS="--p-clean 0.5 --p-vocab-swap 0" INIT=<r1>/model/model.pt EPOCHS=0.5
#     TRAIN_ARGS="--w-delete 1.0 --lr 3e-4"
# Every step is pinned to half the cores at nice 19 and is first in line for the OOM killer, so it can share the host.
set -euo pipefail
: "${WORK:?the asr-bench scratch dir}" "${OUT:?the run dir}"
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${PY:-$WORK/venv-format/bin/python}
T=$WORK/format-33/text
TOK=$WORK/format-33/tiny-256x4-news/tokenizer.json
DATA=${DATA:-$OUT/../data}
PIN=(choom -n 500 -- taskset -c 0-7,16-23 nice -n 19)
export ORT_DISABLE_TELEMETRY=1
mkdir -p "$OUT"

for step in "$@"; do
  case $step in
    data)
      pids=()
      for f in train-0 train-1 train-2 news-0 news-1; do
        "${PIN[@]}" "$PY" "$HERE/tagger_data.py" build "$T/$f.txt" --tokenizer "$TOK" --out "$OUT/$f.pt" \
          --exclude "$DATA/gold.jsonl" "$DATA/dev.jsonl" --seed "167${f//[^0-9]/}${#f}" ${DATA_ARGS:-} 2>"$OUT/build-$f.log" &
        pids+=($!)
      done
      "${PIN[@]}" "$PY" "$HERE/tagger_data.py" build "$T/val.txt" "$T/news-val.txt" --tokenizer "$TOK" \
        --out "$OUT/val.pt" --exclude "$DATA/gold.jsonl" "$DATA/dev.jsonl" --seed 999 ${DATA_ARGS:-} 2>"$OUT/build-val.log"
      for p in "${pids[@]}"; do wait "$p"; done
      cat "$OUT"/build-*.log ;;
    train)
      "${PIN[@]}" "$PY" "$HERE/tagger_model.py" train --data "$OUT"/train-?.pt "$OUT"/news-?.pt --val "$OUT/val.pt" \
        --out "$OUT/model" --init "${INIT:-$WORK/format-33/tiny-256x4-news/model.pt}" --threads "${THREADS:-4}" \
        --epochs "${EPOCHS:-1.0}" --eval-every 1000 ${TRAIN_ARGS:-} 2>&1 | tee "$OUT/train.log" ;;
    export)
      "${PIN[@]}" "$PY" "$HERE/tagger_model.py" export --out "$OUT/model" ;;
    eval)
      for set in dev gold; do
        for input in raw raw_punct; do
          "${PIN[@]}" "$PY" "$HERE/tagger_model.py" run --out "$OUT/model" --tokenizer "$TOK" \
            --onnx "$OUT/model/tagger.int8.onnx" --gold "$DATA/$set.jsonl" --input "$input" \
            --threshold "${THRESHOLD:-0.5}" --to "$OUT/$set-$input.jsonl"
        done
      done ;;
    *) echo "unknown step $step" >&2; exit 2 ;;
  esac
done
