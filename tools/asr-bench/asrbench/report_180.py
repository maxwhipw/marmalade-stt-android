"""The #180 report's bilingual table: what one engine gives a user who speaks two languages.

    python -m asrbench.report_180 --work .. --results results-180 [--json pairs.json]

For each language pair (Hindi, Tamil, Spanish or Urdu, plus English) and each way a user could set the app up
(Omnilingual ASR, which takes no language; Whisper turbo on auto-detect; an engine set to the other language and
spoken to in English too; the app's English engine), the error rates on FLEURS clips of both languages, and how
many texts came out in another script. Only clips every listed setup decoded count, per set, so the rows of one
set compare the same clips. A setup with no run for a set (Parakeet Ultra on Tamil) shows a dash: it can't
serve that half of the pair. Runs come from run_180.sh's turbo, omni and pairs phases.
"""
import argparse
import json
from pathlib import Path

from .report_108 import _errors, script_class
from .report_175 import read

OMNI = "omnilingual-300m-ctc-v2/"
TURBO = "whisper-turbo/"
NEMOTRON = "nemotron-3-5-streaming-1120ms/"
ULTRA = "parakeet-ultra/"

# pair language -> [(setup, {set language: "<engine>/<tag>"})]. Turbo on auto-detect gets the pair's language as
# the spoken one (@spoken: its token budget, as SpeechPrefs.budgetLanguageFor gives it); English has no budget.
PAIRS = {
    "hi": [
        ("Omnilingual ASR", {"hi": OMNI, "en": OMNI}),
        ("Whisper turbo, auto-detect", {"hi": TURBO + "@auto@spoken", "en": TURBO + "@auto"}),
        ("Whisper turbo, set to Hindi", {"hi": TURBO, "en": TURBO + "@hint-hi"}),
        ("Nemotron 3.5, auto-detect", {"hi": NEMOTRON + "@auto", "en": NEMOTRON + "@auto"}),
        ("Nemotron 3.5, set to Hindi (the app's Hindi engine)", {"hi": NEMOTRON, "en": NEMOTRON + "@hint-hi"}),
        ("Parakeet Ultra (the app's English engine)", {"en": ULTRA}),
    ],
    "ta": [
        ("Omnilingual ASR", {"ta": OMNI, "en": OMNI}),
        ("Whisper turbo, auto-detect (the app's Tamil engine)", {"ta": TURBO + "@auto@spoken", "en": TURBO + "@auto"}),
        ("Parakeet Ultra (the app's English engine)", {"en": ULTRA}),
    ],
    "es": [
        ("Omnilingual ASR", {"es": OMNI, "en": OMNI}),
        ("Whisper turbo, auto-detect", {"es": TURBO + "@auto", "en": TURBO + "@auto"}),
        ("Parakeet Ultra (the app's engine for both)", {"es": ULTRA, "en": ULTRA}),
    ],
    "ur": [
        ("Omnilingual ASR", {"ur": OMNI, "en": OMNI}),
        ("Whisper turbo, auto-detect", {"ur": TURBO + "@auto@spoken", "en": TURBO + "@auto"}),
        ("Whisper turbo, set to Urdu (the app's Urdu engine)", {"ur": TURBO, "en": TURBO + "@hint-ur"}),
        ("Parakeet Ultra (the app's English engine)", {"en": ULTRA}),
    ],
}


def pair_rows(work: Path, results: str, lang: str) -> list[dict]:
    """One dict per setup of the pair: per set language, n, WER, CER and the texts not in that set's script."""
    setups = PAIRS[lang]
    out = [{"pair": f"{lang}+en", "setup": name} for name, _ in setups]
    for code in (lang, "en"):
        runs = {name: read(work / results / spec.split("/")[0] / f"fleurs-{code}{spec.split('/', 1)[1]}.jsonl")
                for name, specs in setups if (spec := specs.get(code))}
        present = {k: v for k, v in runs.items() if v is not None}
        if not present:
            continue
        ids = [i for i in next(iter(present.values())) if all(i in r for r in present.values())]
        for row, (name, _) in zip(out, setups):
            if name not in present:
                continue
            rows = [present[name][i] for i in ids]
            ew, nw = _errors(rows, code, chars=False)
            ec, nc = _errors(rows, code, chars=True)
            row[code] = {"n": len(rows), "wer": 100 * ew.sum() / nw.sum(), "cer": 100 * ec.sum() / nc.sum(),
                         "other_script": sum(script_class(r["hyp"], code) not in ("own", "mixed", "empty")
                                             for r in rows)}
    for row in out:
        if lang in row and "en" in row:
            row["mean_wer"] = (row[lang]["wer"] + row["en"]["wer"]) / 2
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--json", type=Path)
    ap.add_argument("pairs", nargs="*", default=list(PAIRS))
    args = ap.parse_args()

    rows = [r for lang in args.pairs for r in pair_rows(args.work, args.results, lang)]
    print("| Pair | Setup | Other language: WER (CER), other script | English: WER, other script | Mean WER |")
    print("|---|---|---|---|---|")
    for r in rows:
        lang = r["pair"].split("+")[0]
        a = r.get(lang)
        e = r.get("en")
        cell_a = f"{a['wer']:.1f} ({a['cer']:.1f}), {a['other_script']} of {a['n']}" if a else "–"
        cell_e = f"{e['wer']:.1f}, {e['other_script']} of {e['n']}" if e else "–"
        mean = f"{r['mean_wer']:.1f}" if "mean_wer" in r else "–"
        print(f"| {r['pair']} | {r['setup']} | {cell_a} | {cell_e} | {mean} |")
    if args.json:
        args.json.write_text(json.dumps(rows, indent=1, ensure_ascii=False, default=float) + "\n")


if __name__ == "__main__":
    main()
