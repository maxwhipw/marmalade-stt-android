# fluid: wrap Fluid Speech Mini for sherpa-onnx

[Fluid Speech Mini](https://huggingface.co/FluidVoice-Labs/fluid-speech-mini-onnx) (FluidVoice,
CC-BY-4.0) is Parakeet Ultra with a fine-tuned 2/4-bit encoder, trained to keep transcribing the main
speaker when another voice is in the room; its decoder and joint network are Ultra's. FluidVoice's ONNX
build is four graphs with their own interfaces, run by their `transcribe.py`. `wrap.py` rewires them into
the encoder / decoder / joiner files sherpa-onnx's NeMo transducer loads, without changing a weight. How
it works, and why ONNX Runtime runs every one of its layers on a slow path, are in its docstring. Ethics
and licence: `docs/model-reviews/fluid-speech-mini.md`. Results: `docs/benchmarks/2026-10-bark-fluid.md`.

This is an evaluation tool (#107). The app doesn't ship the model, and nothing here is hosted.

## Run it

```sh
uv venv -p 3.12 venv-fluid && uv pip install -p venv-fluid/bin/python onnx==1.22.0 onnxruntime==1.28.0 numpy
venv-fluid/bin/python tools/fluid/wrap.py --work /path/to/scratch/fluid
```

About 10 s and 2.2 GB of RAM; two runs gave byte-identical output. Its five ONNX inputs are pinned to commit
`fc592620325027419883cf272e70588d8a788c0a` and checked by sha256 (`FILES`); `tokenizer.json` isn't LFS,
so it has no pinned hash; the `tokens.txt` written from it must come out byte-identical to v3's
(`d5854467…7d37e3c35d`). Downloads send the User-Agent
`marmalade-research-bot`.

Output:
- `<work>/out/`: `encoder.onnx` (262 MB: FluidVoice's front end and encoder, its 2/4-bit `MatMulNBits`
  weights unchanged), `decoder.onnx` and `joiner.onnx` (fp32, as published), `tokens.txt`. Harness engine
  `fluid-speech-mini`.
- `<work>/out-int8compute/`: the same decoder and joiner with an encoder rewritten for ONNX Runtime's packed
  int8 kernels (274 MB; same weights, activations quantized to int8). Run it with
  `--model-dir <it> --variant int8c`.
- `wrap-report.json` and `SHA256SUMS` in each. The report's `parity` is the wrapped encoder against
  FluidVoice's two graphs on random features (relative 8e-6), `parity_rewrite_level0` the rewrite alone in
  fp32 (4e-5: the same weights), `parity_int8compute` the int8 variant (not bit-exact by design).

Copy `out/` to `$WORK/models/fluid-speech-mini/`; `fetch_models` only checks the hashes.

## The 4-bit repack (#110)

On arm64 the int8-compute build's 2-bit layers are its slow part: ONNX Runtime 1.28 runs them on a newer
NEON dot-product kernel, while its 4-bit layers run on KleidiAI's. `repack4.py` stores every 2-bit layer as
4-bit, exactly (symmetric 2-bit q with zero point 2 is the 4-bit q + 6 with zero point 8, same scales), so
all 264 layers take the 4-bit kernels. The encoder grows from 274 to 328 MB. Pixel 6a results:
`docs/benchmarks/2026-10-fluid-pixel6a.md`.

```sh
venv-fluid/bin/python tools/fluid/repack4.py <work>/out-int8compute/encoder.onnx <dir>/encoder.onnx
# exactness: both at accuracy_level 0 (fp32) agree to rounding (relative 3e-5)
venv-fluid/bin/python tools/fluid/repack4.py <int8c encoder> a.onnx --level 0 --keep2
venv-fluid/bin/python tools/fluid/repack4.py <int8c encoder> b.onnx --level 0
```

Decoder, joiner and `tokens.txt` are the int8-compute build's.

## Licenses

`wrap.py` is the project's (Apache-2.0), written from the ONNX graphs, sherpa-onnx's model interface and
FluidVoice's `config.json`; FluidVoice's `transcribe.py` (from the model repo) was read for the interface
and is only run as a reference in `tools/asr-bench/run_107.sh`, never copied. Never copy code from
FluidVoice's macOS app (GPL-3.0). ONNX and ONNX Runtime are Apache-2.0 / MIT. The output is model weights,
which stay out of the repo.
