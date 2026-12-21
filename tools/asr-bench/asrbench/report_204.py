"""#204 (GitHub #36/#37): quiet Polish speech. WER and the share of clips whose text is not Polish.

Two steps, because the language identifier lives in its own venv:

  # 1. label every hypothesis, every Final and every reference with lingua (Apache-2.0)
  $LID_VENV/bin/python -m asrbench.report_204 label --work $WORK --results results-204
  # 2. the table (the harness venv)
  python -m asrbench.report_204 table --work $WORK --results results-204 \
      --runs parakeet-ultra cohere-transcribe-2-nano cohere-transcribe-2-nano/@auto@noagc@softagc

`label` writes <results>/lid-204.json: {"<engine dir>/<file stem>": {"<clip id>": {"hyp": lang, "finals":
[lang, ...]}}, "refs/<set>": {...}}. A language is lingua's ISO 639-1 code, "" for no letters.

"Not Polish" counts a clip whose whole text lingua labels as another language; "any Final" counts a clip with
at least one Final of three or more words labelled as another language (the app types each Final on its own,
so one switched Final is what the user sees). On short texts lingua errs often (it calls one Polish phrase in
ten something else), so the robust columns are "Non-Polish letters" (any letter outside a-z and ą ć ę ł ń ó ś ź
ż: Hungarian ő, Slovak ý, Cyrillic, ...), Cyrillic (any Cyrillic letter) and English (lingua says English,
which it hardly ever says of Polish). "Clearly not Polish" is a text with a non-Polish letter or in English.

Short pieces (c/v sets) have no reference text: WER is against --pseudo-ref's text of the same piece at normal
level, and pieces where it wrote nothing (mostly where the VAD found no speech in a short piece) are left out.
"""

from __future__ import annotations

import argparse
import json
import unicodedata
from collections import Counter
from pathlib import Path

LEVELS = (0, 20, 30, 40)
SUFFIX = "@noagc@softagc"
MIN_FINAL_WORDS = 3


def _rows(f: Path) -> list[dict]:
    return [json.loads(x) for x in f.read_text().splitlines() if x.strip()]


def label(work: Path, results: str) -> None:
    from lingua import LanguageDetectorBuilder

    det = LanguageDetectorBuilder.from_all_languages().with_preloaded_language_models().build()

    def lang(text: str) -> str:
        if not any(c.isalpha() for c in text):
            return ""
        got = det.detect_language_of(text)
        return got.iso_code_639_1.name.lower() if got else "?"

    out: dict[str, dict] = {}
    for f in sorted((work / results).glob("*/*.jsonl")):
        rows = _rows(f)
        out[f"{f.parent.name}/{f.stem}"] = {
            r["id"]: {"hyp": lang(r["hyp"]), "finals": [lang(t) for t in r.get("finals") or []]} for r in rows}
        set_name = f.stem.split("@")[0]
        refs = out.setdefault(f"refs/{set_name}", {})
        refs.update({r["id"]: {"hyp": lang(r["ref"]), "finals": []} for r in rows if r["id"] not in refs})
    (work / results / "lid-204.json").write_text(json.dumps(out, indent=0))


POLISH_LETTERS = set("ąćęłńóśźż")


def _cyrillic(text: str) -> bool:
    return any(c.isalpha() and unicodedata.name(c, "").startswith("CYRILLIC") for c in text)


def _foreign(text: str) -> bool:
    """A letter Polish doesn't write: not a-z, not one of ą ć ę ł ń ó ś ź ż (Hungarian ő á é, Slovak č ľ ý,
    German ü, any Cyrillic, ...). Short texts fool a language identifier; letters don't."""
    return any(c.isalpha() and not ("a" <= c <= "z") and c not in POLISH_LETTERS for c in text.lower())


def _file(work: Path, results: str, run: str, level: int, kind: str = "q") -> tuple[Path, str]:
    """A run on the level's set of `kind` (q: turned down, w: pseudo-whispered, c/v: the same as short
    pieces): its results file and its key in lid-204.json. A run is "<engine dir>" (run.py --no-agc
    --soft-agc) or "<engine dir>/<tags>", the file name's tags after the set's, e.g.
    "cohere-transcribe-2-nano/@auto@noagc@softagc" or "parakeet-ultra/" (the platform-AGC stand-in)."""
    engine, slash, tags = run.partition("/")
    stem = f"fleurs-pl-{kind}{level}" + (tags if slash else SUFFIX)
    return work / results / engine / f"{stem}.jsonl", f"{engine}/{stem}"


def table(work: Path, results: str, runs: list[str], base: str | None, kind: str, pseudo_ref: str) -> None:
    from .report_108 import paired
    from .paired import per_utterance_errors

    lid = json.loads((work / results / "lid-204.json").read_text())
    chunks = kind in ("c", "v")
    if chunks:
        # Pieces have no reference text of their own: score against `pseudo_ref`'s text of the same piece at
        # normal level (set c0), and leave out pieces where it wrote nothing.
        pref = {r["id"]: r["hyp"] for r in _rows(_file(work, results, pseudo_ref, 0, "c")[0])}
    print(f"| Engine | Level | WER{' vs ' + pseudo_ref + ' at normal level' if chunks else ''} | Not Polish "
          "| Any Final not Polish | Non-Polish letters | Cyrillic | English | Clearly not Polish | Empty "
          "| Other languages |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    for run in runs:
        for level in LEVELS:
            f, key = _file(work, results, run, level, kind)
            if not f.exists() or key not in lid:
                continue
            rows = sorted(_rows(f), key=lambda r: r["id"])
            labels = lid[key]
            if any(r["id"] not in labels for r in rows):  # still running when labelled: label again
                continue
            if chunks:
                rows = [{**r, "ref": pref[r["id"]]} for r in rows if pref.get(r["id"], "").strip()]
            err, n = per_utterance_errors(rows, "pl")
            wer = 100 * err.sum() / n.sum()
            if base and run != base:
                b = {r["id"]: r for r in _rows(_file(work, results, base, level, kind)[0])}
                d, lo, hi = paired([b[r["id"]] for r in rows], rows, "pl", chars=False)
                wer_s = f"{wer:.1f} ({d:+.1f} [{lo:+.1f}, {hi:+.1f}])"
            else:
                wer_s = f"{wer:.1f}"
            hyp_l = [labels[r["id"]]["hyp"] for r in rows]
            not_pl = sum(1 for x in hyp_l if x not in ("pl", ""))
            any_final = sum(
                1 for r in rows
                if any(l not in ("pl", "") and len(t.split()) >= MIN_FINAL_WORDS
                       for t, l in zip(r.get("finals") or [], labels[r["id"]]["finals"])))
            cyr = sum(_cyrillic(r["hyp"]) for r in rows)
            foreign = sum(_foreign(r["hyp"]) for r in rows)
            english = sum(1 for x in hyp_l if x == "en")
            clearly = sum(1 for r, x in zip(rows, hyp_l) if x == "en" or _foreign(r["hyp"]))
            empty = sum(1 for x in hyp_l if x == "")
            others = Counter(x for x in hyp_l if x not in ("pl", ""))
            other_s = ", ".join(f"{k} {v}" for k, v in others.most_common()) or "–"
            k = len(rows)
            print(f"| {run} | −{level} dB | {wer_s} | {not_pl}/{k} | {any_final}/{k} | {foreign}/{k} | {cyr}/{k} | {english}/{k} | {clearly}/{k} | {empty}/{k} | {other_s} |"
                  .replace("−0 dB", "normal"))
    if not chunks:
        refs = [v["hyp"] for k, d in lid.items() if k.startswith("refs/fleurs-pl-q0") for v in d.values()]
        print(f"\nlingua on the {len(refs)} reference texts: {dict(Counter(refs))}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("label", "table"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-204")
    ap.add_argument("--runs", nargs="+", default=["parakeet-ultra"])
    ap.add_argument("--base", help="paired WER difference against this run")
    ap.add_argument("--kind", default="q", choices=("q", "w", "c", "v"),
                    help="q: turned-down sets, w: pseudo-whispered, c/v: the same as short pieces")
    ap.add_argument("--pseudo-ref", default="cohere-transcribe-2-nano",
                    help="c/v sets: the run whose normal-level text stands in for the reference")
    args = ap.parse_args()
    if args.step == "label":
        label(args.work, args.results)
    else:
        table(args.work, args.results, args.runs, args.base, args.kind, args.pseudo_ref)


if __name__ == "__main__":
    main()
