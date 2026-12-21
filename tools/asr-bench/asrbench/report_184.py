"""#184: Omnilingual ASR's texts with the app's Indic script fold, before and after.

    python -m asrbench.report_184 --work .. --results results-184 svq-gu svq-te svq-kn fleurs-gu ...
    python -m asrbench.report_184 --bench c184-svq.json --refs <dir of <clip>.txt> --langs gu,te,kn

The app moves runs of any other Indic block into the script of the language the user speaks (textproc's
IndicScripts, for engines with foldsIndicScripts): the nine Indic scripts sit in parallel Unicode blocks, so a
letter keeps its offset in the block; a run moves only when every character in it has a counterpart. fold() is that rule; this scores CER and WER (after
score.normalise_world, CER without spaces) before and after it, with a 95 % paired bootstrap, and counts the
texts' scripts. The first form reads asrbench.run's results; the second the speed bench's JSON from a phone
(clips named <lang><n>, their references beside them as <lang><n>.txt).
"""
import argparse
import json
import unicodedata
from collections import Counter
from pathlib import Path

from .report_108 import _errors, paired, script_class

ENGINE = "omnilingual-300m-ctc-v2"
FIRST, END, BLOCK = 0x0900, 0x0D80, 0x80
MALAYALAM, NUKTA = 0x0D00, 0x3C
JOINERS = {"\u200c", "\u200d"}
DANDAS = {0x64, 0x65}
# IndicScripts.FOLDING: the offsets that are the same sign in every block that has them.
FOLDING = {*range(0x01, 0x04), *range(0x05, 0x3A), NUKTA, *range(0x3D, 0x4E), 0x50, *range(0x60, 0x64), *range(0x66, 0x70)}
# IndicScripts.BLOCKS: the block each Indic language is written in.
BLOCKS = {"hi": 0x0900, "mr": 0x0900, "ne": 0x0900, "sa": 0x0900, "bn": 0x0980, "as": 0x0980, "pa": 0x0A00,
          "gu": 0x0A80, "or": 0x0B00, "ta": 0x0B80, "te": 0x0C00, "kn": 0x0C80, "ml": 0x0D00}
ASSAMESE = {0x30: 0x09F0, 0x35: 0x09F1}


def _assigned(cp: int) -> bool:
    try:
        unicodedata.name(chr(cp))
        return True
    except ValueError:
        return False


def _block(cp: int) -> int | None:
    return cp - (cp - FIRST) % BLOCK if FIRST <= cp < END else None


def _counterpart(ch: str, block: int, target: int, lang: str) -> int | None:
    if ch in JOINERS:
        return ord(ch)
    offset = ord(ch) - block
    if offset in DANDAS:
        return ord(ch)
    if offset not in FOLDING or (offset == NUKTA and MALAYALAM in (block, target)):
        return None
    if lang == "as" and offset in ASSAMESE:
        return ASSAMESE[offset]
    return target + offset if _assigned(target + offset) else None


def fold(text: str, lang: str) -> str:
    """IndicScripts.toScriptOf on the pipeline's NFC text: each run of another Indic block in lang's, when every
    character in it has a counterpart."""
    target = BLOCKS.get(lang)
    if target is None:
        return text
    text = unicodedata.normalize("NFC", text)  # TextPipeline.normalize comes first (nukta letters decompose)
    out, i = [], 0
    while i < len(text):
        block = _block(ord(text[i]))
        if block is None or block == target:
            out.append(text[i])
            i += 1
            continue
        end = i
        while end < len(text) and (_block(ord(text[end])) == block or text[end] in JOINERS):
            end += 1
        moved = [_counterpart(c, block, target, lang) for c in text[i:end]]
        out.append("".join(map(chr, moved)) if None not in moved else text[i:end])
        i = end
    folded = "".join(out)
    return text if folded == text else unicodedata.normalize("NFC", folded)


def rows_from_results(results: Path, set_name: str) -> list[dict]:
    path = results / ENGINE / f"{set_name}.jsonl"
    return [json.loads(line) for line in path.read_text().splitlines() if line.strip()]


def rows_from_bench(bench: Path, refs: Path, lang: str) -> list[dict]:
    """The speed bench's decode texts (the first of each clip) for the clips named <lang><n>."""
    texts: dict[str, str] = {}

    def walk(o):
        if isinstance(o, dict):
            if "text" in o and "clip" in o:
                texts.setdefault(o["clip"], o["text"])
            for v in o.values():
                walk(v)
        elif isinstance(o, list):
            for v in o:
                walk(v)

    walk(json.loads(bench.read_text()))
    return [{"ref": (refs / f"{clip}.txt").read_text().strip(), "hyp": text, "lang": lang}
            for clip, text in sorted(texts.items()) if clip[:len(lang)] == lang and clip[len(lang):].isdigit()]


def report(name: str, rows: list[dict]) -> str:
    lang = rows[0]["lang"]
    folded = [dict(r, hyp=fold(r["hyp"], lang)) for r in rows]
    lines = [f"{name} ({lang}, n={len(rows)}): scripts {dict(Counter(script_class(r['hyp'], lang) for r in rows))}"
             f" -> {dict(Counter(script_class(r['hyp'], lang) for r in folded))},"
             f" {sum(a['hyp'] != b['hyp'] for a, b in zip(rows, folded))} texts changed"]
    for chars in (True, False):
        e, n = _errors(rows, lang, chars)
        d, lo, hi = paired(rows, folded, lang, chars)
        before = 100 * e.sum() / n.sum()
        lines.append(f"  {'CER' if chars else 'WER'} {before:.1f} -> {before + d:.1f} ({d:+.1f}, {lo:+.1f} … {hi:+.1f})")
    return "\n".join(lines)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path)
    ap.add_argument("--results", default="results-184")
    ap.add_argument("--bench", type=Path, help="a speed-bench JSON from the phone")
    ap.add_argument("--refs", type=Path, help="with --bench: the directory of <clip>.txt references")
    ap.add_argument("--langs", default="gu,te,kn", help="with --bench: clip name prefixes")
    ap.add_argument("sets", nargs="*")
    a = ap.parse_args()
    if a.bench:
        for lang in a.langs.split(","):
            print(report(f"{a.bench.name} {lang}", rows_from_bench(a.bench, a.refs, lang)))
    else:
        for s in a.sets:
            print(report(s, rows_from_results(a.work / a.results, s)))


if __name__ == "__main__":
    main()
