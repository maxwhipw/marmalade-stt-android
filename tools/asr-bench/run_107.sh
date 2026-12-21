#!/usr/bin/env bash
# #107: Underdog Bark 3.0 Pro and Fluid Speech Mini against Parakeet Ultra and Parakeet 110M, English.
# Every English set the harness has (LibriSpeech clean/other, AMI headset, AMI long turns, FLEURS-en,
# VoxPopuli-en, the synthetic dictation set, the noise clips), the background-speech sets
# (make_bgspeech.py: LibriSpeech with a second voice mixed in, and Google SVQ), Bark 3.0 Plus and
# Bark 3.0 on the main English sets, FluidVoice's own pipeline (their transcribe.py, ORT 1.28, no VAD) against our sherpa wrapping, the int8-compute
# Fluid variant, Bark Pro's and Ultra's fp32 controls, per-channel int8 encoders for both, then the
# decode-time and memory probes one job at a time. Resumable like run_all.sh. #107 ran it on a Ryzen AI
# Max+ 395 host with PARALLEL=4 THREADS=2 NICE=19; WER=0 skips straight to the probes.
#
# Needs: tools/bark/convert.py's int8 output in $WORK/models/bark-3-0-pro, -plus, bark-3-0;
# tools/fluid/wrap.py's out/ in $WORK/models/fluid-speech-mini; FLUID_INT8C=<wrap.py's out-int8compute>;
# BARK_FP32=<a directory with convert.py's out-pro/fp32 files under the int8 names>; BARK_PC and
# ULTRA_PC=<directories whose encoder.int8.onnx is the fp32 encoder quantized QInt8 per channel, with the
# int8 decoder, joiner and tokens of bark-3-0-pro / parakeet-ultra>; FLUID_REF=<a
# directory with FluidVoice's files and transcribe.py> and FLUID_PY=<a python with onnxruntime 1.28,
# numpy, soundfile>; make_bgspeech for the bgspeech-* sets. PROBES=0 skips the speed and memory probes.
#
# Usage: cd $WORK/harness-107 && WORK=$WORK RESULTS=results-107 ./run_107.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:?set WORK to the scratch directory}"
PARALLEL="${PARALLEL:-3}"
THREADS="${THREADS:-2}"
NICE="${NICE:-19}"
RESULTS="${RESULTS:-results-107}"
PY="${PY:-$WORK/venv/bin/python}"
export OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1

BARK=bark-3-0-pro FLUID=fluid-speech-mini ULTRA=parakeet-ultra P110=parakeet-tdt-110m-en
CORE="ls-clean ls-other ami-ihm fleurs-en"
EN="$CORE vox-en ami-long dictation noise"
BG="bgspeech-10db bgspeech-5db bgspeech-0db svq-bgspeech svq-clean"

jobs() {
  for s in $EN $BG; do
    for e in $BARK $FLUID $ULTRA $P110; do echo "--engine $e $s"; done
  done
  for e in $BARK $FLUID $ULTRA $P110; do echo "--engine $e --direct noise"; done
  for s in $CORE vox-en; do
    for e in bark-3-0-plus bark-3-0; do echo "--engine $e $s"; done
  done
  [ -z "${FLUID_INT8C:-}" ] || echo "--engine $FLUID --model-dir $FLUID_INT8C --variant int8c $CORE vox-en ami-long dictation $BG"
  [ -z "${BARK_FP32:-}" ] || echo "--engine $BARK --model-dir $BARK_FP32 --variant fp32 ls-other ami-ihm fleurs-en"
  echo "--engine parakeet-ultra-fp32 ls-other ami-ihm fleurs-en"
  for s in ls-clean ls-other ami-ihm ami-long fleurs-en vox-en svq-clean svq-bgspeech bgspeech-5db; do
    [ -z "${BARK_PC:-}" ] || echo "--engine $BARK --model-dir $BARK_PC --variant pc $s"
    [ -z "${ULTRA_PC:-}" ] || echo "--engine $ULTRA --model-dir $ULTRA_PC --variant pc $s"
  done
  # sherpa's features vs FluidVoice's, both without the VAD
  echo "--engine $FLUID --direct ls-clean ls-other ami-ihm"
}

mkdir -p "$WORK/logs"
cd "$HERE"
if [ "${WER:-1}" = 1 ]; then
jobs | xargs -P "$PARALLEL" -I{} sh -c \
  'nice -n "$4" "$0" -m asrbench.run --work "$1" --results "$3" --threads "$5" $2 >> "$1/logs/$3-$(echo "$2" | tr " /" "__" | cut -c1-120).log" 2>&1' \
  "$PY" "$WORK" {} "$RESULTS" "$NICE" "$THREADS"

# FluidVoice's own pipeline on the same clips: their NumPy features, their greedy loop, no VAD.
if [ -n "${FLUID_REF:-}" ]; then
  for s in ls-clean ls-other ami-ihm; do
    out="$WORK/$RESULTS/$FLUID/$s@fluidref.jsonl"
    [ -s "$out" ] && continue
    list="$WORK/$RESULTS/fluidref-$s.list.jsonl"
    "$PY" -c 'import json,sys,os; [print(json.dumps({"id": r["id"], "audio": os.path.abspath(r["audio"])})) for r in map(json.loads, open(sys.argv[1]))]' \
      "$WORK/data/$s/manifest.jsonl" > "$list"
    nice -n "$NICE" "$FLUID_PY" "$FLUID_REF/transcribe.py" "$FLUID_REF" --list "$list" --out "$out.hyps" --threads "$THREADS"
    # write $out only when complete, so the -s check above never skips a partial run
    "$PY" -c 'import json,sys
m={r["id"]: r for r in map(json.loads, open(sys.argv[1]))}
for h in map(json.loads, open(sys.argv[2])):
    r=m[h["id"]]; print(json.dumps({"id": h["id"], "lang": r["lang"], "ref": r["text"], "hyp": h["hyp"]}, ensure_ascii=False))' \
      "$WORK/data/$s/manifest.jsonl" "$out.hyps" > "$out.tmp"
    mv "$out.tmp" "$out"
    rm "$out.hyps" "$list"
  done
fi
"$PY" -m asrbench.score --work "$WORK" --results "$RESULTS" > "$WORK/$RESULTS/score.log"
fi
[ "${PROBES:-1}" = 1 ] || exit 0

# Speed and memory, alone. Ultra, Bark Pro and both Fluid builds take turns piece by piece in one process.
# A variant directory must use the base engine's file names, so Fluid's files get *.int8.onnx aliases.
alias_dir() {
  mkdir -p "$2"
  for m in encoder decoder joiner; do ln -sf "$1/$m.onnx" "$2/$m.int8.onnx"; done
  ln -sf "$1/tokens.txt" "$2/tokens.txt"
}
alias_dir "$WORK/models/$FLUID" "$WORK/$RESULTS/alias-fluid"
rm -f "$WORK/$RESULTS/speed.jsonl" "$WORK/$RESULTS/memory.jsonl"  # the probes append; a rerun starts over
[ -z "${FLUID_INT8C:-}" ] || alias_dir "$FLUID_INT8C" "$WORK/$RESULTS/alias-fluid-int8c"
for t in 2 4; do
  nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine $ULTRA --set ls-clean --threads "$t" \
    --lengths 5,10,20 --variant ultra --variant "bark=dir:$WORK/models/$BARK" \
    --variant "fluid=dir:$WORK/$RESULTS/alias-fluid" \
    ${FLUID_INT8C:+--variant "fluid-int8c=dir:$WORK/$RESULTS/alias-fluid-int8c"} \
    --tag "t$t" --out "$WORK/$RESULTS/speed.jsonl" > "$WORK/$RESULTS/speed-main-t$t.md"
  nice -n "$NICE" "$PY" -m asrbench.decode_speed --work "$WORK" --engine $P110 --set ls-clean --threads "$t" \
    --lengths 5,10,20 --variant $P110 --tag "t$t" --out "$WORK/$RESULTS/speed.jsonl" > "$WORK/$RESULTS/speed-$P110-t$t.md"
done
for arena in "" --no-arena; do
  for e in $ULTRA $BARK $FLUID $P110; do
    nice -n "$NICE" "$PY" -m asrbench.memory --work "$WORK" --engine "$e" $arena >> "$WORK/$RESULTS/memory.jsonl"
  done
  [ -z "${FLUID_INT8C:-}" ] || nice -n "$NICE" "$PY" -m asrbench.memory --work "$WORK" --engine $FLUID \
    --dir "$FLUID_INT8C" $arena >> "$WORK/$RESULTS/memory.jsonl"
done
