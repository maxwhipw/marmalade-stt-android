"""The #108 report's tables: Whisper turbo's token budget per language, and what it writes in Bengali.

    python -m asrbench.report_108 --work .. --results results-108 --base @auto \\
        --variants @hint-bn,@hint-bn@budget40-10 fleurs-bn
    python -m asrbench.report_108 --work .. --results results-108 --samples 8 --variants @auto,@hint-bn fleurs-bn

Reads `run.py`'s Whisper turbo rows with their "decodes" (seconds, token limit, tokens out, language
Whisper decoded in; run.py since #108). Per run: the language auto-detect took (the first decode's
of each clip), what script the text is in (`script_class`), tokens a second of the decodes of 2 s
or more (p50 / p95 / max; the seconds hold the 0.6 s pre-roll), the decodes that used their whole
token limit or the 443 the decoder holds (`cut`: within 2 tokens of it, as the tokens are counted by
re-encoding the text), the decodes that wrote more than Whisper's own 224 tokens (`over 224`: on
auto-detect without a budget, before #127, these were cut there), and WER and CER, both after
`score.normalise_world` (marks kept: the Whisper normaliser turns Indic vowel signs into spaces, #37);
CER without spaces, so a compound written apart costs nothing.
Each variant against `--base` on the same clips: the CER and WER difference with a 95 % paired
bootstrap (2000 resamples over clips, seed 14).
"""
import argparse
import json
from collections import Counter
from pathlib import Path

import jiwer
import numpy as np

from .partials import _script
from .score import _chunk_errors, normalise_world

# The script each language is written in, as `partials._script` names it (a character name's first word).
SCRIPTS = {"bn": "BENGALI", "as": "BENGALI", "ta": "TAMIL", "lo": "LAO", "my": "MYANMAR", "ka": "GEORGIAN",
           "gu": "GUJARATI", "ml": "MALAYALAM", "pa": "GURMUKHI", "km": "KHMER", "te": "TELUGU", "am": "ETHIOPIC",
           "kn": "KANNADA", "hy": "ARMENIAN", "ne": "DEVANAGARI", "mr": "DEVANAGARI", "hi": "DEVANAGARI",
           "th": "THAI", "sd": "ARABIC",
           # #175: Shruti's and Omnilingual ASR's other languages.
           "ur": "ARABIC", "or": "ORIYA", "en": "LATIN", "es": "LATIN", "tr": "LATIN",
           # #180: the other languages Whisper turbo is recommended for.
           "nb": "LATIN", "sw": "LATIN", "he": "HEBREW", "fa": "ARABIC", "id": "LATIN"}
TRUNCATED_SLACK = 2
WHISPER_MAX_TOKENS = 443  # SherpaBackends.kt: what one decode holds, whatever its budget
WHISPER_SAMPLE_LEN = 224  # Whisper's own limit, where no budget is set


def cut(limit: int, tokens: int) -> bool:
    """A decode that used its whole token limit, or all the decoder holds."""
    return tokens >= min(limit, WHISPER_MAX_TOKENS) - TRUNCATED_SLACK


def script_class(text: str, lang: str) -> str:
    """'own' (at least 80 % of the letters in the language's script), 'mixed' (most, not 80 %), 'empty',
    else the main script ('Latin', 'Gujarati', ...)."""
    letters = Counter(_script(c) for c in text if c.isalpha())
    if not letters:
        return "empty"
    main, _ = letters.most_common(1)[0]
    if letters[SCRIPTS[lang]] >= 0.8 * sum(letters.values()):
        return "own"
    return "mixed" if main == SCRIPTS[lang] else main.title()


def _errors(rows: list[dict], lang: str, chars: bool) -> tuple[np.ndarray, np.ndarray]:
    """(errors, reference length) per clip, words or (chars) characters without spaces."""
    norm = (lambda t: " ".join(normalise_world(t, lang).replace(" ", ""))) if chars else \
        (lambda t: normalise_world(t, lang))
    refs, hyps = [norm(r["ref"]) for r in rows], [norm(r["hyp"]) for r in rows]
    out = jiwer.process_words(refs, hyps)
    return (np.array([sum(map(_chunk_errors, a)) for a in out.alignments], float),
            np.array([len(r) for r in out.references], float))


def paired(base: list[dict], var: list[dict], lang: str, chars: bool) -> tuple[float, float, float]:
    """var − base error rate in points, with a 95 % paired bootstrap interval; same clips, same order."""
    ea, n = _errors(base, lang, chars)
    eb, _ = _errors(var, lang, chars)
    rng = np.random.default_rng(14)
    boot = [(eb[s].sum() - ea[s].sum()) / n[s].sum() * 100
            for s in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return 100 * (eb.sum() - ea.sum()) / n.sum(), lo, hi


def summary(rows: list[dict], lang: str) -> dict:
    decodes = [d for r in rows for d in r.get("decodes", [])]
    rates = np.array([t / s for s, _, t, _ in decodes if s >= 2.0] or [0.0])
    detected = Counter(r["decodes"][0][3] for r in rows if r.get("decodes"))
    ew, nw = _errors(rows, lang, chars=False)
    ec, nc = _errors(rows, lang, chars=True)
    return {
        "n": len(rows), "detected": detected, "scripts": Counter(script_class(r["hyp"], lang) for r in rows),
        "p50": np.percentile(rates, 50), "p95": np.percentile(rates, 95), "max": rates.max(),
        "decodes": len(decodes), "truncated": sum(cut(limit, t) for _, limit, t, _ in decodes),
        "clips_truncated": sum(any(cut(limit, t) for _, limit, t, _ in r.get("decodes", [])) for r in rows),
        "most_tokens": max((t for _, _, t, _ in decodes), default=0),
        "over_224": sum(t > WHISPER_SAMPLE_LEN for _, _, t, _ in decodes),
        "wer": 100 * ew.sum() / nw.sum(), "cer": 100 * ec.sum() / nc.sum(),
    }


def _counts(c: Counter, n: int = 4) -> str:
    return ", ".join(f"{k or '?'} {v}" for k, v in c.most_common(n))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--base", default="@auto", help="the baseline's tag (the app before #108: auto-detect)")
    ap.add_argument("--variants", default="", help="comma-separated tags; '{lang}' becomes the set's language")
    ap.add_argument("--samples", type=int, default=0, help="print this many clips' reference and texts")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()

    d = args.work / args.results / "whisper-turbo"
    read = lambda f: [json.loads(line) for line in f.read_text().splitlines() if line.strip()]
    print("| Set | Run | n | Detected (auto) | Script | tokens/s p50 / p95 / max | most tokens "
          "| decodes cut / all | over 224 | clips cut | WER | CER | ΔCER (95 %) | ΔWER (95 %) |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    samples = []
    for s in args.sets:
        runs = {}
        for tag in [args.base] + [t.replace("{lang}", s.split("-")[1]) for t in args.variants.split(",") if t]:
            f = d / f"{s}{tag}.jsonl"
            if f.exists():
                runs[tag] = {r["id"]: r for r in read(f)}
        if args.base not in runs:
            print(f"| {s} | no {args.base} run | | | | | | | | | | | | |")
            continue
        ids = [i for i in runs[args.base] if all(i in r for r in runs.values())]
        lang = runs[args.base][ids[0]]["lang"]
        base = [runs[args.base][i] for i in ids]
        for tag, by_id in runs.items():
            rows = [by_id[i] for i in ids]
            m = summary(rows, lang)
            dc = dw = ""
            if tag != args.base:
                dc = "{:+.1f} ({:+.1f} … {:+.1f})".format(*paired(base, rows, lang, chars=True))
                dw = "{:+.1f} ({:+.1f} … {:+.1f})".format(*paired(base, rows, lang, chars=False))
            print(f"| {s} | {tag} | {m['n']} | {_counts(m['detected']) if tag.startswith('@auto') else ''} "
                  f"| {_counts(m['scripts'])} | {m['p50']:.1f} / {m['p95']:.1f} / {m['max']:.1f} | {m['most_tokens']} "
                  f"| {m['truncated']} / {m['decodes']} | {m['over_224']} | {m['clips_truncated']} | {m['wer']:.1f} | {m['cer']:.1f} "
                  f"| {dc} | {dw} |")
        for i in ids[:args.samples]:
            samples.append(f"\n{s} {i}\n  ref: {runs[args.base][i]['ref']}")
            for tag, by_id in runs.items():
                r = by_id[i]
                langs = ",".join(sorted({x[3] for x in r.get("decodes", [])}))
                samples.append(f"  {tag} [{langs}]: {r['hyp']}")
    print("\n".join(samples))


if __name__ == "__main__":
    main()
