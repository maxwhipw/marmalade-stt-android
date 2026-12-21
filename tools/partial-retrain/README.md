# partial-retrain: profiling and healing experiments for smaller engines (#115)

Results: `docs/benchmarks/2026-10-partial-retrain-spike.md`.

| Script | What it does |
|---|---|
| `ultra_layers.py` | Parakeet Ultra in NeMo with encoder layers removed (no retraining): paired WER against the full model on asr-bench sets, one layer at a time (`--drop single`), the top k (`top`) or given sets (`"2,4,15,17;1,2,3,4"`) |
| `heal.py` | drops layers and trains only the layers above the cut (or `--train` ones) to reproduce the full model's encoder output on unlabelled audio, then scores before/after like `ultra_layers.py` |
| `canary_decoder_split.py` | splits a phone profile of the Canary decoder (`-profile` tuning, `tools/speed-bench/ort_profile.py`) by role and projects caching the cross-attention K/V |

Inputs: the `--inputs` directory of `tools/parakeet-ultra/convert.py` (NVIDIA's v3 `.nemo` and Moondream's
`model.safetensors`, fetched and checked by sha256), and an asr-bench harness directory (`--harness`) whose
`../data/<set>/manifest.jsonl` exist (`python -m asrbench.prepare_data`).

Environment: the NeMo venv of `tools/parakeet-ultra/setup.sh`, but with a GPU build of PyTorch. For an AMD
gfx1151 GPU (ROCm 7.13): make a Python 3.12 venv, install
`torch==2.12.0a0+rocm7.13.0a20260411` from `https://rocm.nightlies.amd.com/v2/gfx1151/` (`--prerelease=allow`),
then every package of the CPU NeMo venv except torch, torchaudio, triton and the `nvidia-*`/`cuda-*` wheels,
with `--no-deps` (`uv pip freeze` of that venv, filtered). On that stack the fused LayerNorm backward sometimes
returns NaN gradients, so `heal.py` runs the trained layers' LayerNorms as plain ops and skips (counts)
non-finite steps. `heal.py --device cpu` works too, slowly.
