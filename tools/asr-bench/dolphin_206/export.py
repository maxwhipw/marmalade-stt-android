#!/usr/bin/env python3
"""#206: Dataocean AI's Dolphin CN-Dialect checkpoints as sherpa-onnx v1.13.8 WeNet CTC models (CTC branch only).

The checkpoints are plain WeNet (E-Branchformer encoder, transformer decoder, CTC; state-dict keys match WeNet's
modules), so they load into WeNet's own classes; Dolphin's pip package (funasr/modelscope) isn't needed.

    python export.py export --wenet WENET --src SRC --out OUT [--streaming [--chunk-size 16] [--left-chunks 16]]
    python export.py parity --wenet WENET --src SRC --model OUT clip.wav...

`export` writes OUT/model.onnx and OUT/tokens.txt, then checks ONNX Runtime against PyTorch on random features.
Without --streaming: OfflineWenetCtcModel's interface, full context (for the streaming checkpoint too). With
--streaming: OnlineWenetCtcModel's, one chunk per call. int8 copies: ../int8_206.py OUT OUT-int8.
`parity` decodes 16 kHz mono 16-bit WAVs with WeNet in PyTorch (CTC greedy) and with the ONNX file the way
sherpa-onnx drives it, on WeNet's features and on sherpa-onnx's, and prints the texts and whether they match.

Adapted from sherpa-onnx's scripts/wenet/export-onnx.py and export-onnx-streaming.py (Copyright 2023 Xiaomi Corp.,
Fangjun Kuang; Apache-2.0) and from WeNet's EBranchformerEncoderLayer._forward and BaseEncoder.forward_chunk
(wenet-e2e/wenet, Apache-2.0). Differences from sherpa-onnx's streaming script, for E-Branchformer:
- WeNet's forward_chunk keeps no cache for the merge module's causal depthwise conv (it zero-pads every chunk,
  unlike training, where the conv sees the frames before the chunk). This keeps one, as for the cgMLP conv.
- sherpa-onnx makes the conv cache (blocks, 1, output_size, cnn_module_kernel - 1). E-Branchformer has two conv
  caches per block, (1, cgmlp_linear_units / 2, kernel - 1) and (1, 2 * output_size, merge_kernel - 1); both are
  packed into that shape, and the metadata's cnn_module_kernel is the packed width + 1 (121 for base).
- sherpa-onnx starts `offset` at the cache size, so frame t would get positional encoding t + cache size, not t
  as in training (WeNet's relative attention drops rel_shift, so positions are absolute here). The graph
  subtracts it back.
"""
import argparse
import hashlib
import math
import sys
import types
import wave
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
import yaml

# The WeNet commit this was written against (2026-10-26; the package layout moved to wenet/models/ in 2026).
WENET_REV = "be6ad97fdb512589df113042f7ff3a29d392fb38"
# Checkpoint -> (HF repo, revision, sha256). The hashes are the Dolphin package's (dolphin/model_registry.py at
# DataoceanAI/Dolphin 78ea6151); the downloads match them.
SOURCES = {
    "base.cn.streaming.pt": ("DataoceanAI/dolphin-cn-dialect-base-streaming",
                             "73b8a58aafbe4dbf0fbdc2c8aeadaec2e177200e",
                             "62e4c11fe1e0e42bd34e444172c5a05e792c4b5a03750f794fa3206fc0649cd7"),
    "small.cn.pt": ("DataoceanAI/dolphi-cn-dialect-small", "6a9c336e935cb359dcc351f5f5e65c5d075bb855",
                    "1cee2b8d2133cabb36567625a832d4033569e27eaf5f98df9be1139ec6068bbb"),
}
SAMPLE_RATE = 16000
STREAM_INPUTS = ["x", "offset", "required_cache_size", "attn_cache", "conv_cache", "attn_mask"]
STREAM_OUTPUTS = ["log_probs", "next_att_cache", "next_conv_cache"]


def import_wenet(root: Path) -> None:
    """Make `wenet` importable from a clone without running wenet/__init__.py, which loads WeNet's whole CLI (hub,
    tokenizers, every model family). wenet/utils/common.py imports openai-whisper only for a language list."""
    if not (root / "wenet/models/e_branchformer/encoder_layer.py").is_file():
        raise SystemExit(f"{root} is not a WeNet clone at {WENET_REV}")
    pkg = types.ModuleType("wenet")
    pkg.__path__ = [str(root / "wenet")]
    sys.modules["wenet"] = pkg
    tokenizer = types.ModuleType("whisper.tokenizer")
    tokenizer.LANGUAGES = {}
    whisper = types.ModuleType("whisper")
    whisper.tokenizer = tokenizer
    sys.modules.setdefault("whisper", whisper)
    sys.modules.setdefault("whisper.tokenizer", tokenizer)
    # WeNet's squeezeformer/conv2d.py (pulled in by utils/class_utils.py) imports typing names through
    # torch.nn.modules.conv, which torch 2.11 no longer re-exports.
    import typing

    import torch
    import torch.nn.modules.conv as conv
    for name, value in (("Union", typing.Union), ("Optional", typing.Optional), ("Tensor", torch.Tensor)):
        if not hasattr(conv, name):
            setattr(conv, name, value)


def load(src: Path):
    """The encoder and CTC head from SRC (train.yaml, global_cmvn, units.txt, one *.pt), in eval mode."""
    from wenet.models.e_branchformer.encoder import EBranchformerEncoder
    from wenet.models.transformer.cmvn import GlobalCMVN
    from wenet.models.transformer.ctc import CTC
    from wenet.utils.cmvn import load_cmvn

    configs = yaml.safe_load((src / "train.yaml").read_text())
    assert configs["encoder"] == "e_branchformer" and configs["cmvn"] == "global_cmvn", configs["encoder"]
    (ckpt,) = src.glob("*.pt")
    repo, rev, sha = SOURCES[ckpt.name]
    h = hashlib.sha256()
    with ckpt.open("rb") as f:
        while block := f.read(1 << 24):
            h.update(block)
    assert h.hexdigest() == sha, f"{ckpt}: sha256 {h.hexdigest()}, expected {sha}"

    mean, istd = load_cmvn(str(src / "global_cmvn"), True)
    conf = dict(configs["encoder_conf"])
    # Same maths without SDPA (WeNet drops rel_shift on both paths); the plain path exports more simply.
    conf["use_sdpa"] = False
    encoder = EBranchformerEncoder(configs["input_dim"], global_cmvn=GlobalCMVN(
        torch.from_numpy(mean).float(), torch.from_numpy(istd).float()), **conf)
    ctc = CTC(configs["output_dim"], encoder.output_size(), blank_id=configs["ctc_conf"]["ctc_blank_id"])
    state = torch.load(ckpt, map_location="cpu", mmap=True, weights_only=True)
    model = torch.nn.ModuleDict({"encoder": encoder, "ctc": ctc})
    kept = {k: v for k, v in state.items() if k.startswith(("encoder.", "ctc."))}
    cmvn_diff = (kept["encoder.global_cmvn.mean"] - encoder.global_cmvn.mean).abs().max().item()
    model.load_state_dict(kept, strict=True)  # fails on any missing or misnamed encoder/CTC tensor
    dropped = sorted({k.split(".")[0] for k in state} - {"encoder", "ctc"})
    print(f"{ckpt.name}: {len(kept)} encoder/CTC tensors loaded, dropped {dropped}; "
          f"checkpoint vs global_cmvn mean max |diff| {cmvn_diff:.2e}")

    units = [line.split() for line in (src / "units.txt").read_text(encoding="utf-8").splitlines()]
    assert all(len(u) == 2 and int(u[1]) == i for i, u in enumerate(units)), "units.txt: not `symbol id` in order"
    assert len(units) == configs["output_dim"] and units[0][0] == "<blank>"
    model.eval()
    return encoder, ctc, [u[0] for u in units], (repo, rev)


def _layer_chunk(layer, x, mask, pos_emb, kv_cache, csgu_cache, merge_cache):
    """EBranchformerEncoderLayer._forward (eval) for one chunk, with a cache for the merge conv too."""
    if layer.feed_forward_macaron is not None:
        x = x + layer.ff_scale * layer.feed_forward_macaron(layer.norm_ff_macaron(x))
    x1 = layer.norm_mha(x)
    x_att, kv = layer.attn(x1, x1, x1, mask, pos_emb, kv_cache)
    x2, csgu_cache = layer.cgmlp(layer.norm_mlp(x), torch.ones((0, 0, 0), dtype=torch.bool), csgu_cache)
    x_concat = torch.cat([x_att, x2], dim=-1)
    x_tmp = torch.cat([merge_cache, x_concat.transpose(1, 2)], dim=2)
    merge_cache = x_tmp[:, :, -layer.lorder:]
    x = x + layer.merge_proj(x_concat + layer.depthwise_conv_fusion(x_tmp).transpose(1, 2))
    if layer.feed_forward is not None:
        x = x + layer.ff_scale * layer.feed_forward(layer.norm_ff(x))
    return layer.norm_final(x), kv, csgu_cache, merge_cache


class Streaming(torch.nn.Module):
    """sherpa-onnx v1.13.8's OnlineWenetCtcModel (online-wenet-ctc-model.cc): inputs and outputs by position."""

    def __init__(self, encoder, ctc, chunk: int, left_chunks: int):
        super().__init__()
        self.encoder, self.ctc, self.chunk, self.cache = encoder, ctc, chunk, chunk * left_chunks
        layer = encoder.encoders[0]
        csgu = layer.cgmlp.csgu
        assert csgu.lorder > 0 and layer.lorder > 0, "not a causal model"
        self.csgu_shape = (1, csgu.conv.in_channels, csgu.lorder)
        self.merge_shape = (1, layer.depthwise_conv_fusion.in_channels, layer.lorder)
        self.dim, self.blocks, self.heads = encoder.output_size(), len(encoder.encoders), layer.attn.h
        per_block = math.prod(self.csgu_shape) + math.prod(self.merge_shape)
        assert per_block % self.dim == 0
        self.conv_cols = per_block // self.dim
        embed = encoder.embed
        self.subsampling, self.right_context = embed.subsampling_rate, embed.right_context
        self.window = (chunk - 1) * self.subsampling + self.right_context + 1

    def forward(self, x, offset, required_cache_size, attn_cache, conv_cache, attn_mask):
        enc = self.encoder
        xs, _, _ = enc.embed(enc.global_cmvn(x), torch.ones(1, 1, x.size(1), dtype=torch.bool))
        # Frames before this chunk: offset - required_cache_size (sherpa starts offset at the cache size). Keys get
        # their training positions; cache slots before the first frame clamp to 0 and are masked out anyway.
        first = offset - required_cache_size - self.cache
        index = (first + torch.arange(self.cache + self.chunk)).clamp(0, enc.embed.pos_enc.max_len - 1)
        pos_emb = enc.embed.pos_enc.pe[0][index].unsqueeze(0)
        caches = conv_cache.reshape(self.blocks, -1)
        n = math.prod(self.csgu_shape)
        att_out, conv_out = [], []
        for i, layer in enumerate(enc.encoders):
            kv = attn_cache[i:i + 1]
            d = kv.size(-1) // 2
            xs, (k, v), csgu_cache, merge_cache = _layer_chunk(
                layer, xs, attn_mask, pos_emb, (kv[..., :d], kv[..., d:]),
                caches[i, :n].reshape(self.csgu_shape), caches[i, n:].reshape(self.merge_shape))
            att_out.append(torch.cat([k, v], dim=-1)[:, :, -self.cache:])
            conv_out.append(torch.cat([csgu_cache.reshape(-1), merge_cache.reshape(-1)]))
        if enc.normalize_before and enc.final_norm:
            xs = enc.after_norm(xs)
        return (self.ctc.log_softmax(xs), torch.cat(att_out),
                torch.stack(conv_out).reshape(self.blocks, 1, self.dim, self.conv_cols))


class Offline(torch.nn.Module):
    """sherpa-onnx v1.13.8's OfflineWenetCtcModel: (x, x_lens) -> (log_probs, log_probs_lens int64)."""

    def __init__(self, encoder, ctc):
        super().__init__()
        # Full context without WeNet's per-frame Python loop in subsequent_chunk_mask, which tracing would freeze
        # to the example's length; for one utterance it's the same all-true mask.
        encoder.use_dynamic_chunk, encoder.static_chunk_size = False, 0
        self.encoder, self.ctc = encoder, ctc

    def forward(self, x, x_lens):
        out, mask = self.encoder(x, x_lens, decoding_chunk_size=-1, num_decoding_left_chunks=-1)
        return self.ctc.log_softmax(out), mask.squeeze(1).sum(1).to(torch.int64)


def stream_decode(run, feats: np.ndarray, meta: dict) -> np.ndarray:
    """OnlineRecognizerCtcImpl + OnlineWenetCtcModel (v1.13.8) on whole features: log-probs of every chunk."""
    chunk, left = int(meta["chunk_size"]), int(meta["left_chunks"])
    blocks, heads, dim = int(meta["num_blocks"]), int(meta["head"]), int(meta["output_size"])
    sub, rc = int(meta["subsampling_factor"]), int(meta["right_context"])
    cache = chunk * left
    window, shift = (chunk - 1) * sub + rc + 1, chunk * sub
    att = np.zeros((blocks, heads, cache, dim // heads * 2), np.float32)
    conv = np.zeros((blocks, 1, dim, int(meta["cnn_module_kernel"]) - 1), np.float32)
    offset, start, out = cache, 0, []
    while start + window < len(feats):  # IsReady: processed + ChunkLength() < NumFramesReady()
        mask = np.ones((1, 1, cache + chunk), bool)
        chunk_idx = offset // chunk - left
        if chunk_idx < left:
            mask[..., :cache - chunk_idx * chunk] = False
        lp, att, conv = run(feats[None, start:start + window], np.array([offset], np.int64),
                            np.array([cache], np.int64), att, conv, mask)
        out.append(lp[0])
        offset += lp.shape[1]
        start += shift
    return np.concatenate(out) if out else np.zeros((0, int(meta["vocab_size"])), np.float32)


def torch_runner(model):
    def run(*inputs):
        with torch.no_grad():
            return [t.numpy() for t in model(*(torch.from_numpy(np.asarray(a)) for a in inputs))]
    return run


def ort_runner(path: Path):
    session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
    names = [i.name for i in session.get_inputs()]
    return session, lambda *inputs: session.run(None, dict(zip(names, inputs)))


def model_meta(session) -> dict:
    return session.get_modelmeta().custom_metadata_map


def add_metadata(path: Path, meta: dict) -> None:
    model = onnx.load(str(path))
    del model.metadata_props[:]
    for k, v in meta.items():
        model.metadata_props.add(key=k, value=str(v))
    onnx.save(model, str(path))


def export(args) -> None:
    encoder, ctc, units, (repo, rev) = load(args.src)
    args.out.mkdir(parents=True, exist_ok=True)
    path = args.out / "model.onnx"
    meta = {"model_type": "wenet_ctc", "version": "1", "model_author": "Dataocean AI (Dolphin CN-Dialect)",
            "url": f"https://huggingface.co/{repo}/tree/{rev}", "vocab_size": len(units),
            "subsampling_factor": encoder.embed.subsampling_rate,
            "export": f"marmalade-stt-android tools/asr-bench/dolphin_206/export.py, WeNet {WENET_REV[:8]}"}
    with torch.no_grad():
        if args.streaming:
            assert encoder.use_dynamic_chunk, "not trained with dynamic chunks"
            model = Streaming(encoder, ctc, args.chunk_size, args.left_chunks).eval()
            cache, chunk = model.cache, model.chunk
            mask = torch.ones(1, 1, cache + chunk, dtype=torch.bool)
            mask[..., :cache] = False
            example = (torch.randn(1, model.window, 80), torch.tensor([cache]), torch.tensor([cache]),
                       torch.zeros(model.blocks, model.heads, cache, model.dim // model.heads * 2),
                       torch.zeros(model.blocks, 1, model.dim, model.conv_cols), mask)
            torch.onnx.export(model, example, str(path), dynamo=False, opset_version=17,
                              input_names=STREAM_INPUTS, output_names=STREAM_OUTPUTS)
            meta |= {"comment": "streaming", "chunk_size": chunk, "left_chunks": args.left_chunks,
                     "head": model.heads, "num_blocks": model.blocks, "output_size": model.dim,
                     # Not a kernel: the packed cgMLP + merge conv caches' width + 1 (see the module docstring).
                     "cnn_module_kernel": model.conv_cols + 1, "right_context": model.right_context}
        else:
            model = Offline(encoder, ctc).eval()
            example = (torch.randn(1, 1000, 80), torch.tensor([1000]))
            torch.onnx.export(model, example, str(path), dynamo=False, opset_version=17,
                              input_names=["x", "x_lens"], output_names=["log_probs", "log_probs_lens"],
                              dynamic_axes={"x": {0: "N", 1: "T"}, "x_lens": {0: "N"},
                                            "log_probs": {0: "N", 1: "T"}, "log_probs_lens": {0: "N"}})
            meta |= {"comment": "non-streaming"}
    add_metadata(path, meta)
    # units.txt is already sherpa-onnx's `symbol id` format; it maps a leading ▁ (the English BPE pieces) to a space.
    (args.out / "tokens.txt").write_text("".join(f"{u} {i}\n" for i, u in enumerate(units)), encoding="utf-8")
    print(f"{path}: {path.stat().st_size:,} bytes, metadata {meta}")

    # ONNX Runtime against PyTorch on random features around the CMVN mean, at lengths the trace didn't see.
    session, run = ort_runner(path)
    mean, istd = encoder.global_cmvn.mean.numpy(), encoder.global_cmvn.istd.numpy()
    rng = np.random.default_rng(0)
    if args.streaming:
        m = model_meta(session)
        frames = model.window + 5 * model.chunk * model.subsampling
        feats = (mean + rng.standard_normal((frames, 80)) / istd).astype(np.float32)
        a, b = stream_decode(torch_runner(model), feats, m), stream_decode(run, feats, m)
        print(f"self-check: {len(b)} streamed frames, max |torch - ORT| log-prob {np.abs(a - b).max():.2e}")
    else:
        for t in (311, 1733):
            feats = (mean + rng.standard_normal((1, t, 80)) / istd).astype(np.float32)
            lens = np.array([t], np.int64)
            a, b = torch_runner(model)(feats, lens), run(feats, lens)
            assert a[1].tolist() == b[1].tolist() and b[1].dtype == np.int64, (a[1], b[1])
            print(f"self-check T={t}: {b[1][0]} frames, max |torch - ORT| log-prob {np.abs(a[0] - b[0]).max():.2e}")


def read_wav(path: Path) -> np.ndarray:
    with wave.open(str(path)) as w:
        assert (w.getnchannels(), w.getsampwidth(), w.getframerate()) == (1, 2, SAMPLE_RATE), \
            f"{path}: not 16 kHz mono 16-bit"
        return np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768


def wenet_fbank(samples: np.ndarray) -> np.ndarray:
    """WeNet's compute_fbank (torchaudio's Kaldi fbank on int16-scale samples), dither 0 as at inference."""
    import torchaudio.compliance.kaldi as kaldi
    return kaldi.fbank(torch.from_numpy(samples)[None] * (1 << 15), num_mel_bins=80, frame_length=25, frame_shift=10,
                       dither=0.0, energy_floor=0.0, sample_frequency=SAMPLE_RATE).numpy()


def sherpa_fbank(samples: np.ndarray) -> np.ndarray:
    """sherpa-onnx v1.13.8's FeatureExtractor for WeNet CTC (features.cc defaults; samples x 32768): unlike WeNet,
    snip_edges off and high_freq -400 (7600 Hz, not 8000). Dither 0 here; its offline WeNet recognizer forces 1."""
    import kaldi_native_fbank as knf
    opts = knf.FbankOptions()
    opts.frame_opts.samp_freq = SAMPLE_RATE
    opts.frame_opts.dither = 0
    opts.frame_opts.snip_edges = False
    opts.mel_opts.num_bins = 80
    opts.mel_opts.low_freq = 20
    opts.mel_opts.high_freq = -400
    fbank = knf.OnlineFbank(opts)
    fbank.accept_waveform(SAMPLE_RATE, (samples * 32768).tolist())
    fbank.input_finished()
    return np.stack([np.asarray(fbank.get_frame(i), np.float32) for i in range(fbank.num_frames_ready)])


def parity(args) -> None:
    from wenet.utils.ctc_utils import remove_duplicates_and_blank

    encoder, ctc, units, _ = load(args.src)
    session, run = ort_runner(args.model / "model.onnx")
    meta = model_meta(session)
    streaming = meta["comment"] == "streaming"
    chunk, left = (int(meta["chunk_size"]), int(meta["left_chunks"])) if streaming else (-1, -1)

    def text(lp: np.ndarray) -> str:
        """WeNet's CTC greedy search; tokens joined as sherpa-onnx does (a leading ▁ becomes a space)."""
        ids = remove_duplicates_and_blank(lp.argmax(-1).tolist(), 0)
        s = "".join(" " + units[i][1:] if units[i].startswith("▁") else units[i] for i in ids)
        return s[1:] if s.startswith(" ") else s

    def torch_lp(feats: np.ndarray, chunk_size: int, left_chunks: int) -> np.ndarray:
        with torch.no_grad():
            x = torch.from_numpy(feats)[None]
            out, _ = encoder(x, torch.tensor([x.size(1)]), chunk_size, left_chunks)
            return ctc.log_softmax(out)[0].numpy()

    same = {"export": 0, "features": 0}
    for wav in args.wavs:
        samples = read_wav(wav)
        if streaming:  # the bench's zeros before input_finished: the chunk + 0.2 s
            samples = np.concatenate([samples, np.zeros((chunk * 40 + 200) * SAMPLE_RATE // 1000, np.float32)])
        fw, fs = wenet_fbank(samples), sherpa_fbank(samples)
        if streaming:
            ref = torch_lp(fw, chunk, left)  # WeNet's chunk-masked decode: what the streaming export computes
            ow, osh = stream_decode(run, fw, meta), stream_decode(run, fs, meta)
            with torch.no_grad():  # WeNet's own streaming path (no merge-conv cache), for comparison only
                ys, _ = encoder.forward_chunk_by_chunk(torch.from_numpy(fw)[None], chunk, left)
                sim = text(ctc.log_softmax(ys)[0].numpy())
            full = text(torch_lp(fw, -1, -1))
        else:
            ref = torch_lp(fw, -1, -1)
            ow, osh = (run(f[None], np.array([len(f)], np.int64))[0][0] for f in (fw, fs))
        n = min(len(ref), len(ow))
        diff = np.abs(ref[:n] - ow[:n]).max()
        t_ref, t_ow, t_os = text(ref), text(ow), text(osh)
        same["export"] += t_ref == t_ow
        same["features"] += t_ow == t_os
        print(f"== {wav.name}  export {'match' if t_ref == t_ow else 'DIFFER'} (max |log-prob diff| {diff:.2e} "
              f"over {n} frames), sherpa features {'match' if t_ow == t_os else 'DIFFER'}")
        print(f"  torch      {t_ref}")
        print(f"  onnx       {t_ow}")
        print(f"  onnx+knf   {t_os}")
        if streaming:
            print(f"  torch full {full}")
            print(f"  wenet sim  {sim}")
    print(f"{args.model.name}: export matches torch on {same['export']}/{len(args.wavs)}, "
          f"sherpa's features match WeNet's on {same['features']}/{len(args.wavs)}")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("export", "parity"):
        p = sub.add_parser(name)
        p.add_argument("--wenet", type=Path, required=True, help=f"a wenet-e2e/wenet clone at {WENET_REV}")
        p.add_argument("--src", type=Path, required=True, help="train.yaml, global_cmvn, units.txt and the *.pt")
    e = sub.choices["export"]
    e.add_argument("--out", type=Path, required=True)
    e.add_argument("--streaming", action="store_true")
    e.add_argument("--chunk-size", type=int, default=16, help="output frames (40 ms) per chunk; trained on 1-25")
    e.add_argument("--left-chunks", type=int, default=16, help="chunks of left context kept (trained unlimited)")
    pa = sub.choices["parity"]
    pa.add_argument("--model", type=Path, required=True, help="an export dir (model.onnx, tokens.txt)")
    pa.add_argument("wavs", type=Path, nargs="+")
    args = ap.parse_args()
    import_wenet(args.wenet)
    if args.cmd == "export":
        export(args)
    else:
        parity(args)


if __name__ == "__main__":
    main()
