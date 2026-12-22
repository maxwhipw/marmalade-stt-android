# quant4: 4-bit encoders for sherpa-onnx (#114)

`quant4.py` stores an fp32 ONNX encoder's linear layers as symmetric 4-bit `MatMulNBits` (ONNX Runtime's
`com.microsoft` op), the format #110 found fast on Arm: ONNX Runtime 1.28 packs these weights for Arm's
KleidiAI kernels. It works on any NeMo export with fp32 MatMul weights: Parakeet Ultra
(`tools/parakeet-ultra/convert.py`'s `out/fp32/`), Canary 1B v2 (`tools/canary-1b-v2/export.py`'s
`out/fp32/`). `redux.py` converts Moondream's ternary Parakeet Redux, whose weights fit 4-bit (or 2-bit)
exactly. `calib.py` collects each layer's input statistics on calibration audio for `--imatrix`
(activation-weighted scales). `parity.py` compares two encoders' outputs on the same features. How each works is in its
docstring. Results: `docs/benchmarks/2026-10-4bit.md`.

The app ships three encoders made with `quant4.py --block 32 --imatrix`, from releases of
`maxwhipw/marmalade-stt-engines`:

- Parakeet Ultra's, `v15` (#119);
- Canary 1B v2's, `v14`, then put through `tools/canary-1b-v2/cross_kv.py` (#117);
- Cohere Transcribe 2.0 Nano's, `v24`, with 58 layers kept in 8 bits (`--eight`) and its statistics from
  `tools/cohere2/calib.py` (#230; the commands are in `tools/cohere2/README.md`).

The rest is evaluation. #267 (`docs/benchmarks/2026-12-quant-audit.md`) audits every shipped engine: `inventory.py` lists
what an ONNX file's bytes are, by precision and operator, and `calib_nemotron.py` is `calib.py` for Nemotron 3.5's
streaming encoder. Its best Nemotron build is 8-bit throughout, `--block 128 --eight '.'`, more accurate than the
`quantize_dynamic` files the app ships; it isn't published.

## Run it

```sh
uv venv -p 3.12 venv-q4 && uv pip install -p venv-q4/bin/python onnx==1.22.0 onnxruntime==1.28.0 numpy
# Parakeet Ultra, blocks of 32 (the 265 linear layers, the pointwise convolutions included)
venv-q4/bin/python tools/quant4/quant4.py <ultra out/fp32>/encoder.onnx <dir>/encoder.q4.onnx --block 32
# calibrated: input statistics from held-out audio (NeMo environment; the base model's .nemo for features)
$HOME/venv-nemo/bin/python tools/quant4/calib.py <ultra out/fp32>/encoder.onnx parakeet-tdt-0.6b-v3.nemo wavs.txt imatrix.npz
venv-q4/bin/python tools/quant4/quant4.py <ultra out/fp32>/encoder.onnx <dir>/encoder.q4.onnx --block 32 --imatrix imatrix.npz
# Canary 1B v2: the same on its fp32 encoder (353 layers)
venv-q4/bin/python tools/quant4/quant4.py <canary out/fp32>/encoder.onnx <dir>/encoder.q4.onnx --block 32
# Parakeet Redux, in the NeMo environment of tools/parakeet-ultra/setup.sh, then exactly as 4-bit / 2-bit
$HOME/venv-nemo/bin/python tools/quant4/redux.py --work /path/to/scratch/redux
venv-q4/bin/python tools/quant4/quant4.py <work>/out/fp32/encoder.onnx <dir>/encoder.q4.onnx \
    --block 128 --no-bf16 --keep pre_encode/out
venv-q4/bin/python tools/quant4/quant4.py <work>/out/fp32/encoder.onnx <dir>/encoder.q2.onnx \
    --block 128 --bits 2 --no-bf16 --keep pre_encode/out
# exactness check: at accuracy_level 0 (fp32 activations) the Redux file matches its fp32 encoder to 2e-6
venv-q4/bin/python tools/quant4/quant4.py ... --level 0 && venv-q4/bin/python tools/quant4/parity.py a.onnx b.onnx
```

Each run takes 1–4 minutes on a 16-core Ryzen AI Max+ 395 (`--scales rtn` is the quick one) and up to
about 8 GB of RAM. Its output is a single file. The decoder, joiner and `tokens.txt` are the int8 engine's
own (Ultra's from release `v1`, Canary's from `v12`); `redux.py` writes Redux's.

The harness runs a candidate as a variant of the base engine: a directory with the base engine's file
names (`encoder.int8.onnx` linked to the 4-bit file), `asrbench.run --model-dir <dir> --variant <tag>`;
`tools/asr-bench/run_114.sh` and `asrbench.report_114` are the #114 runs. On a phone, debug builds know
the candidates as `DebugEngines` entries (`app/src/debug/.../install/DebugEngines.kt`), staged with
`tools/speed-bench/push-models.sh`.

## Licenses

The scripts are the project's (Apache-2.0), written from the ONNX operator spec, ONNX Runtime's `MatMulNBits`
contract and Moondream's published `ternary.json` (the packing it describes is decoded, nothing of
Photon's is used). `redux.py` runs in the environment `tools/parakeet-ultra/setup.sh` builds: build-machine
tooling only (see that README for soxr and text-unidecode). Parakeet Redux and Parakeet Ultra are CC-BY-4.0 (Moondream, from NVIDIA's
parakeet-tdt-0.6b-v3), Canary 1B v2 CC-BY-4.0 (NVIDIA). ONNX and ONNX Runtime are Apache-2.0 / MIT. The
outputs are model weights, which stay out of the repo.
