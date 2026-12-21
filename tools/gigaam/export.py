"""Export GigaAM-v4 or GigaAM-Multilingual-v2 (RNN-T) in sherpa-onnx's NeMo-transducer layout (#207).

    python export.py --ckpt-dir DIR --model v4_rnnt|multilingual_v2_rnnt [--head e2e|raw] --out OUT

Both models (Sber / salute-developers, MIT) are a Zapformer encoder with two RNN-T heads over it: `e2e`
(cased, punctuated, numbers as digits) and `raw` (lower case, no punctuation). sherpa-onnx v1.13.8 runs GigaAM
v2/v3 as `nemo_transducer` when the encoder's metadata says `is_giga_am=1`, so this writes the same three files
k2-fsa's `scripts/nemo/GigaAM/export-onnx-rnnt-v3.py` writes, for one head:

- `encoder.onnx` (fp32) / `encoder.int8.onnx`: (audio_signal [B, 64, T] log-mel, length [B] int64) ->
  (encoded [B, D, T/4], encoded_len [B] int64). Multilingual-v2's language conditioning (a 32-slot language
  vector -> embedding -> FiLM in every 4th layer and a late-fusion MLP) is inside it. Its `language_vector`
  input is an *overridable initializer* in the int8 file: sherpa doesn't see it (ORT leaves it out of the input
  count) and gets the default, slot 0 = "auto" (no language given). `encoder.<lang>.int8.onnx` are graph-only
  copies with that default set to one language, all reading the weights from `encoder.int8.weights`, so the
  harness can run each language as if the app passed the hint (a sherpa patch would feed the input instead).
- `decoder.onnx` / `.int8`: one LSTM layer (x [B,1] int32, x_len, h, c) -> (dec [B,320,1], x_len, h, c).
- `joiner.onnx` / `.int8`: (enc [B,D,1], dec [B,320,1]) -> log-softmax [B,1,1,V].
- `tokens.txt`: the head's SentencePiece pieces by id, blank last (GigaAM's blank is num_classes - 1).

int8 is k2-fsa's / tools/transcribepsy's recipe: encoder QUInt8 per tensor, decoder QInt8, joiner QInt8 per
channel. The checkpoint and tokenizers come from Sber's CDN (`gigaam.load_model(..., download_root=)`, md5
checked by the package); fetch them yourself with the User-Agent marmalade-research-bot first, as the package's
own download sends Python's default.

Features are not in the graph: sherpa computes them (Kaldi fbank, Hann window, no pre-emphasis, 64 bins,
0-8000 Hz). GigaAM-v4 and Multilingual-v2 were trained on 20 ms frames (n_fft = win = 320, center=False);
sherpa v1.13.8 uses 25 ms for every GigaAM. `parity.py` measures what that costs.
"""
import argparse
import json
import os
import shutil
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import onnx
import torch
from onnx import numpy_helper

import gigaam
from gigaam.utils import onnx_converter

AUTO_SLOT = 0


def add_meta_data(path: Path, meta: dict) -> None:
    model = onnx.load(str(path), load_external_data=False)
    del model.metadata_props[:]
    for k, v in meta.items():
        model.metadata_props.add(key=k, value=str(v))
    onnx.save(model, str(path))


class Encoder(torch.nn.Module):
    """Log-mel features -> encoder output, with Multilingual-v2's language vector when it has one."""

    def __init__(self, model):
        super().__init__()
        self.m = model

    def forward(self, audio_signal, length, language_vector=None):
        emb = None
        if self.m.language_embedding is not None:
            emb = self.m.language_embedding.forward_for_export(language_vector)
        kwargs = {"lang_embedding": emb} if emb is not None else {}
        encoded, encoded_len = self.m.encoder(audio_signal, length, **kwargs)
        if self.m.language_fusion is not None:
            encoded = self.m.language_fusion(encoded, emb)
        return encoded, encoded_len.to(torch.int64)


class Decoder(torch.nn.Module):
    def __init__(self, head):
        super().__init__()
        self.d = head.decoder

    def forward(self, x, unused_x_len, h, c):
        g, (h, c) = self.d.lstm(self.d.embed(x).transpose(0, 1), (h, c))
        return g.permute(1, 2, 0), unused_x_len + 1, h, c


def language_vector(slots: int, slot: int) -> torch.Tensor:
    v = torch.zeros(1, slots)
    v[0, slot] = 1.0
    return v


def as_overridable(path: Path, out: Path, weights: str, slots: int, slot: int) -> None:
    """Give the int8 encoder's language_vector input a default (an initializer of the same name)."""
    model = onnx.load(str(path))
    init = numpy_helper.from_array(language_vector(slots, slot).numpy(), "language_vector")
    model.graph.initializer.append(init)
    # The graph input's batch dim is symbolic; the default is [1, slots], sherpa decodes one stream at a time.
    onnx.save(model, str(out), save_as_external_data=True, all_tensors_to_one_file=True, location=weights,
              size_threshold=1024)


def with_default(graph_file: Path, out: Path, slots: int, slot: int) -> None:
    """A graph-only copy of graph_file with another language_vector default; weights stay external."""
    model = onnx.load(str(graph_file), load_external_data=False)
    for init in model.graph.initializer:
        if init.name == "language_vector":
            init.CopyFrom(numpy_helper.from_array(language_vector(slots, slot).numpy(), "language_vector"))
    onnx.save(model, str(out))


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ckpt-dir", type=Path, required=True)
    ap.add_argument("--model", choices=("v4_rnnt", "multilingual_v2_rnnt"), required=True)
    ap.add_argument("--head", choices=("e2e", "raw"), default="e2e")
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--skip-export", action="store_true", help="reuse OUT/fp32 (re-quantize only)")
    args = ap.parse_args()
    from onnxruntime.quantization import QuantType, quantize_dynamic

    torch.set_grad_enabled(False)
    model = gigaam.load_model(args.model, fp16_encoder=False, device="cpu", download_root=str(args.ckpt_dir))
    head = model.heads[args.head]
    decoding = model.decodings[args.head]
    sp = decoding.tokenizer.model
    num_classes = head.decoder.embed.num_embeddings
    assert len(sp) == num_classes - 1 and head.decoder.blank_id == num_classes - 1
    fp32, out = args.out / "fp32", args.out
    fp32.mkdir(parents=True, exist_ok=True)

    multi = model.language_embedding is not None
    slots = model.language_embedding.weight.shape[0] if multi else 0
    if not args.skip_export:
        feats = torch.randn(1, 64, 200)
        inputs = (feats, torch.tensor([200], dtype=torch.int64))
        names = ["audio_signal", "length"]
        axes = {"audio_signal": {0: "B", 2: "T"}, "length": {0: "B"}, "encoded": {0: "B", 2: "T4"},
                "encoded_len": {0: "B"}}
        if multi:
            inputs += (language_vector(slots, AUTO_SLOT),)
            names.append("language_vector")
            axes["language_vector"] = {0: "B"}
        with model.encoder.onnx_export_mode():
            onnx_converter("encoder", Encoder(model).eval(), str(fp32), inputs, names, ["encoded", "encoded_len"],
                           axes, export_dtype=None)
        label = torch.zeros(1, 1, dtype=torch.int32)
        h = torch.zeros(1, 1, head.decoder.pred_hidden)
        onnx_converter("decoder", Decoder(head).eval(), str(fp32), (label, torch.zeros(1, dtype=torch.int32), h, h),
                       ["x", "unused_x_len.1", "h.1", "c.1"], ["dec", "unused_x_len", "h", "c"],
                       {"x": {0: "B"}, "unused_x_len.1": {0: "B"}, "h.1": {1: "B"}, "c.1": {1: "B"}},
                       export_dtype=None)
        onnx_converter("joiner", head.joint.eval(), str(fp32), head.joint.input_example(1), ["enc", "dec"],
                       ["joint"], head.joint.dynamic_axes(), export_dtype=None)

    tokens = "".join(f"{sp.IdToPiece(i)} {i}\n" for i in range(len(sp))) + f"<blk> {len(sp)}\n"
    langs = list(model.language_embedding.languages) if multi else []
    meta = {
        "vocab_size": num_classes - 1,
        "pred_rnn_layers": head.decoder.lstm.num_layers,
        "pred_hidden": head.decoder.pred_hidden,
        "normalize_type": "",
        "subsampling_factor": model.encoder.subsampling_factor,
        "model_type": "EncDecRNNTBPEModel",
        "version": "4" if args.model == "v4_rnnt" else "multilingual-v2",
        "model_author": "https://github.com/salute-developers/GigaAM",
        "license": "MIT, Copyright (c) 2026 Giga",
        "comment": f"GigaAM {args.model}, {args.head} head; exported by marmalade-stt-android tools/gigaam/export.py",
        "is_giga_am": 1,
        "feat_dim": 64,
        **({"languages": ",".join(langs), "language_slots": slots} if multi else {}),
    }
    add_meta_data(fp32 / "encoder.onnx", meta)  # its weights stay where they are (external past 2 GB)
    q =args.out / "tmp-encoder.int8.onnx"
    quantize_dynamic(model_input=str(fp32 / "encoder.onnx"), model_output=str(q), weight_type=QuantType.QUInt8,
                     use_external_data_format=multi)
    if multi:
        as_overridable(q, out / "encoder.int8.onnx", "encoder.int8.weights", slots, AUTO_SLOT)
        for p in args.out.glob("tmp-encoder.int8.onnx*"):
            p.unlink()
        add_meta_data(out / "encoder.int8.onnx", meta)
        for i, code in enumerate(langs, start=1):
            with_default(out / "encoder.int8.onnx", out / f"encoder.{code}.int8.onnx", slots, i)
    else:
        q.rename(out / "encoder.int8.onnx")
        add_meta_data(out / "encoder.int8.onnx", meta)
    for m in ("decoder", "joiner"):
        quantize_dynamic(model_input=str(fp32 / f"{m}.onnx"), model_output=str(out / f"{m}.int8.onnx"),
                         weight_type=QuantType.QInt8, per_channel=m == "joiner")
    for d in (out, fp32):
        (d / "tokens.txt").write_text(tokens, encoding="utf-8")
    (out / "export.json").write_text(json.dumps({"model": args.model, "head": args.head, "meta": meta,
                                                 "parameters": sum(p.numel() for p in model.parameters())},
                                                indent=1))
    print(json.dumps(meta, indent=1), flush=True)


if __name__ == "__main__":
    main()
