"""Decoder loops per run (#104: Whisper turbo on Hebrew), and WER with and without them.

    python -m asrbench.loops --work .. --results results-104 --engine whisper-turbo \\
        --base @hint-he@loop_guard0 --variants @auto@loop_guard0,@hint-he fleurs-he

For each run (`<set><tag>.jsonl`): how many hypotheses hold a loop, how many end in one
(a runaway: the decoder never found its way out), WER strict (raw text, only stripped) and
light (`light()`: NFKC, lower case, punctuation to spaces, Hebrew points and in-word quote marks
dropped, Arabic as `score.normalise_world`), the same light WER of the text the app would show
(`shown()`: the Final through Phantoms.cutLoops, ported below), the decode time, and the
light-WER difference against `--base` with a 95 % paired bootstrap (`paired.compare`'s
resampling: 2000 over utterances, seed 14).

A loop here is a block of 1 to 8 words repeated 4 or more times in a row, compared as
cutLoops compares words, or inside a word a unit of 2 to 10 letters 6 or more times or one
letter 10 or more times (cutLoops' in-word rules). Read FLEURS speech never repeats a phrase
4 times; dictation might ("no no no no"), so this counts loops for a benchmark, not for the app.
"""
import argparse
import json
import unicodedata
from pathlib import Path

import jiwer
import numpy as np
import regex

from .partials import cut_loops as cut_word_loops
from .score import _chunk_errors, normalise_world

LOOP_WORDS_MAX_PERIOD = 8
LOOP_WORDS_MIN_COPIES = 4

# Phantoms.kt cutLoopsInWord: UNIT_LOOP, LETTER_RUN (LOOP_MIN_REPEATS 6, LETTER_LOOP_MIN_RUN 10).
_UNIT_LOOP = regex.compile(r"((?:\p{L}\p{M}*){2,10}?)([.,/\-，、]?)(?:\1\2){4,}\1")
_ONE_LETTER_REPEATED = regex.compile(r"(\p{L}\p{M}*)\1+")
_LETTER_RUN = regex.compile(r"([\p{Lu}\p{Ll}\p{Lt}\p{Lo}]\p{M}*)\1{9,}")
_CLAUSE_MARKS = ",;:，；：、"

# Hebrew points and cantillation (U+0591-U+05C7 but maqaf U+05BE and sof pasuq U+05C3, which are
# punctuation), and geresh / gershayim or ASCII quotes inside a word ("צה"ל", "ג'ירפה").
_HEBREW_POINTS = regex.compile(r"[\u0591-\u05bd\u05bf-\u05c2\u05c4-\u05c7]")
_IN_WORD_QUOTES = regex.compile(r"(?<=\p{L})[\"'\u05f3\u05f4\u2019](?=\p{L})")


def light(text: str, lang: str) -> str:
    """The light normalisation: normalise_world plus, for Hebrew, points and in-word quotes dropped."""
    if lang == "he":
        text = _IN_WORD_QUOTES.sub("", _HEBREW_POINTS.sub("", unicodedata.normalize("NFKC", text)))
    return normalise_world(text, lang)


def _script(ch: str) -> str:
    """Unicode script, approximated by the first word of the character's name; kana count as CJK."""
    name = unicodedata.name(ch, "")
    first = name.split(" ")[0]
    return "CJK" if first in ("HIRAGANA", "KATAKANA") else first


def _cut_unit_loops(word: str) -> str:
    if len(word) < 12:
        return word
    last_letter = max((i + 1 for i, c in enumerate(word) if unicodedata.category(c)[0] in "LM"), default=0)
    out, frm, search = [], 0, 0
    while (m := _UNIT_LOOP.search(word, search)) is not None:
        unit, joiner = m.group(1), m.group(2)
        if _ONE_LETTER_REPEATED.fullmatch(unit):
            search = m.start() + 1
            continue
        out.append(word[frm:m.start()] + unit)
        end = m.end()
        if end < last_letter and all(word[i] in unit or word[i] in joiner for i in range(end, last_letter)):
            end = last_letter
        frm = search = end
    return word if frm == 0 else "".join(out) + word[frm:]


def _cut_letter_runs(word: str) -> str:
    if len(word) < 10:
        return word

    def repl(m):
        i = m.start()
        while i > 0 and unicodedata.category(word[i - 1])[0] == "M":
            i -= 1
        before = word[i - 1] if i > 0 else ""
        drawn_out = before.isalpha() and _script(before) == _script(m.group(0)[0])
        return m.group(1) if drawn_out else ""

    return _LETTER_RUN.sub(repl, word)


def cut_loops(text: str) -> str:
    """Phantoms.cutLoops: the in-word cuts, then partials.cut_loops for loops of words."""
    words = text.split(" ")
    cut = [_cut_letter_runs(_cut_unit_loops(w)) for w in words]
    if cut == words:
        return cut_word_loops(text)
    kept = [w for i, w in enumerate(cut) if w or not words[i]]
    last_word = max((i for i, w in enumerate(words) if w), default=-1)
    last_kept = max((i for i, w in enumerate(kept) if w), default=-1)
    if last_word >= 0 and not cut[last_word] and last_kept >= 0:
        kept[last_kept] = kept[last_kept].rstrip(_CLAUSE_MARKS)
    return cut_word_loops(" ".join(kept))


def shown(row: dict) -> str:
    """The Finals as the app shows them: each through cutLoops, joined."""
    finals = row.get("finals") or [row["hyp"]]
    return " ".join(t for t in (cut_loops(f.strip()) for f in finals) if t)


def _key(w: str) -> str:
    return "".join(c for c in w if c.isalpha() or c.isdecimal()).lower()


def find_loop(text: str) -> tuple[bool, bool]:
    """(has a loop, ends in one)."""
    keys = [k for k in map(_key, text.split()) if k]
    n, found, at_end = len(keys), False, False
    for i in range(n):
        for p in range(1, LOOP_WORDS_MAX_PERIOD + 1):
            j = i + p
            while j + p <= n and keys[j:j + p] == keys[i:i + p]:
                j += p
            if (j - i) // p >= LOOP_WORDS_MIN_COPIES:
                found = True
                # Ends in it: at most one unfinished copy after the whole ones.
                rest = keys[j:]
                if len(rest) <= p and all(keys[i + k].startswith(r) for k, r in enumerate(rest)):
                    at_end = True
    words = text.split()
    for k, w in enumerate(words):
        if _cut_letter_runs(_cut_unit_loops(w)) != w:
            found = True
            if k == len(words) - 1:
                at_end = True
    return found, at_end


def errors(rows: list[dict], text, lang: str) -> tuple[np.ndarray, np.ndarray]:
    refs = [light(r["ref"], lang) for r in rows]
    hyps = [light(text(r), lang) for r in rows]
    out = jiwer.process_words(refs, hyps)
    return np.array([sum(map(_chunk_errors, a)) for a in out.alignments], float), \
        np.array([len(r) for r in out.references], float)


def strict_wer(rows: list[dict]) -> float:
    return 100 * jiwer.wer([r["ref"].strip() for r in rows], [r["hyp"].strip() for r in rows])


def bootstrap(ea: np.ndarray, eb: np.ndarray, n: np.ndarray) -> tuple[float, float, float]:
    rng = np.random.default_rng(14)
    boot = [(eb[s].sum() - ea[s].sum()) / n[s].sum() * 100
            for s in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return 100 * (eb.sum() - ea.sum()) / n.sum(), lo, hi


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--engine", default="whisper-turbo")
    ap.add_argument("--base", required=True, help="the baseline's tag, e.g. @hint-he")
    ap.add_argument("--variants", default="", help="comma-separated tags to compare with it")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()

    d = args.work / args.results / args.engine
    read = lambda f: [json.loads(line) for line in f.read_text().splitlines() if line.strip()]
    print("| Run | Set | n | Loops | End in a loop | Shown: end in a loop | WER strict | WER light | "
          "Shown WER light | Δ shown vs base (95 %) | Decode s (sum / max) |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    for s in args.sets:
        fb = d / f"{s}{args.base}.jsonl"
        if not fb.exists():
            continue
        base = {r["id"]: r for r in read(fb)}
        for tag in [args.base, *filter(None, args.variants.split(","))]:
            fv = d / f"{s}{tag}.jsonl"
            if not fv.exists():
                continue
            var = {r["id"]: r for r in read(fv)}
            ids = [i for i in base if i in var]
            rows = [var[i] for i in ids]
            lang = rows[0]["lang"]
            loops = [find_loop(r["hyp"]) for r in rows]
            shown_end = sum(find_loop(shown(r))[1] for r in rows)
            e_raw, n = errors(rows, lambda r: r["hyp"], lang)
            e_shown, _ = errors(rows, shown, lang)
            eb_shown, _ = errors([base[i] for i in ids], shown, lang)
            diff, lo, hi = bootstrap(eb_shown, e_shown, n)
            dec = [r["decode_s"] for r in rows]
            delta = "" if tag == args.base else f"{diff:+.1f} ({lo:+.1f} … {hi:+.1f})"
            print(f"| {tag.lstrip('@') or 'plain'} | {s} | {len(ids)} | {sum(l for l, _ in loops)} | "
                  f"{sum(e for _, e in loops)} | {shown_end} | {strict_wer(rows):.1f} | "
                  f"{100 * e_raw.sum() / n.sum():.1f} | {100 * e_shown.sum() / n.sum():.1f} | {delta} | "
                  f"{sum(dec):.0f} / {max(dec):.1f} |")


if __name__ == "__main__":
    main()
