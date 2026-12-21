"""Measure vocabulary rescoring (#149, `vocab.py`) on our TDT engines.

    python -m asrbench.vocab_bench prepare --work $WORK        # TTS term clips (needs marmalade-tts)
    python -m asrbench.vocab_bench run --work $WORK --engine parakeet-ultra --model-dir DIR \
        --encoder encoder.q4.onnx [--parity] vocab-terms vocab-lookalike ls-clean fleurs-en ami-ihm
    python -m asrbench.vocab_bench score --work $WORK [--boosts 0,1,2,2.5,3,4,5] [--redact]
    python -m asrbench.vocab_bench cost --model-dir DIR --encoder encoder.q4.onnx
    python -m asrbench.vocab_bench spots|lab|lab-truth ...   # phase B: a user's own recordings (README)

`prepare` reads `vocab.tsv`: 100 carrier sentences around 50 listed terms (names, product names,
medications, places; two per term) and 30 look-alike sentences with ordinary words close to a term
and no term. Each is read by one Pocket TTS voice and one Kitten voice (`vocab-terms`, 200 clips;
`vocab-lookalike`, 60). **Synthetic**: the TTS pronounces a rare name the way its G2P guesses.

`run` decodes each clip through the app's offline session (`session.offline_session`: VAD, pre-roll,
0.3 s of tail zeros) with `vocab.TdtModel` (ONNX Runtime on the engine's files; the greedy decode is
sherpa-onnx's) and the whole term list active, as a user's list would be. Per Final it keeps the
greedy tokens and every candidate's two scores, so `score` can apply any boost without decoding
again. `--parity` also decodes each Final with the harness's sherpa-onnx recognizer and keeps its
text: the Python decode must write what the app writes. Output:
`$WORK/<results>/<engine>/<set>.jsonl`.

`score` prints, per engine and boost: term recall on `vocab-terms`, wrong term insertions on every set
(a listed term written more often than the reference has it), normalised WER per set, the clips
the boost changed, and the cost: candidates per Final, rescoring time, joiner columns with
transcribe.cpp's early stop, against the Final's own greedy joiner calls. `--redact` replaces the
terms by numbers in what it prints (phase B: a user's own list).

`spots`, `lab`, `lab-truth` and `score --truth` measure a user's own recordings, which have no hand-made
reference: a person confirms how often each term was said wherever any system writes or nearly writes it.

`cost` times ONNX Runtime's joiner on this machine: one call per column (the greedy decode) against
one call over a window of frames (the rescoring's rows), for the per-column cost estimate.
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import statistics
import subprocess
import time
from collections import Counter
from pathlib import Path

import numpy as np

from . import engines as E
from .backends import NEMO_TAIL_PADDING_SAMPLES, SAMPLE_RATE, OfflineTranscriber, silero_vad
from .run import load_audio, read_jsonl
from .session import agc, offline_session
from .vocab import DEFAULT_BOOST, Scored, Candidate, TdtModel, apply, compile_terms, letters

HERE = Path(__file__).resolve().parent.parent
TERMS_SET, LOOKALIKE_SET = "vocab-terms", "vocab-lookalike"
POCKET = ["alba", "marius", "javert", "fantine", "eponine", "azelma"]
KITTEN = ["Bella", "Jasper", "Luna", "Bruno", "Rosie", "Hugo", "Kiki", "Leo"]


def read_table(path: Path) -> list[dict]:
    with path.open(newline="", encoding="utf-8") as f:
        rows = list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))
    for r in rows:
        r["terms"] = [t for t in r["terms"].split("|") if t]
    return rows


def term_list(rows: list[dict]) -> list[str]:
    """Every listed term, in order of first appearance."""
    return list(dict.fromkeys(t for r in rows for t in r["terms"]))


# ---------------------------------------------------------------------------------------------
# prepare


def prepare(work: Path, tts: str, table: Path) -> None:
    rows = read_table(table)
    for set_name, keep in ((TERMS_SET, True), (LOOKALIKE_SET, False)):
        out = work.resolve() / "data" / set_name  # absolute: the TTS daemon has its own cwd
        (out / "audio").mkdir(parents=True, exist_ok=True)
        manifest = []
        picked = [r for r in rows if bool(r["terms"]) == keep]
        for i, r in enumerate(picked):
            for engine, voice in (("pocket", POCKET[i % len(POCKET)]), ("kitten", KITTEN[i % len(KITTEN)])):
                wav = out / "audio" / f"{r['id']}-{engine}.wav"
                if not wav.exists():
                    subprocess.run([tts, engine, "--voice", voice, "--no-preprocessing", "--no-effects", "--quiet",
                                    "--no-play", "--out", str(wav), "--text", r["text"]], check=True)
                manifest.append({"id": f"{r['id']}-{engine}", "audio": str(wav), "text": r["text"], "lang": "en",
                                 "terms": r["terms"], "voice": f"{engine}:{voice}"})
        (out / "manifest.jsonl").write_text("".join(json.dumps(m, ensure_ascii=False) + "\n" for m in manifest))
        print(f"{set_name}: {len(manifest)} clips", flush=True)


# ---------------------------------------------------------------------------------------------
# run


class VocabTranscriber:
    """The session's transcriber: decodes with TdtModel and keeps a record per Final."""

    def __init__(self, model: TdtModel, terms, sherpa: OfflineTranscriber | None):
        self.model, self.terms, self.sherpa = model, terms, sherpa
        self.tail = np.zeros(NEMO_TAIL_PADDING_SAMPLES, np.float32)
        self.records: list[dict] = []

    def transcribe(self, samples: np.ndarray) -> str:
        m = self.model
        t0 = time.perf_counter()
        enc = m.encode(np.concatenate([samples, self.tail]))
        t1 = time.perf_counter()
        hyp = m.greedy(enc)
        t2 = time.perf_counter()
        scored, timing = m.score(enc, hyp, self.terms)
        text = m.text(hyp.tokens)
        rec = {
            "tokens": hyp.tokens, "text": text, "audio_s": round(len(samples) / SAMPLE_RATE, 3),
            "frames": len(enc), "joiner_calls": hyp.joiner_calls, "decoder_calls": hyp.decoder_calls,
            "encode_s": round(t1 - t0, 4), "greedy_s": round(t2 - t1, 4), "find_s": round(timing["find_s"], 5),
            "score_s": round(timing["score_s"], 4), "candidates": timing["candidates"],
            "scored": [{
                "first": s.cand.first, "end": s.cand.end, "term": s.cand.term, "rank": round(s.cand.rank, 4),
                "text": s.cand.text, "window": list(s.window), "heard_lp": s.heard_lp, "term_lp": s.term_lp,
                "n": s.n_pieces, "heard_n": s.heard_pieces, "bounds": s.term_bounds,
            } for s in scored],
        }
        if self.sherpa is not None:
            rec["sherpa"] = self.sherpa.transcribe(samples).strip()
        self.records.append(rec)
        return text


def _engine_for_parity(name: str, encoder: str) -> E.Engine:
    files = [E.ModelFile("encoder", encoder, "", 0), E.ModelFile("decoder", "decoder.int8.onnx", "", 0),
             E.ModelFile("joiner", "joiner.int8.onnx", "", 0), E.ModelFile("tokens", "tokens.txt", "", 0)]
    return E.Engine(id=name, family=E.NEMO_TRANSDUCER, repo="", revision="", files=files, languages=("en",))


def run(args) -> None:
    rows = read_table(args.table)
    model = TdtModel(args.model_dir, args.encoder, threads=args.threads)
    model.exact_columns = args.exact_columns
    listed = ([t.strip() for t in args.terms.read_text(encoding="utf-8").splitlines() if t.strip()]
              if args.terms else term_list(rows))
    terms = compile_terms(listed, model.bpe)
    dropped = set(listed) - {t.text for t in terms}
    if dropped:
        raise SystemExit(f"terms the model cannot write: {sorted(dropped)}")
    sherpa = (OfflineTranscriber(_engine_for_parity(args.engine, args.encoder), args.model_dir, "en",
                                 num_threads=args.threads) if args.parity else None)
    vad = silero_vad(args.work / "silero_vad.onnx")
    rec = VocabTranscriber(model, terms, sherpa)
    for set_name in args.sets:
        manifest = read_jsonl(args.work / "data" / set_name / "manifest.jsonl")[:args.limit]
        if not manifest:
            raise SystemExit(f"no manifest for {set_name}")
        out = args.work / args.results / args.engine / f"{set_name}{'@exact' if args.exact_columns else ''}.jsonl"
        out.parent.mkdir(parents=True, exist_ok=True)
        done = {r["id"] for r in read_jsonl(out)}
        with out.open("a") as f:
            for utt in manifest:
                if utt["id"] in done:
                    continue
                audio = agc(load_audio(utt["audio"]))
                rec.records = []
                res = offline_session(audio, rec, vad)
                f.write(json.dumps({
                    "id": utt["id"], "ref": utt["text"], "lang": utt.get("lang", "en"),
                    "terms": utt.get("terms", []), "hyp": res.text, "audio_s": round(len(audio) / SAMPLE_RATE, 3),
                    "term_list": [t.text for t in terms], "finals": rec.records,
                }, ensure_ascii=False) + "\n")
                f.flush()
        print(f"done {args.engine} {set_name}", flush=True)


# ---------------------------------------------------------------------------------------------
# score


def _words(text: str) -> list[str]:
    """Lowercase words for term matching: hyphens and slashes split, a possessive and other punctuation
    dropped."""
    text = re.sub(r"['\u2019]s\b", "", text)  # "Forgejo's" is Forgejo
    return [w for w in (letters(x) for x in re.split(r"[\s\-/]+", text)) if w]


def count_term(text: str, term: str) -> int:
    """How often `term` is written in `text`, case and punctuation aside ("agent-wiki" = "agent wiki")."""
    words, tw = _words(text), _words(term)
    return sum(1 for i in range(len(words) - len(tw) + 1) if words[i:i + len(tw)] == tw) if tw else 0


def utterance_hyp(r: dict, model_pieces: list[str], boost: float) -> str:
    from .vocab import Term, pieces_text
    terms = [Term(t, tuple(ids), "", "") for t, ids in zip(r["term_list"], r["_term_ids"])]
    texts = []
    for f in r["finals"]:
        if boost <= 0 or not f["scored"]:
            text = f["text"]
        else:
            scored = [Scored(Candidate(s["first"], s["end"], s["term"], s["rank"], s["text"]), tuple(s["window"]),
                             s["heard_lp"], s["term_lp"], s["n"], s["heard_n"], s["bounds"]) for s in f["scored"]]
            text = pieces_text([model_pieces[i] for i in apply(f["tokens"], scored, terms, boost)])
        text = text.strip()
        if text:
            texts.append(text)
    return " ".join(texts)


def read_truth(path: Path) -> dict[tuple[str, str], int]:
    """Confirmed spots, one JSON object per line: {"id", "term", "said"} (how often the term was said)."""
    return {(r["id"], r["term"]): int(r["said"]) for r in read_jsonl(path)}


def said_count(r: dict, term: str) -> int:
    """How often `term` was said in clip `r`: the confirmed count (phase B) or the reference text's."""
    return r["_said"][term] if "_said" in r else count_term(r["ref"], term)


def score(args) -> None:
    from .score import wer_stats
    from .vocab import Bpe, read_tokens
    base = args.work / args.results
    truth = read_truth(args.truth) if args.truth else None
    ref_text = {r["id"]: r["hyp"] for r in read_jsonl(args.ref_run)} if args.ref_run else {}
    boosts = [float(b) for b in args.boosts.split(",")]
    redact = {}
    report = {}
    for engine_dir in sorted(p for p in base.iterdir() if p.is_dir()):
        engine = engine_dir.name
        tokens_file = Path(json.loads((engine_dir / "model.json").read_text())["tokens"])
        pieces = read_tokens(tokens_file)
        bpe = Bpe(pieces)
        print(f"\n## {engine}\n")
        sets = {f.stem: read_jsonl(f) for f in sorted(engine_dir.glob("*.jsonl"))}
        for rows in sets.values():
            for r in rows:
                if truth is not None:
                    # Phase B: what was said comes from the confirmed spots, not from a reference text.
                    r["_said"] = {t: truth.get((r["id"], t), 0) for t in r["term_list"]}
                    r["terms"] = [t for t, n in r["_said"].items() if n]
                    r["ref"] = ref_text.get(r["id"], r["ref"])
                r["_term_ids"] = [bpe.encode(t) for t in r["term_list"]]
                for i, t in enumerate(r["term_list"]):
                    redact.setdefault(t, f"term #{len(redact) + 1}")
        name = (lambda t: redact[t]) if args.redact else (lambda t: t)
        hyps = {s: {b: [utterance_hyp(r, pieces, b) for r in rows] for b in boosts} for s, rows in sets.items()}
        eng = report.setdefault(engine, {})

        # Term recall on the term clips.
        for key in [k for k in sets if k.split("@")[0] == TERMS_SET or truth is not None]:
            rows = sets[key]
            print(f"{key}:")
            print("| boost | terms right | clips changed | per term (right of said) |")
            print("|---|---|---|---|")
            for b in boosts:
                per = Counter()
                said = Counter()
                for r, h in zip(rows, hyps[key][b]):
                    for t in r["terms"]:
                        n_ref = said_count(r, t)
                        said[t] += n_ref
                        per[t] += min(n_ref, count_term(h, t))
                changed = sum(h != h0 for h, h0 in zip(hyps[key][b], hyps[key][boosts[0]]))
                worst = ", ".join(f"{name(t)} {per[t]}/{said[t]}" for t in sorted(said, key=lambda t: per[t] - said[t])[:6])
                print(f"| {b:g} | {sum(per.values())}/{sum(said.values())} | {changed} | {worst} … |")
                eng.setdefault("recall", {}).setdefault(key, {})[b] = [sum(per.values()), sum(said.values())]
            print()

        # Wrong insertions and WER on every set.
        print("| set | boost | WER | wrong term insertions | new vs boost 0 | clips changed |")
        print("|---|---|---|---|---|---|")
        for s, rows in sets.items():
            ins0 = None
            for b in boosts:
                ins, new = 0, []
                for r, h, h0 in zip(rows, hyps[s][b], hyps[s][boosts[0]]):
                    for t in r["term_list"]:
                        extra = count_term(h, t) - said_count(r, t)
                        if extra > 0:
                            ins += extra
                            extra0 = count_term(h0, t) - said_count(r, t)
                            if extra > max(extra0, 0):
                                new.append((r["id"], name(t), h0, h))
                ins0 = ins if ins0 is None else ins0
                w = wer_stats([{"ref": r["ref"], "hyp": h, "lang": "en"} for r, h in zip(rows, hyps[s][b])], True)
                changed = sum(h != h0 for h, h0 in zip(hyps[s][b], hyps[s][boosts[0]]))
                print(f"| {s} | {b:g} | {w['wer']:.2f} | {ins} | {len(new)} | {changed} |")
                eng.setdefault("sets", {}).setdefault(s, {})[b] = {"wer": w["wer"], "ins": ins, "new_ins": len(new),
                                                                     "changed": changed, "n": len(rows)}
                if truth is not None:
                    # Where no listed term was said, every change the boost makes is a wrong one.
                    free = [(r, h) for r, h in zip(rows, hyps[s][b]) if not r["terms"]]
                    wf = wer_stats([{"ref": r["ref"], "hyp": h, "lang": "en"} for r, h in free], True)
                    print(f"| {s} term-free ({len(free)}) | {b:g} | {wf['wer']:.2f} | | | |")
                    eng["sets"][s][b]["wer_term_free"] = wf["wer"]
                if args.show_new and new and not args.redact:
                    for cid, t, h0, h in new:
                        print(f"|  | new: {cid} {t}: `{h0}` -> `{h}` | | | | |")
            if all("sherpa" in f for r in rows for f in r["finals"]):
                sh = [" ".join(t for t in (f["sherpa"] for f in r["finals"]) if t) for r in rows]
                w = wer_stats([{"ref": r["ref"], "hyp": h, "lang": "en"} for r, h in zip(rows, sh)], True)
                print(f"| {s} | sherpa-onnx | {w['wer']:.2f} | | | |")
                eng["sets"][s]["sherpa_wer"] = w["wer"]
        print()

        # Cost per Final.
        # The cost and parity of the default runs only (an @exact run decodes the same clips again).
        finals = [f for k, rows in sets.items() if "@" not in k for r in rows for f in r["finals"]]
        with_c = [f for f in finals if f["scored"]]
        print(f"Finals: {len(finals)}, with a candidate: {len(with_c)} ({100 * len(with_c) / max(len(finals), 1):.0f} %)")
        if with_c:
            def q(xs, p):
                return float(np.percentile(xs, p)) if xs else float("nan")
            b = DEFAULT_BOOST
            cols = [sum(_scored(s).columns_at(b) for s in f["scored"]) for f in with_c]
            steps = [sum(s["heard_n"] + _scored(s).term_rows_at(b) - 1 for s in f["scored"]) for f in with_c]
            ms = [1000 * (f["find_s"] + f["score_s"]) for f in with_c]
            dec_ms = [1000 * (f["encode_s"] + f["greedy_s"]) for f in with_c]
            share = [100 * a / d for a, d in zip(ms, dec_ms)]
            jc = [f["joiner_calls"] for f in with_c]
            print(f"candidates scored per Final (with one): median {statistics.median([len(f['scored']) for f in with_c])}, "
                  f"max {max(len(f['scored']) for f in with_c)}")
            print(f"host rescoring ms: median {q(ms, 50):.0f}, p90 {q(ms, 90):.0f}, max {max(ms):.0f}; "
                  f"as % of the Final's host decode: median {q(share, 50):.0f} %, p90 {q(share, 90):.0f} %")
            print(f"joiner columns at boost {b:g} (early stop): median {q(cols, 50):.0f}, p90 {q(cols, 90):.0f}; "
                  f"predictor steps: median {q(steps, 50):.0f}; the Final's greedy joiner calls: median {q(jc, 50):.0f}")
            eng["cost"] = {"finals": len(finals), "with_candidate": len(with_c), "ms_median": q(ms, 50),
                           "ms_p90": q(ms, 90), "share_median": q(share, 50), "cols_median": q(cols, 50),
                           "cols_p90": q(cols, 90), "steps_median": q(steps, 50), "greedy_joiner_median": q(jc, 50)}
        # Parity with sherpa-onnx.
        par = [(f["text"].strip(), f["sherpa"]) for f in finals if "sherpa" in f]
        if par:
            same = sum(a == b for a, b in par)
            print(f"parity with sherpa-onnx: {same}/{len(par)} Finals identical")
            eng["parity"] = [same, len(par)]
    if args.json:
        Path(args.json).write_text(json.dumps(report, indent=1))


def _scored(s: dict) -> Scored:
    return Scored(Candidate(s["first"], s["end"], s["term"], s["rank"], s["text"]), tuple(s["window"]),
                  s["heard_lp"], s["term_lp"], s["n"], s["heard_n"], s["bounds"])


# ---------------------------------------------------------------------------------------------
# spots


def spots(args) -> None:
    """Every (clip, term) where some text writes the term or some candidate nearly becomes it.

    Phase B has no hand-made reference, so what was said is settled per spot: a person confirms how often
    the term was said in each listed clip, and every other (clip, term) counts as not said. Evidence: the
    term in the set's own text (`lab`), in any `--ref` run, in each engine's decode at boost 0 or at
    `--max-boost`, or a candidate that would win at a boost up to `--weak`. A term no text writes and no
    candidate reaches stays unseen: recall is over the spots found.
    """
    from .vocab import Bpe, read_tokens
    base = args.work / args.results
    manifest = {u["id"]: u for u in read_jsonl(args.work / "data" / args.set / "manifest.jsonl")}
    texts: dict[str, dict[str, str]] = {i: {"lab": u["text"]} for i, u in manifest.items()}
    for spec in args.ref:
        name, path = spec.split("=", 1)
        for r in read_jsonl(Path(path)):
            texts[r["id"]][name] = r["hyp"]
    cands: dict[tuple[str, str], list] = {}
    term_list: list[str] = []
    for engine_dir in sorted(p for p in base.iterdir() if (p / f"{args.set}.jsonl").exists()):
        engine = engine_dir.name
        pieces = read_tokens(Path(json.loads((engine_dir / "model.json").read_text())["tokens"]))
        bpe = Bpe(pieces)
        for r in read_jsonl(engine_dir / f"{args.set}.jsonl"):
            term_list = term_list or r["term_list"]
            r["_term_ids"] = [bpe.encode(t) for t in r["term_list"]]
            texts[r["id"]][f"{engine}@0"] = utterance_hyp(r, pieces, 0)
            texts[r["id"]][f"{engine}@{args.max_boost:g}"] = utterance_hyp(r, pieces, args.max_boost)
            for f in r["finals"]:
                for sc in f["scored"]:
                    at = (sc["heard_lp"] - sc["term_lp"]) / sc["n"]  # the boost where it swaps
                    if at <= args.weak:
                        cands.setdefault((r["id"], r["term_list"][sc["term"]]), []).append(
                            {"engine": engine, "heard": sc["text"], "swaps_at": round(at, 2)})
    out = []
    for i, tx in texts.items():
        for t in term_list:
            counts = {k: count_term(v, t) for k, v in tx.items()}
            if any(counts.values()) or (i, t) in cands:
                out.append({"id": i, "term": t, "counts": counts, "candidates": cands.get((i, t), []),
                            "texts": tx, "audio": manifest[i]["audio"]})
    with args.out.open("w") as f:
        f.writelines(json.dumps(o, ensure_ascii=False) + "\n" for o in out)
    print(f"{len(out)} spots in {len({o['id'] for o in out})} clips -> {args.out}")


LAB_PAGE = """<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Which names were said?</title>
<style>
:root{color-scheme:light dark;font:17px/1.45 system-ui,sans-serif}body{max-width:56rem;margin:auto;padding:1rem}
.card{border:1px solid #8886;border-radius:.6rem;padding:.8rem 1rem;margin:1rem 0}.card.agree{opacity:.75}
.t{font-weight:700;font-size:1.15rem}.src{font-size:.95rem;margin:.15rem 0}.src b{display:inline-block;min-width:11rem}
mark{padding:0 .15rem;border-radius:.2rem}audio{width:100%;margin:.4rem 0}
.pick button{font:inherit;padding:.35rem .9rem;margin-right:.4rem;border-radius:.4rem;border:1px solid #8888}
.pick button.on{background:#d9822b;color:#fff;border-color:#d9822b}#bar{position:sticky;top:0;padding:.5rem 0;
background:Canvas;border-bottom:1px solid #8886}#bar button{font:inherit;padding:.4rem 1rem}
</style>
<div id="bar"><b>Which names were said?</b> <span id="n"></span> <button id="save">Save</button> <span id="st"></span>
<label><input type="checkbox" id="hide" checked> hide the ones every transcript agrees on</label></div>
<p>Each card is one recording and one name from the list. Listen, then pick how many times the name was said
(0 if it wasn't). The pick is pre-filled with a guess from the transcripts; change it where it's wrong. The audio is
the whole recording: the texts show where the name falls.</p><div id="cards"></div>
<script>
const SPOTS = __SPOTS__, KEY = "__KEY__";
const picks = {};
function esc(t){return t.replace(/[&<>]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;"}[c]))}
function hl(text, words){let h=esc(text);for(const w of words){if(!w)continue;
  h=h.replace(new RegExp("("+w.replace(/[.*+?^${}()|[\\]\\\\]/g,"\\\\$&")+")","gi"),"<mark>$1</mark>")}return h}
function render(){const box=document.getElementById("cards");box.innerHTML="";
  SPOTS.forEach((s,i)=>{const d=document.createElement("div");d.className="card"+(s.agree?" agree":"");d.dataset.agree=s.agree?1:0;
    let h=`<div class=t>${esc(s.term)}</div><audio controls preload=none src="${s.audio}"></audio>`;
    for(const [k,v] of Object.entries(s.texts)) h+=`<div class=src><b>${esc(k)}</b> ${hl(v,s.marks)}</div>`;
    h+=`<div class=pick>said: `+[0,1,2,3].map(n=>`<button data-i=${i} data-n=${n}>${n}${n==3?"+":""}</button>`).join("")+`</div>`;
    d.innerHTML=h;box.appendChild(d)});
  document.querySelectorAll(".pick button").forEach(b=>b.onclick=()=>{picks[b.dataset.i]=+b.dataset.n;mark()});
  document.getElementById("hide").onchange();mark()}
function mark(){document.querySelectorAll(".pick button").forEach(b=>b.classList.toggle("on",
  (picks[b.dataset.i]??SPOTS[b.dataset.i].guess)==+b.dataset.n));
  document.getElementById("n").textContent=`${SPOTS.length} cards, ${Object.keys(picks).length} changed`}
document.getElementById("hide").onchange=()=>document.querySelectorAll(".card").forEach(c=>
  c.style.display=document.getElementById("hide").checked&&c.dataset.agree==1?"none":"");
document.getElementById("save").onclick=async()=>{const out=SPOTS.map((s,i)=>({k:s.k,said:picks[i]??s.guess,
  changed:i in picks}));const st=document.getElementById("st");
  try{const r=await fetch(`/_state/${KEY}.json`,{method:"POST",headers:{"Content-Type":"application/json"},
    body:JSON.stringify({saved:new Date().toISOString(),spots:out})});st.textContent=r.ok?"saved":"save failed "+r.status}
  catch(e){st.textContent="save failed: "+e}};
fetch(`/_state/${KEY}.json`).then(r=>r.ok?r.json():null).then(j=>{if(j)j.spots.forEach((o,i)=>{
  if(o.changed&&SPOTS[i]&&SPOTS[i].k==o.k)picks[i]=o.said});render()}).catch(render);
</script></html>
"""


def lab(args) -> None:
    """A page where a person confirms the spots: how often each term was said in each clip.

    The page sits next to an `audio/` directory of links to the clips (read in place). Saved verdicts go
    to the labs server's state file `--key` as {k, said} with k = "<clip id>|<term number>", so the state
    file holds no term. `--guess` pre-fills the picks ({id, term, said[, unsure]} lines, as `score --truth`
    reads); unsure guesses are marked. A spot no text writes, guessed 0 and not unsure, changes no number
    and is left off the page (`lab-truth` keeps its guess).
    """
    spots_ = read_jsonl(args.spots)
    guess = {(g["id"], g["term"]): g for g in read_jsonl(args.guess)} if args.guess else {}
    numbers = {t: n for n, t in enumerate(dict.fromkeys(s["term"] for s in spots_), 1)}
    args.out.mkdir(parents=True, exist_ok=True)
    (args.out / "audio").mkdir(exist_ok=True)
    cards = []
    for s in spots_:
        g = guess.get((s["id"], s["term"]), {"said": max(s["counts"].values())})
        if not any(s["counts"].values()) and not g["said"] and not g.get("unsure"):
            continue
        src = args.audio_dir / Path(s["audio"]).name if args.audio_dir else Path(s["audio"])
        link = args.out / "audio" / src.name
        if not link.is_symlink():
            link.symlink_to(src)
        heard = {c["heard"] for c in s["candidates"]}
        unsure = bool(g.get("unsure"))
        cards.append({"k": f"{s['id']}|{numbers[s['term']]}", "audio": f"audio/{src.name}",
                      "term": s["term"] + (" (unsure)" if unsure else ""), "texts": s["texts"],
                      "marks": sorted({s["term"], *heard}, key=len, reverse=True), "guess": g["said"],
                      # Every text without the boost writes the guessed count: little to check by ear.
                      "agree": not unsure and all(n == g["said"] for k, n in s["counts"].items()
                                                  if "@" not in k or k.endswith("@0"))})
    page = LAB_PAGE.replace("__SPOTS__", json.dumps(cards, ensure_ascii=False)).replace("__KEY__", args.key)
    (args.out / "index.html").write_text(page, encoding="utf-8")
    print(f"{len(cards)} cards of {len(spots_)} spots -> {args.out / 'index.html'}")


def lab_truth(args) -> None:
    """The guesses with the saved lab state applied, as `score --truth` lines."""
    spots_ = read_jsonl(args.spots)
    numbers = {t: n for n, t in enumerate(dict.fromkeys(s["term"] for s in spots_), 1)}
    by_k = {f"{s['id']}|{numbers[s['term']]}": (s["id"], s["term"]) for s in spots_}
    said = {(g["id"], g["term"]): int(g["said"]) for g in read_jsonl(args.guess)} if args.guess else {}
    state = json.loads(args.state.read_text())
    for o in state["spots"]:
        said[by_k[o["k"]]] = o["said"]
    with args.out.open("w") as f:
        for (i, t), n in said.items():
            f.write(json.dumps({"id": i, "term": t, "said": n}, ensure_ascii=False) + "\n")
    print(f"{len(said)} verdicts, {sum(o['changed'] for o in state['spots'])} changed on the page -> {args.out}")


# ---------------------------------------------------------------------------------------------
# cost


def cost(args) -> None:
    model = TdtModel(args.model_dir, args.encoder, threads=args.threads)
    rng = np.random.default_rng(14)
    d_enc = model.join.get_inputs()[0].shape[1]
    d_dec = model.join.get_inputs()[1].shape[1]
    frames = (rng.standard_normal((args.window, d_enc)) * 0.3).astype(np.float32)
    g = (rng.standard_normal((1, d_dec)) * 0.3).astype(np.float32)
    for _ in range(20):
        model.joint(frames[:1], g)
        model.joint(frames, g)
    n = 300
    t0 = time.perf_counter()
    for i in range(n):
        model.joint(frames[i % args.window:i % args.window + 1], g)
    single = (time.perf_counter() - t0) / n
    t0 = time.perf_counter()
    for _ in range(n // 10):
        model.joint(frames, g)
    row = (time.perf_counter() - t0) / (n // 10)
    print(f"joiner, {args.threads} threads: one column per call {1000 * single:.3f} ms; a {args.window}-frame row "
          f"{1000 * row:.3f} ms = {1000 * row / args.window:.3f} ms per column "
          f"({row / args.window / single:.2f} x a single call)")


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("prepare")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--tts", default="marmalade-tts")
    p.add_argument("--table", type=Path, default=HERE / "vocab.tsv")
    p = sub.add_parser("run")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--engine", required=True, help="result directory name")
    p.add_argument("--model-dir", type=Path, required=True)
    p.add_argument("--encoder", default="encoder.int8.onnx")
    p.add_argument("--table", type=Path, default=HERE / "vocab.tsv", help="its terms are the active list")
    p.add_argument("--terms", type=Path, help="the active list instead, one term per line")
    p.add_argument("--results", default="results-149")
    p.add_argument("--threads", type=int, default=E.NUM_THREADS)
    p.add_argument("--limit", type=int)
    p.add_argument("--parity", action="store_true", help="also decode each Final with sherpa-onnx")
    p.add_argument("--exact-columns", action="store_true", help="one joiner call per window column (@exact)")
    p.add_argument("sets", nargs="+")
    p = sub.add_parser("score")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--results", default="results-149")
    p.add_argument("--boosts", default="0,1,1.5,2,2.5,3,4,5")
    p.add_argument("--redact", action="store_true", help="terms as numbers in the output")
    p.add_argument("--show-new", action="store_true", help="print every new wrong insertion")
    p.add_argument("--truth", type=Path, help="confirmed spots (`spots`, then a person's verdicts): what was said")
    p.add_argument("--ref-run", type=Path, help="a run.py result whose hyps are the WER reference (with --truth)")
    p.add_argument("--json")
    p = sub.add_parser("spots")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--results", default="results-149")
    p.add_argument("--set", required=True)
    p.add_argument("--ref", action="append", default=[], metavar="NAME=RUN.jsonl", help="another run's text")
    p.add_argument("--max-boost", type=float, default=5.0)
    p.add_argument("--weak", type=float, default=8.0, help="candidates that swap at up to this boost")
    p.add_argument("--out", type=Path, required=True)
    p = sub.add_parser("lab")
    p.add_argument("--spots", type=Path, required=True)
    p.add_argument("--guess", type=Path, help="pre-filled verdicts, {id, term, said} per line")
    p.add_argument("--key", required=True, help="the labs server state name")
    p.add_argument("--audio-dir", type=Path, help="link the clips from here (same file names) instead")
    p.add_argument("--out", type=Path, required=True, help="a directory outside any git checkout")
    p = sub.add_parser("lab-truth")
    p.add_argument("--spots", type=Path, required=True)
    p.add_argument("--state", type=Path, required=True)
    p.add_argument("--guess", type=Path, help="the guesses the page started from (kept for spots left off it)")
    p.add_argument("--out", type=Path, required=True)
    p = sub.add_parser("cost")
    p.add_argument("--model-dir", type=Path, required=True)
    p.add_argument("--encoder", default="encoder.int8.onnx")
    p.add_argument("--threads", type=int, default=E.NUM_THREADS)
    p.add_argument("--window", type=int, default=24)
    args = ap.parse_args()
    if args.cmd == "run":
        args.model_dir = args.model_dir.resolve()
        out = args.work / args.results / args.engine
        out.mkdir(parents=True, exist_ok=True)
        (out / "model.json").write_text(json.dumps({"model_dir": str(args.model_dir), "encoder": args.encoder,
                                                     "tokens": str(args.model_dir / "tokens.txt")}))
    {"prepare": lambda: prepare(args.work, args.tts, args.table), "run": lambda: run(args),
     "score": lambda: score(args), "spots": lambda: spots(args), "lab": lambda: lab(args),
     "lab-truth": lambda: lab_truth(args), "cost": lambda: cost(args)}[args.cmd]()


if __name__ == "__main__":
    main()
