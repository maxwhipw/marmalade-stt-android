"""How much does each of Parakeet Ultra's 24 encoder layers matter? (#115)

    python ultra_layers.py --inputs DIR --harness DIR --out layers.json [--drop single|top|none|<list>]

Loads Ultra in NeMo as tools/parakeet-ultra/convert.py does (NVIDIA's v3 `.nemo` for the graph, Moondream's
weights), then transcribes asr-bench test sets with encoder layers removed and no retraining:

- `single`: each layer alone (24 runs), the cheap map of which layers a distilled student could lose;
- `top`: the top 1, 2, 4, 6 and 8 layers;
- comma lists separated by `;` (`--drop "10,14;1,2,3,4"`): each set, once.

Every run also scores the full model, so the WER differences are paired on the same clips with the same
decoder (NeMo's greedy TDT over features computed once, in length-sorted batches; not sherpa-onnx's, and
without the app's VAD: a relative map, not the app's absolute WER).
`--inputs` holds `parakeet-tdt-0.6b-v3.nemo` and Ultra's `model.safetensors` (convert.py fetches and checks
both). `--harness` is an asr-bench harness dir one level under its work dir, whose `../data/<set>/manifest.jsonl`
paths resolve from there.
"""

import argparse
import json
import random
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "parakeet-ultra"))
sys.path.insert(0, str(HERE.parent / "asr-bench"))

# FLEURS de and es have 50 clips in the harness: the whole set.
DEFAULT_SETS = "ls-other:100,ami-ihm:100,fleurs-en:100,fleurs-de:50,fleurs-es:50,fleurs-it:60,fleurs-pl:60,fleurs-ru:60"


def load_ultra(inputs: Path, device: str):
    import nemo.collections.asr as nemo_asr
    import torch
    from convert import load_ultra_into

    torch.set_grad_enabled(False)
    model = nemo_asr.models.ASRModel.restore_from(
        restore_path=str(inputs / "parakeet-tdt-0.6b-v3.nemo"), map_location="cpu")
    load_ultra_into(model, inputs / "model.safetensors")
    return model.eval().to(device)


def read_sets(harness: Path, spec: str, seed: int = 115) -> dict[str, list[dict]]:
    """{set: [rows]}: the first n rows of a seeded shuffle of each manifest, audio paths made absolute."""
    sets = {}
    for item in spec.split(","):
        name, n = item.split(":")
        rows = [json.loads(line) for line in (harness / ".." / "data" / name / "manifest.jsonl").open()]
        random.Random(seed).shuffle(rows)
        for r in rows:
            r["audio"] = str((harness / r["audio"]).resolve())
        sets[name] = rows[: int(n)]
    return sets


def set_layers(model, keep: list):
    """Keep only the encoder layers in `keep` (module list), as if the others were never there."""
    import torch

    enc = model.encoder
    enc.layers = torch.nn.ModuleList(keep)
    enc.layer_drop_probs = [0.0] * len(keep)
    enc.n_layers = len(keep)


def featurize(model, sets, device: str) -> dict[str, list]:
    """{set: [(features (128, frames), frames)]}: the model's own preprocessor, once per clip."""
    import librosa
    import soundfile
    import torch

    feats = {}
    for name, rows in sets.items():
        out = []
        for r in rows:
            audio, sr = soundfile.read(r["audio"], dtype="float32", always_2d=True)
            audio = audio.mean(axis=1)
            if sr != 16000:
                audio = librosa.resample(audio, orig_sr=sr, target_sr=16000)
            x = torch.from_numpy(audio).to(device)[None]
            f, n = model.preprocessor(input_signal=x, length=torch.tensor([x.shape[1]], device=device))
            out.append((f[0, :, : int(n[0])], int(n[0])))
        feats[name] = out
    return feats


def transcribe(model, feats, batch: int) -> dict[str, list[str]]:
    """Encoder and greedy TDT decode over cached features, in length-sorted batches (same batches every run)."""
    import torch

    out = {}
    for name, items in feats.items():
        order = sorted(range(len(items)), key=lambda i: items[i][1])
        texts = [""] * len(items)
        for b in range(0, len(order), batch):
            ix = order[b : b + batch]
            n = max(items[i][1] for i in ix)
            x = torch.zeros(len(ix), items[ix[0]][0].shape[0], n, device=items[ix[0]][0].device)
            for j, i in enumerate(ix):
                x[j, :, : items[i][1]] = items[i][0]
            lens = torch.tensor([items[i][1] for i in ix], device=x.device)
            enc, enc_len = model.encoder(audio_signal=x, length=lens)
            hyps = model.decoding.rnnt_decoder_predictions_tensor(encoder_output=enc, encoded_lengths=enc_len)
            if isinstance(hyps, tuple):
                hyps = hyps[0]
            for j, i in enumerate(ix):
                texts[i] = hyps[j].text
        out[name] = texts
    return out


def score(sets, hyps) -> dict:
    """Per set: pooled normalised WER and per-utterance (errors, words) for paired comparisons."""
    import jiwer
    from asrbench.score import normalise

    res = {}
    for name, rows in sets.items():
        per = []
        for r, h in zip(rows, hyps[name]):
            ref, hyp = normalise(r["text"], r["lang"]), normalise(h, r["lang"])
            words = len(ref.split())
            if not words or not hyp:
                errs = len(hyp.split()) if not words else words
            else:
                m = jiwer.process_words(ref, hyp)
                errs = m.substitutions + m.deletions + m.insertions
            per.append((errs, words))
        e, w = sum(p[0] for p in per), sum(p[1] for p in per)
        res[name] = {"wer": 100 * e / max(w, 1), "per": per}
    return res


def paired_delta(base: list, test: list, n: int = 2000, seed: int = 0) -> dict:
    """Pooled WER difference test − base in points, with a 95 % bootstrap interval over utterances."""
    rng = random.Random(seed)
    idx = range(len(base))

    def d(ix):
        w = sum(base[i][1] for i in ix)
        return 100 * (sum(test[i][0] for i in ix) - sum(base[i][0] for i in ix)) / max(w, 1)

    boots = sorted(d([rng.choice(idx) for _ in idx]) for _ in range(n))
    return {"delta": d(list(idx)), "lo": boots[int(0.025 * n)], "hi": boots[int(0.975 * n)]}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--inputs", type=Path, required=True)
    ap.add_argument("--harness", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--sets", default=DEFAULT_SETS)
    ap.add_argument("--drop", default="single")
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--device", default="cuda")
    args = ap.parse_args()

    model = load_ultra(args.inputs, args.device)
    layers = list(model.encoder.layers)
    n = len(layers)
    sets = read_sets(args.harness.resolve(), args.sets)

    if args.drop == "single":
        plans = [[k] for k in range(n)]
    elif args.drop == "top":
        plans = [list(range(n - t, n)) for t in (1, 2, 4, 6, 8)]
    elif args.drop == "none":
        plans = []
    else:
        plans = [[int(k) for k in plan.split(",")] for plan in args.drop.split(";")]

    feats = featurize(model, sets, args.device)
    t0 = time.time()
    base = score(sets, transcribe(model, feats, args.batch))
    print(f"full: " + " ".join(f"{s} {v['wer']:.2f}" for s, v in base.items()), f"({time.time() - t0:.0f} s)", flush=True)
    result = {"layers": n, "sets": {s: len(r) for s, r in sets.items()},
              "full": {s: v["wer"] for s, v in base.items()}, "runs": []}
    for drop in plans:
        set_layers(model, [l for i, l in enumerate(layers) if i not in drop])
        t0 = time.time()
        sc = score(sets, transcribe(model, feats, args.batch))
        deltas = {s: paired_delta(base[s]["per"], sc[s]["per"]) for s in sets}
        result["runs"].append({"drop": drop, "wer": {s: v["wer"] for s, v in sc.items()}, "delta": deltas})
        print(f"drop {drop}: " + " ".join(f"{s} {d['delta']:+.2f}" for s, d in deltas.items()),
              f"({time.time() - t0:.0f} s)", flush=True)
        args.out.write_text(json.dumps(result, indent=1))
    set_layers(model, layers)
    args.out.write_text(json.dumps(result, indent=1))


if __name__ == "__main__":
    main()
