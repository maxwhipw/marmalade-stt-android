# transcribepsy: export TranscribePsy-250M-EU for the asr-bench harness

[TranscribePsy-250M-EU](https://huggingface.co/qvac/TranscribePsy-250M-EU) (Tether AI
Research, Apache-2.0 on NVIDIA's CC-BY-4.0) is a pruned and distilled
parakeet-tdt-0.6b-v3: the same FastConformer-TDT transducer and tokenizer with a
640-dim encoder, 254M parameters. Tether publishes it as a NeMo checkpoint plus
small language adapters that every language but English runs through. No ONNX
export exists, so `export.py` builds one with NeMo and ONNX Runtime. How it works
is in its docstring. Ethics and licence: `docs/model-reviews/transcribepsy-250m.md`.
Results: `docs/benchmarks/2026-10-transcribepsy.md`.

This is an evaluation tool (#102). The app doesn't ship the model, and nothing
here is hosted.

## Run it

```sh
VENV=$HOME/venv-nemo tools/parakeet-ultra/setup.sh     # the same environment as Parakeet Ultra's conversion
$HOME/venv-nemo/bin/python tools/transcribepsy/export.py --work /path/to/scratch/transcribepsy
```

Its two inputs are pinned to commit `49d2b21e72018798a755c0cbe5ebb4fefe2384a1` and
checked by sha256: `TranscribePsy-250M-EU.nemo` (`84b06a58…37f9927`) and
`adapters.safetensors` (`c7023d49…7598b`). Downloads send the User-Agent
`marmalade-research-bot`.

Output:
- `<work>/out/`: `encoder.int8.onnx` with the adapters folded in (the 24
  languages other than English), `decoder.int8.onnx`, `joiner.int8.onnx`,
  `tokens.txt`. Harness engine `transcribepsy-250m-eu`.
- `<work>/out-en/`: the same with the bare-trunk encoder, Tether's English path.
  Harness engine `transcribepsy-250m-eu-en`.
- `fp32/` in each, `export-report.json` (architecture, adapter rank, and the
  largest ONNX − PyTorch difference of each encoder on random features) and
  `SHA256SUMS`.

`--model eu-sub` exports [TranscribePsy-250M-EU-sub](https://huggingface.co/qvac/TranscribePsy-250M-EU-sub)
(commit `ccf70de9ff9848f5cd5975adda1370ce4addf6f1`, `.nemo` sha256 `0acdaf1e…c528903c`): the
same licence and architecture trained on the eight Multilingual LibriSpeech
languages, with no adapters, so one encoder in `<work>/out-sub/` (harness engine
`transcribepsy-250m-eu-sub`).

The joiner is quantized per channel, not per tensor as in Parakeet Ultra's
recipe: per tensor, this model drops runs of words (see the docstring).

Copy `out/` (without `fp32/`) to `$WORK/models/transcribepsy-250m-eu/`, `out-en/`
to `$WORK/models/transcribepsy-250m-eu-en/` and `out-sub/` to
`$WORK/models/transcribepsy-250m-eu-sub/`; `fetch_models` only checks their
hashes.

## Licenses

`export.py` is the project's (Apache-2.0). Its `attach_adapters` follows Tether's
`inference.py` (Apache-2.0). The environment is the one `tools/parakeet-ultra/setup.sh`
builds: build-machine tooling only (see that README for soxr and
text-unidecode). Nothing from it is committed or shipped, and the output is model
weights, which stay out of the repo.
