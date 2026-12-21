"""Host speed of the Cohere Transcribe 2 ONNX exports, and their text against the fp32 export's (#199).

    # every clip of the model repo's tests/: load, front-end, encoder, decoder per token, RTF, peak RSS, text
    OMP_NUM_THREADS=4 taskset -c 0-3 python tools/cohere2/speed.py clips --src $WORK/models/cohere-transcribe-2-0-src \\
        --model-dir $WORK/models/cohere-transcribe-2-0-int8 --threads 4 --out speed-2b-int8-t4.json
    # encoder time against audio length (the streaming question: re-encode growing audio every 0.5-1 s?)
    python tools/cohere2/speed.py lengths ... --seconds 1,2,5,10,20,30 --repeat 5
    # text of one run against another's (the fp32 export's): exact matches, CER and WER per clip
    python tools/cohere2/speed.py compare speed-2b-fp32-t8.json speed-2b-int8-t8.json

Decodes as asrbench.cohere2 does (its front-end, language set, verbatim,
greedy to <|endoftext|> within the cache), on the whole clip (no VAD), so the
encoder and decoder times are per call. RTF = (front-end + encoder + decoder)
/ audio. Load = both InferenceSessions created (the files in the page cache:
run once before timing). Pin the process to --threads physical cores.
"""

import argparse
import json
import os
import resource
import sys
import time
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import numpy as np  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "asr-bench"))
from asrbench import cohere2 as C  # noqa: E402

sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import edits, test_clips  # noqa: E402


def load(args):
    engine = C.Cohere2Engine("speed", encoder=args.encoder, decoder=args.decoder)
    t0 = time.perf_counter()
    rec = C.Cohere2Transcriber(engine, args.model_dir, num_threads=args.threads, frontend=args.frontend)
    return rec, time.perf_counter() - t0


def clips(args) -> dict:
    rec, load_s = load(args)
    rows = []
    for s in test_clips(args.src, args.limit):
        audio = s["samples"]
        t0 = time.perf_counter()
        feats = C.features(audio, args.frontend)
        t1 = time.perf_counter()
        k, v = rec.encode(feats)
        t2 = time.perf_counter()
        prompt = rec.vocab.prompt(s["language"], args.transcript_mode)
        ids = rec.greedy(k, v, prompt, rec.max_seq_len)
        t3 = time.perf_counter()
        rows.append({"id": s["sample_id"], "lang": s["language"], "audio_s": len(audio) / C.SAMPLE_RATE,
                     "frontend_ms": (t1 - t0) * 1e3, "encoder_ms": (t2 - t1) * 1e3, "decoder_ms": (t3 - t2) * 1e3,
                     "decoder_calls": len(ids) + 1, "tokens": len(ids), "text": rec.vocab.decode(ids)})
        print(f"{s['sample_id']} enc {rows[-1]['encoder_ms']:.0f} ms dec {rows[-1]['decoder_ms']:.0f} ms "
              f"{len(ids)} tok  {rows[-1]['text'][:60]}", flush=True)
    audio = sum(r["audio_s"] for r in rows)
    total = sum(r["frontend_ms"] + r["encoder_ms"] + r["decoder_ms"] for r in rows) / 1e3
    calls = sum(r["decoder_calls"] for r in rows)
    return {"summary": {
        "model_dir": str(args.model_dir), "threads": args.threads, "frontend": args.frontend,
        "load_s": round(load_s, 2), "audio_s": round(audio, 1), "rtf": round(total / audio, 4),
        "encoder_ms_per_audio_s": round(sum(r["encoder_ms"] for r in rows) / audio, 2),
        "frontend_ms_per_audio_s": round(sum(r["frontend_ms"] for r in rows) / audio, 2),
        # the first call runs the 6-token prompt; the per-token figure counts it as one call
        "decoder_ms_per_token": round(sum(r["decoder_ms"] for r in rows) / calls, 2),
        "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024),
    }, "rows": rows}


def lengths(args) -> dict:
    rec, load_s = load(args)
    speech = np.concatenate([s["samples"] for s in test_clips(args.src) if s["language"] == "en"])
    out = {}
    for sec in [float(x) for x in args.seconds.split(",")]:
        x = np.resize(speech, int(sec * C.SAMPLE_RATE))
        feats = C.features(x, args.frontend)
        rec.encode(feats)  # warm-up for this shape
        times = []
        for _ in range(args.repeat):
            t0 = time.perf_counter()
            rec.encode(C.features(x, args.frontend))
            times.append((time.perf_counter() - t0) * 1e3)
        out[f"{sec:g}"] = {"median_ms": round(float(np.median(times)), 1), "min_ms": round(min(times), 1)}
        print(sec, out[f"{sec:g}"], flush=True)
    return {"summary": {"model_dir": str(args.model_dir), "threads": args.threads, "load_s": round(load_s, 2),
                        "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024)},
            "encoder_ms_by_seconds": out}


def compare(base: Path, other: Path) -> dict:
    """Raw text (no normalisation) of `other` against `base`, pooled over clips: CER over characters, WER over
    space-separated words (zh and ja: CER only)."""
    b = {r["id"]: r for r in json.loads(base.read_text())["rows"]}
    o = {r["id"]: r for r in json.loads(other.read_text())["rows"]}
    ce = cn = we = wn = same = 0
    diffs = []
    for i, r in b.items():
        x, y = r["text"], o[i]["text"]
        same += x == y
        ce += edits(list(x), list(y))
        cn += len(x)
        if r["lang"] not in ("zh", "ja"):
            we += edits(x.split(), y.split())
            wn += len(x.split())
        if x != y:
            diffs.append({"id": i, "base": x, "other": y})
    return {"base": str(base), "other": str(other), "clips": len(b), "same": same,
            "cer": round(ce / cn, 4), "wer": round(we / wn, 4), "diffs": diffs}


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("clips", "lengths"):
        p = sub.add_parser(name)
        p.add_argument("--src", type=Path, required=True, help="the model snapshot (its tests/)")
        p.add_argument("--model-dir", type=Path, required=True)
        p.add_argument("--encoder", default="encoder.onnx")
        p.add_argument("--decoder", default="decoder.onnx")
        p.add_argument("--threads", type=int, default=4)
        p.add_argument("--frontend", default="cohere", choices=C.FRONTENDS)
        p.add_argument("--transcript-mode", default="verbatim", choices=C.TRANSCRIPT_MODES)
        p.add_argument("--out", type=Path, required=True)
    sub.choices["clips"].add_argument("--limit", type=int)
    sub.choices["lengths"].add_argument("--seconds", default="1,2,5,10,20,30")
    sub.choices["lengths"].add_argument("--repeat", type=int, default=5)
    c = sub.add_parser("compare")
    c.add_argument("base", type=Path)
    c.add_argument("others", type=Path, nargs="+")
    args = ap.parse_args()
    if args.cmd == "compare":
        for o in args.others:
            r = compare(args.base, o)
            print(json.dumps({k: v for k, v in r.items() if k != "diffs"}))
            for d in r["diffs"]:
                print(f"  {d['id']}\n    base:  {d['base']}\n    other: {d['other']}")
        return
    res = clips(args) if args.cmd == "clips" else lengths(args)
    args.out.write_text(json.dumps(res, ensure_ascii=False, indent=1))
    print(json.dumps(res["summary"]))


if __name__ == "__main__":
    main()
