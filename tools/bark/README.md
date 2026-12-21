# bark: convert Underdog Bark 3.0 for the asr-bench harness

[Underdog Bark 3.0](https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Pro) (Conway Research,
CC-BY-4.0) is Moondream's Parakeet Ultra post-trained for English: parakeet-tdt-0.6b-v3's architecture
and tokenizer with new weights. Pro is a transformers checkpoint (bf16, 1.25 GB); Plus and the base model
ship in Conway's own low-bit `model.bark` format (180 and 163 MB). `convert.py` builds int8 sherpa-onnx
files from any of the three with tools/parakeet-ultra/convert.py's recipe and mapping, plus a per-channel
joiner (#102). How it works is in its docstring. Ethics and licence:
`docs/model-reviews/underdog-bark-3.0.md`. Results: `docs/benchmarks/2026-10-bark-fluid.md`.

This is an evaluation tool (#107). The app doesn't ship these models, and nothing here is hosted.

## Run it

```sh
VENV=$HOME/venv-nemo tools/parakeet-ultra/setup.sh     # the same environment as Parakeet Ultra's conversion
$HOME/venv-nemo/bin/python tools/bark/convert.py --work /path/to/scratch/bark --model pro
# Plus and base also need constriction (MIT OR Apache-2.0 OR BSL-1.0) for Conway's bark_loader.py:
uv pip install --target /path/to/pylib --no-deps -p $HOME/venv-nemo/bin/python constriction==0.5.0
$HOME/venv-nemo/bin/python tools/bark/convert.py --work /path/to/scratch/bark --model plus --pylib /path/to/pylib
```

Each conversion takes under a minute on a 16-core Ryzen AI Max+ 395 (8 threads) and needs NVIDIA's v3
`.nemo` (2.5 GB, fetched once into `<work>/inputs/`, the same pinned file Ultra's conversion uses).
Inputs, pinned by revision and checked by sha256 (downloads send the User-Agent `marmalade-research-bot`):

| `--model` | Repo | Revision | File | SHA-256 |
|---|---|---|---|---|
| `pro` | `ConwayResearch/Underdog-Bark-3.0-Pro` | `4b5c51e0…` | `model.safetensors` | `6f84b33e…9af464e0e5` |
| `plus` | `ConwayResearch/Underdog-Bark-3.0-Plus` | `d4fab2f8…` | `model.bark` | `fdd9f105…7e1e501857` |
| `base` | `ConwayResearch/Underdog-Bark-3.0` | `85db2ad1…` | `model.bark` | `c18de941…02e66d92ed` |
| `clean` (#110) | `ConwayResearch/Underdog-Bark-3.0-Clean` | `6d34ed86…` | `model.bark` | `b67ca90d…6c4cfd3436` |

Plus and base also fetch their `bark_loader.py` (sha256 `e86b7f13…fdd4312b02`, the same file in both; Clean's
is its own, `97ee639c…b9b44ec21ba`, and reads format `bark-levels-v3`), which is imported from
`<work>/inputs/<model>/` and not copied into this repo. Clean is Plus post-trained to leave out fillers, false
starts and repeats: `docs/benchmarks/2026-10-bark-clean.md`. Plus and Clean need `--pylib` too.

Output, in `<work>/out-<model>/`: `encoder.int8.onnx` (652 MB), `decoder.int8.onnx`, `joiner.int8.onnx`,
`tokens.txt` (v3's, byte-identical), `fp32/`, `conversion-report.json` (every one of the 651 learned
weights comes from Bark; Ultra's `vad_head` isn't in Bark) and `SHA256SUMS`. Harness engines
`bark-3-0-pro`, `bark-3-0-plus`, `bark-3-0`: copy the int8 files to `$WORK/models/<engine>/`, and
`fetch_models` only checks their hashes. Plus and base share one decoder and joiner; Pro's differ from
theirs and from Ultra's.

In int8 sherpa-onnx all three are the size of Ultra (670 MB of files): Plus and base are small only in
Conway's own format.

## Licenses

`convert.py` is the project's (Apache-2.0). The environment is the one `tools/parakeet-ultra/setup.sh` builds:
build-machine tooling only (see that README for soxr and text-unidecode). Conway's `bark_loader.py`
(CC-BY-4.0, from its model repo) and `constriction` run on the build machine only. Nothing from either is
committed or shipped, and the output is model weights, which stay out of the repo.
