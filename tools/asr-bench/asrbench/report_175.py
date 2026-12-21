"""The #175 report's tables: newly screened engines against what the app offers, per FLEURS language.

    python -m asrbench.report_175 --work .. --results results-175 \\
        --runs 'whisper-turbo/@hint-{lang},shruti-{lang}/,omnilingual-300m-ctc-v2/' fleurs-hi fleurs-ta ...
    python -m asrbench.report_175 --work .. --results results-175 --no-digits \\
        --runs 'whisper-turbo/,zipformer-tr-streaming-640ms/' fleurs-tr

`--runs` lists `<engine>/<tag>` (an empty tag is the default run); `{lang}` becomes the set's language. A run
whose file is missing for a set is left out of that set's rows; the first run present is the set's baseline.
Only clips every present run decoded count. Per run: the script of each text (`script_class`), empty texts,
WER and CER after `score.normalise_world` (CER without spaces, so compounds written apart cost nothing; the
measure for languages written without spaces), the real-time factor (decode seconds over audio seconds:
compare only runs that had the machine to themselves), the run's peak RSS (whole harness process), the
share of the text's words holding a Latin letter (Shruti writes English words in Latin script, as its cards
say, where FLEURS writes them in the language's own script, so each costs a word error), and
against the baseline, on the same clips, the CER and WER difference with a 95 % paired bootstrap.

`--no-digits` keeps only clips whose reference has no digit: FLEURS writes numbers as digits, and engines
that spell them out (the Turkish Zipformer, Shruti, Omnilingual ASR) lose every one of them otherwise.
`--digits-only` keeps the others (#181).
`--join-apostrophes` deletes apostrophes before scoring instead of splitting words at them: FLEURS writes
Turkish suffixes on names after one ("Afrika'daki"), the Turkish Zipformer writes the word whole
("afrikadaki"), and the split costs it two word errors (CER, which ignores spaces, is unaffected).
Rows marked ⚑ are engines whose training data includes FLEURS's train split (`FLEURS_TRAINED`, from the
model cards): FLEURS test speakers and sentences are held out, but the domain is not.
"""
import argparse
import json
import re
from collections import Counter
from pathlib import Path

from .report_108 import _counts, _errors, paired, script_class

# Engines that trained on FLEURS's train split (model cards, #175): Shruti's Hindi model (udgamlabs/Shruti,
# "Google FLEURS, Hindi train split"; the other per-language cards say "we did not train on FLEURS") and
# Orukeet (oruk/orukeet NOTICE: FLEURS among its 24 adaptation partitions). #180: Omnilingual ASR (arXiv 2511.09690
# §3.3: "FLEURS-102" in its AllASR training mix).
FLEURS_TRAINED = {"shruti-hi", "orukeet", "omnilingual-300m-ctc-v2"}

_DIGIT = re.compile(r"\d")
_APOSTROPHES = re.compile("['’ʼ]")
_LATIN = re.compile("[A-Za-z]")


def latin_share(rows: list[dict]) -> float:
    """Percent of the texts' words that hold a Latin letter."""
    words = [w for r in rows for w in r["hyp"].split()]
    return 100 * sum(bool(_LATIN.search(w)) for w in words) / max(len(words), 1)


def read(f: Path) -> dict[str, dict] | None:
    if not f.exists():
        return None
    return {r["id"]: r for r in (json.loads(x) for x in f.read_text().splitlines() if x.strip())}


def peak_rss(f: Path) -> int | None:
    meta = f.with_suffix(".meta.json")
    return json.loads(meta.read_text()).get("peak_rss_mb") if meta.exists() else None


def table(work: Path, results: str, runs: list[str], sets: list[str], no_digits: bool = False,
          join_apostrophes: bool = False, digits_only: bool = False) -> list[dict]:
    """One dict per (set, run) present: the columns of the printed table."""
    out = []
    for s in sets:
        lang = s.split("-")[1]
        present = {}
        for spec in runs:
            engine, tag = spec.replace("{lang}", lang).split("/", 1)
            f = work / results / engine / f"{s}{tag}.jsonl"
            if (rows := read(f)) is not None:
                present[f"{engine}/{tag}"] = (rows, f)
        if not present:
            continue
        ids = [i for i in next(iter(present.values()))[0] if all(i in r for r, _ in present.values())]
        if no_digits:
            ids = [i for i in ids if not _DIGIT.search(next(iter(present.values()))[0][i]["ref"])]
        if digits_only:
            ids = [i for i in ids if _DIGIT.search(next(iter(present.values()))[0][i]["ref"])]
        base = None
        for name, (by_id, f) in present.items():
            rows = [by_id[i] for i in ids]
            if join_apostrophes:
                rows = [{**r, "ref": _APOSTROPHES.sub("", r["ref"]), "hyp": _APOSTROPHES.sub("", r["hyp"])}
                        for r in rows]
            ew, nw = _errors(rows, lang, chars=False)
            ec, nc = _errors(rows, lang, chars=True)
            row = {
                "set": s, "run": name, "n": len(rows),
                "fleurs_trained": name.split("/")[0] in FLEURS_TRAINED and s.startswith("fleurs-"),
                "scripts": Counter(script_class(r["hyp"], lang) for r in rows),
                "empty": sum(not r["hyp"].strip() for r in rows), "latin_pct": latin_share(rows),
                "wer": 100 * ew.sum() / nw.sum(), "cer": 100 * ec.sum() / nc.sum(),
                "rtf": sum(r["decode_s"] for r in rows) / sum(r["audio_s"] for r in rows),
                "peak_rss_mb": peak_rss(f),
            }
            if base is None:
                base = rows
            else:
                row["d_cer"] = paired(base, rows, lang, chars=True)
                row["d_wer"] = paired(base, rows, lang, chars=False)
            out.append(row)
    return out


def _diff(d) -> str:
    if d is None:
        return ""
    bold = "**" if d[1] > 0 or d[2] < 0 else ""
    return f"{bold}{d[0]:+.1f}{bold} ({d[1]:+.1f} … {d[2]:+.1f})"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--runs", required=True, help="comma-separated <engine>/<tag>, '{lang}' = the set's language")
    ap.add_argument("--no-digits", action="store_true", help="only clips whose reference has no digit")
    ap.add_argument("--digits-only", action="store_true", help="only clips whose reference has a digit (#181)")
    ap.add_argument("--join-apostrophes", action="store_true", help="delete apostrophes before scoring")
    ap.add_argument("--samples", type=int, default=0, help="print this many clips' reference and texts per set")
    ap.add_argument("--json", type=Path)
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()

    runs = args.runs.split(",")
    rows = table(args.work, args.results, runs, args.sets, args.no_digits, args.join_apostrophes, args.digits_only)
    print("| Set | Run | n | Script | Empty | Latin words % | WER | CER | RTF | Peak RSS MB | ΔCER (95 %) "
          "| ΔWER (95 %) |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for r in rows:
        flag = " ⚑" if r["fleurs_trained"] else ""
        print(f"| {r['set']} | {r['run']}{flag} | {r['n']} | {_counts(r['scripts'])} | {r['empty']} | {r['latin_pct']:.1f} "
              f"| {r['wer']:.1f} | {r['cer']:.1f} | {r['rtf']:.3f} | {r['peak_rss_mb'] or ''} "
              f"| {_diff(r.get('d_cer'))} | {_diff(r.get('d_wer'))} |")
    if args.json:
        args.json.write_text(json.dumps(rows, indent=1, ensure_ascii=False, default=float) + "\n")
    for s in args.sets if args.samples else []:
        lang = s.split("-")[1]
        texts = {}
        for spec in runs:
            engine, tag = spec.replace("{lang}", lang).split("/", 1)
            if (by_id := read(args.work / args.results / engine / f"{s}{tag}.jsonl")) is not None:
                texts[f"{engine}/{tag}"] = by_id
        if not texts:
            continue
        first = next(iter(texts.values()))
        for i in [i for i in first if all(i in t for t in texts.values())][:args.samples]:
            print(f"\n{s} {i}\n  ref: {first[i]['ref']}")
            for name, by_id in texts.items():
                print(f"  {name}: {by_id[i]['hyp']}")


if __name__ == "__main__":
    main()
