"""#245: how much of the written form (capitals, punctuation) engines get right, which plain WER doesn't score.

    python -m asrbench.report_245 --work .. --results results-245 \\
        --runs whisper-turbo/@itn,mihu-tr-v2-streaming-320ms/@itn,kulak-tdt-hf/@itn fleurs-tr-400

(#245 ran kulak as `kulak-tdt`, its id until #259 gave that id to the app's engine; the same runs are `kulak-tdt-hf`.)

`score.normalise_world` (every WER in report_175) lowercases and drops punctuation. Here, on the clips every run
decoded, per run:
- cased WER: NFKC, punctuation and symbols to spaces, apostrophes deleted (as report_175 --join-apostrophes),
  case KEPT, so "haiti" for "Haiti" is an error;
- written WER: the same, but `. , ? ! : ;` are words of their own, so a missed or extra mark is an error too;
- the share of clips whose text ends in `.`, `?` or `!` (FLEURS references: all of them), and commas written
  per comma in the references.
The difference to the first run (the baseline) is paired, with a 95 % bootstrap interval, as in report_108.
"""
import argparse
import re
import unicodedata
from pathlib import Path

import jiwer
import numpy as np

from .report_175 import read
from .score import _chunk_errors

_MARKS = ".,?!:;"
_APOSTROPHES = re.compile("['’ʼ]")


def words(text: str, marks: bool) -> str:
    t = _APOSTROPHES.sub("", unicodedata.normalize("NFKC", text))
    t = "".join(f" {c} " if marks and c in _MARKS else " " if unicodedata.category(c)[0] in "PS" else c for c in t)
    return " ".join(t.split())


def errors(rows: list[dict], marks: bool) -> tuple[np.ndarray, np.ndarray]:
    out = jiwer.process_words([words(r["ref"], marks) for r in rows], [words(r["hyp"], marks) or "∅" for r in rows])
    return (np.array([sum(map(_chunk_errors, a)) for a in out.alignments], float),
            np.array([len(r) for r in out.references], float))


def paired(ea: np.ndarray, eb: np.ndarray, n: np.ndarray) -> tuple[float, float, float]:
    rng = np.random.default_rng(14)
    boot = [(eb[s].sum() - ea[s].sum()) / n[s].sum() * 100
            for s in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return 100 * (eb.sum() - ea.sum()) / n.sum(), lo, hi


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--runs", required=True, help="comma-separated <engine>/<tag>")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    print("| Set | Run | n | Cased WER | ΔCased (95 %) | Written WER | ΔWritten (95 %) | Ends in . ? ! % "
          "| Commas per ref comma |")
    print("|---|---|---|---|---|---|---|---|---|")
    for s in args.sets:
        present = {}
        for spec in args.runs.split(","):
            engine, tag = spec.split("/", 1)
            if (rows := read(args.work / args.results / engine / f"{s}{tag}.jsonl")) is not None:
                present[spec] = rows
        if not present:
            continue
        ids = [i for i in next(iter(present.values())) if all(i in r for r in present.values())]
        base = None
        for name, by_id in present.items():
            rows = [by_id[i] for i in ids]
            (ec, nc), (ew, nw) = errors(rows, False), errors(rows, True)
            ends = 100 * sum(r["hyp"].rstrip().endswith(tuple(".?!")) for r in rows) / len(rows)
            commas = sum(r["hyp"].count(",") for r in rows) / max(sum(r["ref"].count(",") for r in rows), 1)
            d = ("", "")
            if base is None:
                base = (ec, ew)
            else:
                d = tuple("{:+.1f} ({:+.1f} … {:+.1f})".format(*paired(b, e, n))
                          for b, e, n in ((base[0], ec, nc), (base[1], ew, nw)))
            print(f"| {s} | {name} | {len(rows)} | {100 * ec.sum() / nc.sum():.1f} | {d[0]} "
                  f"| {100 * ew.sum() / nw.sum():.1f} | {d[1]} | {ends:.0f} | {commas:.2f} |")


if __name__ == "__main__":
    main()
