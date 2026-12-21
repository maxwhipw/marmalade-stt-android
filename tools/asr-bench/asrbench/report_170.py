"""#170's tables: SoftAgc variants against today's, with intervals, per engine.

    python -m asrbench.report_170 --out $C [--engines ...] [--cands agc-r03m20,agc-m20] [--base softagc]

Per engine, one row per cell: the base's WER, then each candidate's Δ WER points with its 95 % paired
bootstrap interval (cleanup.paired; ▲/▼ when it excludes 0), its background words leaked (per minute
of background-only audio for meet/Krisp cells, per utterance for talker cells) and its last / first
word deletions (% of utterances). Reads the cleanup bench's results; decodes nothing.
"""

import argparse
from pathlib import Path

from . import cleanup as C
from .run import read_jsonl

CELLS = ["clean", "quiet", "road-5", "tv-10", "talker-10", "talker-5", "room", "fleurs", "svq-bg", "svq-clean",
         "meet-10", "meet-20", "krisp-work", "krisp-call_center"]


def leak(cell: str, rs: list[dict], rows: list[dict]) -> str:
    if cell.startswith(("meet-", "krisp-")):
        return C.krisp_leak(rs, rows)
    if cell.startswith("talker-"):
        return f"{sum(C.utt_stats(r)['leaked'] for r in rs) / max(1, len(rs)):.2f}"
    return ""


def ends(rs: list[dict]) -> str:
    st = [C.utt_stats(r) for r in rs]
    return f"{100 * sum(s['last_del'] for s in st) / len(st):.0f} / {100 * sum(s['first_del'] for s in st) / len(st):.0f}"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--engines", default="parakeet-ultra,parakeet-tdt-110m-en,canary-180m-flash-v4,whisper-turbo")
    ap.add_argument("--cands", default="agc-r03m20,agc-m20")
    ap.add_argument("--base", default="softagc")
    args = ap.parse_args()
    rows = C.load_manifest(args.out)
    cands = args.cands.split(",")
    for engine in args.engines.split(","):
        res = args.out / "results" / engine
        cells = [c for c in CELLS if (res / args.base / f"{c}.jsonl").exists()]
        if not cells:
            continue
        print(f"## {engine}\n")
        head = ["cell", f"{args.base} WER %", f"{args.base} leak", f"{args.base} last / first"]
        for c in cands:
            head += [f"{c} Δ [95 %]", f"{c} leak", f"{c} last / first"]
        print("| " + " | ".join(head) + " |\n|" + "---|" * len(head))
        for cell in cells:
            base = read_jsonl(res / args.base / f"{cell}.jsonl")
            p0 = C.paired(base, base)
            line = [cell, f"{p0['base']:.2f}", leak(cell, base, rows), ends(base)]
            for c in cands:
                var = read_jsonl(res / c / f"{cell}.jsonl")
                p = C.paired(base, var) if var else None
                if not p:
                    line += ["–", "–", "–"]
                    continue
                n = "" if p["n"] == len(base) else f" (n={p['n']})"
                line += [f"{C.mark(p)} [{p['lo']:+.2f}, {p['hi']:+.2f}]{n}", leak(cell, var, rows), ends(var)]
            print("| " + " | ".join(line) + " |")
        print()


if __name__ == "__main__":
    main()
