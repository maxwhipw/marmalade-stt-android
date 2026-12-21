"""The #105 report's tables: `<unk>` in the engines' text, and Greek as the app writes it.

    python -m asrbench.report_105 --work ..

Reads earlier runs, so nothing is decoded: Parakeet Ultra and Whisper turbo (hinted) from `results-109`, Canary
1B v2's shipped files from `results-112` (`@encmm`), and Whisper turbo on FLEURS-el from `results-105`, on
auto-detect (the app gives turbo no Greek hint) and hinted:

    python -m asrbench.run --work .. --results results-105 --engine whisper-turbo --auto fleurs-el
    python -m asrbench.run --work .. --results results-105 --engine whisper-turbo --hint el fleurs-el

Text as the app writes it: word-final Greek `<unk>` read as ς for the engines the catalog marks
(`unkAsFinalSigma`), then `<unk>` stripped as `TextPipeline.normalize` does (a space between two letters of a
spaced script, else nothing). Prints: Greek WER per engine paired against turbo on auto-detect (as `paired.py`);
`<unk>` per engine and set; `<unk>` between two letters, deleted or a space; Canary's leaked `<|…|>` tokens
before and after sherpa patch 0009.
"""
import argparse
import json
import re
import unicodedata
from pathlib import Path

import jiwer

from .paired import compare
from .score import normalise

UNK = "<unk>"
# SttTextUtils.kt WORD_FINAL_GREEK_UNK.
FINAL_SIGMA = re.compile(r"(?<=[\u03ac-\u03ce\u1f00-\u1fff])<unk>(?![^\W\d_]|[\u0300-\u036f])")
# TextPipeline.kt UNK_BETWEEN_LETTERS: a letter or combining mark before, a letter after, neither CJK (Words.CJK:
# Han, U+3000-30FF, U+31F0-31FF, U+FF00-FF9F, U+FFE0-FFEF).
CJK = re.compile("[\u3000-\u30ff\u31f0-\u31ff\uff00-\uff9f\uffe0-\uffef]")


def _spaced(c: str, marks: bool) -> bool:
    cat = unicodedata.category(c)
    han = unicodedata.name(c, "").startswith("CJK")
    return (cat[0] == "L" or marks and cat[0] == "M") and not CJK.match(c) and not han


def between_letters(text: str) -> list[int]:
    """Where `<unk>` sits between two letters (UNK_BETWEEN_LETTERS): its start indices."""
    return [m.start() for m in re.finditer(UNK, text)
            if m.start() > 0 and m.end() < len(text)
            and _spaced(text[m.start() - 1], True) and _spaced(text[m.end()], False)]


GREEK = re.compile(r"[\u0370-\u03ff\u1f00-\u1fff]")
SPECIAL = re.compile(r"<\|[^|<>\s]{1,40}\|>")

ULTRA = ("parakeet-ultra", "results-109", "")
CANARY = ("canary-1b-v2", "results-112", "@encmm")
SIGMA_ENGINES = {"parakeet-ultra", "canary-1b-v2"}


def app_text(text: str, sigma: bool, between: str = " ") -> str:
    if sigma:
        text = FINAL_SIGMA.sub("ς", text)
    for i in reversed(between_letters(text)):
        text = text[:i] + between + text[i + len(UNK):]
    return " ".join(text.replace(UNK, "").split())


def read(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text().splitlines() if line.strip()]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    args = ap.parse_args()
    w = args.work

    def run(engine: str, results: str, tag: str, s: str, sigma: bool | None = None) -> list[dict]:
        sigma = engine in SIGMA_ENGINES if sigma is None else sigma
        return [{**r, "hyp": app_text(r["hyp"], sigma)} for r in read(w / results / engine / f"fleurs-{s}{tag}.jsonl")]

    greek = {
        "Whisper turbo, auto-detect (the app)": run("whisper-turbo", "results-105", "@auto", "el"),
        "Whisper turbo, hint el": run("whisper-turbo", "results-105", "@hint-el", "el"),
        "Whisper turbo, hint el (#109's run)": run("whisper-turbo", "results-109", "@hint-el", "el"),
        "Canary 1B v2 (shipped), with ς": run(*CANARY, "el"),
        "Canary 1B v2 (shipped), without": run(*CANARY, "el", sigma=False),
        "Parakeet Ultra, with ς": run(*ULTRA, "el"),
        "Parakeet Ultra, without": run(*ULTRA, "el", sigma=False),
    }
    base = greek["Whisper turbo, auto-detect (the app)"]
    print("| FLEURS-el, 100 clips | WER | − turbo auto-detect (95 %) | Worse / better clips | No Greek letter |")
    print("|---|---|---|---|---|")
    for name, rows in greek.items():
        c = compare(base, rows)
        nogreek = sum(not GREEK.search(r["hyp"]) for r in rows)
        diff = "" if rows is base else f"{c['diff']:+.1f} ({c['lo']:+.1f} … {c['hi']:+.1f})"
        print(f"| {name} | {c['var']:.1f} | {diff} | {c['worse']} / {c['better']} | {nogreek} |")

    print("\n| Engine | Set | Clips with `<unk>` | `<unk>` | Word-final Greek (ς) | WER, `<unk>` stripped |")
    print("|---|---|---|---|---|---|")
    for engine, results, tag in (ULTRA, CANARY):
        for s in ("el", "uk", "ru"):
            raw = read(w / results / engine / f"fleurs-{s}{tag}.jsonl")
            refs = [normalise(r["ref"], s) for r in raw]
            hyps = [normalise(r["hyp"], s) for r in run(engine, results, tag, s)]
            n = sum(r["hyp"].count(UNK) for r in raw)
            sig = sum(len(FINAL_SIGMA.findall(r["hyp"])) for r in raw)
            clips = sum(UNK in r["hyp"] for r in raw)
            print(f"| {engine} | fleurs-{s} | {clips} | {n} | {sig} | {jiwer.wer(refs, hyps) * 100:.1f} |")

    print("\n| Engine | Set | `<unk>` between letters | WER, deleted | WER, a space |")
    print("|---|---|---|---|---|")
    for engine, results, tag in (ULTRA, CANARY):
        for f in sorted((w / results / engine).glob(f"fleurs-*{tag}.jsonl")):
            if tag == "" and "@" in f.name:
                continue
            raw = read(f)
            s = raw[0]["lang"]
            sigma = engine in SIGMA_ENGINES
            k = sum(len(between_letters(FINAL_SIGMA.sub("ς", r["hyp"]) if sigma else r["hyp"])) for r in raw)
            if not k or s in ("ja", "zh", "ko"):
                continue
            refs = [normalise(r["ref"], s) for r in raw]
            wer = {b: jiwer.wer(refs, [normalise(app_text(r["hyp"], sigma, b), s) for r in raw]) * 100 for b in ("", " ")}
            print(f"| {engine} | {f.stem.split('@')[0]} | {k} | {wer['']:.2f} | {wer[' ']:.2f} |")

    print("\n| Canary 1B v2 run | Clips | With a `<|…|>` token |")
    print("|---|---|---|")
    before = [f for f in w.glob("results-109/canary-1b-v2/*.jsonl") if "nemopos" not in f.name]
    after = [*w.glob("results-109/canary-1b-v2/*@nemopos*.jsonl"), *w.glob("results-112/canary-1b-v2/*.jsonl")]
    for label, files in (("#109, sherpa v1.13.8 (before patch 0009)", before),
                         ("#109 @nemopos and #112 (patch 0009, the app's)", after)):
        rows = [r for f in sorted(files) for r in read(f)]
        print(f"| {label} | {len(rows)} | {sum(bool(SPECIAL.search(r['hyp'])) for r in rows)} |")


if __name__ == "__main__":
    main()
