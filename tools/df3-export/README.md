# df3-export: DeepFilterNet3 as one stateful ONNX graph (#169)

The app's noise reduction (`Df3Denoiser`, `docs/ARCHITECTURE.md` step 2) runs DeepFilterNet3 on ONNX
Runtime. The graphs DeepFilterNet publishes keep no state between calls (the `deep-filter` binary
streams them through tract, which adds the state), so this exports the released checkpoint as one
graph with every state as an input and an output. See `export.py`'s docstring for the inputs, outputs
and what happens inside.

| file | what |
|---|---|
| `export.py` | the export, and `--check`: the ONNX file against the torch module, ten-frame calls vs one call |
| `parity.py` | the export against `deep-filter` (16-bit, after its delay cut) and against DeepFilterNet's PyTorch model, on whole clips |
| `bench_slice.py` | the export in the #166 cleanup bench as the app runs it (`prep`), and the paired comparison with the bench's own DF3 (`compare`) |
| `gate_tweak.py` | the end-of-dictation gate replayed on a cleanup bench's streams with the DF3 stream's Silero threshold or minimum silence changed, scored as #172 scored the gate |

## Setup

DeepFilterNet v0.5.6's source archive has the checkpoint (`models/DeepFilterNet3.zip`) and the
published graphs (`models/DeepFilterNet3_onnx.tar.gz`):

```
curl -L -o dfn.tar.gz https://codeload.github.com/Rikorose/DeepFilterNet/tar.gz/refs/tags/v0.5.6
tar xzf dfn.tar.gz && unzip DeepFilterNet-0.5.6/models/DeepFilterNet3.zip -d m
uv venv -p 3.11 venv
VIRTUAL_ENV=venv uv pip install torch "numpy<2" onnx==1.17.0 onnxruntime==1.28.0 \
    deepfilternet==0.5.6 deepfilterlib==0.5.6 scipy
export ORT_DISABLE_TELEMETRY=1
venv/bin/python export.py --model-dir m/DeepFilterNet3 --out df3_stream.onnx --check
```

DeepFilterNet's `df` package imports torchaudio for file I/O only; `export.py` stubs it. Pin CPU work
on a shared machine (`taskset`, `nice`).

## Parity and the bench slice

```
venv/bin/python parity.py --onnx df3_stream.onnx --model-dir m/DeepFilterNet3 \
    --deep-filter <deep-filter 0.5.6> --clips "$C/prep/softagc/clean/*.npy" ... --limit 10
venv/bin/python bench_slice.py prep --out $C --onnx df3_stream.onnx
# then, in tools/asr-bench: python -m asrbench.cleanup decode --engine parakeet-ultra \
#     --model-dir <Ultra v15 files> --cands softagc,df3-al6,df3s-al6 --cells '^(clean|road-0|tv-0)$'
python bench_slice.py compare --out $C --harness ../asr-bench
```

`$C` is a cleanup bench directory (`python -m asrbench.cleanup corpus` and `prep --cands
softagc,df3-al6`, see the asr-bench README). Results: `docs/benchmarks/2026-11-df3-stateful.md`.

## Phone cost

`tools/cleanup-phone`'s `ort_hop_bench df3s df3_stream.onnx --frames 10 [--load <encoder>]`.
