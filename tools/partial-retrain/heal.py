"""Heal Parakeet Ultra after dropping encoder layers: distil only the layers above the cut (#115).

    python heal.py --inputs DIR --harness DIR --audio DIR --drop 2,4,15,17 [--train 3,5,16,18] --minutes 45 --out run.json

The student is Ultra with the `--drop` layers removed. Everything below the lowest dropped layer, the
subsampling front end, the decoder and the joiner stay frozen; the student's remaining layers above the cut
(or only the `--train` ones) are trained to reproduce the full model's encoder output (MSE over the valid frames, no labels; the log
shows it relative to the target's mean square). That is the
marmalade-tts-android #14 recipe moved to STT: the teacher's own outputs are the targets, so any openly
licensed speech works, transcribed or not.

Training audio: every `*.flac` / `*.wav` under `--audio` (e.g. LibriSpeech train-clean-100, CC-BY-4.0), cut
into random crops of at most `--crop` seconds. The shared frozen bottom runs once per batch for both models.
Afterwards the student is scored on the asr-bench sets of `ultra_layers.py` against the full model, before
and after healing (paired differences), and the trained layers are saved next to `--out`.

Runs on one GPU (ROCm or CUDA) in bf16 autocast. The trained layers' LayerNorms run as plain ops: on gfx1151
(ROCm 7.13) the fused LayerNorm backward intermittently returns NaN gradients (marmalade-tts-android X2); any
step with a non-finite loss or gradient is skipped and counted.
"""

import argparse
import json
import math
import random
import time
from pathlib import Path

import ultra_layers as U


class PlainLayerNorm:
    """Factory: a LayerNorm with the same parameters, computed with plain tensor ops."""

    @staticmethod
    def swap(module):
        import torch

        class LN(torch.nn.Module):
            def __init__(self, ln):
                super().__init__()
                self.eps = ln.eps
                self.weight = ln.weight
                self.bias = ln.bias

            def forward(self, x):
                mean = x.mean(-1, keepdim=True)
                var = (x - mean).pow(2).mean(-1, keepdim=True)
                y = (x - mean) * torch.rsqrt(var + self.eps)
                return y * self.weight + (self.bias if self.bias is not None else 0)

        for name, child in list(module.named_children()):
            if isinstance(child, torch.nn.LayerNorm):
                setattr(module, name, LN(child))
            else:
                PlainLayerNorm.swap(child)


def audio_files(root: Path) -> list[Path]:
    return sorted(p for p in root.rglob("*") if p.suffix in (".flac", ".wav"))


def batches(files: list[Path], crop_s: float, batch_s: float, seed: int):
    """Endless batches of float32 16 kHz crops, about batch_s seconds of audio each."""
    import soundfile

    rng = random.Random(seed)
    while True:
        rng.shuffle(files)
        out, total = [], 0.0
        for f in files:
            audio, sr = soundfile.read(str(f), dtype="float32", always_2d=True)
            audio = audio.mean(axis=1)
            assert sr == 16000, f
            n = int(crop_s * sr)
            if len(audio) > n:
                start = rng.randrange(len(audio) - n)
                audio = audio[start : start + n]
            out.append(audio)
            total += len(audio) / sr
            if total >= batch_s:
                yield out
                out, total = [], 0.0


def encode_parts(model, feats, flen, cut: int):
    """The frozen front end and layers below `cut` (as ConformerEncoder.forward_internal, not streaming):
    (hidden, pos_emb, pad_mask, att_mask, lengths)."""
    import torch

    enc = model.encoder
    h, length = enc.pre_encode(x=feats.transpose(1, 2), lengths=flen)
    length = length.to(torch.int64)
    enc.update_max_seq_length(seq_length=h.size(1), device=h.device)
    h, pos = enc.pos_enc(x=h, cache_len=0)
    pad_mask, att_mask = enc._create_masks(att_context_size=enc.att_context_size, padding_length=length,
                                           max_audio_length=h.size(1), offset=None, device=h.device)
    for layer in enc.layers[:cut]:
        h = layer(x=h, att_mask=att_mask, pos_emb=pos, pad_mask=pad_mask)
    return h, pos, pad_mask, att_mask, length


def run_top(layers, h, pos, pad_mask, att_mask):
    for layer in layers:
        h = layer(x=h, att_mask=att_mask, pos_emb=pos, pad_mask=pad_mask)
    return h


def main() -> None:
    import copy

    import numpy as np
    import torch

    ap = argparse.ArgumentParser()
    ap.add_argument("--inputs", type=Path, required=True)
    ap.add_argument("--harness", type=Path, required=True)
    ap.add_argument("--audio", type=Path, required=True)
    ap.add_argument("--drop", required=True, help="comma list of encoder layers to remove")
    ap.add_argument("--train", help="comma list of the (original) layers to train; default every kept layer above the cut")
    ap.add_argument("--minutes", type=float, default=45)
    ap.add_argument("--lr", type=float, default=1e-4)
    ap.add_argument("--crop", type=float, default=16)
    ap.add_argument("--batch-seconds", type=float, default=160)
    ap.add_argument("--sets", default=U.DEFAULT_SETS)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--seed", type=int, default=115)
    ap.add_argument("--device", default="cuda")
    args = ap.parse_args()
    torch.manual_seed(args.seed)
    dev = args.device

    teacher = U.load_ultra(args.inputs, dev)
    torch.set_grad_enabled(True)
    drop = sorted(int(k) for k in args.drop.split(","))
    cut = drop[0]
    layers = list(teacher.encoder.layers)
    teacher_top = layers[cut:]
    kept = [i for i in range(len(layers)) if i >= cut and i not in drop]
    train = [int(k) for k in args.train.split(",")] if args.train else kept
    assert set(train) <= set(kept), (train, kept)
    student_top = torch.nn.ModuleList(copy.deepcopy([layers[i] for i in kept]))
    for p in [*teacher.parameters(), *student_top.parameters()]:
        p.requires_grad_(False)
    params = []
    for i, layer in zip(kept, student_top):
        if i in train:
            PlainLayerNorm.swap(layer)
            params += list(layer.parameters())
    for p in params:
        p.requires_grad_(True)
    student_top.eval()  # no dropout; batch norms keep their running statistics
    print(f"cut at {cut}, student top {len(student_top)} layers (teacher {len(teacher_top)}), "
          f"{sum(p.numel() for p in params) / 1e6:.1f} M trainable", flush=True)

    sets = U.read_sets(args.harness.resolve(), args.sets)
    with torch.no_grad():
        feats = U.featurize(teacher, sets, dev)
        base = U.score(sets, U.transcribe(teacher, feats, 16))
        U.set_layers(teacher, layers[:cut] + list(student_top))
        before = U.score(sets, U.transcribe(teacher, feats, 16))
        U.set_layers(teacher, layers)
    log = {"drop": drop, "cut": cut, "train": train, "full": {s: v["wer"] for s, v in base.items()},
           "before": {s: v["wer"] for s, v in before.items()},
           "before_delta": {s: U.paired_delta(base[s]["per"], before[s]["per"]) for s in sets}}
    print("before: " + " ".join(f"{s} {d['delta']:+.2f}" for s, d in log["before_delta"].items()), flush=True)

    files = audio_files(args.audio)
    opt = torch.optim.AdamW(params, lr=args.lr, weight_decay=0.0)
    gen = batches(files, args.crop, args.batch_seconds, args.seed)
    t0, step, skipped, seen_s, losses = time.time(), 0, 0, 0.0, []
    budget = args.minutes * 60
    warm_s = 0.05 * budget  # warm-up: the first 5 % of the time budget
    while time.time() - t0 < budget:
        clips = next(gen)
        n = max(len(c) for c in clips)
        x = torch.zeros(len(clips), n, device=dev)
        for i, c in enumerate(clips):
            x[i, : len(c)] = torch.from_numpy(c)
        lens = torch.tensor([len(c) for c in clips], device=dev)
        elapsed = time.time() - t0
        lr = args.lr * min(1.0, elapsed / warm_s) * 0.5 * (1 + math.cos(math.pi * elapsed / budget))
        for g in opt.param_groups:
            g["lr"] = lr
        with torch.no_grad():
            fb, flen = teacher.preprocessor(input_signal=x, length=lens)
        with torch.autocast(dev, dtype=torch.bfloat16):
            with torch.no_grad():
                h, pos, pm, am, length = encode_parts(teacher, fb, flen, cut)
                target = run_top(teacher_top, h, pos, pm, am).float()
            pred = run_top(student_top, h, pos, pm, am).float()
        valid = (~pm).unsqueeze(-1).float()
        loss = (((pred - target) ** 2) * valid).sum() / (valid.sum() * pred.size(-1))
        rel = float(loss.detach() / ((target ** 2 * valid).sum() / (valid.sum() * pred.size(-1))))
        opt.zero_grad(set_to_none=True)
        loss.backward()
        gnorm = torch.nn.utils.clip_grad_norm_(params, 1.0)
        if not (torch.isfinite(loss) and torch.isfinite(gnorm)):
            skipped += 1
            opt.zero_grad(set_to_none=True)
        else:
            opt.step()
            losses.append(rel)
        step += 1
        seen_s += float(lens.sum()) / 16000
        if step % 50 == 0:
            print(f"step {step} rel. error {np.mean(losses[-50:]):.4f} lr {lr:.2e} audio {seen_s / 3600:.2f} h "
                  f"skipped {skipped} ({time.time() - t0:.0f} s)", flush=True)

    train_minutes = (time.time() - t0) / 60
    torch.set_grad_enabled(False)
    U.set_layers(teacher, layers[:cut] + list(student_top))
    after = U.score(sets, U.transcribe(teacher, feats, 16))
    log.update({"after": {s: v["wer"] for s, v in after.items()},
                "after_delta": {s: U.paired_delta(base[s]["per"], after[s]["per"]) for s in sets},
                "steps": step, "skipped": skipped, "audio_hours": seen_s / 3600, "train_minutes": train_minutes,
                "rel_error_first": float(np.mean(losses[:50])) if losses else None,
                "rel_error_last": float(np.mean(losses[-50:])) if losses else None,
                "trainable_m": sum(p.numel() for p in params) / 1e6, "lr": args.lr, "crop": args.crop,
                "batch_seconds": args.batch_seconds, "audio_dir": str(args.audio), "files": len(files)})
    print("after: " + " ".join(f"{s} {d['delta']:+.2f}" for s, d in log["after_delta"].items()), flush=True)
    args.out.write_text(json.dumps(log, indent=1))
    torch.save({k: v.cpu() for k, v in student_top.state_dict().items()}, args.out.with_suffix(".pt"))


if __name__ == "__main__":
    main()
