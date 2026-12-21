#!/usr/bin/env bash
# The export environment for tools/gigaam (#207): CPU torch, the GigaAM package at a pinned commit, ONNX tools.
#   VENV=/path/venv-gigaam SRC=/path/gigaam-src tools/gigaam/setup.sh
# SRC is a clone of https://github.com/salute-developers/GigaAM (MIT); it is checked out at GIGAAM_COMMIT.
set -euo pipefail
: "${VENV:?set VENV}" "${SRC:?set SRC}"
GIGAAM_COMMIT=323ca69  # 2026-12, "Fine-tuning: train and validate in streaming modes (#105)"; v4 + Multilingual-v2 since e9bbf2e
export ORT_DISABLE_TELEMETRY=1
[ -d "$SRC/.git" ] || git clone -q https://github.com/salute-developers/GigaAM.git "$SRC"
git -C "$SRC" -c advice.detachedHead=false checkout -q "$GIGAAM_COMMIT"
uv venv -q --python 3.12 "$VENV"
uv pip install -q --python "$VENV/bin/python" --index-url https://download.pytorch.org/whl/cpu \
  torch==2.9.1 torchaudio==2.9.1
# The package's own pins: onnx 1.19, onnxruntime 1.23 (older than 1.29, which phones home; the variable is set anyway).
uv pip install -q --python "$VENV/bin/python" -e "$SRC" kaldi-native-fbank==1.22.3
"$VENV/bin/python" -c "import gigaam, onnxruntime, onnx, torch; print('gigaam ok', onnxruntime.__version__, onnx.__version__, torch.__version__)"
