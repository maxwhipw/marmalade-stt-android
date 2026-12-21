"""#230: Cohere Transcribe 2 Nano quantisations against the shipped 8-bit files, paired, on #199's 16 sets.

    python -m asrbench.report_230 --work $WORK [--results results-230] [--variants q4imx,q4mse]

Reads $WORK/<results>/cohere-transcribe-2-nano/<set>.jsonl (the shipped files, engines repo v19) and
<set>@<variant>.jsonl (`run.py --model-dir ... --variant <variant>`). Per set: the shipped files' error, each
variant's difference in points with its 95 % paired bootstrap interval (`paired.compare`), `*` when the interval
is clear of 0, and how many texts changed. Then, per variant, the WER sets and the CER sets (ja ko zh) pooled:
errors summed over every clip, the interval from a bootstrap that resamples clips within each set.
"""

import argparse
from pathlib import Path

import numpy as np

from .paired import compare, per_utterance_errors
from .run import read_jsonl

ENGINE = "cohere-transcribe-2-nano"
SETS = ["fleurs-en", "ls-clean", "ls-other", "fleurs-es", "fleurs-fr", "fleurs-de", "fleurs-it", "fleurs-pt",
        "fleurs-nl", "fleurs-pl", "fleurs-el", "fleurs-ar", "fleurs-vi", "fleurs-ja", "fleurs-ko", "fleurs-zh"]
CER_SETS = {"fleurs-ja", "fleurs-ko", "fleurs-zh"}


def read(work: Path, results: str, set_name: str, variant: str = "") -> list[dict]:
    return read_jsonl(work / results / ENGINE / f"{set_name}{'@' + variant if variant else ''}.jsonl")


def cell(c: dict) -> str:
    star = "*" if c["lo"] > 0 or c["hi"] < 0 else ""
    return f"{c['diff']:+.2f}{star} ({c['lo']:+.2f} … {c['hi']:+.2f}), {c['changed']} changed"


def paired_errors(base: list[dict], var: list[dict]) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    a, b = {r["id"]: r for r in base}, {r["id"]: r for r in var}
    ids = [i for i in a if i in b]
    lang = a[ids[0]]["lang"]
    ea, n = per_utterance_errors([a[i] for i in ids], lang)
    eb, _ = per_utterance_errors([b[i] for i in ids], lang)
    return ea, eb, n


def pooled(groups: list[tuple[np.ndarray, np.ndarray, np.ndarray]]) -> dict:
    """Pooled difference (points) over several sets, bootstrap resampling clips within each set."""
    ea = sum(g[0].sum() for g in groups)
    eb = sum(g[1].sum() for g in groups)
    n = sum(g[2].sum() for g in groups)
    rng = np.random.default_rng(230)
    boot = []
    for _ in range(2000):
        da = db = dn = 0.0
        for a, b, m in groups:
            s = rng.integers(0, len(a), len(a))
            da, db, dn = da + a[s].sum(), db + b[s].sum(), dn + m[s].sum()
        boot.append((db - da) / dn * 100)
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return {"base": 100 * ea / n, "var": 100 * eb / n, "diff": 100 * (eb - ea) / n, "lo": lo, "hi": hi}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-230")
    ap.add_argument("--variants", default="q4imx,q4mse")
    args = ap.parse_args()
    variants = [v for v in args.variants.split(",") if v]
    print(f"| Set | n | shipped 8-bit | {' | '.join(variants)} |")
    print("|---|---|---|" + "---|" * len(variants))
    groups: dict[tuple[str, bool], list] = {}
    worse: dict[str, list[str]] = {v: [] for v in variants}
    better: dict[str, list[str]] = {v: [] for v in variants}
    for s in SETS:
        base = read(args.work, args.results, s)
        if not base:
            continue
        cells = []
        for v in variants:
            var = read(args.work, args.results, s, v)
            if not var:
                cells.append("–")
                continue
            c = compare(base, var)
            cells.append(cell(c))
            if c["lo"] > 0:
                worse[v].append(s)
            elif c["hi"] < 0:
                better[v].append(s)
            groups.setdefault((v, s in CER_SETS), []).append(paired_errors(base, var))
        e, n = per_utterance_errors(base, base[0]["lang"])
        unit = " (CER)" if s in CER_SETS else ""
        print(f"| {s}{unit} | {len(base)} | {100 * e.sum() / n.sum():.2f} | {' | '.join(cells)} |")
    print()
    print("| Variant | Pooled WER sets | Pooled CER sets | Sets clearly worse | Sets clearly better |")
    print("|---|---|---|---|---|")
    for v in variants:
        out = []
        for cer in (False, True):
            g = groups.get((v, cer))
            if not g:
                out.append("–")
                continue
            p = pooled(g)
            star = "*" if p["lo"] > 0 or p["hi"] < 0 else ""
            out.append(f"{p['base']:.2f} → {p['var']:.2f}: {p['diff']:+.2f}{star} ({p['lo']:+.2f} … {p['hi']:+.2f}), "
                       f"{len(g)} sets")
        print(f"| {v} | {out[0]} | {out[1]} | {', '.join(worse[v]) or '–'} | {', '.join(better[v]) or '–'} |")


if __name__ == "__main__":
    main()
