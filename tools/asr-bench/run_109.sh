#!/usr/bin/env bash
# #109: Canary 1B v2 against Parakeet Ultra, Canary 180M Flash (es/de/fr, and English for its
# loops) and Whisper turbo. English: LibriSpeech clean/other, AMI, FLEURS-en, VoxPopuli-en.
# Canary's three other languages on FLEURS and VoxPopuli; FLEURS in all 25 European languages
# plus VoxPopuli it. Every hinted engine gets the set's language, as the app passes it. Then
# Canary 1B v2's fp32 and per-channel int8 files on three sets (int8 controls), the decode-time
# probe (Ultra and Canary 1B v2 taking turns piece by piece in one process) and the memory
# probe, one job at a time. Resumable like run_all.sh. report_109.py prints the tables.
#
# The venv must be built with the language patch (third_party/patches/sherpa-onnx/0008, upstream #3962;
# #109 ran it from a harness copy that #111 shipped as 0008): v1.13.8 decodes every Canary language but
# en/es/de/fr as English (it translates). v1.13.8's own decoder loop is patches 0001-0008. Build it once:
#   mkdir -p $WORK/patches-109/{sherpa-onnx,kaldi-native-fbank}
#   cp third_party/patches/sherpa-onnx/000[1-8]*.patch $WORK/patches-109/sherpa-onnx/
#   cp third_party/patches/kaldi-native-fbank/*.patch $WORK/patches-109/kaldi-native-fbank/
#   WORK=$WORK PATCH_ROOT=$WORK/patches-109 VENV=venv-109 tools/asr-bench/setup.sh
#
# Needs: tools/canary-1b-v2/export.py --per-channel --matmul-only's output: out/*.int8.onnx + tokens.txt in
# $WORK/models/canary-1b-v2/, and C1B_FP32 / C1B_PC directories holding out/fp32 (under the int8
# names, encoder.onnx.data beside them) and out-pc. prepare_data for every set below.
# TURBO=0 skips Whisper turbo, PROBES=0 the probes.
#
# FIX=1 runs only the decoder-position pass: Canary 1B v2 and Canary 180M on all their sets (and the
# int8 controls) with PY_FIX's sherpa-onnx, built as above plus 0009 (NeMo's decoder positions and prompt
# prefix; the repo's whole patch set, so `VENV=venv-109b tools/asr-bench/setup.sh`), tagged <set>@nemopos.
# #111 checked that 0001-0007 and 0001-0009 give #109's Canary 180M text on all 1,350 clips (so 0008 alone
# changes nothing for it). With C1B_FP32 set it also runs which half loses: SPLIT (a
# directory it fills with symlinks: encint8/ = the int8 encoder + fp32 decoder, decint8/ = the reverse) and
# C1B_MM (export.py --matmul-only's out-mm), on the control sets; and the export-fidelity runs, the first 50
# clips of fleurs-lv without VAD (int8 and fp32; the main grid runs v1.13.8's decoder on them), which
# report_109.py pairs with tools/canary-1b-v2/nemo_reference.py's NeMo transcripts of the same clips.
# C1B_MM in the main run adds its speed and memory probes (speed-mm.jsonl, memory-mm.jsonl).
#
# Since #112 the harness's canary-1b-v2 engine pins the app's MatMul-only files (engines repo v12), under the
# same names, so `fetch_models` without ids replaces the k2-fsa recipe's files in $WORK/models/canary-1b-v2/,
# which the main grid reads. To rerun it, keep the k2-fsa export there (encoder 51f04513…, engines.py's comment).
#
# Usage: cd $WORK/harness-109 && WORK=$WORK RESULTS=results-109 ./run_109.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
PARALLEL="${PARALLEL:-4}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-109}"
PY="${PY:-$WORK/venv-109/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

C1B=canary-1b-v2
EN="ls-clean ls-other ami-ihm fleurs-en vox-en"
CANARY_ML="fleurs-es fleurs-de fleurs-fr vox-es vox-de vox-fr"
OTHER_EU="fleurs-it fleurs-pt vox-it fleurs-pl fleurs-nl fleurs-sv fleurs-cs fleurs-uk fleurs-ru fleurs-fi \
fleurs-ro fleurs-el fleurs-hu fleurs-bg fleurs-hr fleurs-da fleurs-et fleurs-lv fleurs-lt fleurs-mt fleurs-sk fleurs-sl"
CONTROL="ls-other fleurs-de fleurs-lv"

jobs() {
  for s in $EN; do
    for e in $C1B parakeet-ultra canary-180m-flash; do echo "--engine $e $s"; done
  done
  for s in $CANARY_ML; do
    for e in $C1B parakeet-ultra canary-180m-flash; do echo "--engine $e $s"; done
  done
  for s in $OTHER_EU; do
    for e in $C1B parakeet-ultra; do echo "--engine $e $s"; done
  done
  [ -n "${C1B_FP32:-}" ] && echo "--engine $C1B --model-dir $C1B_FP32 --variant fp32 $CONTROL"
  [ -n "${C1B_PC:-}" ] && echo "--engine $C1B --model-dir $C1B_PC --variant pc $CONTROL"
  echo "--engine $C1B --direct --limit 50 fleurs-lv"   # export fidelity (FIX=1 below), v1.13.8's decoder
  if [ "${TURBO:-1}" = 1 ]; then
    # The catalog entry lists only the languages earlier runs scored; --hint passes the set's language
    # anyway (outputs <set>@hint-<lang>), as the app does for every language it offers turbo.
    for s in fleurs-en $CANARY_ML $OTHER_EU; do echo "--engine whisper-turbo --hint ${s#*-} $s"; done
  fi
}

fix_jobs() {
  for s in $EN $CANARY_ML $OTHER_EU; do
    echo "--engine $C1B --model-dir $WORK/models/$C1B --variant nemopos $s"
  done
  for s in $EN $CANARY_ML; do
    echo "--engine canary-180m-flash --model-dir $WORK/models/canary-180m-flash --variant nemopos $s"
  done
  [ -n "${C1B_FP32:-}" ] && echo "--engine $C1B --model-dir $C1B_FP32 --variant fp32@nemopos $CONTROL"
  [ -n "${C1B_PC:-}" ] && echo "--engine $C1B --model-dir $C1B_PC --variant pc@nemopos $CONTROL"
  if [ -n "${C1B_FP32:-}" ]; then
    [ -n "${SPLIT:-}" ] && for v in encint8 decint8; do echo "--engine $C1B --model-dir $SPLIT/$v --variant $v@nemopos $CONTROL"; done
    [ -n "${C1B_MM:-}" ] && echo "--engine $C1B --model-dir $C1B_MM --variant encmm@nemopos $CONTROL"
    echo "--engine $C1B --direct --limit 50 --model-dir $WORK/models/$C1B --variant nemopos fleurs-lv"
    echo "--engine $C1B --direct --limit 50 --model-dir $C1B_FP32 --variant fp32@nemopos fleurs-lv"
  fi
  return 0
}

split_dirs() {
  # $C1B_FP32 holds the fp32 files under the int8 names (encoder.onnx.data beside them).
  local int8="$WORK/models/$C1B"
  mkdir -p "$SPLIT/encint8" "$SPLIT/decint8"
  ln -sf "$int8/encoder.int8.onnx" "$SPLIT/encint8/encoder.int8.onnx"
  ln -sf "$(readlink -f "$C1B_FP32/decoder.int8.onnx")" "$SPLIT/encint8/decoder.int8.onnx"
  ln -sf "$(readlink -f "$C1B_FP32/encoder.int8.onnx")" "$SPLIT/decint8/encoder.int8.onnx"
  ln -sf "$(readlink -f "$C1B_FP32/encoder.onnx.data")" "$SPLIT/decint8/encoder.onnx.data"
  ln -sf "$int8/decoder.int8.onnx" "$SPLIT/decint8/decoder.int8.onnx"
  for v in encint8 decint8; do ln -sf "$int8/tokens.txt" "$SPLIT/$v/tokens.txt"; done
}

mkdir -p "$WORK/logs"
cd "$HERE"
if [ "${FIX:-0}" = 1 ]; then
  PY="${PY_FIX:-$WORK/venv-109b/bin/python}"
  [ -n "${SPLIT:-}" ] && [ -n "${C1B_FP32:-}" ] && split_dirs
  fix_jobs | xargs -P "$PARALLEL" -I{} sh -c \
    'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" $2 >> "$1/logs/$3-$(echo "$2" | tr " /" "__" | cut -c1-120).log" 2>&1' \
    "$PY" "$WORK" {} "$RESULTS" "$NICE" "$THREADS"
  exit 0
fi
jobs | xargs -P "$PARALLEL" -I{} sh -c \
  'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" $2 >> "$1/logs/$3-$(echo "$2" | tr " /" "__" | cut -c1-120).log" 2>&1' \
  "$PY" "$WORK" {} "$RESULTS" "$NICE" "$THREADS"
"$PY" -m asrbench.score --work "$WORK" --results "$RESULTS" > "$WORK/$RESULTS/score.log"
[ "${PROBES:-1}" = 1 ] || exit 0

# Speed and memory, alone. Ultra and Canary 1B v2 take turns piece by piece in one process.
for t in 2 4; do
  nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine parakeet-ultra --set ls-clean --threads "$t" \
    --lengths 5,10,20,27 --variant ultra --variant "c1b=engine:$C1B" --variant "c180=engine:canary-180m-flash" \
    --tag "t$t" --out "$WORK/$RESULTS/speed.jsonl" > "$WORK/$RESULTS/speed-t$t.md"
done
# The MatMul-only encoder against the full int8 one (the decoder fix doesn't change the cost).
if [ -n "${C1B_MM:-}" ]; then
  nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine parakeet-ultra --set ls-clean --threads 4 \
    --lengths 5,10,20,27 --variant ultra --variant "c1b=engine:$C1B" --variant "c1b_mm=engine:$C1B,dir:$C1B_MM" \
    --tag t4mm --out "$WORK/$RESULTS/speed-mm.jsonl" > "$WORK/$RESULTS/speed-t4mm.md"
  for arena in "" --no-arena; do
    nice -n "$NICE" "$PY" -m asrbench.memory --work "$WORK" --engine "$C1B" --dir "$C1B_MM" $arena >> "$WORK/$RESULTS/memory-mm.jsonl"
  done
fi
for e in parakeet-ultra $C1B canary-180m-flash; do
  for arena in "" --no-arena; do
    nice -n "$NICE" "$PY" -m asrbench.memory --work "$WORK" --engine "$e" $arena >> "$WORK/$RESULTS/memory.jsonl"
  done
done
