#!/bin/bash
# Convert the official Cohere Transcribe 2 safetensors to transcribe.cpp GGUFs and quantise them.
# usage: make_ggufs.sh WORK_DIR SNAPSHOT_DIR REPO_ID OUT_DIR [PRESET ...]
#   SNAPSHOT_DIR: a local copy of CohereLabs/cohere-transcribe-2.0 (48365bd7) or -nano (5c711e69)
#   REPO_ID:      CohereLabs/cohere-transcribe-2.0 or CohereLabs/cohere-transcribe-2.0-nano
#   PRESET:       transcribe-quantize presets (default: F16 Q8_0 Q6_K Q5_K_M Q4_K_M)
# Needs build.sh's build-native (transcribe-quantize) and a Python env with the converter's
# dependencies (VENV, default WORK_DIR/venv-conv): see setup_venv below.
# The 2B conversion peaks at about 4-5x the BF16 file in RAM (4.3 GB file); the quantiser at about
# the input file's size.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
W=$(realpath "$1") SNAP=$(realpath "$2") REPO=$3 OUT=$(realpath "$4")
shift 4
presets=${*:-F16 Q8_0 Q6_K Q5_K_M Q4_K_M}
VENV=${VENV:-$W/venv-conv}
variant=${REPO#*/}

setup_venv() {
    # The converter imports torch, transformers' cohere_asr_v2 (released in transformers main after
    # 2026-12-04; this pin was used), gguf, safetensors and numpy.
    uv venv --python 3.12 "$VENV"
    VIRTUAL_ENV=$VENV uv pip install --index-strategy unsafe-best-match \
        --extra-index-url https://download.pytorch.org/whl/cpu \
        "torch==2.11.0+cpu" "numpy==2.3.3" "safetensors==0.8.0" "gguf==0.19.0" "jinja2==3.1.6" \
        "tokenizers==0.23.3" "huggingface-hub==2.6.0" \
        "transformers @ git+https://github.com/huggingface/transformers@581cb5576f975c0d36a1d05a23ea41d0b5b7cc16"
}
[ -x "$VENV/bin/python" ] || setup_venv

mkdir -p "$OUT"
bf16=$OUT/$variant-BF16.gguf
# -I: don't put the converter's directory or the cwd on sys.path implicitly (it adds its lib/ itself).
(cd /tmp && HF_HUB_OFFLINE=1 "$VENV/bin/python" -I "$HERE/convert_wrapper.py" \
    "$W/src-transcribe.cpp/scripts/convert-cohere_v2.py" "$SNAP" "$bf16" --repo-id "$REPO")
for p in $presets; do
    "$W/build-native/bin/transcribe-quantize" "$bf16" "$OUT/$variant-$p.gguf" --quant "$p"
done
(cd "$OUT" && sha256sum "$variant"-*.gguf && ls -l "$variant"-*.gguf)
