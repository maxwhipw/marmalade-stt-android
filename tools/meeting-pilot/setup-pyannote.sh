#!/usr/bin/env bash
# A CPU-only venv for pyannote_run.py (#197): pyannote.audio 4.0.7 (MIT; the version data-curator's record
# read, telemetry included) on PyTorch's CPU wheels, plus miniaudio for pilot.load_audio.
#   ./setup-pyannote.sh VENV_DIR
# Needs uv. Nothing here fetches model weights: those come from Max's own copy (see pyannote_run.py).
set -euo pipefail
venv=${1:?venv dir}
uv venv -q --python 3.12 "$venv"
VIRTUAL_ENV=$venv uv pip install -q --index-url https://download.pytorch.org/whl/cpu \
  torch==2.9.1 torchaudio==2.9.1
VIRTUAL_ENV=$venv uv pip install -q pyannote.audio==4.0.7 miniaudio==1.61 numpy==2.3.3
PYANNOTE_METRICS_ENABLED=0 "$venv/bin/python" -c "import pyannote.audio, torch; print('pyannote.audio', pyannote.audio.__version__, 'torch', torch.__version__)"
