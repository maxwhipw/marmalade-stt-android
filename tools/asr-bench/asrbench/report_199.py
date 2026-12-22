"""The #199 report: Cohere Transcribe 2.0 (2B) and 2.0 Nano (450M) on the harness, every table from the files.

    python -m asrbench.report_199 --work .. --results results-199 [--bark results-107] \\
        [--ts Nano=ts-nano.json,2B=ts-2b.json] > tables.md

Runs come from run_199.sh (phases ladder, gguf, auto, today, disfl) and word times from
tools/cohere2/timestamp_survival.py. All error rates are the harness's (`paired.compare`: `score.normalise`,
WER; CER for ja/zh/ko) over the clips both runs decoded, differences with a 95 % paired bootstrap (2000
resamples over clips, seed 14); `*` marks an interval clear of 0.

Tables:
1. The quant ladder per model: fp32 ONNX, then each 8-/4-bit ONNX file and each transcribe.cpp GGUF against it.
2. Per quantised engine: sets where it is clearly worse or better than fp32, texts changed, runaways
   (`paired.compare`'s), and decodes transcribe.cpp stopped early (`loops_stopped`).
3. Auto-detect (`<|unklang|>`) against the language set, per model and quant, with the texts in another
   language (`wrong_language`).
4. Today's recommended engine per language against each model's chosen quant (`--pick-2b`, `--pick-nano`).
5. The model card's FLEURS numbers beside ours.
6. Disfluencies: DisfluencySpeech (reference A, every word; C, cleaned) and AMI, verbatim and clean mode.
7. Word timestamps through the 8- and 4-bit alignment encoders, against PyTorch fp32.

`wrong_language` (a heuristic): a text is in another language when its letters are mostly in another script
(`report_108.script_class`), when a Japanese set's text of 5+ letters has no kana (read as Chinese) or a
Chinese set's text is more than a tenth kana, or, for the Latin-script languages, when another language's
common words (`STOPWORDS`) outnumber the set language's by 2 or more. Empty texts don't count.
"""
import argparse
import json
from pathlib import Path

import numpy as np

from .disfluency import APP_FILLERS, annotated_words, edits, words
from .disfluency import align as align_annotated
from .partials import _script
from .paired import compare, per_utterance_errors
from .report_108 import script_class
from .run import read_jsonl

MODELS = {"2B": "cohere-transcribe-2-0", "Nano": "cohere-transcribe-2-0-nano"}
QUANTS = {"int8": "ONNX 8-bit", "int4": "ONNX 4-bit", "gguf-q8_0": "GGUF Q8_0", "gguf-q4_k_m": "GGUF Q4_K_M"}
FLEURS = ["en", "es", "fr", "de", "it", "pt", "nl", "pl", "el", "ar", "ja", "ko", "vi", "zh"]
SETS = [f"fleurs-{x}" for x in FLEURS] + ["ls-clean", "ls-other"]
CJK = {"ja", "zh", "ko"}

# EngineRecommender's pick on a phone every engine fits (app/src/test/resources/recommender-snapshot.txt, rules
# 7+qwen3); parakeet-ja-ctc is the harness id of parakeet-ja's files. Ultra is also the nl/el pick on phones too
# small for Canary 1B v2.
TODAY = {"en": "parakeet-ultra", "es": "parakeet-ultra", "fr": "parakeet-ultra", "de": "parakeet-ultra",
         "it": "parakeet-ultra", "pt": "parakeet-ultra", "pl": "parakeet-ultra", "nl": "canary-1b-v2",
         "el": "canary-1b-v2", "ar": "nemotron-3-5-streaming-1120ms", "vi": "nemotron-3-5-streaming-1120ms",
         "ja": "parakeet-ja-ctc", "zh": "qwen3-asr-0-6b", "ko": "qwen3-asr-0-6b"}
# Today's rows not decoded by run_199.sh: Canary 1B v2's shipped v14 files aren't on the bench host, so #117's
# run of them (results-117, tag @kvq4: the 4-bit encoder through cross_kv.py, the v14 files) stands in. Its
# harness defaults are today's: Parakeet Ultra's 450 texts on fleurs-nl/-el/-de and ls-other from #114's run of
# the same day (@q4b32i, the shipped encoder) are identical to run_199.sh's.
REUSED = {"canary-1b-v2": ("results-117", "@kvq4")}
TODAY_NAMES = {"parakeet-ultra": "Parakeet Ultra", "canary-1b-v2": "Canary 1B v2",
               "nemotron-3-5-streaming-1120ms": "Nemotron 3.5 1120 ms", "parakeet-ja-ctc": "Parakeet ja",
               "qwen3-asr-0-6b": "Qwen3-ASR 0.6B"}

# The model card's per-language FLEURS table (CohereLabs/cohere-transcribe-2.0 README at 48365bd7, "Per-language
# WER / CER on FLEURS"): Cohere's own runs, the whole test split, language auto-detected, verbatim, scored after
# Cohere's normaliser. CER for ja, ko, zh. None: not on the card.
CARD = {
    "2B": dict(zip(FLEURS, [2.98, 2.06, 2.73, 2.45, 1.21, 2.57, 3.48, 2.72, 4.05, 3.23, 2.28, 2.28, 3.05, 6.84])),
    "Nano": dict(zip(FLEURS, [3.95, 2.68, 4.31, 3.68, 1.73, 3.55, 4.80, 5.44, 7.38, 4.35, 4.17, 2.67, 5.54, 8.83])),
    "parakeet-ultra": dict(zip(FLEURS[:9], [4.18, 2.79, 4.34, 4.35, 2.12, 3.84, 6.57, 5.93, 31.69])),
    "qwen3-asr-0-6b": dict(zip(FLEURS, [4.11, 4.35, 6.97, 6.43, 4.98, 5.91, 13.98, 24.44, 48.13, 17.99, 8.50, 3.28,
                                        8.68, 7.73])),
}
CARD_AVG = {"2B": 2.99, "Nano": 4.51}

# Frequent words that tell the Latin-script languages apart (overlaps are fine: the counts are compared).
STOPWORDS = {
    "en": ("the and of to is in that it was for with as are this by be from have which they were has but not "
           "their his on at").split(),
    "es": ("el la los las y que del en un una por con es para se como más su al lo pero muy este esta sus "
           "también").split(),
    "fr": ("le la les et des du un une est que qui dans pour sur pas au avec ce il ils sont ont mais aux cette "
           "leur été").split(),
    "de": ("der die das und ist nicht ein eine zu den von mit sich des auf für dem im auch wird werden sind oder "
           "aber dass wurde").split(),
    "it": ("il di che è la le del della un una per con non sono gli nel alla anche si al sua suo come e dei "
           "nella questo ha molto ma più").split(),
    "pt": ("o a os as de do da dos das e que em um uma para com não no na é mais seu sua ao pelo pela também "
           "foi").split(),
    "nl": "de het een en van is dat in op te zijn met voor niet die er ook aan wordt worden maar wel bij naar".split(),
    "pl": "i w na z się nie to jest że do o jak ale od po przez są jego który oraz był była także tym tego ich".split(),
    "vi": "và của là các những được trong có không một cho với người này đã khi cũng đến về từ".split(),
}
SCRIPT = {"el": "GREEK", "ar": "ARABIC", "ko": "HANGUL", "ja": "CJK", "zh": "CJK"}
# The app's filler words (TextProcConfig.DEFAULT_FILLER_WORDS) plus the hums AMI writes.
FILLERS = APP_FILLERS | {"mm", "mmm", "mhm"}


def wrong_language(text: str, lang: str) -> bool:
    letters = [c for c in text if c.isalpha()]
    if not letters:
        return False
    kana = sum(_script(c) == "CJK" and "぀" <= c <= "ヿ" for c in letters)
    if lang in SCRIPT:
        main = max(set(map(_script, letters)), key=[_script(c) for c in letters].count)
        if main != SCRIPT[lang]:
            return True
        if lang == "ja":
            return len(letters) >= 5 and kana == 0
        if lang == "zh":
            return kana > 0.1 * len(letters)
        return False
    if script_class(text, "en") != "own":
        return True
    toks = words(text)
    counts = {k: sum(t in set(v) for t in toks) for k, v in STOPWORDS.items()}
    best = max(counts, key=counts.get)
    return best != lang and counts[best] >= counts[lang] + 2


def read(work: Path, results: str, engine: str, set_name: str, tag: str = "") -> list[dict] | None:
    rows = read_jsonl(work / results / engine / f"{set_name}{tag}.jsonl")
    return rows or None


def read_today(work: Path, results: str, engine: str, set_name: str) -> list[dict] | None:
    if engine in REUSED:
        return read(work, REUSED[engine][0], engine, set_name, REUSED[engine][1])
    return read(work, results, engine, set_name)


def error_rate(rows: list[dict]) -> float:
    e, n = per_utterance_errors(rows, rows[0]["lang"])
    return 100 * e.sum() / n.sum()


def sig(c: dict) -> str:
    return "*" if c["lo"] > 0 or c["hi"] < 0 else ""


def diff_cell(c: dict | None) -> str:
    if c is None:
        return "–"
    return f"{c['diff']:+.2f}{sig(c)} ({c['lo']:+.2f} … {c['hi']:+.2f})"


def unit(set_name: str) -> str:
    return " (CER)" if set_name.split("-")[-1] in CJK and set_name.startswith("fleurs") else ""


def ladder(work: Path, results: str, model: str) -> list[str]:
    base_id = MODELS[model]
    out = [f"| Set | n | fp32 | {' | '.join(QUANTS.values())} |", "|---|---|---|" + "---|" * len(QUANTS)]
    means: dict[str, list] = {q: [] for q in QUANTS}
    base_rates = []
    for s in SETS:
        base = read(work, results, f"{base_id}-fp32", s)
        if base is None:
            continue
        base_rates.append(error_rate(base))
        cells = []
        for q in QUANTS:
            var = read(work, results, f"{base_id}-{q}", s)
            c = compare(base, var) if var else None
            cells.append(diff_cell(c))
            if c:
                means[q].append(c["diff"])
        out.append(f"| {s}{unit(s)} | {len(base)} | {base_rates[-1]:.2f} | {' | '.join(cells)} |")
    if base_rates:
        mean_cells = [f"{np.mean(v):+.2f}" if len(v) == len(base_rates) else "–" for v in means.values()]
        out.append(f"| mean of the sets | | {np.mean(base_rates):.2f} | {' | '.join(mean_cells)} |")
    return out


def ladder_detail(work: Path, results: str) -> list[str]:
    out = ["| Engine | Sets | Clearly worse | Clearly better | Texts changed | Runaways (fp32 → quant) "
           "| Decodes stopped early |", "|---|---|---|---|---|---|---|"]
    for model, base_id in MODELS.items():
        for q, label in QUANTS.items():
            worse, better, changed, run_b, run_v, stops, sets, clips = [], [], 0, 0, 0, 0, 0, 0
            for s in SETS:
                base = read(work, results, f"{base_id}-fp32", s)
                var = read(work, results, f"{base_id}-{q}", s)
                if not (base and var):
                    continue
                c = compare(base, var)
                sets, clips = sets + 1, clips + c["n"]
                (worse if c["lo"] > 0 else better if c["hi"] < 0 else []).append(s.replace("fleurs-", ""))
                changed += c["changed"]
                run_b, run_v = run_b + c["runaways"][0], run_v + c["runaways"][1]
                stops += sum(r.get("loops_stopped", 0) for r in var)
            if sets:
                out.append(f"| {model} {label} | {sets} | {', '.join(worse) or '–'} | {', '.join(better) or '–'} | "
                           f"{changed} of {clips} | {run_b} → {run_v} | {stops if q.startswith('gguf') else '–'} |")
    return out


def auto_table(work: Path, results: str, model: str) -> list[str]:
    base_id = MODELS[model]
    qs = ["fp32", "int8", "int4"]
    head = " | ".join(f"{q}: auto − set (95 %) | {q}: other language" for q in qs)
    out = [f"| Set | n | fp32 set | fp32 auto | {head} |", "|---|---|---|---|" + "---|---|" * len(qs)]
    totals = {q: [0, 0, 0] for q in qs}  # wrong on auto, wrong when set, clips
    for s in SETS[:len(FLEURS)]:
        lang = s.split("-")[1]
        cells, n, rates = [], None, None
        for q in qs:
            hinted = read(work, results, f"{base_id}-{q}", s)
            auto = read(work, results, f"{base_id}-{q}", s, "@auto")
            if not (hinted and auto):
                cells += ["–", "–"]
                continue
            c = compare(hinted, auto)
            ids = {r["id"] for r in hinted} & {r["id"] for r in auto}
            wa = sum(wrong_language(r["hyp"], lang) for r in auto if r["id"] in ids)
            wh = sum(wrong_language(r["hyp"], lang) for r in hinted if r["id"] in ids)
            t = totals[q]
            t[0], t[1], t[2] = t[0] + wa, t[1] + wh, t[2] + len(ids)
            cells += [diff_cell(c), str(wa)]
            if q == "fp32":
                n, rates = c["n"], (c["base"], c["var"])
        if n is not None:
            out.append(f"| {s}{unit(s)} | {n} | {rates[0]:.2f} | {rates[1]:.2f} | {' | '.join(cells)} |")
    tot = " | ".join(f" | {t[0]} of {t[2]} (set: {t[1]})" for t in totals.values())
    out.append(f"| all | | | | {tot.strip()} |")
    return out


def today_table(work: Path, results: str, picks: dict[str, str]) -> list[str]:
    head = " | ".join(f"{m} {QUANTS.get(q, q)} | {m} − today (95 %)" for m, q in picks.items())
    out = [f"| Set | Today's engine | n | Today | {head} |", "|---|---|---|---|" + "---|---|" * len(picks)]
    for s in SETS:
        lang = "en" if s.startswith("ls-") else s.split("-")[1]
        engine = TODAY[lang]
        base = read_today(work, results, engine, s)
        if base is None:
            continue
        cells, n = [], len(base)
        for model, q in picks.items():
            var = read(work, results, f"{MODELS[model]}-{q}", s)
            if not var:
                cells += ["–", "–"]
                continue
            c = compare(base, var)
            n = c["n"]
            cells += [f"{c['var']:.2f}", diff_cell(c)]
        out.append(f"| {s}{unit(s)} | {TODAY_NAMES[engine]} | {n} | {error_rate(base):.2f} | {' | '.join(cells)} |")
    if any(read(work, results, "parakeet-ultra", f"fleurs-{x}") for x in ("nl", "el")):
        out.append("")
        out.append("Parakeet Ultra on Dutch and Greek (the pick on phones too small for Canary 1B v2):")
        out.append("")
        out.append(f"| Set | n | Ultra | {head} |")
        out.append("|---|---|---|" + "---|---|" * len(picks))
        for s in ("fleurs-nl", "fleurs-el"):
            base = read(work, results, "parakeet-ultra", s)
            if base is None:
                continue
            cells = []
            for model, q in picks.items():
                var = read(work, results, f"{MODELS[model]}-{q}", s)
                c = compare(base, var) if var else None
                cells += [f"{c['var']:.2f}" if c else "–", diff_cell(c)]
            out.append(f"| {s} | {len(base)} | {error_rate(base):.2f} | {' | '.join(cells)} |")
    return out


def card_table(work: Path, results: str) -> list[str]:
    out = ["| Language | 2B card | 2B ours, set | 2B ours, auto | Nano card | Nano ours, set | Nano ours, auto "
           "| Today's engine | its card | ours |", "|---|---|---|---|---|---|---|---|---|---|"]
    ours: dict[str, list] = {k: [] for k in ("2B", "2B@auto", "Nano", "Nano@auto")}
    for lang in FLEURS:
        s = f"fleurs-{lang}"
        cells = []
        for model in MODELS:
            cells.append(f"{CARD[model][lang]:.2f}")
            for tag in ("", "@auto"):
                rows = read(work, results, f"{MODELS[model]}-fp32", s, tag)
                rate = error_rate(rows) if rows else None
                ours[model + tag].append(rate)
                cells.append(f"{rate:.2f}" if rate is not None else "–")
        engine = TODAY[lang]
        rows = read_today(work, results, engine, s)
        card = CARD.get(engine, {}).get(lang)
        cells += [TODAY_NAMES[engine], f"{card:.2f}" if card is not None else "–",
                  f"{error_rate(rows):.2f}" if rows else "–"]
        out.append(f"| {lang}{' (CER)' if lang in CJK else ''} | {' | '.join(cells)} |")
    mean = {k: (f"{np.mean(v):.2f}" if v and None not in v else "–") for k, v in ours.items()}
    out.append(f"| mean | {CARD_AVG['2B']:.2f} | {mean['2B']} | {mean['2B@auto']} | {CARD_AVG['Nano']:.2f} | "
               f"{mean['Nano']} | {mean['Nano@auto']} | | | |")
    return out


DISFL_RUNS = [("Cohere 2B 8-bit, verbatim", "cohere-transcribe-2-0-int8", ""),
              ("Cohere 2B 8-bit, clean", "cohere-transcribe-2-0-int8", "@clean"),
              ("Cohere Nano 8-bit, verbatim", "cohere-transcribe-2-0-nano-int8", ""),
              ("Cohere Nano 8-bit, clean", "cohere-transcribe-2-0-nano-int8", "@clean"),
              ("Parakeet Ultra", "parakeet-ultra", "")]


def disfl_table(work: Path, results: str, bark: str | None) -> list[str]:
    manifest = read_jsonl(work / "data" / "disfl" / "manifest.jsonl")
    runs = [(name, results, e, t) for name, e, t in DISFL_RUNS]
    if bark:
        runs.append(("Bark 3.0 Clean (#110's rows)", bark, "bark-3-0-plus", "@clean"))
    ref_words = sum(len(words(r["text"])) for r in manifest)
    ref_fill = sum(w in FILLERS for r in manifest for w in words(r["text"]))
    total = {k: 0 for k in ("F", "D", "E", "R", "content")}
    for r in manifest:
        for _, kind in annotated_words(r["annotated"]):
            total[kind] += 1
    out = [f"DisfluencySpeech test, {len(manifest)} clips, {ref_words} words in reference A, "
           f"{100 * ref_fill / ref_words:.2f} fillers per 100 of them.", "",
           "| Run | Fillers per 100 ref. words | WER vs A (verbatim) | WER vs C (cleaned) | Filled pauses (F) dropped "
           "| False starts, repeats (R) dropped | Content words dropped |", "|---|---|---|---|---|---|---|"]
    for name, res, engine, tag in runs:
        hyps = {h["id"]: h["hyp"] for h in read_jsonl(work / res / engine / f"disfl{tag}.jsonl")}
        if not hyps:
            continue
        dropped = {k: 0 for k in total}
        ea = ec = na = nc = fill = 0
        for r in manifest:
            hyp = words(hyps.get(r["id"], ""))
            fill += sum(w in FILLERS for w in hyp)
            ann = annotated_words(r["annotated"])
            for (_, kind), op in zip(ann, align_annotated(ann, hyp)):
                dropped[kind] += op == "del"
            a, c = words(r["text"]), words(r["clean"])
            ea, na, ec, nc = ea + edits(a, hyp), na + len(a), ec + edits(c, hyp), nc + len(c)
        pct = lambda k: 100 * dropped[k] / max(total[k], 1)
        out.append(f"| {name} | {100 * fill / ref_words:.2f} | {100 * ea / na:.2f} | {100 * ec / nc:.2f} | "
                   f"{pct('F'):.0f} % | {pct('R'):.0f} % | {pct('content'):.1f} % |")
    ami = {r["id"]: words(r["text"]) for r in read_jsonl(work / "data" / "ami-ihm" / "manifest.jsonl")}
    a_words = sum(map(len, ami.values()))
    a_fill = sum(w in FILLERS for r in ami.values() for w in r)
    out += ["", f"AMI headset test, {len(ami)} utterances, {a_words} reference words, "
                f"{100 * a_fill / a_words:.2f} fillers per 100 of them.", "",
            "| Run | Fillers per 100 ref. words | WER, every word | WER without fillers |", "|---|---|---|---|"]
    for name, res, engine, tag in runs:
        hyps = {h["id"]: words(h["hyp"]) for h in read_jsonl(work / res / engine / f"ami-ihm{tag}.jsonl")}
        if not hyps:
            continue
        e_all = e_nof = n_nof = fill = 0
        for uid, ref in ami.items():
            hyp = hyps.get(uid, [])
            fill += sum(w in FILLERS for w in hyp)
            e_all += edits(ref, hyp)
            rn, hn = [w for w in ref if w not in FILLERS], [w for w in hyp if w not in FILLERS]
            e_nof, n_nof = e_nof + edits(rn, hn), n_nof + len(rn)
        out.append(f"| {name} | {100 * fill / a_words:.2f} | {100 * e_all / a_words:.2f} | {100 * e_nof / n_nof:.2f} |")
    return out


def ts_table(specs: dict[str, Path]) -> list[str]:
    out = ["| Model | Encoder | Clips | Clips aligned | Word boundaries | Mean error, ms | Within 20 ms | "
           "Within 50 ms | Largest, ms | Alignment failures |", "|---|---|---|---|---|---|---|---|---|---|"]
    for model, path in specs.items():
        summary = json.loads(path.read_text())["summary"]
        for variant, groups in summary.items():
            if not isinstance(groups, dict) or "all" not in groups:
                continue
            for g in ("ls-clean", "fleurs", "all"):
                d = groups[g]
                out.append(f"| {model} | {variant}, {g} | {d['clips']} | {d['clips_aligned']} | {d['boundaries']} | "
                           f"{d['mean_ms']} | {d['within_20ms']} % | {d['within_50ms']} % | {d['max_ms']} | "
                           f"{d['alignment_errors']} |")
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-199")
    ap.add_argument("--bark", help="the results directory with #110's Bark 3.0 Clean rows (results-107)")
    ap.add_argument("--pick-2b", default="int8", help="the 2B quant compared with today's engines")
    ap.add_argument("--pick-nano", default="int8", help="the Nano quant compared with today's engines")
    ap.add_argument("--ts", default="", help="Model=timestamp_survival.json,...")
    args = ap.parse_args()
    w, r = args.work, args.results
    picks = {"2B": args.pick_2b, "Nano": args.pick_nano}
    sections = [
        ("1. Quant ladder: Cohere Transcribe 2.0 (2B)",
         "Each quantised engine against the fp32 ONNX export on the same clips: error rate difference in points "
         "(quant − fp32), 95 % paired bootstrap; `*` = interval clear of 0. Language set (hinted), verbatim, the "
         "harness's VAD session.", ladder(w, r, "2B")),
        ("1b. Quant ladder: Cohere Transcribe 2.0 Nano", "As table 1, for the Nano.", ladder(w, r, "Nano")),
        ("2. Quantised engines in summary",
         "Sets (of 16) where the quant is clearly worse or better than fp32; texts that changed at all; runaways "
         "(a repeat cut or a text over twice its reference); GGUF decodes transcribe.cpp stopped early (token "
         "budget or repetition).", ladder_detail(w, r)),
        ("3. Auto-detect against the language set: 2B",
         "No language (`<|unklang|>`) against the same engine with the language set, same clips. Other language: "
         "auto texts the heuristic in report_199's docstring reads as another language (set: the same count on "
         "the hinted texts, the heuristic's false alarms).", auto_table(w, r, "2B")),
        ("3b. Auto-detect against the language set: Nano", "As table 3, for the Nano.", auto_table(w, r, "Nano")),
        ("4. Against today's recommended engine",
         f"The app's pick per language on a phone every engine fits (EngineRecommender, rules 7+qwen3) against the "
         f"2B's {QUANTS.get(picks['2B'], picks['2B'])} and the Nano's {QUANTS.get(picks['Nano'], picks['Nano'])}: "
         "Cohere − today in points, 95 % paired bootstrap, `*` = clear of 0. Today's engines decoded in this run, "
         "except Canary 1B v2 (#117's run of its shipped files; see REUSED in report_199.py).",
         today_table(w, r, picks)),
        ("5. The model card's FLEURS numbers and ours",
         "Card: Cohere's runs on the whole FLEURS test split, language auto-detected, Cohere's normaliser. Ours: "
         "the fp32 ONNX export through the harness on its seeded subsets (50–200 clips), the harness's normaliser "
         "(Whisper's English normaliser for en, its basic one for the other Latin and Greek sets, normalise_world "
         "for ar and vi, CER without punctuation for ja/ko/zh). The normalisers differ, so compare the shape, "
         "not the decimals.", card_table(w, r)),
        ("6. Disfluencies",
         "Words lower-cased with punctuation dropped, no number normalisation (disfluency.py's scoring). Fillers: "
         "the app's filler words plus mm, mmm, mhm. F/R/content: share of the annotated words of that kind "
         "missing from the text.", disfl_table(w, r, args.bark)),
    ]
    if args.ts:
        specs = {k: Path(v) for k, v in (x.split("=", 1) for x in args.ts.split(","))}
        sections.append(("7. Word timestamps through quantised alignment encoders",
                         "One transcript per clip (the fp32 alignment encoder's, language set); its words timed "
                         "from each encoder's alignment logits and from PyTorch fp32's on the same features; every "
                         "word's start and end error against PyTorch's.", ts_table(specs)))
    print("# Cohere Transcribe 2.0 and 2.0 Nano: accuracy tables (#199)\n")
    print("Generated by `python -m asrbench.report_199` from the harness's result files. Host: Ryzen AI Max+ 395 "
          "(AVX-512 VNNI), ONNX Runtime 1.28, transcribe.cpp 0.6.0 (fcdf11ce).\n")
    for title, caption, lines in sections:
        print(f"## {title}\n\n{caption}\n")
        print("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
