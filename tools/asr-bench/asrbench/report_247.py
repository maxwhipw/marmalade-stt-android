"""#247: tables for "hold engines to the languages the user speaks".

    # the language identifier has its own venv (report_204.py, lingua, Apache-2.0)
    $LID_VENV/bin/python -m asrbench.report_204 label --work $WORK --results results-247
    python -m asrbench.report_247 drift --work $WORK bg cs hr hu sk pl
    python -m asrbench.report_247 modes --work $WORK --engine whisper-turbo

Short pieces (quiet_sets.py --chunks) have no reference of their own, but the sentence they were cut from has one. So
a piece's text is scored by its words that are in that sentence ("found", each at most as often as the sentence has
it) and those that aren't ("wrong"). Languages without spaces count pairs of letters. That favours no engine, unlike
one engine's text as the reference.

`drift`: per language, engine and level, how many pieces came out in another language: with a letter the language
doesn't write, or in English by lingua ("clear"), and by lingua's every verdict ("lingua", which errs on short text:
read it against an engine that was told the language). `modes`: one engine told the language, detecting freely, and
held to a set.
"""

import argparse
import json
import re
from collections import Counter
from pathlib import Path

from .report_204 import SUFFIX, _rows

LETTERS = {
    "bg": "абвгдежзийклмнопрстуфхцчшщъьюя", "cs": "aábcčdďeéěfghiíjklmnňoópqrřsštťuúůvwxyýzž",
    "hr": "abcčćdđefghijklmnoprsštuvzžqwxy", "hu": "aábcdeéfghiíjklmnoóöőpqrstuúüűvwxyz",
    "sk": "aáäbcčdďeéfghiíjklĺľmnňoóôpqrŕsštťuúvwxyýzž", "pl": "aąbcćdeęfghijklłmnńoóprsśtuwyzźżqvx",
}
PAIRS = ("ja", "zh", "yue", "th")
PIECES = ("c0", "c30", "c40", "v0", "v30")


def units(text: str, lang: str) -> Counter:
    text = re.sub(r"[^\w\s]", "", text.lower(), flags=re.UNICODE)
    if lang in PAIRS:
        t = "".join(text.split())
        return Counter(t[i:i + 2] for i in range(len(t) - 1))
    return Counter(text.split())


def score(work: Path, rows: list[dict], lang: str) -> tuple[int, int]:
    refs = {r["id"]: units(r["text"], lang) for r in _rows(work / "data" / f"fleurs-{lang}" / "manifest.jsonl")}
    found = wrong = 0
    for r in rows:
        h = units(r["hyp"], lang)
        ok = sum((h & refs[r["id"].rsplit("-", 1)[0]]).values())
        found, wrong = found + ok, wrong + sum(h.values()) - ok
    return found, wrong


def foreign(text: str, lang: str) -> bool:
    return any(c.isalpha() and c not in LETTERS[lang] for c in text.lower())


def drift(a) -> None:
    lid = json.loads((a.work / a.results / "lid-204.json").read_text())
    print("| Language | Engine | Pieces | With text | Clearly another language | lingua: another | Words found | Words wrong |")
    print("|---|---|---|---|---|---|---|---|")
    for lang in a.args:
        for piece in PIECES:
            for engine in a.engines:
                f = a.work / a.results / engine / f"fleurs-{lang}-{piece}{SUFFIX}.jsonl"
                if not f.exists():
                    continue
                rows = _rows(f)
                labels = lid[f"{engine}/{f.stem}"]
                said = [r for r in rows if any(c.isalpha() for c in r["hyp"])]
                clear = sum(foreign(r["hyp"], lang) or labels[r["id"]]["hyp"] == "en" for r in said)
                other = sum(labels[r["id"]]["hyp"] not in (lang, "") for r in said)
                found, wrong = score(a.work, rows, lang)
                print(f"| {lang} | {engine} | {piece} ({len(rows)}) | {len(said)} | {clear} | {other} | {found} | {wrong} |")


def modes(a) -> None:
    print("| Set | Mode | Clips | With text | Units found | Units wrong |")
    print("|---|---|---|---|---|---|")
    for f in sorted((a.work / a.results / a.engine).glob("fleurs-*-[cv][0-9]*@*.jsonl")):
        name, *tags = f.stem.split("@")
        rows = _rows(f)
        if not rows:
            continue
        mode = "+".join(t for t in tags if t not in ("noagc", "softagc", "clean", "native")) or "told"
        found, wrong = score(a.work, rows, rows[0]["lang"])
        print(f"| {name} | {mode} | {len(rows)} | {sum(bool(r['hyp'].strip()) for r in rows)} | {found} | {wrong} |")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("drift", "modes"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-247")
    ap.add_argument("--engines", nargs="+", default=["parakeet-ultra", "canary-1b-v2"])
    ap.add_argument("--engine")
    ap.add_argument("args", nargs="*", help="drift: languages")
    a = ap.parse_args()
    (drift if a.step == "drift" else modes)(a)


if __name__ == "__main__":
    main()
