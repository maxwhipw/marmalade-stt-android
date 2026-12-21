"""What sherpa-onnx's front-end does to Cohere Transcribe 2's text, against Cohere's own feature extractor (#199).

    $WORK/venv-cohere2/bin/python tools/cohere2/frontend_check.py --src $WORK/models/cohere-transcribe-2-0-src \\
        --model-dir $WORK/models/cohere-transcribe-2-0-fp32 --ref ref-2b-t8.json --out frontend-2b.json

Four front-ends feed the fp32 ONNX export on the model repo's 28 clips
(language set, verbatim):

  hf            transformers' CohereAsrFeatureExtractor as the model card runs it (deterministic dither 1e-5),
                the padding frame it masks dropped: PyTorch's path, so its text should be the reference's
  hf-nodither   the same without dither (NeMo's inference)
  sherpa        kaldi-native-fbank as sherpa-onnx's Cohere recognizer sets it up today (asrbench.cohere2)
  fixed         kaldi-native-fbank's options set to match CohereAsrFeatureExtractor (asrbench.cohere2)
  cohere        fixed, plus zero padding instead of reflected edges, log(power + 2^-24) instead of knf's
                log(max(power, FLT_EPSILON)), and the sample variance (asrbench.cohere2)

Prints, per front-end, the largest feature difference from hf-nodither (on the
frames both have), the clips whose text differs from the PyTorch reference
(--ref, from reference.py) and the raw CER against it. Also one ablation per
difference between `sherpa` and `fixed` (window, upper mel edge, frame
centring), each alone on top of `fixed`.
"""

import argparse
import json
import os
import sys
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import numpy as np  # noqa: E402

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))
sys.path.insert(0, str(HERE))

from asrbench import cohere2 as C  # noqa: E402
from common import edits, test_clips  # noqa: E402


def knf_features(x: np.ndarray, window: str, high_freq: float, centre: bool) -> np.ndarray:
    import kaldi_native_fbank as knf

    o = C.fbank_options("sherpa")
    o.frame_opts.window_type = window
    o.mel_opts.high_freq = high_freq
    if centre:
        x = np.concatenate([np.zeros(C.HOP // 2, np.float32), x])
    fb = knf.OnlineFbank(o)
    fb.accept_waveform(C.SAMPLE_RATE, x.tolist())
    fb.input_finished()
    n = fb.num_frames_ready
    if centre:
        n = min(n, (len(x) - C.HOP // 2) // C.HOP)
    return C.nemo_normalize(np.array([fb.get_frame(i) for i in range(n)], np.float32))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", type=Path, required=True)
    ap.add_argument("--model-dir", type=Path, required=True)
    ap.add_argument("--ref", type=Path, required=True, help="reference.py output (mode set)")
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--out", type=Path)
    args = ap.parse_args()

    from transformers import AutoProcessor

    fe = AutoProcessor.from_pretrained(args.src).feature_extractor
    ref = {r["id"]: r["text"] for r in json.loads(args.ref.read_text())["rows"] if r["mode"] == "set"}
    rec = C.Cohere2Transcriber(C.Cohere2Engine("fe"), args.model_dir, num_threads=args.threads)

    def hf(x, dither):
        fe.dither = dither
        f = fe(x, sampling_rate=C.SAMPLE_RATE, return_tensors="np")
        n = int(f["attention_mask"][0].sum())
        return f["input_features"][0, :n].astype(np.float32)

    variants = {
        "hf": lambda x: hf(x, 1e-5),
        "hf-nodither": lambda x: hf(x, 0.0),
        "sherpa": lambda x: C.features(x, "sherpa"),
        "fixed": lambda x: C.features(x, "fixed"),
        "cohere": lambda x: C.features(x, "cohere"),
        "fixed+periodic-hann": lambda x: knf_features(x, "hann", 0, True),
        "fixed+7600Hz": lambda x: knf_features(x, "hanning", -400, True),
        "fixed+kaldi-frames": lambda x: knf_features(x, "hanning", 0, False),
    }
    rows = []
    for s in test_clips(args.src):
        x = s["samples"]
        base = variants["hf-nodither"](x)
        prompt = rec.vocab.prompt(s["language"])
        for name, f in variants.items():
            feats = f(x)
            n = min(len(feats), len(base))
            k, v = rec.encode(feats)
            text = rec.vocab.decode(rec.greedy(k, v, prompt, rec.max_seq_len))
            rows.append({"id": s["sample_id"], "lang": s["language"], "frontend": name, "frames": len(feats),
                         "max_feat_diff": float(np.abs(feats[:n] - base[:n]).max()),
                         "mean_feat_diff": float(np.abs(feats[:n] - base[:n]).mean()),
                         "text": text, "same_as_ref": text == ref[s["sample_id"]],
                         "char_edits": edits(list(ref[s["sample_id"]]), list(text)),
                         "ref_chars": len(ref[s["sample_id"]])})
        print(s["sample_id"], " ".join(f"{r['frontend']}={'=' if r['same_as_ref'] else r['char_edits']}"
                                       for r in rows[-len(variants):]), flush=True)
    summary = {}
    for name in variants:
        rs = [r for r in rows if r["frontend"] == name]
        summary[name] = {"same_as_ref": sum(r["same_as_ref"] for r in rs),
                         "cer_vs_ref": round(sum(r["char_edits"] for r in rs) / sum(r["ref_chars"] for r in rs), 4),
                         "max_feat_diff": round(max(r["max_feat_diff"] for r in rs), 4),
                         "mean_feat_diff": round(float(np.mean([r["mean_feat_diff"] for r in rs])), 4)}
    print(json.dumps(summary, indent=1))
    for r in rows:
        if not r["same_as_ref"] and r["frontend"] in ("hf", "sherpa", "fixed", "cohere"):
            print(f"{r['frontend']} {r['id']}\n  ref:  {ref[r['id']]}\n  this: {r['text']}")
    if args.out:
        args.out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
