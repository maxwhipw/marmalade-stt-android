"""#261 (for #244 / #247): the Cohere Nano told the language against detecting it, on FLEURS el, en and pl.

A phone with Greek or Polish and an English keyboard ticks both languages (#244), and the Nano then detects
between them (#247 will limit detection to the ticked ones; today it detects among all 14). Two steps, because
the language identifier lives in its own venv:

    $LID_VENV/bin/python -m asrbench.report_261_detect label --work .. --results results-261   # lingua 2.1.1
    python -m asrbench.report_261_detect table --work .. --results results-261

`label` writes <results>/lid-261.json: {"<set><tag>": {"<clip id>": [language of each Final]}} for the Nano's
told (`<set>`) and detected (`<set>@auto`) runs, a language being lingua's ISO 639-1 code, "" for no letters.
`table` prints, per set: WER told and detected (report_261's scorer and the app's text, 95 % bootstrap half-widths),
detected minus told paired (95 %, 2000 resamples), and the wrong-language rate: Finals in another language than
the set's, of the Finals with three or more words (lingua errs on shorter ones, #204), and the clips with one.
Greek counts a Final as wrong by its letters instead (more Latin than Greek letters): script is certain where
lingua is not.
"""
import argparse
import json
import unicodedata
from pathlib import Path

NANO = "cohere-transcribe-2-nano"
SETS = {"fleurs-el": "el", "fleurs-en": "en", "fleurs-pl": "pl"}
TAGS = ("", "@auto")
MIN_WORDS = 3


def _rows(f: Path) -> list[dict]:
    return [json.loads(x) for x in f.read_text().splitlines() if x.strip()]


def finals(row: dict) -> list[str]:
    return [f for f in (row.get("finals") or [row["hyp"]]) if f.strip()]


def label(work: Path, results: str) -> None:
    from lingua import LanguageDetectorBuilder

    det = LanguageDetectorBuilder.from_all_languages().with_preloaded_language_models().build()

    def lang(text: str) -> str:
        if not any(c.isalpha() for c in text):
            return ""
        got = det.detect_language_of(text)
        return got.iso_code_639_1.name.lower() if got else "?"

    out = {}
    for s in SETS:
        for tag in TAGS:
            f = work / results / NANO / f"{s}{tag}.jsonl"
            if f.exists():
                out[f"{s}{tag}"] = {r["id"]: [lang(t) for t in finals(r)] for r in _rows(f)}
    (work / results / "lid-261.json").write_text(json.dumps(out, indent=0))


def greek_wrong(text: str) -> bool:
    letters = [unicodedata.name(c, "") for c in text if c.isalpha()]
    return sum(n.startswith("LATIN") for n in letters) > sum(n.startswith("GREEK") for n in letters)


def wrong_finals(rows: list[dict], labels: dict, lang: str) -> tuple[int, int, int]:
    """(wrong Finals, Finals counted, clips with a wrong one)."""
    wrong = counted = clips = 0
    for r in rows:
        bad = False
        for text, got in zip(finals(r), labels[r["id"]]):
            if len(text.split()) < MIN_WORDS:
                continue
            counted += 1
            if (greek_wrong(text) if lang == "el" else got not in (lang, "")):
                wrong += 1
                bad = True
        clips += bad
    return wrong, counted, clips


def table(work: Path, results: str) -> list[dict]:
    from .report_261 import score_set

    lid = json.loads((work / results / "lid-261.json").read_text())
    res = work / results
    out = []
    for s, lang in SETS.items():
        told, auto = (res / NANO / f"{s}{tag}.jsonl" for tag in TAGS)
        if not (told.exists() and auto.exists()):
            continue
        row = {"set": s, "lang": lang}
        for tag, f in zip(TAGS, (told, auto)):
            rows = _rows(f)
            sc = score_set(rows, NANO, lang, False)
            w, n, c = wrong_finals(rows, lid[f"{s}{tag}"], lang)
            row[tag or "told"] = {"n": sc["n"], "wer": sc["error"], "ci95": sc["ci95"], "wrong_finals": w,
                                  "finals": n, "wrong_clips": c}
        row["auto_minus_told"] = paired_diff_tags(res, s, lang)
        out.append(row)
    return out


def paired_diff_tags(res: Path, s: str, lang: str) -> dict:
    """Detected minus told on the clips both decoded, in points, with a 95 % paired bootstrap (2000, seed 14)."""
    import numpy as np

    from .report_261 import as_shown, clip_errors

    told = {r["id"]: r for r in _rows(res / NANO / f"{s}.jsonl")}
    auto = {r["id"]: r for r in _rows(res / NANO / f"{s}@auto.jsonl")}
    ids = [i for i in told if i in auto]
    et, n = clip_errors(as_shown([told[i] for i in ids], NANO, lang), lang, False)
    ea, _ = clip_errors(as_shown([auto[i] for i in ids], NANO, lang), lang, False)
    rng = np.random.default_rng(14)
    boot = [(ea[x].sum() - et[x].sum()) / n[x].sum() * 100 for x in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return {"n": len(ids), "diff": 100 * (ea.sum() - et.sum()) / n.sum(), "lo": float(lo), "hi": float(hi)}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=["label", "table"])
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-261")
    ap.add_argument("--json", type=Path)
    a = ap.parse_args()
    if a.step == "label":
        label(a.work, a.results)
        return
    rows = table(a.work, a.results)
    print("| Set | WER told | WER detected | Detected − told (95 %) | Wrong-language Finals, told | detected "
          "| Clips with one, told | detected |")
    print("|---|---|---|---|---|---|---|---|")
    for r in rows:
        t, d, p = r["told"], r["@auto"], r["auto_minus_told"]
        print(f"| {r['set']} | {t['wer']:.1f} ± {t['ci95']:.1f} | {d['wer']:.1f} ± {d['ci95']:.1f} | "
              f"{p['diff']:+.1f} ({p['lo']:+.1f} … {p['hi']:+.1f}) | {t['wrong_finals']}/{t['finals']} | "
              f"{d['wrong_finals']}/{d['finals']} | {t['wrong_clips']}/{t['n']} | {d['wrong_clips']}/{d['n']} |")
    if a.json:
        a.json.write_text(json.dumps(rows, indent=1, default=lambda o: o.item()))  # numpy scalars


if __name__ == "__main__":
    main()
