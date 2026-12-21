#!/usr/bin/env bash
# run_172.sh — #172's DF3-across-languages run, every phase through run_166.sh's game-gated queue:
#
#   WORK=$WORK C=$C NOISE=$NOISE DF=<deep-filter 0.5.6> [LANGS=es,pt,...] [MORE="--more es-road0=400"] [P=6] [MEM_BUDGET=12] \
#     choom -n 500 -- taskset -c <cores> nice -n 19 tools/asr-bench/run_172.sh
#
# Phases: corpus, prep (one job per language), the two end-of-speech references, decode + turn
# (df3_langs jobs), score -> $C/tables.md. Each phase's logs go to $C/logs/<phase>/. Every step resumes,
# so a stopped run is simply started again; rerunning with MORE adds clips to the named cells
# (LANGS=the rerun's languages; MORE="--more fr-road5=200 --more pt-clean=400"; TAG=-more). MORE must repeat
# every earlier rerun's --more: the corpus is rebuilt from it.
set -euo pipefail
: "${WORK:?}" "${C:?}" "${NOISE:?}" "${DF:?}"
HERE=$(cd "$(dirname "$0")" && pwd)
PY=${PY:-$WORK/venv/bin/python}
ALL=$(cd "$HERE" && "$PY" -c 'from asrbench.df3_langs import LANGS; print(",".join(x[0] for x in LANGS))')
LANGS=${LANGS:-$ALL}  # prep and decode/turn only these; the corpus is always every language (it rewrites the manifest)
mkdir -p "$C/jobs"
T=${TAG:-}  # a rerun's job files and logs go under <phase>$TAG, beside the first run's
phase() {  # phase <name> <module>; job lines in $C/jobs/<name>$T.txt
  rm -f "$C/logs/$1$T/run_166.done"
  WORK=$WORK C=$C JOBS="$C/jobs/$1$T.txt" LOGS="$C/logs/$1$T" MOD=$2 "$HERE/run_166.sh"
  grep -q ", 0 failed" "$C/logs/$1$T/run_166.done" || { echo "phase $1$T had failures: see $C/logs/$1$T" >&2; exit 1; }
}
echo "corpus --noise-root $NOISE --langs $ALL ${MORE:-}" > "$C/jobs/corpus$T.txt"
phase corpus asrbench.df3_langs
tr , '\n' <<< "$LANGS" | sed "s|.*|prep --cands softagc,df3-al6 --workers 1 --deep-filter $DF --cells '^&-'|" > "$C/jobs/prep$T.txt"
phase prep asrbench.cleanup
echo refs > "$C/jobs/refs$T.txt"
phase refs asrbench.df3_langs
(cd "$HERE" && "$PY" -m asrbench.df3_langs jobs --work "$WORK" --out "$C" --langs "$LANGS") > "$C/jobs/run$T.txt"
phase run asrbench.cleanup
(cd "$HERE" && "$PY" -m asrbench.df3_langs score --work "$WORK" --out "$C") > "$C/tables.md"
echo "scored: $C/tables.md"
