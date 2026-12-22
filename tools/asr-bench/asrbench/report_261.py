"""#261: every EngineQuality.SCORES cell measured again in one run (run_261.sh), old against new.

    python -m asrbench.report_181 --work .. --results results-261 --probe $PROBE \\
        --engines whisper-turbo,nemotron-3-5-streaming-1120ms,qwen3-asr-0-6b,kulak-tdt fleurs-tr-400
    python -m asrbench.report_261 --work .. --results results-261 --ratings <repo>/app/src/main/java/app/marmalade/stt/install/EngineRatings.kt [--json OUT]

Reads the SCORES table from EngineRatings.kt, finds each cell's run in the results and scores it the one way its
language is scored (the rows before #261 came from runs months apart, each scored its own way, #251):

- **English:** Whisper's English normaliser (score.normalise), the mean of the four sets.
- **es de fr and the other European languages:** Whisper's basic normaliser, WER.
  Both keep the words inside ( ) and [ ] since #261 (score.KEEP_BRACKETS); `--drop-brackets` scores as before.
- **ja zh ko:** CER as cer.py (CJK, by the paired.py rule).
- **hi ar vi nb:** score.normalise_world, WER.
- **ru, tr and GigaAM's and Omnilingual's WER languages (kk ky uz be tg az hy sw):** normalise_world WER, as
  #207 and #180 scored them; Turkish on the app's cleanup with "Write numbers as digits" on (report_181's
  `@itn` files) over FLEURS-tr's 400 clips, apostrophes split as FLEURS writes them, as #245 scored it.
- **The other `characters` languages (Omnilingual's scripts, Georgian, Marathi):** normalise_world CER without
  spaces (report_108._errors), as #175, #180 and #207 scored them.

Each Final first becomes the text the app shows: word-final Greek `<unk>` as ς for the engines that read it so
(Parakeet Ultra, Canary 1B v2), Qwen3's and Canary's leaked special tokens cut (strip_special_tokens; since #305, #261's
own numbers count the text Qwen3 made up after its end token), `<unk>` stripped as TextPipeline does (report_105.app_text), Phantoms.cutLoops
(loops.cut_loops); then Omnilingual ASR's texts get the app's Indic script fold (indic.fold). Whisper turbo
runs on auto-detect with the spoken language's budget (`@auto@spoken`) where the app offers it without a hint.

New rows (NEW_ROWS, Max 2026-12-20): Qwen3-ASR and Whisper turbo on FLEURS in yue th id fil fa ms mk, each with a
verdict on Qwen3 against turbo: Cantonese by cer.py's CER, as Chinese (Traditional folded to Simplified; the share
of clips written in Simplified is printed apart), Thai by normalise_world CER without spaces, the rest by
normalise_world WER.

Prints the old-vs-new table per language (with the 95 % bootstrap half-width of each set), every quality marker
that changes for a language the engine is offered for (EngineQuality.stars, ported), Parakeet Ultra minus Canary
1B v2 paired per language (the rule behind EngineRecommender.CANARY_1B_V2_RECOMMENDED), and the new SCORES lines.
"""
import argparse
import json
import re
from pathlib import Path

import numpy as np

from . import cer, score
from .indic import fold
from .loops import cut_loops
from .paired import per_utterance_errors
from .partials import strip_special_tokens
from .report_105 import app_text
from .report_108 import _errors
from .score import _chunk_errors

OMNI = "omnilingual-300m-ctc-v2"
TURBO = "whisper-turbo"
SIGMA = {"parakeet-ultra", "canary-1b-v2"}
# TextPipeline.SPECIAL_TOKEN_RECOGNIZERS: Qwen3's and Canary's special tokens can leak into the text (#57, #105).
SPECIAL_TOKENS = {"qwen3-asr-0-6b", "canary-180m-flash", "canary-1b-v2"}
TURBO_AUTO = {"ta", "hy", "sw", "kk", "uz", "be", "tg", "az", "yue", "th", "fil", "fa", "ms", "mk"}
CJK = {"ja", "zh", "ko"}
WORLD_WER = {"ru", "tr", "kk", "ky", "uz", "be", "tg", "az", "hy", "sw", "id", "fil", "fa", "ms", "mk"}
QWEN = "qwen3-asr-0-6b"
# New rows (Max, 2026-12-20): Qwen3-ASR against Whisper turbo in languages where turbo was the only measured engine;
# Cantonese and Thai by CER (no spaces between words), the rest by normalise_world WER. Language -> characters.
NEW_ROWS = {"yue": True, "th": True, "id": False, "fil": False, "fa": False, "ms": False, "mk": False}

# EngineRatings.kt's private consts -> engine ids (SttEngineCatalog; the harness uses the same ids).
CONSTS = {
    "TURBO": TURBO, "CANARY": "canary-180m-flash", "CANARY_1B": "canary-1b-v2", "P110M": "parakeet-tdt-110m-en",
    "GRANITE": "granite-speech-5-470m", "ULTRA": "parakeet-ultra", "NEMOTRON": "nemotron-3-5-streaming-1120ms",
    "QWEN3": "qwen3-asr-0-6b", "PARAKEET_JA": "parakeet-ja", "OMNI": OMNI, "NANO": "cohere-transcribe-2-nano",
    "GIGAAM_V4": "gigaam-v4-rnnt", "GIGAAM_ML": "gigaam-multilingual-v2-rnnt",
    "XASR": "xasr-zh-en-int8-streaming-960ms", "KULAK": "kulak-tdt",
}
SHORT = {v: k for k, v in CONSTS.items()}

EU25 = set("bg hr cs da nl en et fi fr de el hu it lv lt mt pl pt ro sk sl es sv ru uk".split())
NANO_LANGS = set("ar de el en es fr it ja ko nl pl pt vi zh".split())
QWEN3_LANGS = set("zh en yue ar de fr es pt id it ko ru th vi ja tr hi ms nl sv da fi pl cs fil fa el ro hu mk".split())
# EngineLanguages.of per engine, for the languages SCORES rates (turbo is offered in all of its rated ones).
OFFERED = {
    "parakeet-ultra": EU25, "canary-1b-v2": EU25, "canary-180m-flash": {"en", "es", "de", "fr"},
    "nemotron-3-5-streaming-1120ms": {"hi", "ar", "vi"}, "qwen3-asr-0-6b": QWEN3_LANGS,
    OMNI: set("ta te kn gu ml ne pa as sd am ka my km".split()), "gigaam-v4-rnnt": {"ru"},
    "gigaam-multilingual-v2-rnnt": set("kk ky uz be tg az hy ka ru".split()), "xasr-zh-en-int8-streaming-960ms": {"zh"},
    "parakeet-tdt-110m-en": {"en"}, "granite-speech-5-470m": {"en"}, "parakeet-ja": {"ja"},
    "cohere-transcribe-2-nano": NANO_LANGS, "kulak-tdt": {"tr"},
}
EN_SETS = {"LibriSpeech clean": "ls-clean", "LibriSpeech other": "ls-other", "FLEURS": "fleurs-en", "AMI": "ami-ihm"}


def set_id(lang: str, name: str) -> str:
    if lang == "en":
        return EN_SETS[name]
    return {"AISHELL-1": "aishell1", "Zeroth-Korean": "zeroth-ko", "SVQ": f"svq-{lang}"}.get(
        name, "fleurs-tr-400" if lang == "tr" else f"fleurs-{lang}")


# ---- EngineRatings.kt's SCORES, read back ----------------------------------------------------------------------

_NUM = r"-?\d+(?:\.\d+)?"


def parse_scores(kotlin: str) -> dict[str, dict]:
    """lang -> {"sets": [...], "characters": bool, "scores": {engine id: [errors]}} as SCORES holds them."""
    body = kotlin[kotlin.index("val SCORES: Map<String, LanguageScores> = mapOf("):]
    body = body[:body.index("\n    )\n")]
    body = re.sub(r"//[^\n]*", "", body)
    out = {}
    for m in re.finditer(r'"([a-z]+)" to (fleurs\(|fleursSvq\(|LanguageScores\()', body):
        lang, kind = m.group(1), m.group(2)
        depth, i = 1, m.end()
        while depth:
            depth += {"(": 1, ")": -1}.get(body[i], 0)
            i += 1
        args = body[m.end():i - 1]
        if kind == "fleurs(":
            chars = args.strip().startswith("true")
            scores = {CONSTS[k]: [float(v)] for k, v in re.findall(rf"([A-Z_0-9]+) to ({_NUM})", args)}
            out[lang] = {"sets": ["FLEURS"], "characters": chars, "scores": scores}
        elif kind == "fleursSvq(":
            pairs = {k: (float(a), float(b)) for k, a, b in re.findall(rf"(omni|turbo) = ({_NUM}) to ({_NUM})", args)}
            out[lang] = {"sets": ["FLEURS", "SVQ"], "characters": True,
                         "scores": {OMNI: list(pairs["omni"]), TURBO: list(pairs["turbo"])}}
        else:
            sets = re.findall(r'"([^"]+)"', args[:args.index(")")])
            chars = "characters = true" in args
            scores = {CONSTS[k]: [float(x) for x in re.findall(_NUM, v)]
                      for k, v in re.findall(r"([A-Z_0-9]+) to listOf\(([^)]*)\)", args)}
            out[lang] = {"sets": sets, "characters": chars, "scores": scores}
    return out


# ---- EngineQuality's markers, ported ---------------------------------------------------------------------------

def scale(lang: str, chars: bool, e: float) -> int:
    if lang == "en":
        bars = (7.0, 8.0, 9.5, 11.0)
    elif chars:
        bars = (4.0, 7.0, 10.0, 15.0)
    else:
        bars = (5.0, 8.0, 11.0, 15.0)
    return 5 - sum(e > b for b in bars)


def near_best(e: float, best: float) -> bool:
    return e <= max(best + 2.0, best * 1.2)


def stars(table: dict, lang: str, engine: str) -> int:
    t = table[lang]
    errors = {k: float(np.mean(v)) for k, v in t["scores"].items()}
    e, best = errors[engine], min(errors.values())
    s = scale(lang, t["characters"], e)
    return max(s, 3) if near_best(e, best) else s


# ---- scoring the run -------------------------------------------------------------------------------------------

def shown(row: dict, engine: str, lang: str) -> str:
    """The text the app shows for this clip (see the module docstring)."""
    finals = row.get("finals") or [row["hyp"]]
    if engine in SPECIAL_TOKENS:
        finals = [strip_special_tokens(f) for f in finals]
    text = " ".join(t for t in (cut_loops(app_text(f, sigma=engine in SIGMA)) for f in finals) if t)
    return fold(text, lang) if engine == OMNI else text


def run_file(results: Path, engine: str, set_name: str) -> Path:
    lang = set_name.split("-")[1] if set_name.startswith(("fleurs-", "svq-")) else ""
    tag = "@itn" if set_name == "fleurs-tr-400" else "@auto@spoken" if engine == TURBO and lang in TURBO_AUTO else ""
    return results / engine / f"{set_name}{tag}.jsonl"


def as_shown(rows: list[dict], engine: str, lang: str) -> list[dict]:
    return [dict(r, hyp=r["hyp"] if r.get("tag") == "@itn" else shown(r, engine, lang)) for r in rows]


def clip_errors(texts: list[dict], lang: str, chars: bool) -> tuple[np.ndarray, np.ndarray]:
    """(errors, reference length) per clip, by the language's one scorer (the module docstring)."""
    if lang == "yue":  # cer.py, as Chinese: Traditional folded to Simplified (the script is counted apart)
        refs, hyps = ([cer.normalise(t[k], lang) for t in texts] for k in ("ref", "hyp"))
        out = cer._align(refs, hyps)
        return (np.array([sum(map(_chunk_errors, a)) for a in out.alignments], float),
                np.array([len(r) for r in refs], float))
    if lang not in CJK and (chars or lang in WORLD_WER):
        return _errors(texts, lang, chars)
    return per_utterance_errors(texts, lang)


def simplified_share(rows: list[dict]) -> float:
    """Percent of clips whose text has no Traditional-only character where the reference has one: Cantonese
    written in Simplified characters, which cer.py's fold doesn't count."""
    t2s = cer._t2s()
    refs = [r for r in rows if t2s.convert(r["ref"]) != r["ref"]]
    return 100 * sum(t2s.convert(r["hyp"]) == r["hyp"] for r in refs) / max(len(refs), 1)


def score_set(rows: list[dict], engine: str, lang: str, chars: bool) -> dict:
    texts = as_shown(rows, engine, lang)
    e, n = clip_errors(texts, lang, chars)
    rng = np.random.default_rng(14)
    boot = [e[s].sum() / n[s].sum() for s in (rng.integers(0, len(n), len(n)) for _ in range(1000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return {"n": len(rows), "error": 100 * e.sum() / n.sum(), "ci95": 100 * (hi - lo) / 2,
            "changed_by_app_text": sum(a["hyp"] != b["hyp"] for a, b in zip(rows, texts)),
            "empty": sum(not t["hyp"].strip() for t in texts)}


def read_rows(f: Path, tag: str = "") -> list[dict] | None:
    if not f.exists():
        return None
    return [dict(json.loads(x), tag=tag) for x in f.read_text().splitlines() if x.strip()]


def manifest_size(work: Path, set_name: str) -> int | None:
    m = work / "data" / set_name / "manifest.jsonl"
    return sum(1 for x in m.read_text().splitlines() if x.strip()) if m.exists() else None


def rescore(work: Path, results: Path, old: dict, extra: dict[str, list[str]]) -> tuple[dict, list[str]]:
    """The new table (old's shape; `extra` adds engines per language) and the problems found."""
    new, problems = {}, []
    for lang, t in old.items():
        engines = list(t["scores"]) + [e for e in extra.get(lang, []) if e not in t["scores"]]
        cells = {}
        for engine in engines:
            per_set = []
            for name in t["sets"]:
                s = set_id(lang, name)
                f = run_file(results, engine, s)
                rows = read_rows(f, "@itn" if f.stem.endswith("@itn") else "")
                if rows is None:
                    problems.append(f"missing {f.relative_to(results)}")
                    per_set = None
                    break
                want = manifest_size(work, s)
                if want is not None and len(rows) != want:
                    problems.append(f"{f.relative_to(results)}: {len(rows)} of {want} clips")
                per_set.append(score_set(rows, engine, lang, t["characters"]) | {"set": s})
            if per_set:
                cells[engine] = per_set
        new[lang] = {"sets": t["sets"], "characters": t["characters"],
                     "scores": {e: [round(float(c["error"]), 1) for c in v] for e, v in cells.items()}, "detail": cells}
    return new, problems


# EngineRecommender.CANARY_1B_V2_RECOMMENDED's rule (#112, #251): Canary 1B v2 where it is clearly more accurate
# than Parakeet Ultra on FLEURS, the paired 95 % interval clear of 0.
CANARY_PAIR = ("parakeet-ultra", "canary-1b-v2")


def paired_diff(results: Path, a: str, b: str, set_name: str, lang: str, chars: bool) -> dict | None:
    """a's error minus b's in points on the clips both decoded, with a 95 % paired bootstrap (2000, seed 14)."""
    ra, rb = (read_rows(run_file(results, e, set_name)) for e in (a, b))
    if not ra or not rb:
        return None
    by_b = {r["id"]: r for r in rb}
    ids = [r["id"] for r in ra if r["id"] in by_b]
    by_a = {r["id"]: r for r in ra}
    ea, n = clip_errors(as_shown([by_a[i] for i in ids], a, lang), lang, chars)
    eb, _ = clip_errors(as_shown([by_b[i] for i in ids], b, lang), lang, chars)
    rng = np.random.default_rng(14)
    boot = [(ea[s].sum() - eb[s].sum()) / n[s].sum() * 100 for s in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return {"set": set_name, "n": len(ids), "diff": 100 * (ea.sum() - eb.sum()) / n.sum(), "lo": lo, "hi": hi}


def qwen3_verdicts(results: Path, new: dict) -> list[dict]:
    """Per new row: Qwen3 at least as good as turbo (clearly fewer errors), about the same (inside the margin,
    EngineQuality.nearBest, or an interval across 0), or worse (outside the margin and the interval above 0)."""
    out = []
    for lang, chars in NEW_ROWS.items():
        s = new.get(lang, {}).get("scores", {})
        if QWEN not in s or TURBO not in s:
            continue
        d = paired_diff(results, QWEN, TURBO, set_id(lang, "FLEURS"), lang, chars)
        if d is None:  # one of the two isn't decoded yet
            continue
        q, t = s[QWEN][0], s[TURBO][0]
        verdict = ("better" if d["hi"] < 0 else "about the same" if near_best(q, t) or d["lo"] <= 0 else "worse")
        row = {"lang": lang, "metric": "CER" if chars else "WER", "qwen3": q, "turbo": t, **d, "verdict": verdict}
        if lang == "yue":
            row["simplified_pct"] = {e: simplified_share(read_rows(run_file(results, e, "fleurs-yue")))
                                     for e in (QWEN, TURBO)}
        out.append(row)
    return out


def canary_pairs(results: Path, old: dict) -> list[dict]:
    out = []
    for lang, t in old.items():
        if lang != "en" and all(e in t["scores"] for e in CANARY_PAIR):
            d = paired_diff(results, *CANARY_PAIR, set_id(lang, "FLEURS"), lang, t["characters"])
            if d:
                out.append({"lang": lang, **d, "clear": d["lo"] > 0})
    return out


def fmt_errors(v: list[float] | None) -> str:
    return "–" if v is None else " / ".join(f"{x:.1f}" for x in v)


def report(old: dict, new: dict) -> tuple[list[str], list[dict]]:
    lines = ["| Language | Engine | Sets | Old | New | Δ mean | ± (95 %) | Old ★ | New ★ | Offered |",
             "|---|---|---|---|---|---:|---|---:|---:|---|"]
    flips = []
    for lang, t in new.items():
        for engine in t["scores"]:
            o = old[lang]["scores"].get(engine)
            n = t["scores"][engine]
            offered = lang in OFFERED.get(engine, set()) or engine == TURBO
            so = stars(old, lang, engine) if o else None
            sn = stars(new, lang, engine)
            if offered and so is not None and so != sn:
                flips.append({"lang": lang, "engine": engine, "old": so, "new": sn,
                              "old_error": float(np.mean(o)), "new_error": float(np.mean(n))})
            d = f"{np.mean(n) - np.mean(o):+.1f}" if o else "new"
            ci = " / ".join(f"{c['ci95']:.1f}" for c in t["detail"][engine])
            lines.append(f"| {lang} | {SHORT.get(engine, engine)} | {' + '.join(t['sets'])} | {fmt_errors(o)} | "
                         f"{fmt_errors(n)} | {d} | {ci} | {so or '–'} | {sn} | {'yes' if offered else 'no'} |")
    return lines, flips


def kotlin_lines(new: dict) -> list[str]:
    out = []
    for lang, t in new.items():
        s = t["scores"]
        if t["sets"] == ["FLEURS"]:
            cells = ", ".join(f"{SHORT[e]} to {v[0]}" for e, v in s.items())
            out.append(f'"{lang}" to fleurs({str(t["characters"]).lower()}, {cells}),')
        else:
            cells = ", ".join(f"{SHORT[e]} to listOf({', '.join(map(str, v))})" for e, v in s.items())
            out.append(f'"{lang}" to {t["sets"]} chars={t["characters"]}: {cells}')
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-261")
    ap.add_argument("--ratings", type=Path, required=True, help="EngineRatings.kt")
    ap.add_argument("--extra", default="", help="lang:engine,... cells to add (kulak: tr:kulak-tdt)")
    ap.add_argument("--drop-brackets", action="store_true",
                    help="score as before #261: Whisper's normalisers drop the words inside ( ) and [ ]")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    score.KEEP_BRACKETS = not args.drop_brackets
    old = parse_scores(args.ratings.read_text())
    extra: dict[str, list[str]] = {lang: [QWEN, TURBO] for lang in NEW_ROWS if lang not in old}
    old |= {lang: {"sets": ["FLEURS"], "characters": chars, "scores": {}} for lang, chars in NEW_ROWS.items()
            if lang not in old}
    for spec in filter(None, args.extra.split(",")):
        lang, engine = spec.split(":")
        extra.setdefault(lang, []).append(engine)
    new, problems = rescore(args.work, args.work / args.results, old, extra)
    lines, flips = report(old, new)
    print("\n".join(lines))
    print("\n## Markers that change (offered languages)\n")
    for f in flips:
        print(f"- {f['lang']} {SHORT.get(f['engine'], f['engine'])}: {f['old']} → {f['new']} "
              f"({f['old_error']:.1f} → {f['new_error']:.1f})")
    print("\n## New SCORES cells\n")
    print("\n".join(kotlin_lines(new)))
    verdicts = qwen3_verdicts(args.work / args.results, new)
    print("\n## Qwen3-ASR against Whisper turbo, new rows (Qwen3 minus turbo, paired)\n")
    for v in verdicts:
        print(f"- {v['lang']} ({v['metric']}): Qwen3 {v['qwen3']:.1f}, turbo {v['turbo']:.1f}; {v['diff']:+.1f} "
              f"({v['lo']:+.1f} … {v['hi']:+.1f}): {v['verdict']}"
              + (f"; clips in Simplified characters: Qwen3 {v['simplified_pct'][QWEN]:.0f} %, turbo "
                 f"{v['simplified_pct'][TURBO]:.0f} %" if "simplified_pct" in v else ""))
    pairs = canary_pairs(args.work / args.results, old)
    print("\n## Parakeet Ultra minus Canary 1B v2, paired (CANARY_1B_V2_RECOMMENDED: clear where the interval > 0)\n")
    for p in pairs:
        print(f"- {p['lang']}: {p['diff']:+.2f} ({p['lo']:+.2f} … {p['hi']:+.2f}){' clear' if p['clear'] else ''}")
    if problems:
        print("\n## Problems\n")
        print("\n".join(f"- {p}" for p in problems))
    if args.json:
        args.json.write_text(json.dumps({"old": old, "new": new, "flips": flips, "canary_pairs": pairs, "qwen3_verdicts": verdicts,
                                         "problems": problems},
                                        indent=1, ensure_ascii=False, default=lambda o: o.item()))  # numpy scalars


if __name__ == "__main__":
    main()
