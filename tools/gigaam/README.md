# gigaam: export GigaAM-v4 and GigaAM-Multilingual-v2 for sherpa-onnx (#207)

Sber's [GigaAM](https://github.com/salute-developers/GigaAM) (MIT, "Copyright (c) 2026 Giga") v4 (Russian and
English, 238M) and Multilingual-v2 (21 languages, 776M): Zapformer encoders with two RNN-T heads. `export.py`
writes one head (`e2e`, cased and punctuated, by default) in the layout sherpa-onnx's NeMo transducer reads, with
the `is_giga_am` metadata, so the app's sherpa-onnx v1.13.8 runs them unchanged. How it works, including
Multilingual-v2's language vector as an overridable initializer, is in its docstring. Results:
`docs/benchmarks/2026-12-gigaam.md`.

Since #208 the app offers both as user engines (GigaAM v4, GigaAM Multilingual), on engines-repo releases `v22`
and `v23`: these files, exported with the defaults below. The app's Multilingual entry carries the auto-slot
encoder, the shared weights and the graphs of its nine hint languages (kk ky uz be tg az hy ka ru); the hashes are
in `SttEngineCatalog.kt` and NOTICE.md.

## Run it

On the bench machine (heavy: the Multilingual-v2 export peaks at about 12.5 GB):

```sh
VENV=$WORK/venv-gigaam SRC=$WORK/gigaam-src tools/gigaam/setup.sh   # uv, CPU torch 2.9.1, the package at a pinned commit
# Sber's checkpoints and tokenizers (md5-checked by the package when it loads them):
U=https://cdn.chatwm.opensmodel.sberdevices.ru/GigaAM
for f in v4_rnnt.ckpt v4_rnnt_raw_tokenizer.model v4_rnnt_e2e_tokenizer.model multilingual_v2_rnnt.ckpt \
         multilingual_v2_rnnt_raw_tokenizer.model multilingual_v2_rnnt_e2e_tokenizer.model; do
  curl -sfL -A marmalade-research-bot -o "$CKPT/$f" "$U/$f"
done
$WORK/venv-gigaam/bin/python tools/gigaam/export.py --ckpt-dir $CKPT --model v4_rnnt --out $OUT/v4
$WORK/venv-gigaam/bin/python tools/gigaam/export.py --ckpt-dir $CKPT --model multilingual_v2_rnnt --out $OUT/ml
```

Download the checkpoints yourself as above: the package's own download sends Python's default User-Agent.

Output per model: `encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx`, `tokens.txt` (Multilingual-v2
also `encoder.int8.weights` and one `encoder.<lang>.int8.onnx` graph per language, each defaulting to that
language), `fp32/` and `export.json`. Copy the int8 files (not `fp32/`) to `$WORK/models/gigaam-v4-rnnt/` and
`$WORK/models/gigaam-multilingual-v2-rnnt/`; `fetch_models` only checks their hashes.

**Parity** against Sber's PyTorch model (whole clips, no VAD; PyTorch, ONNX fp32 and int8 on the package's
features, int8 on Kaldi fbank as sherpa-onnx computes it at 25 and 20 ms):

```sh
$WORK/venv-gigaam/bin/python tools/gigaam/parity.py --ckpt-dir $CKPT --model multilingual_v2_rnnt --onnx $OUT/ml \
    --manifest $WORK/data/fleurs-kk/manifest.jsonl --audio-root $WORK/harness-<n> --language kk --results $OUT/parity
cd tools/asr-bench && $WORK/venv/bin/python ../gigaam/score_parity.py $OUT/parity
```

## Licenses

The scripts are the project's (Apache-2.0). The GigaAM package (MIT) and its dependencies (torch, torchaudio, onnx,
onnxruntime 1.23, sentencepiece, hydra, kaldi-native-fbank) are build-machine tooling only: nothing from the
environment is committed or shipped, and the output is model weights, which stay out of the repo. The app's
download of them carries the MIT notice (NOTICE.md, the in-app licences screen).
