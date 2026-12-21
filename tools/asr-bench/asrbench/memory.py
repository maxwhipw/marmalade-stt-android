"""An offline engine's own memory on the host: resident after load, and peak while decoding (#102).

    python -m asrbench.memory --work .. --engine parakeet-ultra [--dir PATH] [--seconds 27] [--threads 2] [--no-arena]

One engine per process, so nothing else's allocations count. Baseline is the process's resident memory
(VmRSS) after the imports and the test audio are in memory; then the model loads (`load`: VmRSS − baseline)
and decodes one piece of real speech `--seconds` long, the longest utterance the app decodes at once
(`peak`: VmHWM − baseline, the same peak − baseline rule as the phone's speed bench, #47). The decode
runs twice, since ONNX Runtime's arena grows on the first one. `--no-arena` turns the arena off, as the app
runs an engine on a phone it fits only that way (`OrtTuning` `-noarena`, #47). Prints one JSON line.
"""
import argparse
import json
from pathlib import Path

from . import engines as E
from .backends import OfflineTranscriber, no_arena_provider
from .decode_speed import pieces, timed
from .run import read_jsonl


def status_mb(key: str) -> float:
    for line in Path("/proc/self/status").read_text().splitlines():
        if line.startswith(key + ":"):
            return int(line.split()[1]) / 1024
    raise KeyError(key)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--engine", required=True, choices=list(E.BY_ID))
    ap.add_argument("--dir", type=Path, help="the engine's files from another directory")
    ap.add_argument("--set", default="ls-clean", help="where the speech comes from; its language is the hint")
    ap.add_argument("--seconds", type=float, default=27.0)
    ap.add_argument("--threads", type=int, default=E.NUM_THREADS)
    ap.add_argument("--no-arena", action="store_true", help="ONNX Runtime's CPU memory arena off")
    args = ap.parse_args()

    engine = E.BY_ID[args.engine]
    lang = read_jsonl(args.work / "data" / args.set / "manifest.jsonl")[0]["lang"]
    x = pieces(args.work, args.set, args.seconds, 1)[0]
    base = status_mb("VmRSS")
    tr = OfflineTranscriber(engine, args.dir or args.work / "models" / engine.id, lang, num_threads=args.threads,
                            provider=no_arena_provider(args.work) if args.no_arena else "cpu")
    loaded = status_mb("VmRSS")
    for _ in range(2):
        _, model_s, text = timed(tr, x)
    print(json.dumps({"engine": engine.id, "dir": str(args.dir) if args.dir else None, "set": args.set,
                      "seconds": args.seconds, "threads": args.threads, "arena": not args.no_arena,
                      "baseline_mb": round(base),
                      "load_mb": round(loaded - base), "peak_mb": round(status_mb("VmHWM") - base),
                      "model_s": round(model_s, 3), "words": len(text.split())}))


if __name__ == "__main__":
    main()
