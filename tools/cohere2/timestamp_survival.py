"""Do word timestamps survive the 8- and 4-bit encoders? (#199, phase c)

    # in the harness venv (reads the test sets' audio):
    $WORK/venv/bin/python tools/cohere2/timestamp_survival.py prep --work $WORK --out clips.npz
    # in venv-cohere2 (torch + transformers):
    $WORK/venv-cohere2/bin/python tools/cohere2/timestamp_survival.py run \\
        --src $WORK/models/cohere-transcribe-2-0-nano-src --decoder-dir $WORK/models/cohere-transcribe-2-0-nano-fp32 \\
        --clips clips.npz \\
        --variants fp32=ts/encoder-ts.onnx,int8=ts-int8/encoder-ts.onnx,int4=ts-int4/encoder-ts.onnx --out ts.json

`prep` takes the first 100 clips of ls-clean and the first 4 of each of the 14 FLEURS sets (whole clips, as
recorded). `run` gives every clip one transcript, the fp32 alignment encoder's (`export_onnx.py export
--alignment`) through the fp32 decoder, language set, verbatim; then times that same transcript's words from
each variant's alignment logits and from PyTorch's (fp32, the same features), with transformers'
`CohereAsrV2Processor.align_word_timestamps` (see timestamps.py). With one transcript the words line up one to
one, so the comparison isolates the alignment heads: per variant against PyTorch, every word's start and end
error, pooled (mean, share within 20 and 50 ms, the largest), and the clips whose alignment failed. Each model
runs in its own process, one at a time (the 2B's fp32 encoder and PyTorch model don't fit beside each other in our
budget); the summary has each stage's peak resident size.
"""

import argparse
import json
import os
import sys
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import numpy as np  # noqa: E402

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))

FLEURS = ("en", "es", "fr", "de", "it", "pt", "nl", "pl", "el", "ar", "ja", "ko", "vi", "zh")


def prep(work: Path, out: Path, ls: int, fleurs: int) -> None:
    from asrbench.run import load_audio, read_jsonl

    picks = [("ls-clean", ls), *((f"fleurs-{lang}", fleurs) for lang in FLEURS)]
    rows = [{**r, "set": s} for s, n in picks for r in read_jsonl(work / "data" / s / "manifest.jsonl")[:n]]
    # manifest audio paths are relative to a directory one level under $WORK
    audio = [load_audio(str((work / "data" / r["audio"]).resolve())) for r in rows]
    np.savez(out, ids=np.array([r["id"] for r in rows]), langs=np.array([r["lang"] for r in rows]),
             sets=np.array([r["set"] for r in rows]), offsets=np.cumsum([0] + [len(a) for a in audio]),
             samples=np.concatenate(audio))
    print(f"{len(rows)} clips, {sum(map(len, audio)) / 16000:.0f} s -> {out}")


def load_clips(path: Path) -> list[dict]:
    z = np.load(path)
    o, samples = z["offsets"], z["samples"]  # each z[...] reads the whole array again: once only
    return [{"id": str(i), "lang": str(lang), "set": str(s), "samples": samples[o[k]:o[k + 1]]}
            for k, (i, lang, s) in enumerate(zip(z["ids"], z["langs"], z["sets"]))]


def word_times(aligned: dict) -> list[tuple[str, float, float]]:
    return [(w["text"], *w["timestamp"]) for w in aligned["chunks"]]


def errors(var: list, ref: list) -> np.ndarray | None:
    """|start| and |end| differences (s) of each word; None when the word lists differ."""
    if [w[0] for w in var] != [w[0] for w in ref]:
        return None
    return np.abs(np.array([w[1:] for w in var], float) - np.array([w[1:] for w in ref], float)).ravel()


def pooled(per_clip: list) -> dict:
    ok = [e for e in per_clip if e is not None]
    e = np.concatenate(ok) if ok else np.zeros(0)
    return {"clips": len(per_clip), "clips_aligned": len(ok), "boundaries": int(e.size),
            "mean_ms": round(1000 * float(e.mean()), 2) if e.size else None,
            "within_20ms": round(100 * float((e <= 0.020 + 1e-9).mean()), 2) if e.size else None,
            "within_50ms": round(100 * float((e <= 0.050 + 1e-9).mean()), 2) if e.size else None,
            "max_ms": round(1000 * float(e.max()), 1) if e.size else None}


class Stage:
    """What every stage needs, rebuilt in its own process: the processor, the clips and their features."""

    def __init__(self, src: Path, clips: Path, threads: int):
        import torch
        from transformers import AutoProcessor

        from asrbench import cohere2 as C

        torch.set_num_threads(threads)
        self.processor = AutoProcessor.from_pretrained(src)
        self.clips = load_clips(clips)
        self.feats = [C.features(c["samples"]) for c in self.clips]
        self.masks = [torch.ones(1, len(f), dtype=torch.long) for f in self.feats]

    def align(self, k: int, text: str, ctc, boundary) -> tuple[list, bool]:
        import torch
        from transformers.models.cohere_asr_v2.modeling_cohere_asr_v2 import CohereAsrV2AlignmentLogits

        logits = CohereAsrV2AlignmentLogits(word_timestamp_logits=torch.as_tensor(ctc),
                                            word_boundary_logits=torch.as_tensor(boundary))
        out = self.processor.align_word_timestamps(text, logits, self.masks[k], language=self.clips[k]["lang"])
        return word_times(out), bool(out["alignment_error"])


def peak_mb() -> int:
    import resource

    return round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024)


def onnx_stage(src, clips, threads, encoder, decoder_dir, texts):
    """One alignment encoder's word times; with texts None, also the transcripts (this encoder + decoder_dir)."""
    from asrbench import cohere2 as C

    st = Stage(src, clips, threads)
    rec = C.Cohere2Transcriber(C.Cohere2Engine("ts", encoder=str(Path(encoder).resolve())), decoder_dir,
                               num_threads=threads)
    texts = list(texts) if texts else []
    words, failed = [], []
    for k, c in enumerate(st.clips):
        out = rec.encoder.run(None, {"mel": np.ascontiguousarray(st.feats[k].T[None])})
        if len(texts) <= k:
            ids = rec.greedy(out[0], out[1], rec.vocab.prompt(c["lang"]),
                             C.token_budget(len(c["samples"]), rec.max_seq_len))
            texts.append(rec.vocab.decode(ids))
        w, bad = st.align(k, texts[k], out[2], out[3])
        words.append(w)
        failed.append(bad)
    return texts, words, failed, peak_mb()


def torch_stage(src, clips, threads, texts):
    """PyTorch fp32's word times for the same transcripts, on the same features."""
    import torch
    from transformers import AutoModelForSpeechSeq2Seq

    st = Stage(src, clips, threads)
    model = AutoModelForSpeechSeq2Seq.from_pretrained(src, dtype=torch.float32).eval()
    hc = model.config.alignment_head_config
    words, failed = [], []
    for k in range(len(st.clips)):
        x = torch.from_numpy(st.feats[k])[None]
        with torch.no_grad():
            enc = model.model.encoder(x, attention_mask=st.masks[k], output_hidden_states=[
                hc.word_timestamp_layer + 1, hc.word_boundary_layer + 1])
            t = model.get_alignment_logits(enc, x, st.masks[k])
        w, bad = st.align(k, texts[k], t.word_timestamp_logits.numpy(), t.word_boundary_logits.numpy())
        words.append(w)
        failed.append(bad)
    return words, failed, peak_mb()


def in_child(fn, *args):
    """fn(*args) in a fresh process, so each model's memory goes back to the system when it is done."""
    import multiprocessing

    with multiprocessing.get_context("spawn").Pool(1) as pool:
        return pool.apply(fn, args)


def run(args) -> None:
    clips = load_clips(args.clips)
    variants = dict(v.split("=", 1) for v in args.variants.split(","))
    texts, words, failed, peaks = None, {}, {}, {}
    for name, enc in variants.items():  # the first variant (fp32) also writes the transcripts
        texts, words[name], failed[name], peaks[name] = in_child(onnx_stage, args.src, args.clips, args.threads,
                                                                 enc, args.decoder_dir, texts)
        print(name, "done, peak", peaks[name], "MB", flush=True)
    ref, ref_failed, peaks["torch"] = in_child(torch_stage, args.src, args.clips, args.threads, texts)
    print("torch done, peak", peaks["torch"], "MB", flush=True)

    groups = {"all": range(len(clips)), "ls-clean": [k for k, c in enumerate(clips) if c["set"] == "ls-clean"],
              "fleurs": [k for k, c in enumerate(clips) if c["set"] != "ls-clean"]}
    summary = {}
    for name in variants:
        per = [errors(words[name][k], ref[k]) for k in range(len(clips))]
        summary[name] = {g: {**pooled([per[k] for k in ks]),
                             "alignment_errors": sum(failed[name][k] for k in ks)} for g, ks in groups.items()}
        worst = max((k for k in range(len(clips)) if per[k] is not None and per[k].size),
                    key=lambda k: per[k].max(), default=None)
        if worst is not None:
            summary[name]["worst_clip"] = {"id": clips[worst]["id"], "set": clips[worst]["set"],
                                           "max_ms": round(1000 * float(per[worst].max()), 1)}
    summary["torch_alignment_errors"] = sum(ref_failed)
    summary["peak_rss_mb"] = peaks
    print(json.dumps(summary, indent=1))
    rows = [{"id": c["id"], "set": c["set"], "text": texts[k], "torch": ref[k], **{n: words[n][k] for n in variants}}
            for k, c in enumerate(clips)]
    args.out.write_text(json.dumps({"src": str(args.src.name), "variants": list(variants), "summary": summary,
                                    "rows": rows}, ensure_ascii=False, indent=1))


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("prep")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--ls", type=int, default=100)
    p.add_argument("--fleurs", type=int, default=4, help="clips per FLEURS language")
    r = sub.add_parser("run")
    r.add_argument("--src", type=Path, required=True)
    r.add_argument("--decoder-dir", type=Path, required=True, help="the fp32 export (decoder.onnx, tokens.txt)")
    r.add_argument("--clips", type=Path, required=True)
    r.add_argument("--variants", required=True, help="name=encoder-ts.onnx,...; the first one gives the transcripts")
    r.add_argument("--threads", type=int, default=4)
    r.add_argument("--out", type=Path, required=True)
    args = ap.parse_args()
    if args.cmd == "prep":
        prep(args.work, args.out, args.ls, args.fleurs)
    else:
        run(args)


if __name__ == "__main__":
    main()
