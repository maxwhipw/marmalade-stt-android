"""#186's summary tables: voice isolators against today's pipeline and against VoxLock, per engine.

    python -m asrbench.report_186 --out $C [--engines ...] [--cands ...] [--bases softagc,vl-live]

For each engine and base: one row per candidate, one column per cell, Δ WER points against the base with ▲/▼
when the 95 % paired bootstrap interval (cleanup.paired) excludes 0; the base's own row is its WER (%). Then
background words leaked (per utterance in talker cells, per minute of background-only audio in meet/Krisp
cells), last / first word deletions (% of utterances), and the live models' locking (one row for the VoxLock
family, whose live rule depends on the input only): how often they never locked and how often the voice they
locked on was mostly someone or something else. Reads the cleanup bench's results; decodes nothing.
`cleanup score` prints every cell.
"""

import argparse
from pathlib import Path

from . import cleanup as C
from .run import read_jsonl

CELLS = ["clean", "quiet", "road-5", "road-0", "fan-0", "kitchen-0", "tv-5", "tv-0", "talker-10", "talker-5",
         "talker-0", "room", "room-road10", "meet-10", "meet-20", "krisp-work", "krisp-call_center",
         "krisp-phone_calls", "svq-bg", "fleurs", "de-clean", "es-clean", "fr-clean", "it-clean", "de-road5",
         "es-road5", "fr-road5", "it-road5"]
CANDS = ["softagc", "df3-al6", "vl-live", "vl-live+df3-al6", "vl-sample", "x7-live", "x7-live+df3-al6", "x7q-live",
         "x5-live", "x7-sample", "alk-none", "alk-none+df3-al6", "alk-learn", "alk-learn+df3-al6", "alk-print"]
# The VoxLock family's live rule looks at the input only, so VoxLock and its students lock identically: one row.
LIVE = {"vl-live": "VoxLock family (vl, x7, x7q, x5)", "alk-learn": "alk-learn"}
LEAK_CELLS = ["talker-10", "talker-5", "talker-0", "meet-10", "meet-20", "krisp-work", "krisp-call_center"]
END_CELLS = ["clean", "road-0", "talker-0", "room", "meet-20", "krisp-phone_calls"]
LOCK_CELLS = ["clean", "quiet", "room", "road-5", "road-0", "fan-0", "tv-0", "talker-10", "talker-5", "talker-0",
              "meet-10", "meet-20", "krisp-phone_calls", "fleurs"]


def table(head: list[str], lines: list[list[str]]) -> None:
    print("| " + " | ".join(head) + " |\n|" + "---|" * len(head))
    for line in lines:
        print("| " + " | ".join(line) + " |")
    print()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--engines", default="parakeet-ultra,parakeet-tdt-110m-en,whisper-turbo")
    ap.add_argument("--cands", default=",".join(CANDS))
    ap.add_argument("--bases", default="softagc,vl-live")
    args = ap.parse_args()
    rows = C.load_manifest(args.out)
    cands = args.cands.split(",")

    for engine in args.engines.split(","):
        res = args.out / "results" / engine

        def rs(cand: str, cell: str) -> list[dict]:
            return read_jsonl(res / cand / f"{cell}.jsonl")

        present = [c for c in cands if (res / c).exists()]
        if not present:
            continue
        for base in args.bases.split(","):
            cells = [c for c in CELLS if (res / base / f"{c}.jsonl").exists()]
            if not cells:
                continue
            print(f"## {engine}: Δ WER points against `{base}`\n")
            lines = []
            for cand in present:
                line = [f"**{cand}**" if cand == base else cand]
                for cell in cells:
                    b, v = rs(base, cell), rs(cand, cell)
                    if cand == base:
                        p = C.paired(b, b)
                        line.append(f"{p['base']:.2f}" if p else "–")
                    else:
                        p = C.paired(b, v) if v else None
                        line.append(C.mark(p) if p else "–")
                lines.append(line)
            table(["candidate"] + cells, lines)

        cells = [c for c in LEAK_CELLS if (res / "softagc" / f"{c}.jsonl").exists()]
        if cells:
            print(f"## {engine}: background words leaked\n")
            lines = []
            for cand in present:
                line = [cand]
                for cell in cells:
                    v = rs(cand, cell)
                    if not v:
                        line.append("–")
                    elif cell.startswith(("meet-", "krisp-")):
                        line.append(C.krisp_leak(v, rows))
                    else:
                        line.append(f"{sum(C.utt_stats(r)['leaked'] for r in v) / len(v):.2f}")
                lines.append(line)
            table(["candidate"] + cells, lines)
            print("Talker cells: the second talker's words in the transcript, per utterance. Meet and Krisp: words of "
                  "Finals inside stretches where only someone else speaks, per minute of that audio.\n")

        cells = [c for c in END_CELLS if (res / "softagc" / f"{c}.jsonl").exists()]
        if cells:
            print(f"## {engine}: deletions % / last word deleted % / first word deleted %\n")
            lines = []
            for cand in present:
                line = [cand]
                for cell in cells:
                    st = [C.utt_stats(r) for r in rs(cand, cell)]
                    if not st:
                        line.append("–")
                        continue
                    n = max(1, sum(s["n"] for s in st))
                    line.append(f"{100 * sum(s['del'] for s in st) / n:.1f} / "
                                f"{100 * sum(s['last_del'] for s in st) / len(st):.0f} / "
                                f"{100 * sum(s['first_del'] for s in st) / len(st):.0f}")
                lines.append(line)
            table(["candidate"] + cells, lines)

    cell_of = {r["id"]: r["cell"] for r in rows}
    stats = {c: read_jsonl(args.out / "prep" / c / "stats.jsonl") for c in LIVE}
    stats = {c: s for c, s in stats.items() if s}
    if stats:
        print("## Locking: never locked % / locked mostly on another voice or the noise % / median lock time s\n")
        print("VoxLock family: 3 s of speech, then that voice. alk-learn: when its first print was ready (about 6 s "
              "of speech), and whose voice its windows held.\n")
        lines = []
        for cand, ss in stats.items():
            line = [LIVE[cand]]
            for cell in LOCK_CELLS:
                xs = [s for s in ss if cell_of.get(s["id"]) == cell]
                if not xs:
                    line.append("–")
                    continue
                locked = [s for s in xs if s.get("locked_s") is not None]
                wrong = [s for s in locked if s["share"]["target"] < 0.5]
                med = sorted(s["locked_s"] for s in locked)
                line.append(f"{100 * (len(xs) - len(locked)) / len(xs):.0f} / {100 * len(wrong) / max(1, len(locked)):.0f}"
                            f" / {med[len(med) // 2]:.1f}" if med else f"{100 * (len(xs) - len(locked)) / len(xs):.0f} / – / –")
            lines.append(line)
        table(["candidate"] + LOCK_CELLS, lines)


if __name__ == "__main__":
    main()
