#!/usr/bin/env python3
"""Score cohere2_bench JSONL output against Cohere's expected transcripts.

The reference is the model repo's tests/samples.json: per clip, the transcript
Cohere's Transformers implementation gives (`transcript`) and NeMo's
(`nemo_transcript`), greedy fp32, for the chosen transcript mode. Text is
compared as written (no normalisation): an exact match is the bar, and CER/WER
show how far a miss is. WER is left out for zh and ja (no spaces).

As a secondary, accuracy-flavoured number it also scores against the FLEURS human
`reference` after a light normalisation (NFKC, casefold, punctuation removed,
whitespace collapsed): WER over the spaced languages, CER over zh and ja. Two clips
per language is far too few for a WER benchmark; it only shows whether a quant's
drift from the reference output moves it away from the human transcript.

usage: score.py SAMPLES_JSON RUN.jsonl [RUN2.jsonl ...] [--mode verbatim|clean] [--clips]
"""
import argparse
import json
import unicodedata


def edit_distance(a, b):
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


NO_SPACE = {"zh", "ja"}


def norm(text):
    text = unicodedata.normalize("NFKC", text).casefold()
    text = "".join(" " if unicodedata.category(c)[0] == "P" else c for c in text)
    return " ".join(text.split())


def score(samples, rows, mode):
    out = []
    for r in rows:
        s = samples[r["id"]]
        o = s["outputs"][mode]
        ref, nemo, hyp = o["transcript"], o.get("nemo_transcript"), r["text"]
        ce = edit_distance(ref, hyp)
        we = None if s["language"] in NO_SPACE else edit_distance(ref.split(), hyp.split())
        fr, fh = norm(s["reference"]), norm(hyp)
        if s["language"] in NO_SPACE:
            fr, fh = fr.replace(" ", ""), fh.replace(" ", "")
            f_err, f_len = edit_distance(fr, fh), len(fr)
        else:
            f_err, f_len = edit_distance(fr.split(), fh.split()), len(fr.split())
        out.append({
            "fleurs_err": f_err, "fleurs_len": f_len,
            "id": r["id"], "language": s["language"], "exact": hyp == ref, "exact_nemo": hyp == nemo,
            "char_err": ce, "chars": len(ref), "word_err": we, "words": len(ref.split()), "hyp": hyp, "ref": ref,
        })
    return out


def summary(res):
    n = len(res)
    exact = sum(r["exact"] for r in res)
    either = sum(r["exact"] or r["exact_nemo"] for r in res)
    cer = sum(r["char_err"] for r in res) / max(1, sum(r["chars"] for r in res))
    sp = [r for r in res if r["word_err"] is not None]
    wer = sum(r["word_err"] for r in sp) / max(1, sum(r["words"] for r in sp))
    cjk = [r for r in res if r["language"] in NO_SPACE]
    f_wer = sum(r["fleurs_err"] for r in sp) / max(1, sum(r["fleurs_len"] for r in sp))
    f_cer = sum(r["fleurs_err"] for r in cjk) / max(1, sum(r["fleurs_len"] for r in cjk))
    return {"clips": n, "exact": exact, "exact_or_nemo": either, "cer": cer, "wer_spaced": wer,
            "fleurs_wer_spaced": f_wer, "fleurs_cer_zh_ja": f_cer}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("samples")
    ap.add_argument("runs", nargs="+")
    ap.add_argument("--mode", default="verbatim")
    ap.add_argument("--clips", action="store_true", help="print every clip that differs")
    a = ap.parse_args()
    samples = {s["sample_id"]: s for s in json.load(open(a.samples, encoding="utf-8"))["samples"]}
    for path in a.runs:
        rows = [json.loads(l) for l in open(path, encoding="utf-8") if l.strip()]
        meta = next((r for r in rows if r.get("summary")), {})
        res = score(samples, [r for r in rows if not r.get("summary")], a.mode)
        s = summary(res)
        print(json.dumps({"run": path, **s, "rtf": meta.get("rtf"), "load_ms": meta.get("load_ms")}, ensure_ascii=False))
        if a.clips:
            for r in res:
                if not r["exact"]:
                    print(f"  {r['id']} cer {r['char_err']}/{r['chars']} wer {r['word_err']}/{r['words']}"
                          f"{' (= NeMo)' if r['exact_nemo'] else ''}\n    ref: {r['ref']}\n    hyp: {r['hyp']}")


if __name__ == "__main__":
    main()
