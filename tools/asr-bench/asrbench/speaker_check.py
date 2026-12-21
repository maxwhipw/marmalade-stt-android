"""#187: speaker-verification models for the voice isolator's owner check.

With a stored voice print, the app passes the sound through until the isolator would lock on (3 s of
speech), then checks whether the voice heard so far is the phone's owner: a match locks the isolator to
the print (`cleanup` candidate `x7-lsample`), a mismatch to the voice it just heard (`x7-live`). This
module measures that check with small speaker-verification (SV) models, shortlisted in data-curator #113:

- enrolment: the owner's setup sample, `cleanup.partner_sample` (3 s of another utterance of the same
  speaker, high-passed and through SoftAgc), the print `x7-lsample` locks to;
- trial: everything the app heard up to the lock point (`voxlock.lock_point`) in the cell's mix, after
  HighPass and SoftAgc;
- impostor: another speaker's setup sample, from the same corpus and the same fold;
- `other` (clean and road-5 only): the print `x7-lsother` locked to (someone else's), for the
  guarded-WER mix of someone else dictating.

Rows with a known speaker only: LibriSpeech readers and AMI meeting speakers (the synthetic `dictation`
set has no speaker labels). Speakers are split into two folds; a threshold chosen on one fold (the lowest
with at most `--fa` false accepts, pooled over cells) is applied to the other, so every reported FA/FR
and guarded WER is on speakers the threshold never saw.

  python -m asrbench.cleanup ...                         # corpus, prep and decode as for cleanup
  python -m asrbench.speaker_check fetch --models-dir D  # the pinned files (User-Agent marmalade-research-bot)
  python -m asrbench.speaker_check score --out C --models-dir D --models campplus,redimnet2-b2 [--int8]
  python -m asrbench.speaker_check report --out C --models campplus,redimnet2-b2 [--int8]
  python -m asrbench.speaker_check quantize --models-dir D --models campplus   # needs the onnx package

The 3D-Speaker and NeMo files take features computed outside the graph; sherpa-onnx's
`SpeakerEmbeddingExtractor` (the harness's `_sherpa_onnx`) computes them as in training. The WeSpeaker
files need per-utterance mean subtraction (CMN) on their fbank, which WeSpeaker's own front end applies and
sherpa-onnx's (v1.13.8) doesn't: without it ResNet34's different-speaker scores sit near 0.5 and its EER is
about 30 % on this bench. They get kaldi-native-fbank + CMN here (`wespeaker`). ReDimNet2 takes the
waveform. Embeddings are compared by cosine similarity.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import random
import re
import urllib.request
import zlib
from pathlib import Path

import numpy as np

SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/"
REDIMNET2 = "https://huggingface.co/lzrhahahahaha/ReDimNet2-ONNX/resolve/04f41495369d7798eb856999095c2b5f16c7ccc7/fp32/"
# name: (file, url, sha256, front end). sha256s from the sherpa-onnx release's checksum.txt and the HF
# LFS ids at the pinned revision (both 2026-11-19, as data-curator's records). ReDimNet2's ONNX is a
# community export of PalabraAI/redimnet2 v1.0.0 (MIT), not checked against the official weights here.
MODELS = {
    "campplus": ("3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx", SHERPA,
                 "98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5", "sherpa"),
    "redimnet2-b1": ("redimnet2-b1-vox2-lm.onnx", REDIMNET2 + "b1-vox2-lm.onnx",
                     "32b79540cc698fd37b0cb0d049eb855edfede3055f5a01af1c46fbef2cb82ba6", "wave"),
    "redimnet2-b2": ("redimnet2-b2-vox2-lm.onnx", REDIMNET2 + "b2-vox2-lm.onnx",
                     "3e8b2d636a93d6171ada61b8b51a9ce9758378c872e9f42eb41c0095f02b5a73", "wave"),
    "resnet34": ("wespeaker_en_voxceleb_resnet34.onnx", SHERPA,
                 "5ef208a9da1453335308a6b6f4e6dfbd7e183a38b604de0a57664f45d257fe94", "wespeaker"),
    "resnet34-lm": ("wespeaker_en_voxceleb_resnet34_LM.onnx", SHERPA,
                    "e9848563da86f263117134dfd7ad63c92355b37de492b55e325400c9d9c39012", "wespeaker"),
    "titanet-s": ("nemo_en_titanet_small.onnx", SHERPA,
                  "ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e", "sherpa"),
}
OTHER_CELLS = {"clean", "road-5"}  # where x7-lsother was decoded
SEED = 187


def model_path(models_dir: Path, name: str, int8: bool = False) -> Path:
    f = models_dir / MODELS[name][0]
    return f.with_suffix(".int8.onnx") if int8 else f


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


class Embedder:
    """One SV model: 16 kHz float audio in, a unit-length embedding out."""

    def __init__(self, path: Path, front: str, threads: int = 1):
        self.front = front
        if front == "wespeaker":
            import kaldi_native_fbank as knf

            self.knf = knf
        if front == "sherpa":
            from .backends import native

            s = native()
            self.ex = s.SpeakerEmbeddingExtractor(s.SpeakerEmbeddingExtractorConfig(model=str(path), num_threads=threads))
        else:  # wave, wespeaker: the ONNX graph itself
            import onnxruntime as ort

            so = ort.SessionOptions()
            so.intra_op_num_threads = threads
            self.sess = ort.InferenceSession(str(path), so, providers=["CPUExecutionProvider"])
            self.name = self.sess.get_inputs()[0].name

    def __call__(self, x: np.ndarray) -> np.ndarray:
        x = np.asarray(x, np.float32)
        if self.front == "sherpa":
            st = self.ex.create_stream()
            st.accept_waveform(16_000, x)
            st.input_finished()
            e = np.asarray(self.ex.compute(st), np.float32)
        elif self.front == "wespeaker":
            e = self.sess.run(None, {self.name: wespeaker_fbank(self.knf, x)[None]})[0][0]
        else:
            e = self.sess.run(None, {self.name: x[None]})[0][0]
        return e / (np.linalg.norm(e) + 1e-12)


def wespeaker_fbank(knf, x: np.ndarray) -> np.ndarray:
    """WeSpeaker's front end: 80-dim kaldi fbank of int16-scaled samples, no dither, mean-subtracted."""
    o = knf.FbankOptions()
    o.frame_opts.dither = 0
    o.frame_opts.samp_freq = 16_000
    o.mel_opts.num_bins = 80
    f = knf.OnlineFbank(o)
    f.accept_waveform(16_000, (x * 32768).tolist())
    f.input_finished()
    feats = np.stack([f.get_frame(i) for i in range(f.num_frames_ready)]).astype(np.float32)
    return feats - feats.mean(0)


def speaker_of(row: dict) -> str | None:
    """A row's speaker: the LibriSpeech reader or the AMI speaker id; None for unlabelled sets."""
    if row["set"].startswith("ls-"):
        return "ls-" + row["id"].split("/", 1)[1][len(row["set"]) + 1:].split("-")[0]
    m = re.search(r"_([MF][EO][EO]\d+)_", row["id"]) if row["set"].startswith("ami") else None
    return "ami-" + m.group(1) if m else None


def fold_of(spk: str) -> int:
    return zlib.crc32(spk.encode()) % 2


def impostor_of(row: dict, rows: list[dict]) -> dict | None:
    """Another speaker's row from the same corpus and fold (seeded per row), for its setup sample."""
    spk = speaker_of(row)
    pool = sorted({speaker_of(r) for r in rows if r["set"] == row["set"] and r.get("partner")} - {spk, None})
    pool = [s for s in pool if fold_of(s) == fold_of(spk)]
    if not pool:
        return None
    pick = pool[random.Random(f"{SEED}-imp-{row['id']}").randrange(len(pool))]
    return min((r for r in rows if speaker_of(r) == pick and r.get("partner")), key=lambda r: r["id"])


class _Speakers:
    """What `cleanup.enrol_sample("x7-sother", ...)` needs: the LibriSpeech readers of the manifest."""

    def __init__(self, out: Path):
        from . import cleanup

        self.out, self._speakers = out, None
        self.speakers = lambda: cleanup.Tools.speakers(self)


_job: dict = {}


def _init(models_dir: Path, names: list[str], int8: bool, out: Path) -> None:
    _job["emb"] = {n: Embedder(model_path(models_dir, n, int8), MODELS[n][3]) for n in names}
    _job["sp"] = _Speakers(out)


def _score_one(task) -> list[dict]:
    from . import cleanup
    from .session import HighPass, SoftAgc
    from .voxlock import lock_point

    row, imp = task
    hp = cleanup.hop_apply(cleanup.build(row)["mix"], HighPass())
    gained = cleanup.hop_apply(hp, SoftAgc())
    at = lock_point(gained)
    base = {"id": row["id"], "cell": row["cell"], "set": row["set"], "spk": speaker_of(row),
            "fold": fold_of(speaker_of(row)), "lock_s": None if at is None else round(at / cleanup.SR, 2)}
    if at is None:
        return [dict(base, model=n) for n in _job["emb"]]
    clips = {"user": cleanup.partner_sample(row), "imp": cleanup.partner_sample(imp) if imp else None,
             "other": cleanup.enrol_sample("x7-sother", row, _job["sp"]) if row["cell"] in OTHER_CELLS else None}
    out = []
    for n, emb in _job["emb"].items():
        live = emb(gained[:at])
        out.append(dict(base, model=n, **{k: None if c is None else round(float(live @ emb(c)), 5)
                                          for k, c in clips.items()}))
    return out


def score(args) -> None:
    from multiprocessing import Pool

    from .cleanup import load_manifest

    names = args.models.split(",")
    rows = [r for r in load_manifest(args.out, args.cells) if speaker_of(r) and r.get("partner")]
    every = [r for r in load_manifest(args.out) if speaker_of(r) and r.get("partner")]
    tasks = [(r, impostor_of(r, [x for x in every if x["cell"] == r["cell"]])) for r in rows]
    dst = args.out / "speaker"
    dst.mkdir(parents=True, exist_ok=True)
    files = {n: (dst / f"{n}{'-int8' if args.int8 else ''}.jsonl").open("w") for n in names}
    with Pool(args.workers, _init, (args.models_dir, names, args.int8, args.out)) as pool:
        for i, res in enumerate(pool.imap_unordered(_score_one, tasks, chunksize=4), 1):
            for r in res:
                files[r.pop("model")].write(json.dumps(r) + "\n")
            if i % 100 == 0:
                print(f"{i}/{len(tasks)}", flush=True)
    for f in files.values():
        f.close()


def eer(same: np.ndarray, diff: np.ndarray) -> float:
    """Equal error rate: where the false-reject and false-accept rates cross."""
    best = (2.0, 1.0)
    for t in np.unique(np.r_[same, diff]):
        fr, fa = float(np.mean(same < t)), float(np.mean(diff >= t))
        best = min(best, (abs(fr - fa), (fr + fa) / 2))
    return best[1]


def eer_interval(trials: list[dict], boot: int = 200) -> tuple[float, float]:
    """95 % interval of the pooled EER, resampling speakers (their trials move together)."""
    by: dict[str, list[dict]] = {}
    for r in trials:
        by.setdefault(r["spk"], []).append(r)
    spks = sorted(by)
    rng = np.random.default_rng(14)
    vals = []
    for _ in range(boot):
        t = [r for k in rng.choice(len(spks), len(spks)) for r in by[spks[k]]]
        vals.append(eer(np.array([r["user"] for r in t]), np.array([r["imp"] for r in t])))
    lo, hi = np.percentile(vals, [2.5, 97.5])
    return float(lo), float(hi)


def threshold_at(diff: np.ndarray, fa: float) -> float:
    """The lowest threshold that lets through at most `fa` of the impostor scores."""
    d = np.sort(diff)
    k = int(np.floor(fa * len(d)))
    return float(d[len(d) - k - 1]) + 1e-6 if k < len(d) else float(d[0])


def report(args) -> None:
    from .cleanup import paired, utt_stats

    def res(engine: str, cand: str, cell: str) -> dict:
        p = args.out / "results" / engine / cand / f"{cell}.jsonl"
        return {json.loads(l)["id"]: json.loads(l) for l in p.open()} if p.exists() else {}

    def wer(rows: list[dict]) -> float:
        st = [utt_stats(r) for r in rows]
        return 100 * sum(s["err"] for s in st) / max(1, sum(s["n"] for s in st))

    engines = args.engines.split(",")
    for name in args.models.split(","):
        tag = name + ("-int8" if args.int8 else "")
        rows = [json.loads(l) for l in (args.out / "speaker" / f"{tag}.jsonl").open()]
        trials = [r for r in rows if r.get("user") is not None and r.get("imp") is not None]
        cells = sorted({r["cell"] for r in rows})
        th = {}
        for f in (0, 1):  # threshold from the other fold
            th[1 - f] = threshold_at(np.array([r["imp"] for r in trials if r["fold"] == f]), args.fa)
        print(f"#### {tag}: thresholds (from the other fold) {th[0]:.3f} / {th[1]:.3f}")
        pooled = 100 * eer(np.array([r["user"] for r in trials]), np.array([r["imp"] for r in trials]))
        print(f"  pooled EER {pooled:.1f} % [{' – '.join(f'{100 * v:.1f}' for v in eer_interval(trials))}] (95 %, speakers resampled)")
        accept = lambda r, k: r[k] >= th[r["fold"]]
        for cell in cells + ["all"]:
            t = [r for r in trials if cell in ("all", r["cell"])]
            fr = 100 * np.mean([not accept(r, "user") for r in t])
            fa = 100 * np.mean([accept(r, "imp") for r in t])
            e = 100 * eer(np.array([r["user"] for r in t]), np.array([r["imp"] for r in t]))
            nolock = sum(r["lock_s"] is None for r in rows if cell in ("all", r["cell"]))
            print(f"  {cell:12s} n {len(t):4d} (no lock {nolock:3d}) EER {e:5.1f} %  held-out FA {fa:5.1f} %  FR {fr:5.1f} %"
                  f"  {'ok' if fa < 5 and fr < 10 else '--'}")
        by = {r["id"]: r for r in rows}
        for engine in engines:
            for cell in cells:
                live, lock = res(engine, "x7-live", cell), res(engine, "x7-lsample", cell)
                ids = [i for i in by if by[i]["cell"] == cell and i in live and i in lock]
                if not ids:
                    continue
                pick = [lock[i] if by[i].get("user") is not None and accept(by[i], "user") else live[i] for i in ids]
                p = paired([live[i] for i in ids], pick)
                line = (f"  {engine:22s} {cell:12s} user n {len(ids)}: live {wer([live[i] for i in ids]):5.2f}"
                        f"  perfect {wer([lock[i] for i in ids]):5.2f}  guarded {wer(pick):5.2f}"
                        f" ({p['diff']:+.2f} [{p['lo']:+.2f}, {p['hi']:+.2f}] vs live)")
                other = res(engine, "x7-lsother", cell)
                oids = [i for i in ids if i in other and by[i].get("other") is not None]
                if oids:
                    opick = [other[i] if accept(by[i], "other") else live[i] for i in oids]
                    line += (f" | someone else n {len(oids)}: live (perfect) {wer([live[i] for i in oids]):5.2f}"
                             f"  their print {wer([other[i] for i in oids]):5.2f}  guarded {wer(opick):5.2f}"
                             f"  let through {100 * np.mean([accept(by[i], 'other') for i in oids]):4.1f} %")
                print(line)


def fetch(args) -> None:
    args.models_dir.mkdir(parents=True, exist_ok=True)
    for name in args.models.split(","):
        f, url, digest, _ = MODELS[name]
        dst = args.models_dir / f
        if not dst.exists():
            req = urllib.request.Request(url + f if url.endswith("/") else url,
                                         headers={"User-Agent": "marmalade-research-bot"})
            with urllib.request.urlopen(req) as r, open(dst.with_suffix(".part"), "wb") as o:
                o.write(r.read())
            dst.with_suffix(".part").replace(dst)
        if sha256(dst) != digest:
            raise SystemExit(f"{f}: sha256 mismatch")
        print(f"{name}: {f} ok")


def quantize(args) -> None:
    """int8 dynamic quantisation (weights int8, activations quantised at run time), metadata kept."""
    import onnx
    from onnxruntime.quantization import QuantType, quantize_dynamic

    for name in args.models.split(","):
        src, dst = model_path(args.models_dir, name), model_path(args.models_dir, name, True)
        # ReDimNet2's community export keeps a stale value_info shape that fails the quantiser's shape
        # inference; quantise a copy without value_info (shapes are re-inferred).
        tmp = dst.with_suffix(".src.onnx")
        m = onnx.load(str(src))
        del m.graph.value_info[:]
        onnx.save(m, str(tmp))
        # Keep a waveform model's front end (STFT and mel filters, `model.spec.*` in ReDimNet2) in float:
        # quantised, its EER went from 4 % to 36 % on this bench.
        front = [n.name for n in m.graph.node if any(i.startswith("model.spec.") for i in n.input)]
        quantize_dynamic(str(tmp), str(dst), weight_type=QuantType.QInt8, nodes_to_exclude=front)
        tmp.unlink()
        meta = {p.key: p.value for p in onnx.load(str(src), load_external_data=False).metadata_props}
        m = onnx.load(str(dst))
        if {p.key for p in m.metadata_props} != set(meta):  # sherpa-onnx reads its settings from these
            del m.metadata_props[:]
            onnx.helper.set_model_props(m, meta)
            onnx.save(m, str(dst))
        print(f"{name}: {src.stat().st_size / 1e6:.1f} MB -> {dst.stat().st_size / 1e6:.1f} MB"
              f" ({len(front)} front-end nodes kept in float)")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for c in ("fetch", "score", "report", "quantize"):
        p = sub.add_parser(c)
        p.add_argument("--models", default=",".join(MODELS))
        p.add_argument("--models-dir", type=Path)
        p.add_argument("--out", type=Path)
        p.add_argument("--int8", action="store_true")
    sub.choices["score"].add_argument("--cells", default="")
    sub.choices["score"].add_argument("--workers", type=int, default=4)
    sub.choices["report"].add_argument("--fa", type=float, default=0.05)
    sub.choices["report"].add_argument("--engines", default="parakeet-ultra,parakeet-tdt-110m-en")
    args = ap.parse_args()
    {"fetch": fetch, "score": score, "report": report, "quantize": quantize}[args.cmd](args)


if __name__ == "__main__":
    main()
