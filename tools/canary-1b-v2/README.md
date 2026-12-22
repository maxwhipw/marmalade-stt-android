# canary-1b-v2: export Canary 1B v2 for the asr-bench harness

[Canary 1B v2](https://huggingface.co/nvidia/canary-1b-v2) (NVIDIA, CC-BY-4.0) is a
1B-parameter attention encoder-decoder for speech recognition and translation in
25 European languages. k2-fsa publishes no sherpa-onnx export of it, so `export.py`
builds one with NeMo and ONNX Runtime, following k2-fsa's script for Canary 180M
Flash. How it works is in its docstring. Ethics and licence:
`docs/model-reviews/canary-1b-v2.md`. Results: `docs/benchmarks/2026-10-canary-1b-v2.md`.

It was the evaluation tool of #109. The app has offered Canary 1B v2 since #112; its files are
release `v14` of our engines repo (`maxwhipw/marmalade-stt-engines`), pinned in
`SttEngineCatalog.kt` and the harness's `engines.py`. They take three steps:

1. `export.py` (below): the fp32 encoder (`out/fp32/`), `out/decoder.int8.onnx` and `tokens.txt`.
2. `tools/quant4/calib.py`, then `quant4.py --block 32 --imatrix` on the fp32 encoder: the calibrated
   4-bit encoder (`tools/quant4/README.md`).
3. `cross_kv.py ENCODER DECODER OUT_DIR --logits int8` on the two: `encoder.kv.q4.onnx`
   (530 MB) and `decoder.kv.int8.onnx` (136 MB).

Their sizes, SHA-256s and the changes made are in [NOTICE.md](../../NOTICE.md)'s Canary 1B v2 section.
Release `v12`, the `--matmul-only` files (`out-mm/`), was a draft that never shipped.

## Run it

```sh
VENV=$HOME/venv-nemo tools/parakeet-ultra/setup.sh     # the same environment as Parakeet Ultra's conversion
# The decoder goes through torch.export (dynamo), which needs onnxscript; the NeMo venv has none:
uv pip install -p $HOME/venv-nemo/bin/python --target $SCRATCH/pylib --no-deps onnxscript==0.7.2 onnx-ir==1.1.0
PYTHONPATH=$SCRATCH/pylib $HOME/venv-nemo/bin/python tools/canary-1b-v2/export.py --work $SCRATCH/canary-1b-v2 \
    --per-channel --matmul-only
```

Its input is pinned to commit `d455706339a6b32e1aa40f82c713a482a0c938e2` and checked
by sha256: `canary-1b-v2.nemo` (6.36 GB, `ae5ef1bf…00431094`). The download sends
the User-Agent `marmalade-research-bot`. The export takes a few minutes and about
20 GB of RAM on the benchmark host's CPU.

Output:
- `<work>/out/`: `encoder.int8.onnx` (857 MB), `decoder.int8.onnx` (153 MB),
  `tokens.txt` (16,384 pieces). Harness engine `canary-1b-v2`.
- `<work>/out/fp32/`: the fp32 files (`encoder.onnx` + `encoder.onnx.data`,
  3.3 GB; `decoder.onnx`, 609 MB).
- `<work>/out-pc/` with `--per-channel`: QInt8 per-channel weights instead.
- `<work>/out-mm/` with `--matmul-only`: the encoder quantized on its MatMuls only (Conv
  layers fp32, 1.16 GB), the decoder as in `out/`. In #109 it matched fp32's accuracy,
  where `out/`'s encoder costs up to 3 points. These were
  release `v12` (#112), which never shipped:
  encoder `3415ee5b…`, decoder `f16dee4e…` (the same as `out/`'s), tokens `2c9efe61…`.
- `export-report.json` (architecture, the language tokens, and the largest ONNX −
  PyTorch difference of the encoder states and decoder logits) and `SHA256SUMS`.

Two export runs, from different script paths, gave identical files: the hashes in
`tools/asr-bench/asrbench/engines.py`. The decoder goes through the dynamo exporter, which
records each node's Python stack trace (with this script's path and line numbers); the
script drops those, or every edit would change the decoder's hash.

`nemo_reference.py` transcribes a harness set with NeMo itself (PyTorch fp32), the
reference `asrbench.report_109` checks the export against (its docstring has the command).

## Running it in sherpa-onnx

The files load in sherpa-onnx's `OfflineCanaryModelConfig` like Canary 180M's
(`num_decoder_layers` = 10 is in the encoder metadata). But sherpa-onnx v1.13.8, the
app's version, knows only the en/es/de/fr language tokens: any other `src_lang`
falls back to `<|en|>`, and the model then **translates into English**.
The app's sherpa-onnx patch 0008
(`third_party/patches/sherpa-onnx/0008-canary-vocab-languages-3962.patch`, since #111)
is that upstream fix (sherpa-onnx PR #3962, after v1.13.8), so the harness's default
venv has it; `tools/asr-bench/run_109.sh` says how #109 built its two venvs.

## Faster decoding: `cross_kv.py` (#117, both Canary engines)

The int8 decoders (this export's and k2-fsa's Canary 180M Flash) take the encoder states and mask at
every step and project them again to every layer's cross-attention keys and values, and dequantize
the whole output table before an fp32 product: on a Pixel 6a 42 % and 21 % of Canary 1B v2's decoder
time (`docs/benchmarks/2026-10-partial-retrain-spike.md`). Neither needs a re-export:

```sh
python tools/canary-1b-v2/cross_kv.py ENCODER DECODER OUT_DIR --logits int8
```

moves the decoder nodes that depend only on the encoder's outputs (the activation quantization of the
encoder states, the K and V projections and their head reshapes, the mask's attention bias) unchanged to
the end of the encoder graph, which then also outputs `cross_k_<layer>`, `cross_v_<layer>` and
`cross_mask`; the decoder takes those instead of `enc_states` and `enc_mask`. It writes
`encoder.kv.int8.onnx` and `decoder.kv.int8.onnx` (new names: they need patch 0011, and phones keep
the old files under the old names). The weights move with
the nodes, and the decoder keeps its shape annotations, so ONNX Runtime fuses it as before: on the host
the logits are bit-identical to the original pair's at every optimization level. `--logits int8` also
applies `logits_rewrite.py --mode int8`, which is not exact (activation quantization; see #115).
sherpa-onnx needs the app's patch 0011 to feed the new inputs (each from the encoder output of the
same name; the original files still load). Any Python with `onnx` and `onnxruntime` runs it; the
output is the same bytes every run. It works on any encoder file with those three outputs, so a
re-quantized encoder (#114) can go through it too. Results and the files the app ships:
`docs/benchmarks/2026-10-canary-decoder-speed.md`.
