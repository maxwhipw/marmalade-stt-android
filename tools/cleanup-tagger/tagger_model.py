"""The cleanup tagger (#167): the Granite formatter's Transformer (#33) with a fourth label, delete.

Per word it predicts delete (keep / drop), case and the mark after it (format_data's merge outputs stay
in the head, untrained, so a formatter checkpoint loads as is). Training starts from the formatter's
weights; case and mark losses count only on words that stay.

    python tagger_model.py train --data d-*.pt --val v.pt --out DIR [--init formatter/model.pt] [--threads 4]
    python tagger_model.py export --out DIR                       # DIR/tagger.onnx, tagger.int8.onnx
    python tagger_model.py run --out DIR --tokenizer tokenizer.json --gold gold.jsonl --to OUT.jsonl \
        [--onnx tagger.int8.onnx] [--input raw|raw_punct] [--threshold 0.5]
    python tagger_model.py dump-ids --tokenizer tokenizer.json --gold gold.jsonl --to ids.txt   # phone/tagger_bench input
"""

import argparse
import json
import math
import sys
import time
from pathlib import Path

import torch
from torch import nn

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "asr-bench" / "granite"))
import format_model as fm  # noqa: E402
import tagger_data as td  # noqa: E402

N_OUT = fm.N_CASE + fm.N_PUNCT + fm.N_MERGE + 2  # case 0:3, punct 3:9, (merge 9:11), delete 11:13


class Tagger(fm.Formatter):
    def __init__(self, **config):
        super().__init__(**config)
        self.head = nn.Linear(self.config["dim"], N_OUT)


def init_from_formatter(model: Tagger, path: Path) -> None:
    state = torch.load(path)["state"]
    w, b = state.pop("head.weight"), state.pop("head.bias")
    model.load_state_dict(state, strict=False)
    with torch.no_grad():
        model.head.weight[: w.shape[0]] = w
        model.head.bias[: b.shape[0]] = b


def _example(data, i):
    t0, t1 = data["tok_off"][i].item(), data["tok_off"][i + 1].item()
    w0, w1 = data["word_off"][i].item(), data["word_off"][i + 1].item()
    return (data["ids"][t0:t1].long(), data["starts"][w0:w1].long(), data["case"][w0:w1].long(),
            data["punct"][w0:w1].long(), data["delete"][w0:w1].long())


def batches(data, batch_tokens, shuffle, seed):
    # format_model.batches with our example reader
    fm_example, fm._example = fm._example, _example
    try:
        yield from fm.batches(data, batch_tokens, shuffle, seed)
    finally:
        fm._example = fm_example


def losses(model, batch, w_delete):
    ids, mask, rows, cols, case, punct, delete = batch
    logits = model(ids, mask)[rows, cols]
    ce = nn.functional.cross_entropy
    ld = ce(logits[:, 11:13], delete)
    lc = ce(logits[:, :3], case, ignore_index=td.IGNORE)
    lp = ce(logits[:, 3:9], punct, ignore_index=td.IGNORE)
    return w_delete * ld + lc + lp, (ld, lc, lp), logits


@torch.no_grad()
def evaluate(model, data):
    model.eval()
    t = {"loss": 0.0, "words": 0, "kept": 0, "case": 0, "punct": 0, "tp": 0, "fp": 0, "fn": 0}
    for batch in batches(data, 16384, False, 0):
        loss, _, logits = losses(model, batch, 1.0)
        case, punct, delete = batch[4], batch[5], batch[6]
        n = len(delete)
        t["loss"] += loss.item() * n
        t["words"] += n
        pd = logits[:, 11:13].argmax(-1)
        t["tp"] += ((pd == 1) & (delete == 1)).sum().item()
        t["fp"] += ((pd == 1) & (delete == 0)).sum().item()
        t["fn"] += ((pd == 0) & (delete == 1)).sum().item()
        keep = delete == 0
        t["kept"] += keep.sum().item()
        t["case"] += (logits[keep, :3].argmax(-1) == case[keep]).sum().item()
        t["punct"] += (logits[keep, 3:9].argmax(-1) == punct[keep]).sum().item()
    model.train()
    p = t["tp"] / max(1, t["tp"] + t["fp"])
    r = t["tp"] / max(1, t["tp"] + t["fn"])
    return {"loss": t["loss"] / t["words"], "del_p": p, "del_r": r, "del_f1": 2 * p * r / max(1e-9, p + r),
            "case": t["case"] / t["kept"], "punct": t["punct"] / t["kept"]}


def load_data(paths):
    parts = [torch.load(p) for p in paths]
    out = {k: torch.cat([p[k] for p in parts]) for k in ("ids", "starts", "case", "punct", "delete")}
    for key, base in (("tok_off", "ids"), ("word_off", "starts")):
        offs, total = [torch.zeros(1, dtype=torch.int64)], 0
        for p in parts:
            offs.append(p[key][1:] + total)
            total += len(p[base])
        out[key] = torch.cat(offs)
    return out


def train(args) -> None:
    torch.manual_seed(167)
    torch.set_num_threads(args.threads)
    data, val = load_data(args.data), load_data(args.val)
    model = Tagger(dim=args.dim, layers=args.layers, heads=args.heads, ff=args.ff)
    if args.init:
        init_from_formatter(model, args.init)
    print(f"{sum(p.numel() for p in model.parameters()) / 1e6:.2f} M parameters; "
          f"{len(data['tok_off']) - 1} examples; init {args.init}", flush=True)
    print(f"val before: {json.dumps({k: round(x, 4) for k, x in evaluate(model, val).items()})}", flush=True)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    steps = int(args.epochs * len(data["ids"]) / (args.batch_tokens * 0.8))
    warm = min(1000, steps // 10)
    sched = torch.optim.lr_scheduler.LambdaLR(
        opt, lambda s: min(1.0, (s + 1) / warm) * max(0.05, 0.5 * (1 + math.cos(math.pi * min(1.0, s / steps)))))
    args.out.mkdir(parents=True, exist_ok=True)
    step, t0, best = 0, time.time(), None
    for epoch in range(math.ceil(args.epochs)):
        for batch in batches(data, args.batch_tokens, True, epoch):
            loss, (ld, lc, lp), _ = losses(model, batch, args.w_delete)
            opt.zero_grad()
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            step += 1
            if step % 200 == 0:
                print(f"step {step}/{steps} loss {loss.item():.4f} (del {ld.item():.3f} case {lc.item():.3f} "
                      f"punct {lp.item():.3f}) {time.time() - t0:.0f}s", flush=True)
            if step % args.eval_every == 0 or step >= steps:
                v = evaluate(model, val)
                print(f"val step {step}: {json.dumps({k: round(x, 4) for k, x in v.items()})}", flush=True)
                if best is None or v["loss"] < best:
                    best = v["loss"]
                    torch.save({"config": model.config, "state": model.state_dict(), "step": step, "val": v},
                               args.out / "model.pt")
            if step >= steps:
                return


def export(args) -> None:
    from onnxruntime.quantization import QuantType, quantize_dynamic

    ckpt = torch.load(args.out / "model.pt")
    model = Tagger(**ckpt["config"])
    model.load_state_dict(ckpt["state"])
    model.eval()
    ids = torch.randint(1, fm.VOCAB, (1, 37))
    with torch.no_grad():
        assert torch.allclose(model(ids), fm._Export(model)(ids), atol=1e-4)
    fp32 = args.out / "tagger.onnx"
    torch.onnx.export(fm._Export(model), (ids,), str(fp32), input_names=["ids"], output_names=["logits"],
                      dynamic_axes={"ids": {1: "tokens"}, "logits": {1: "tokens"}}, opset_version=17, dynamo=False)
    quantize_dynamic(str(fp32), str(args.out / "tagger.int8.onnx"), weight_type=QuantType.QInt8)
    print(f"{fp32} and tagger.int8.onnx written")


def encode(tok, words: list[str]) -> tuple[list[int], list[int]]:
    """Token ids for the words (each as " word"), at most 256, and each kept word's first-token index."""
    ids, starts = [], []
    for w in words:
        e = tok.encode(" " + w, add_special_tokens=False).ids
        if len(ids) + len(e) > 256:
            break
        starts.append(len(ids))
        ids += e
    return ids, starts


class Runner:
    """Text in, clean text out, with the PyTorch checkpoint or an ONNX file."""

    def __init__(self, out: Path, tokenizer: Path, onnx: Path | None, threshold: float, threads: int = 1):
        from tokenizers import Tokenizer

        self.tok = Tokenizer.from_file(str(tokenizer))
        self.threshold = threshold
        if onnx:
            import onnxruntime as ort

            so = ort.SessionOptions()
            so.intra_op_num_threads = threads
            so.add_session_config_entry("session.x64quantprecision", "1")  # the phone's int8 math (#104)
            self.sess = ort.InferenceSession(str(onnx), so, providers=["CPUExecutionProvider"])
            self.model = None
        else:
            torch.set_num_threads(threads)
            ckpt = torch.load(out / "model.pt")
            self.model = Tagger(**ckpt["config"])
            self.model.load_state_dict(ckpt["state"])
            self.model.eval()

    def __call__(self, text: str) -> str:
        words = td.strip(text)
        if not words:
            return ""
        ids, starts = encode(self.tok, words)
        words = words[: len(starts)]
        if self.model is None:
            import numpy as np

            logits = torch.from_numpy(self.sess.run(None, {"ids": np.array([ids], dtype=np.int64)})[0][0])
        else:
            with torch.no_grad():
                logits = self.model(torch.tensor([ids]))[0]
        logits = logits[starts]
        p_del = torch.softmax(logits[:, 11:13], -1)[:, 1]
        delete = (p_del > self.threshold).long().tolist()
        if all(delete):  # never delete a whole utterance
            delete = [0] * len(delete)
        return td.apply(words, delete, logits[:, :3].argmax(-1).tolist(), logits[:, 3:9].argmax(-1).tolist())


def run(args) -> None:
    runner = Runner(args.out, args.tokenizer, args.onnx, args.threshold, args.threads)
    items = [json.loads(line) for line in args.gold.read_text().splitlines() if line.strip()]
    with open(args.to, "w") as f:
        for it in items:
            text = it.get(args.input) or it["raw"]
            t = time.perf_counter()
            out = runner(text)
            ms = (time.perf_counter() - t) * 1000
            f.write(json.dumps({"id": it["id"], "output": out, "ms": round(ms, 3)}, ensure_ascii=False) + "\n")
    print(f"{len(items)} items -> {args.to}", file=sys.stderr)


def dump_ids(args) -> None:
    from tokenizers import Tokenizer

    tok = Tokenizer.from_file(str(args.tokenizer))
    items = [json.loads(line) for line in args.gold.read_text().splitlines() if line.strip()]
    with open(args.to, "w") as f:
        for it in items:
            f.write(" ".join(map(str, encode(tok, td.strip(it["raw"]))[0])) + "\n")


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    t = sub.add_parser("train")
    t.add_argument("--data", type=Path, nargs="+", required=True)
    t.add_argument("--val", type=Path, nargs="+", required=True)
    t.add_argument("--out", type=Path, required=True)
    t.add_argument("--init", type=Path, help="a formatter model.pt to start from")
    t.add_argument("--threads", type=int, default=4)
    t.add_argument("--dim", type=int, default=256)
    t.add_argument("--layers", type=int, default=4)
    t.add_argument("--heads", type=int, default=4)
    t.add_argument("--ff", type=int, default=1024)
    t.add_argument("--lr", type=float, default=5e-4)
    t.add_argument("--epochs", type=float, default=1.0)
    t.add_argument("--batch-tokens", type=int, default=8192)
    t.add_argument("--eval-every", type=int, default=2000)
    t.add_argument("--w-delete", type=float, default=2.0)
    e = sub.add_parser("export")
    e.add_argument("--out", type=Path, required=True)
    r = sub.add_parser("run")
    r.add_argument("--out", type=Path, required=True)
    r.add_argument("--tokenizer", type=Path, required=True)
    r.add_argument("--gold", type=Path, required=True)
    r.add_argument("--to", type=Path, required=True)
    r.add_argument("--onnx", type=Path)
    r.add_argument("--input", choices=["raw", "raw_punct"], default="raw")
    r.add_argument("--threshold", type=float, default=0.5)
    r.add_argument("--threads", type=int, default=1)
    d = sub.add_parser("dump-ids")
    d.add_argument("--tokenizer", type=Path, required=True)
    d.add_argument("--gold", type=Path, required=True)
    d.add_argument("--to", type=Path, required=True)
    args = ap.parse_args()
    {"train": train, "export": export, "run": run, "dump-ids": dump_ids}[args.cmd](args)


if __name__ == "__main__":
    main()
