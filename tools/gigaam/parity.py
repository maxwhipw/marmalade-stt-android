"""Check export.py's files against GigaAM's own PyTorch model, clip by clip (#207).

    python parity.py --ckpt-dir DIR --model M --onnx OUT --manifest $WORK/data/fleurs-ru/manifest.jsonl \
        --limit 50 [--language ru] --results DIR

Decodes each clip whole (no VAD) several ways and writes one harness-style jsonl per way
({"id", "ref", "hyp", "lang"}), for asrbench's scorer:

- `torch-<head>`: the package's model and greedy decoding, both heads (the reference);
- `ort-fp32-exact`, `ort-int8-exact`: the ONNX files on the package's own log-mel features
  (20 ms frames), with a Python copy of sherpa-onnx's NeMo greedy search (10 symbols a frame,
  blank as the first context);
- `ort-int8-knf25`, `ort-int8-knf20`: the int8 files on Kaldi fbank features as sherpa-onnx v1.13.8
  computes them for GigaAM (Hann, no pre-emphasis, no DC removal, 64 bins, 0-8000 Hz, no
  power-of-two FFT), with its 25 ms frames and with the 20 ms frames the model was trained on.

`--language` is Multilingual-v2's hint (the encoder's language vector); without it, "auto".
Paths in the manifest are relative to its harness directory (`--audio-root`, default the
manifest's grandparent's sibling `harness-207`).
"""
import argparse
import json
import os
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import kaldi_native_fbank as knf
import numpy as np
import onnxruntime as ort
import soundfile as sf
import torch

import gigaam


def session(path: Path, threads: int) -> ort.InferenceSession:
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    o.inter_op_num_threads = 1
    return ort.InferenceSession(str(path), o, providers=["CPUExecutionProvider"])


def knf_features(wav: np.ndarray, frame_ms: float) -> np.ndarray:
    o = knf.FbankOptions()
    o.frame_opts.dither = 0
    o.frame_opts.window_type = "hann"
    o.frame_opts.preemph_coeff = 0
    o.frame_opts.remove_dc_offset = False
    o.frame_opts.frame_length_ms = frame_ms
    o.frame_opts.round_to_power_of_two = False
    o.frame_opts.snip_edges = False
    o.mel_opts.num_bins = 64
    o.mel_opts.low_freq = 0
    o.mel_opts.high_freq = 8000
    fb = knf.OnlineFbank(o)
    fb.accept_waveform(16000, wav.tolist())
    fb.input_finished()
    return np.stack([fb.get_frame(i) for i in range(fb.num_frames_ready)]).T[None].astype(np.float32)


class OrtTransducer:
    def __init__(self, enc: Path, dec: Path, joiner: Path, tokens: Path, threads: int):
        self.enc, self.dec, self.joiner = session(enc, threads), session(dec, threads), session(joiner, threads)
        self.pieces = [line.rsplit(" ", 1)[0] for line in tokens.read_text(encoding="utf-8").splitlines()]
        self.blank = len(self.pieces) - 1
        # The int8 encoder's language_vector is an overridable initializer: not among get_inputs() (what
        # sherpa-onnx feeds), but it can still be fed.
        self.enc_inputs = [i.name for i in self.enc.get_inputs()]
        self.enc_overridable = [i.name for i in self.enc.get_overridable_initializers()]
        print(enc.name, "inputs", self.enc_inputs, "overridable", self.enc_overridable, flush=True)

    def decode(self, feats: np.ndarray, language_vector: np.ndarray | None) -> str:
        feeds = {"audio_signal": feats, "length": np.array([feats.shape[2]], np.int64)}
        if "language_vector" in self.enc_inputs + self.enc_overridable:
            feeds["language_vector"] = language_vector
        encoded, enc_len = self.enc.run(None, feeds)
        h = np.zeros((1, 1, 320), np.float32)
        c = np.zeros_like(h)
        dec, _, h2, c2 = self.dec.run(None, {"x": np.array([[self.blank]], np.int32),
                                             "unused_x_len.1": np.array([1], np.int32), "h.1": h, "c.1": c})
        out = []
        for t in range(int(enc_len[0])):
            frame = encoded[:, :, t:t + 1]
            for _ in range(10):
                tok = int(self.joiner.run(None, {"enc": frame, "dec": dec})[0].reshape(-1).argmax())
                if tok == self.blank:
                    break
                out.append(tok)
                h, c = h2, c2
                dec, _, h2, c2 = self.dec.run(None, {"x": np.array([[tok]], np.int32),
                                                     "unused_x_len.1": np.array([1], np.int32), "h.1": h, "c.1": c})
        return "".join(self.pieces[t] for t in out).replace("▁", " ").strip()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ckpt-dir", type=Path, required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--onnx", type=Path, required=True)
    ap.add_argument("--manifest", type=Path, required=True)
    ap.add_argument("--audio-root", type=Path)
    ap.add_argument("--limit", type=int, default=50)
    ap.add_argument("--language")
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--results", type=Path, required=True)
    ap.add_argument("--ways", default="torch,ort-fp32-exact,ort-int8-exact,ort-int8-knf25,ort-int8-knf20")
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    torch.set_grad_enabled(False)
    ways = args.ways.split(",")
    root = args.audio_root or args.manifest.parents[2] / "harness-207"
    rows = [json.loads(line) for line in args.manifest.read_text().splitlines()][:args.limit]

    model = gigaam.load_model(args.model, fp16_encoder=False, device="cpu", download_root=str(args.ckpt_dir))
    lv = None
    if model.language_embedding is not None:
        lv = model.language_embedding.encode_tags(args.language or "auto").numpy().astype(np.float32)
    o = args.onnx
    ort_models = {}
    if "ort-fp32-exact" in ways:
        ort_models["fp32"] = OrtTransducer(o / "fp32/encoder.onnx", o / "fp32/decoder.onnx", o / "fp32/joiner.onnx",
                                           o / "tokens.txt", args.threads)
    if any(w.startswith("ort-int8") for w in ways):
        ort_models["int8"] = OrtTransducer(o / "encoder.int8.onnx", o / "decoder.int8.onnx", o / "joiner.int8.onnx",
                                           o / "tokens.txt", args.threads)
    tag = f"@hint-{args.language}" if args.language else "@auto" if lv is not None else ""
    args.results.mkdir(parents=True, exist_ok=True)
    outs = {}
    for r in rows:
        wav, sr = sf.read(root / r["audio"], dtype="float32")
        assert sr == 16000
        t = torch.from_numpy(wav)[None]
        length = torch.tensor([t.shape[1]])
        hyps = {}
        if "torch" in ways:
            encoded, enc_len = model.forward(t, length, args.language if lv is not None else None)
            for head, items in model._decode(encoded, enc_len, length).items():
                hyps[f"torch-{head}"] = items[0][0]
        feats = model.preprocessor(t, length)[0].numpy()
        if "ort-fp32-exact" in ways:
            hyps["ort-fp32-exact"] = ort_models["fp32"].decode(feats, lv)
        if "ort-int8-exact" in ways:
            hyps["ort-int8-exact"] = ort_models["int8"].decode(feats, lv)
        for ms in (25, 20):
            if f"ort-int8-knf{ms}" in ways:
                hyps[f"ort-int8-knf{ms}"] = ort_models["int8"].decode(knf_features(wav, ms), lv)
        for way, hyp in hyps.items():
            if way not in outs:
                outs[way] = (args.results / f"{args.manifest.parent.name}{tag}.{way}.jsonl").open("w")
            outs[way].write(json.dumps({"id": r["id"], "ref": r["text"], "hyp": hyp, "lang": r["lang"]},
                                       ensure_ascii=False) + "\n")
            outs[way].flush()
        print(r["id"], json.dumps(hyps, ensure_ascii=False)[:300], flush=True)
    for f in outs.values():
        f.close()


if __name__ == "__main__":
    main()
