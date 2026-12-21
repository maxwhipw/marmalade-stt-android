"""PyTorch fp32 reference for Cohere Transcribe 2.0 / 2.0 Nano on the model repo's 28 test clips (#199).

    OMP_NUM_THREADS=8 $WORK/venv-cohere2/bin/python tools/cohere2/reference.py \\
        --src $WORK/models/cohere-transcribe-2-0-src --threads 8 --modes set,auto --out ref-2b-t8.json

The model card's path, in fp32 instead of the checkpoint's bf16: transformers'
CohereAsrV2ForConditionalGeneration, `processor.apply_transcription_request`
(the feature extractor's deterministic dither on, as the card runs it),
greedy `generate`, `processor.decode(skip_special_tokens=True)`. Modes:
`set` passes each clip's language, `auto` passes language=None
(`<|unklang|>`). Verbatim transcripts unless --transcript-mode clean.

Every clip's text is compared with the repo's tests/samples.json
(transformers' and NeMo's transcripts, made by Cohere in fp32). Also
records the time per clip (features + generate), the model load time and
the peak RSS, so the same run is the PyTorch speed measurement: pin it
(`taskset`) to as many cores as --threads.
"""

import argparse
import json
import os
import resource
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import test_clips  # noqa: E402


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", type=Path, required=True, help="the model snapshot (config, weights, tests/)")
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--modes", default="set,auto", help="comma list of set (language passed) and auto (None)")
    ap.add_argument("--transcript-mode", default="verbatim", choices=["verbatim", "clean"])
    ap.add_argument("--no-dither", action="store_true", help="feature extractor dither 0 (NeMo's inference)")
    ap.add_argument("--limit", type=int)
    args = ap.parse_args()

    os.environ.setdefault("OMP_NUM_THREADS", str(args.threads))
    import torch
    from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

    torch.set_num_threads(args.threads)
    t0 = time.perf_counter()
    processor = AutoProcessor.from_pretrained(args.src)
    model = AutoModelForSpeechSeq2Seq.from_pretrained(args.src, dtype=torch.float32).eval()
    load_s = time.perf_counter() - t0
    if args.no_dither:
        processor.feature_extractor.dither = 0.0
    rss_loaded = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024

    samples = test_clips(args.src, args.limit)
    rows = []
    audio_s = 0.0
    compute_s = {m: 0.0 for m in args.modes.split(",")}
    for s in samples:
        audio, sr = s["samples"], 16_000
        audio_s += len(audio) / sr
        expected = s["outputs"][args.transcript_mode]
        for mode in args.modes.split(","):
            lang = s["language"] if mode == "set" else None
            t = time.perf_counter()
            inputs = processor.apply_transcription_request(audio, language=lang, transcript_mode=args.transcript_mode)
            inputs = inputs.to(model.device, dtype=model.dtype)
            with torch.inference_mode():
                out = model.generate(**inputs)
            text = processor.decode(out, skip_special_tokens=True, audio_chunk_index=inputs["audio_chunk_index"])[0]
            dt = time.perf_counter() - t
            compute_s[mode] += dt
            prompt_len = inputs["decoder_input_ids"].shape[1]
            ids = out[0].tolist()
            rows.append({
                "id": s["sample_id"], "lang": s["language"], "mode": mode,
                "prompt_ids": inputs["decoder_input_ids"][0].tolist(), "ids": ids[prompt_len:],
                "text": text, "seconds": round(dt, 3), "audio_s": round(len(audio) / sr, 3),
                "same_as_samples": text == expected["transcript"],
                "same_as_nemo": text == expected["nemo_transcript"],
            })
            print(f"{s['sample_id']} {mode} {dt:.2f}s {'=' if rows[-1]['same_as_samples'] else '!='} {text[:80]}",
                  flush=True)

    summary = {
        "src": str(args.src), "threads": args.threads, "transcript_mode": args.transcript_mode,
        "dither": 0.0 if args.no_dither else processor.feature_extractor.dither,
        "torch": torch.__version__, "load_s": round(load_s, 2), "rss_after_load_mb": round(rss_loaded),
        "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024),
        "audio_s": round(audio_s, 2),
        "rtf": {m: round(v / audio_s, 4) for m, v in compute_s.items()},
        "same_as_samples": {m: sum(r["same_as_samples"] for r in rows if r["mode"] == m) for m in compute_s},
        "same_as_nemo": {m: sum(r["same_as_nemo"] for r in rows if r["mode"] == m) for m in compute_s},
        "clips": len(samples),
    }
    args.out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1))
    print(json.dumps(summary, indent=1))


if __name__ == "__main__":
    sys.exit(main())
