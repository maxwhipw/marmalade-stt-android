"""#206's tables: the Chinese candidates against Qwen3-ASR 0.6B and Cohere Nano on fleurs-zh and aishell1.

    python -m asrbench.report_206 --work .. [--results results-206] [--runs engine/tag,...]

`--runs` lists `<engine>/<tag>` (tag '' for the plain run, e.g. `paraformer-zh-streaming-600ms/@tail1.6s`);
the default is every engine directory in the results. Per set: CER (CER rules of `cer.py`), CER on the
utterances where no reference and no listed run has a digit (these engines spell numbers out or don't), the
paired difference against each baseline with its 95 % interval (`paired.compare`), on all utterances and on
the no-digit ones, dropped first and last characters, and the host RTF and peak RSS of the run (2 threads; relative only).
"""
import argparse
import json
from pathlib import Path

from .cer import cer_stats, common_subset
from .paired import compare

SETS = ("fleurs-zh", "aishell1")
BASES = ("qwen3-asr-0-6b/", "cohere-transcribe-2-0-nano-int8/")


def _read(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text().splitlines() if line.strip()]


def _rtf(rows: list[dict]) -> float:
    return sum(r["decode_s"] for r in rows) / sum(r["audio_s"] for r in rows)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-206")
    ap.add_argument("--runs", help="comma-separated engine/tag (default: every engine's plain run)")
    args = ap.parse_args()
    res = args.work / args.results
    runs = args.runs.split(",") if args.runs else sorted(f"{d.name}/" for d in res.iterdir() if d.is_dir())
    runs = [*BASES, *(r for r in runs if r not in BASES)]
    for s in SETS:
        files = {r: res / r.split("/")[0] / f"{s}{r.split('/', 1)[1]}.jsonl" for r in runs}
        rows = {r: _read(f) for r, f in files.items() if f.exists()}
        ids = common_subset(list(rows.values()))
        print(f"\n### {s} (CER %)\n")
        print("| Run | n | CER | no digits (n={}) | vs Qwen3 0.6B | vs Nano | no digits vs Qwen3 | no digits vs Nano | "
              "first / last char dropped | RTF | peak RSS MB |".format(len(ids)))
        print("|---|---|---|---|---|---|---|---|---|---|---|")
        for r, rs in rows.items():
            a = cer_stats(rs)
            no_digits = f"{(b := cer_stats(rs, ids))['cer']:.1f} ±{b['ci95']:.1f}" if ids else "–"
            meta = json.loads(files[r].with_suffix(".meta.json").read_text())
            diffs = []
            for subset in (None, ids):
                for base in BASES:
                    if base == r or base not in rows or (subset is not None and not ids):
                        diffs.append("–")
                        continue
                    pick = (lambda xs: xs) if subset is None else (lambda xs: [x for x in xs if x["id"] in subset])
                    c = compare(pick(rows[base]), pick(rs))
                    star = "*" if c["lo"] > 0 or c["hi"] < 0 else ""
                    diffs.append(f"{c['diff']:+.1f}{star} ({c['lo']:+.1f} … {c['hi']:+.1f})")
            print(f"| {r.rstrip('/')} | {a['n']} | {a['cer']:.1f} ±{a['ci95']:.1f} | {no_digits} | "
                  f"{' | '.join(diffs)} | {a['head_drop']} / {a['tail_drop']} | {_rtf(rs):.3f} | "
                  f"{meta.get('peak_rss_mb', '–')} |")
    print("\n`*`: the 95 % paired interval excludes 0 (positive = worse than the baseline).")


if __name__ == "__main__":
    main()
