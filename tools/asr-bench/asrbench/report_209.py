"""Cohere Transcribe 2's clean mode against verbatim, set by set: does it drop real words (#209)?

    python -m asrbench.report_209 --work .. --results results-209 --engine cohere-transcribe-2-nano \\
        fleurs-zh fleurs-ja fleurs-ko fleurs-ar fleurs-fr fleurs-el fleurs-en noise noise-short

Reads `<set>.jsonl` (verbatim) and `<set>@clean.jsonl` from `run.py`. Per set:
- the error rate both ways (WER, CER for ja/zh/ko) and how many texts changed;
- `lost` / `won`: reference words (characters for ja/zh/ko) verbatim got right and clean doesn't, and the
  other way round. On fluent read speech (FLEURS) there is nothing for a cleanup to remove, so `lost` beyond
  `won` is real words dropped;
- runaways both ways (`paired.compare`'s rule: a loop, or more than twice the reference plus 5);
- empty texts both ways, and for sets without references (`noise`) the texts written at all: phantoms;
- `+fillers`: texts the app's filler rule (`disfluency.APP_FILLERS`, English only in the app) still changes
  after clean mode. For non-English sets the app doesn't run it; it is counted anyway, as a check.
`--examples N` prints up to N clips per set where clean lost words.
"""
import argparse
import json
import re
from pathlib import Path

import jiwer

from .cer import _align
from .cer import normalise as cer_normalise
from .disfluency import APP_FILLERS
from .paired import CJK, compare
from .score import normalise

_FILLER = re.compile(r"(?<![\w'-])(?:%s)(?![\w'-])[,.]?\s*" % "|".join(sorted(APP_FILLERS, key=len, reverse=True)),
                     re.IGNORECASE)


def remove_fillers(text: str) -> str:
    """A stand-in for textproc's `Fillers` (whole words, any case, a following comma or full stop with them)."""
    return re.sub(r"\s{2,}", " ", _FILLER.sub("", text)).strip()


def _hits(ref: str, hyp: str, lang: str) -> set[int]:
    """Indices of the reference tokens (words, or CJK characters) the hypothesis matches."""
    if lang in CJK:
        out = _align([cer_normalise(ref, lang)], [cer_normalise(hyp, lang)])
    else:
        r, h = normalise(ref, lang), normalise(hyp, lang)
        if not r:
            return set()
        out = jiwer.process_words([r], [h if h else ""])
    return {i for c in out.alignments[0] if c.type == "equal" for i in range(c.ref_start_idx, c.ref_end_idx)}


def lost_won(verbatim: dict, clean: dict) -> tuple[int, int]:
    lang = verbatim["lang"]
    a, b = _hits(verbatim["ref"], verbatim["hyp"], lang), _hits(clean["ref"], clean["hyp"], lang)
    return len(a - b), len(b - a)


def report(base: list[dict], var: list[dict]) -> dict:
    a = {r["id"]: r for r in base}
    b = {r["id"]: r for r in var}
    ids = [i for i in a if i in b]
    has_refs = any(a[i]["ref"].strip() for i in ids)
    out = {"n": len(ids), "lang": a[ids[0]]["lang"], "refs": has_refs,
           "changed": sum(a[i]["hyp"] != b[i]["hyp"] for i in ids),
           "empty": (sum(not a[i]["hyp"].strip() for i in ids), sum(not b[i]["hyp"].strip() for i in ids)),
           "fillers": sum(remove_fillers(b[i]["hyp"]) != b[i]["hyp"].strip() for i in ids)}
    if has_refs:
        c = compare(base, var)
        pairs = [(i, *lost_won(a[i], b[i])) for i in ids]
        out.update(base=c["base"], var=c["var"], lo=c["lo"], hi=c["hi"], runaways=c["runaways"],
                   lost=sum(p[1] for p in pairs), won=sum(p[2] for p in pairs),
                   ref_tokens=sum(len(_ref_tokens(a[i])) for i in ids),
                   losses=[(i, a[i], b[i]) for i, lost, won in pairs if lost > won])
    return out


def _ref_tokens(r: dict) -> list[str]:
    lang = r["lang"]
    return list(cer_normalise(r["ref"], lang)) if lang in CJK else normalise(r["ref"], lang).split()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--engine", required=True)
    ap.add_argument("--examples", type=int, default=0)
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    d = args.work / args.results / args.engine
    read = lambda f: [json.loads(line) for line in f.read_text().splitlines() if line.strip()]
    print("| Set | n | Verbatim | Clean | Difference (95 %) | Changed | Lost / won (of) | Runaways | Empty | "
          "+fillers |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    examples = []
    for s in args.sets:
        fb, fv = d / f"{s}.jsonl", d / f"{s}@clean.jsonl"
        if not (fb.exists() and fv.exists()):
            print(f"| {s} | missing | | | | | | | | |")
            continue
        r = report(read(fb), read(fv))
        empty = f"{r['empty'][0]} → {r['empty'][1]}"
        if not r["refs"]:
            print(f"| {s} (no speech) | {r['n']} | | | | {r['changed']} | | | {empty} | {r['fillers']} |")
            continue
        unit = " (CER)" if r["lang"] in CJK else ""
        print(f"| {s}{unit} | {r['n']} | {r['base']:.2f} | {r['var']:.2f} | {r['var'] - r['base']:+.2f} "
              f"({r['lo']:+.2f} … {r['hi']:+.2f}) | {r['changed']} | {r['lost']} / {r['won']} ({r['ref_tokens']}) | "
              f"{r['runaways'][0]} → {r['runaways'][1]} | {empty} | {r['fillers']} |")
        examples += [(s, *x) for x in r["losses"][:args.examples]]
    for s, i, v, c in examples:
        print(f"\n{s} {i}\n  ref:      {v['ref']}\n  verbatim: {v['hyp']}\n  clean:    {c['hyp']}")


if __name__ == "__main__":
    main()
