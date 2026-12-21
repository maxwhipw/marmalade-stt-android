"""Word timestamps from an ONNX encoder with the alignment heads (`export_onnx.py export --alignment`) (#199).

    $WORK/venv-cohere2/bin/python tools/cohere2/timestamps.py --src $WORK/models/cohere-transcribe-2-0-nano-src \\
        --model-dir $WORK/models/cohere-transcribe-2-0-nano-fp32 --encoder encoder-ts.onnx --out ts-nano-fp32.json

The two heads read encoder blocks before the final norm (the 2B: blocks 8 and
24; Nano: 8 and 18): the word timestamp head (a 1x1 convolution to 14965 CTC
labels, 80 ms frames) and the word boundary head (a small dilated CNN over the
block's states and the log-mel features, word start/end per 10 ms frame). The
export adds their logits as two more encoder outputs, `ctc_logits`
[1, T', 14965] and `boundary_logits` [1, T, 2]; sherpa ignores outputs it
doesn't ask for. Turning logits into word times (CTC forced alignment of the
transcript's alignment-tokenizer labels, then boundary refinement) is
transformers' `CohereAsrV2Processor.align_word_timestamps`, run here on
ONNX Runtime's logits.

Per clip (language set, verbatim, asrbench.cohere2's front-end): the
transcript from this encoder + decoder.onnx, both heads' logits against
PyTorch's on the same features, and the word times against PyTorch's
(same features) and against the model repo's tests/samples.json (Cohere's
run, transformers' own features): mean and largest start/end difference
over the words both time, and how many words differ in count.
"""

import argparse
import json
import os
import sys
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import numpy as np  # noqa: E402
import torch  # noqa: E402

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))
sys.path.insert(0, str(HERE))

from asrbench import cohere2 as C  # noqa: E402
from common import test_clips  # noqa: E402


def times(words) -> list[tuple[str, float, float]]:
    return [(w["text"], *w["timestamp"]) for w in words]


def diff(a, b) -> dict:
    """Start/end differences (s) over the words of a and b, when both have the same words."""
    if [w[0] for w in a] != [w[0] for w in b]:
        return {"same_words": False}
    d = np.abs(np.array([w[1:] for w in a], float) - np.array([w[1:] for w in b], float))
    return {"same_words": True, "mean_s": float(d.mean()) if d.size else 0.0, "max_s": float(d.max()) if d.size else 0.0}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", type=Path, required=True)
    ap.add_argument("--model-dir", type=Path, required=True)
    ap.add_argument("--encoder", default="encoder-ts.onnx", help="relative to --model-dir, or absolute")
    ap.add_argument("--decoder", default="decoder.onnx")
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--no-torch", action="store_true", help="skip PyTorch (compare with samples.json only)")
    ap.add_argument("--out", type=Path)
    args = ap.parse_args()
    torch.set_num_threads(args.threads)

    from transformers import AutoProcessor
    from transformers.models.cohere_asr_v2.modeling_cohere_asr_v2 import CohereAsrV2AlignmentLogits

    processor = AutoProcessor.from_pretrained(args.src)
    rec = C.Cohere2Transcriber(C.Cohere2Engine("ts", encoder=args.encoder, decoder=args.decoder), args.model_dir,
                               num_threads=args.threads)
    clips = test_clips(args.src)
    ort_out = []
    for s in clips:
        feats = C.features(s["samples"])
        k, v, ctc, boundary = rec.encoder.run(None, {"mel": np.ascontiguousarray(feats.T[None])})
        text = rec.vocab.decode(rec.greedy(k, v, rec.vocab.prompt(s["language"]), rec.max_seq_len))
        ort_out.append((s, feats, text, ctc, boundary))
    del rec
    C.release_sessions()

    model = None
    if not args.no_torch:
        from transformers import AutoModelForSpeechSeq2Seq

        model = AutoModelForSpeechSeq2Seq.from_pretrained(args.src, dtype=torch.float32).eval()
        hc = model.config.alignment_head_config
    rows = []
    for s, feats, text, ctc, boundary in ort_out:
        mask = torch.ones(1, len(feats), dtype=torch.long)
        ort_logits = CohereAsrV2AlignmentLogits(word_timestamp_logits=torch.from_numpy(ctc),
                                                word_boundary_logits=torch.from_numpy(boundary))
        ours = processor.align_word_timestamps(text, ort_logits, mask, language=s["language"])
        ref = s["outputs"]["verbatim"]
        row = {"id": s["sample_id"], "text": text, "same_text_as_samples": text == ref["transcript"],
               "words": times(ours["chunks"]), "alignment_error": ours["alignment_error"],
               "vs_samples": diff(times(ours["chunks"]), [tuple(w) for w in ref["words"]])}
        if model is not None:
            x = torch.from_numpy(feats)[None]
            with torch.no_grad():
                enc = model.model.encoder(x, attention_mask=mask, output_hidden_states=[hc.word_timestamp_layer + 1,
                                                                                         hc.word_boundary_layer + 1])
                t_logits = model.get_alignment_logits(enc, x, mask)
            row["ctc_max_abs_diff"] = float(np.abs(t_logits.word_timestamp_logits.numpy() - ctc).max())
            row["boundary_max_abs_diff"] = float(np.abs(t_logits.word_boundary_logits.numpy() - boundary).max())
            theirs = processor.align_word_timestamps(text, t_logits, mask, language=s["language"])
            row["vs_torch"] = diff(times(ours["chunks"]), times(theirs["chunks"]))
        rows.append(row)
        print(s["sample_id"], {k: v for k, v in row.items() if k not in ("words", "text")}, flush=True)

    def pooled(key):
        same = [r[key] for r in rows if key in r and r[key]["same_words"]]
        return {"clips_same_words": len(same), "clips": sum(key in r for r in rows),
                "mean_s": round(float(np.mean([d["mean_s"] for d in same])), 4) if same else None,
                "max_s": round(max(d["max_s"] for d in same), 3) if same else None}

    summary = {"encoder": args.encoder, "vs_samples": pooled("vs_samples"), "vs_torch": pooled("vs_torch"),
               "same_text_as_samples": sum(r["same_text_as_samples"] for r in rows)}
    if model is not None:
        summary["ctc_max_abs_diff"] = max(r["ctc_max_abs_diff"] for r in rows)
        summary["boundary_max_abs_diff"] = max(r["boundary_max_abs_diff"] for r in rows)
    print(json.dumps(summary, indent=1))
    if args.out:
        args.out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
