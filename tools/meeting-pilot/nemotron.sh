#!/usr/bin/env bash
# N: Nemotron 3 Diarization (NVIDIA, OpenMDW-1.1) through NeMo-Speech.cpp's CPU build (#197).
#
#   NEMO_SPEECH=/path/to/nemo-speech NEMOTRON_GGUF=/path/to/Nemotron-3-Diarization.q8_0.gguf \
#     ./nemotron.sh REC.wav OUT [CORES]
#
# REC must be a 16 kHz mono WAV (ffmpeg -i in.mp3 -ac 1 -ar 16000 -c:a pcm_s16le rec.wav).
# Writes OUT/n.rttm and OUT/n.time (GNU time -v: wall clock and peak RSS). CORES (default 0-7) pins the
# run with taskset; NeMo-Speech.cpp picks its own thread count. Preset v3-offline: the long streaming
# geometry NVIDIA's card calls offline (30.4 s chunks with a speaker cache); fine for any length.
# Build: NeMo-Speech.cpp (Apache-2.0) at e790e463, `scripts/configure.sh cpu-diar` +
# `cmake --build --preset cpu-diar`; it needs SentencePiece's static library under .deps/sentencepiece.
# GGUF: NVIDIA's own q8_0 file from nvidia/Nemotron-3-Diarization at revision 52a43267
# (sha256 08456d9e22cd9a323c0364d98375f3746d6e68507ebb705cd46438c534c7a3a1).
set -euo pipefail
rec=$1 out=$2 cores=${3:-0-7}
: "${NEMO_SPEECH:?path to the nemo-speech binary}" "${NEMOTRON_GGUF:?path to the q8_0 GGUF}"
mkdir -p "$out"
/usr/bin/time -v -o "$out/n.time" taskset -c "$cores" nice -n 19 \
  "$NEMO_SPEECH" diarize "$rec" --model "$NEMOTRON_GGUF" --device cpu --preset v3-offline \
  --format rttm --recording-id rec --output "$out/n.rttm" --force
grep -E "Elapsed|Maximum resident" "$out/n.time"
