"""The #207 report: GigaAM-v4 and GigaAM-Multilingual-v2 against the app's engines, language by language.

    python -m asrbench.report_207 --work .. --results results-207 [--json out.json]

Per FLEURS or VoxPopuli set, every listed run's error rate on the clips all of them decoded (WER with normalise_world;
CER for Georgian, as EngineRatings scores it), and each engine's difference from GigaAM-Multilingual-v2
(hinted) with a 95 % paired bootstrap interval. A run with no file is left out of its set. Runs come
from run_207.sh.
"""
import argparse
import json
from pathlib import Path

from .report_108 import _errors, paired
from .report_175 import read

ML, ML_AUTO, V4 = "gigaam-multilingual-v2-rnnt/", "gigaam-multilingual-v2-rnnt/@auto", "gigaam-v4-rnnt/"
ULTRA, CANARY, NANO = "parakeet-ultra/", "canary-1b-v2/", "cohere-transcribe-2-0-nano-int8/"
TURBO, TURBO_AUTO, OMNI = "whisper-turbo/", "whisper-turbo/@auto@spoken", "omnilingual-300m-ctc-v2/"

NAMES = {ML: "GigaAM-Multilingual-v2, language set", ML_AUTO: "GigaAM-Multilingual-v2, auto", V4: "GigaAM-v4",
         ULTRA: "Parakeet Ultra", CANARY: "Canary 1B v2", NANO: "Cohere Transcribe 2.0 Nano",
         TURBO: "Whisper turbo, language set", TURBO_AUTO: "Whisper turbo, auto-detect", OMNI: "Omnilingual ASR"}

GIGAAM = [ML, ML_AUTO]
EUROPEAN = [ULTRA, CANARY]
CIS = [TURBO_AUTO, OMNI]  # the app offers turbo for these without its hint (WHISPER_TURBO_HINTS)
# set language -> runs, the app's engine(s) for it first after GigaAM. CER for Georgian.
SETS = {
    "ru": GIGAAM + [V4] + EUROPEAN + [TURBO],
    "ro": GIGAAM + EUROPEAN + [TURBO_AUTO],
    "pl": GIGAAM + EUROPEAN + [NANO, TURBO],
    "de": GIGAAM + EUROPEAN + [NANO, TURBO],
    "es": GIGAAM + EUROPEAN + [NANO, TURBO],
    "kk": GIGAAM + CIS, "ky": GIGAAM + [OMNI], "uz": GIGAAM + CIS, "be": GIGAAM + CIS, "tg": GIGAAM + CIS,
    "az": GIGAAM + CIS, "hy": GIGAAM + CIS, "ka": GIGAAM + [OMNI],
}
SETS = {f"fleurs-{lang}": runs for lang, runs in SETS.items()} | {
    # VoxPopuli (#207's vox phase): parliament speech, outside FLEURS.
    "vox-pl": GIGAAM + EUROPEAN + [NANO, TURBO], "vox-ro": GIGAAM + EUROPEAN + [TURBO_AUTO],
    "vox-de": GIGAAM + EUROPEAN + [NANO, TURBO], "vox-es": GIGAAM + EUROPEAN + [NANO, TURBO],
}
CHARS = {"ka"}


def set_rows(work: Path, results: str, set_name: str) -> list[dict]:
    lang = set_name.split("-")[1]
    chars = lang in CHARS
    runs = {spec: read(work / results / spec.split("/")[0] / f"{set_name}{spec.split('/', 1)[1]}.jsonl")
            for spec in SETS[set_name]}
    present = {k: v for k, v in runs.items() if v}
    if ML not in present:
        return []
    ids = [i for i in present[ML] if all(i in r for r in present.values())]
    base = [present[ML][i] for i in ids]
    out = []
    for spec, run in present.items():
        rows = [run[i] for i in ids]
        e, n = _errors(rows, lang, chars)
        row = {"set": set_name, "run": spec, "engine": NAMES[spec], "n": len(rows),
               "metric": "CER" if chars else "WER", "error": 100 * e.sum() / n.sum(),
               "empty": sum(not r["hyp"].strip() for r in rows)}
        if spec != ML:
            d, lo, hi = paired(base, rows, lang, chars)
            row["vs_ml"] = {"diff": d, "lo": lo, "hi": hi}
        out.append(row)
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-207")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    table = [r for name in SETS for r in set_rows(args.work, args.results, name)]
    print("| Set | Engine | n | Error % | This − GigaAM-ML-v2 set (points, 95 %) | Empty |")
    print("|---|---|---:|---:|---|---:|")
    for r in table:
        vs = r.get("vs_ml")
        cell = f"{vs['diff']:+.1f} [{vs['lo']:+.1f}, {vs['hi']:+.1f}]" if vs else "—"
        print(f"| {r['set']} ({r['metric']}) | {r['engine']} | {r['n']} | {r['error']:.1f} | {cell} | {r['empty']} |")
    if args.json:
        args.json.write_text(json.dumps(table, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    main()
