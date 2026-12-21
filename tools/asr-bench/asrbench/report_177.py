"""The #177 tables: Whisper turbo with patch 0007's old loop guard (blocks up to 16 tokens) against the new
one (any length), the same runs in two results directories built from the two patch sets.

    python -m asrbench.report_177 --work .. --before results-177 --after results-177n [--show]

For each `<set><tag>.jsonl` both directories hold: the clips, how many texts changed, the decodes the guard
stopped (`loops_stopped`, patch 0012's flag) before and after, the runaways `paired.compare` counts, the
decode seconds summed and the longest, and the error rate (WER, CER for ja/zh/ko, as `score.py`) with the
difference after − before and its 95 % paired bootstrap. `--show` prints every changed text, both versions:
each must be a loop the new rule stopped, not speech it cut.
"""
import argparse
import json
from pathlib import Path

from .paired import compare


def read(f: Path) -> list[dict]:
    return [json.loads(line) for line in f.read_text().splitlines() if line.strip()]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--before", required=True)
    ap.add_argument("--after", required=True)
    ap.add_argument("--engine", default="whisper-turbo")
    ap.add_argument("--show", action="store_true", help="print the changed texts")
    args = ap.parse_args()

    db, da = args.work / args.before / args.engine, args.work / args.after / args.engine
    print("| Run | Clips | Changed | Guard stops (before → after) | Runaways | Decode s, sum (longest) | "
          "Error rate | Δ (95 %) |")
    print("|---|---|---|---|---|---|---|---|")
    shown = []
    for fb in sorted(db.glob("*.jsonl")):
        fa = da / fb.name
        if not fa.exists():
            continue
        before, after = read(fb), read(fa)
        ids = {r["id"] for r in before} & {r["id"] for r in after}
        before = [r for r in before if r["id"] in ids]
        after = [r for r in after if r["id"] in ids]
        c = compare(before, after)
        stops = lambda rows: sum(r.get("loops_stopped", 0) for r in rows)
        dec = lambda rows: f"{sum(r['decode_s'] for r in rows):.0f} ({max(r['decode_s'] for r in rows):.1f})"
        measure = "CER" if c["lang"] in ("ja", "zh", "ko") else "WER"
        print(f"| {fb.stem} | {c['n']} | {c['changed']} | {stops(before)} → {stops(after)} | "
              f"{c['runaways'][0]} → {c['runaways'][1]} | {dec(before)} → {dec(after)} | "
              f"{measure} {c['base']:.2f} → {c['var']:.2f} | {c['diff']:+.2f} ({c['lo']:+.2f} … {c['hi']:+.2f}) |")
        a = {r["id"]: r for r in after}
        shown += [(fb.stem, r, a[r["id"]]) for r in before if r["hyp"] != a[r["id"]]["hyp"]]
    if args.show:
        for name, b, a in shown:
            print(f"\n{name} {b['id']} ({b['decode_s']:.1f} s → {a['decode_s']:.1f} s)\n  before: {b['hyp'][:300]}"
                  f"\n  after:  {a['hyp'][:300]}\n  ref:    {b['ref'][:300]}")


if __name__ == "__main__":
    main()
