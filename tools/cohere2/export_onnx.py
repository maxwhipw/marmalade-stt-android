"""Export Cohere Transcribe 2.0 / 2.0 Nano to ONNX for sherpa-onnx's Cohere Transcribe recognizer, and check it (#199).

    $WORK/venv-cohere2/bin/python tools/cohere2/export_onnx.py export \\
        --src $WORK/models/cohere-transcribe-2-0-src --out $WORK/models/cohere-transcribe-2-0-fp32
    $WORK/venv-cohere2/bin/python tools/cohere2/export_onnx.py check \\
        --src $WORK/models/cohere-transcribe-2-0-src --model-dir $WORK/models/cohere-transcribe-2-0-fp32

Build-time only; nothing here ships. Input: the Apache-2.0 checkpoint
(huggingface.co/CohereLabs/cohere-transcribe-2.0 or -nano at the revisions
below; model.safetensors' sha256 is checked), built with transformers'
CohereAsrV2ForConditionalGeneration in fp32.

The files fit sherpa-onnx v1.13.8's OfflineCohereTranscribeModel:

  encoder.onnx  mel [1, 128, T] -> n_layer_cross_k, n_layer_cross_v [layers, 1, T', 1024]
                (T' = ceil(T / 8): every decoder layer's cross-attention keys (after k_norm) and values
                over the projected encoder output, computed once per utterance)
  decoder.onnx  tokens [1, n] int64, in_n_layer_self_k_cache, in_n_layer_self_v_cache
                [layers, 1, kv_heads, max_seq_len, head_dim], n_layer_cross_k, n_layer_cross_v,
                offset (int64 scalar: the position of tokens[0])
                -> logits [1, 1, 16384] (the last token's only), out_n_layer_self_{k,v}_cache
  tokens.txt    "<symbol> <id>" per line, tokenizer.json's vocabulary

The self-attention cache holds the 4 key-value heads of the grouped-query
attention (both models), not the 8 query heads; sherpa v1 derives head_dim as
cross width / cache heads, so its patch must read head_dim from the cache
shape instead (metadata `head_dim` has it too). Rewrites for export only, each
exact: the attention is written out (no SDPA, explicit GQA broadcast), the
conformer convolution module's pointwise Conv1d layers are Linear layers (so
quantize_dynamic and MatMulNBits see them as MatMuls), the new keys and values
are scattered into the fixed-size cache at `offset` (ScatterElements) and the
causal mask is `position <= offset + i` over the whole cache.

`check` runs ONNX Runtime and PyTorch on the same features (asrbench.cohere2's
front-end) for the repo's 28 test clips, language set and auto: the greedy
text must match, and it prints the largest logit difference. Then several
input lengths (0.1 s to 35 s, token prompts of 1 to 6 tokens) against PyTorch,
so nothing in the graph is frozen to the export's dummy shapes.
"""

import argparse
import gc
import hashlib
import json
import os
import resource
import sys
import time
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))

from asrbench import cohere2 as C  # noqa: E402

sys.path.insert(0, str(HERE))
from common import test_clips  # noqa: E402

SOURCES = {
    # repo, revision, model.safetensors sha256 (the HF API's LFS hash at that revision)
    "cohere-transcribe-2.0": ("CohereLabs/cohere-transcribe-2.0", "48365bd792a8542f8a833ee468c261106a9dc80d",
                              "fa297096a0ca09110b7d21c89a8987ed5e8bfbd377809221dd45f0da11319e30"),
    "cohere-transcribe-2.0-nano": ("CohereLabs/cohere-transcribe-2.0-nano", "5c711e69110b7a9759876fe2e1ad4d831ab7bdc8",
                                   "4b59b6cec716eb988ac7e2e519293d42c5ddd6c615f58914849508f6d2bedc14"),
}
MAX_SEQ_LEN = 512  # transformers' generation max_length (prompt included)


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def rms(norm, x):
    """CohereAsrV2RMSNorm, written out."""
    return norm.weight * (x * torch.rsqrt(x.pow(2).mean(-1, keepdim=True) + norm.variance_epsilon))


def rotate_half(x):
    half = x.shape[-1] // 2
    return torch.cat((-x[..., half:], x[..., :half]), dim=-1)


def rope(x, cos, sin):
    return x * cos + rotate_half(x) * sin


def rope_cos_sin(inv_freq, positions):
    freqs = positions[:, None].float() * inv_freq[None, :]
    emb = torch.cat((freqs, freqs), dim=-1)
    return emb.cos(), emb.sin()  # [n, head_dim]


class TLinear(nn.Module):
    """x @ wt + b with the weight stored transposed: the exporter writes `wt` as the MatMul's initializer as is,
    instead of constant-folding a transposed copy of every Linear weight (which doubles the 2B export's memory)."""

    def __init__(self, weight: torch.Tensor, bias: torch.Tensor | None):
        super().__init__()
        self.wt = nn.Parameter(weight.detach().t().contiguous(), requires_grad=False)
        self.b = None if bias is None else nn.Parameter(bias.detach(), requires_grad=False)

    def forward(self, x):
        y = torch.matmul(x, self.wt)
        return y if self.b is None else y + self.b


def transpose_linears(module: nn.Module) -> None:
    """Every nn.Linear under `module` -> TLinear, one at a time (the old weight is freed as it goes)."""
    for name, child in list(module.named_children()):
        if isinstance(child, nn.Linear):
            setattr(module, name, TLinear(child.weight, child.bias))
            del child
        else:
            transpose_linears(child)


class Encoder(nn.Module):
    """mel [1, 128, T] -> cross keys, values [layers, 1, T', H] (+ alignment heads' logits with `alignment`).

    Takes the model's modules over (their Linear layers become TLinear): use the model for nothing else after."""

    def __init__(self, model, alignment: bool = False):
        super().__init__()
        m = model.model
        self.enc = m.encoder
        self.proj = m.multi_modal_projector
        self.cross = nn.ModuleList(layer.encoder_attn for layer in m.decoder.layers)
        self.alignment = model.alignment_head if alignment else None
        cfg = self.enc.config
        self.heads, self.head_dim = cfg.num_attention_heads, cfg.hidden_size // cfg.num_attention_heads
        # The convolution modules' pointwise Conv1d (kernel 1) as MatMuls (same weights), and the BatchNorm folded
        # into the depthwise convolution, as ONNX Runtime would fold it (the exporter's own folding makes weights
        # that export_params=False leaves out).
        for layer in self.enc.layers:
            c = layer.conv
            c.pw1 = TLinear(c.pointwise_conv1.weight[:, :, 0], c.pointwise_conv1.bias)
            c.pw2 = TLinear(c.pointwise_conv2.weight[:, :, 0], c.pointwise_conv2.bias)
            del c.pointwise_conv1, c.pointwise_conv2
            bn, dw = c.norm, c.depthwise_conv
            scale = bn.weight / torch.sqrt(bn.running_var + bn.eps)
            dw.weight = nn.Parameter(dw.weight * scale[:, None, None], requires_grad=False)
            bias = dw.bias if dw.bias is not None else torch.zeros_like(bn.running_mean)
            dw.bias = nn.Parameter((bias - bn.running_mean) * scale + bn.bias, requires_grad=False)
            c.norm = nn.Identity()
        for a in self.cross:
            del a.q_proj, a.o_proj  # the decoder's
        for mod in (self.enc, self.proj, self.cross):
            transpose_linears(mod)

    def block(self, i, layer, x, cos, sin):
        ff = layer.feed_forward1
        h = rms(layer.norm_feed_forward1, x)
        x = x + 0.5 * ff.down_proj(F.silu(ff.gate_proj(h)) * ff.up_proj(h))
        a = layer.self_attn
        h = rms(layer.norm_self_att, x)
        b, t = h.shape[:2]
        q = rms(a.q_norm, a.q_proj(h).view(b, t, -1, self.head_dim)).transpose(1, 2)
        k = rms(a.k_norm, a.k_proj(h).view(b, t, -1, self.head_dim)).transpose(1, 2)
        v = a.v_proj(h).view(b, t, -1, self.head_dim).transpose(1, 2)
        q, k = rope(q, cos, sin), rope(k, cos, sin)
        w = torch.softmax(torch.matmul(q, k.transpose(2, 3)) * a.scaling, dim=-1)
        x = x + a.o_proj(torch.matmul(w, v).transpose(1, 2).reshape(b, t, -1))
        c = layer.conv
        h = F.glu(c.pw1(rms(layer.norm_conv, x)), dim=-1).transpose(1, 2)
        h = c.activation(c.norm(c.depthwise_conv(h))).transpose(1, 2)
        x = x + c.pw2(h)
        ff = layer.feed_forward2
        h = rms(layer.norm_feed_forward2, x)
        return x + 0.5 * ff.down_proj(F.silu(ff.gate_proj(h)) * ff.up_proj(h))

    def forward(self, mel):
        feats = mel.transpose(1, 2)  # [1, T, 128]
        x = self.enc.subsampler(feats, None)
        cos, sin = rope_cos_sin(self.enc.rotary_emb.inv_freq, torch.arange(x.shape[1]))
        hidden = []
        for i, layer in enumerate(self.enc.layers):
            x = self.block(i, layer, x, cos, sin)
            hidden.append(x)
        mem = self.proj(rms(self.enc.out_norm, x))
        ks, vs = [], []
        for a in self.cross:
            k = rms(a.k_norm, a.k_proj(mem).view(1, mem.shape[1], -1, a.head_dim)).flatten(2)
            ks.append(k)
            vs.append(a.v_proj(mem))
        out = (torch.stack(ks), torch.stack(vs))
        if self.alignment is not None:
            head = self.alignment
            hc = head.config
            ctc = head.word_timestamp_head[str(hc.word_timestamp_layer)]
            ctc_logits = ctc(hidden[hc.word_timestamp_layer])
            projected = head.projector(hidden[hc.word_boundary_layer], feats)
            boundary = head.word_boundary_head(projected, padding_mask=None)
            out = out + (ctc_logits, boundary)
        return out


class Decoder(nn.Module):
    """One decoder call over n tokens at positions offset .. offset + n - 1 with a fixed-size cache."""

    def __init__(self, model):
        super().__init__()
        d = model.model.decoder
        self.d = d
        self.proj_out = model.proj_out
        cfg = d.config
        self.heads, self.kv_heads, self.head_dim = cfg.num_attention_heads, cfg.num_key_value_heads, cfg.head_dim
        self.groups = self.heads // self.kv_heads

    def forward(self, tokens, k_cache, v_cache, cross_k, cross_v, offset):
        n = tokens.shape[1]
        s = k_cache.shape[3]
        x = self.d.embed_tokens(tokens)
        pos = offset + torch.arange(n)
        cos, sin = rope_cos_sin(self.d.rotary_emb.inv_freq, pos)
        mask = torch.where(torch.arange(s)[None, :] <= pos[:, None], 0.0, torch.finfo(torch.float32).min)
        idx = pos[None, None, :, None].expand(1, self.kv_heads, -1, self.head_dim)
        new_k, new_v = [], []
        for i, layer in enumerate(self.d.layers):
            a = layer.self_attn
            h = rms(layer.input_layernorm, x)
            q = rms(a.q_norm, a.q_proj(h).view(1, n, self.heads, self.head_dim)).transpose(1, 2)
            k = rms(a.k_norm, a.k_proj(h).view(1, n, self.kv_heads, self.head_dim)).transpose(1, 2)
            v = a.v_proj(h).view(1, n, self.kv_heads, self.head_dim).transpose(1, 2)
            q, k = rope(q, cos, sin), rope(k, cos, sin)
            kc = k_cache[i].scatter(2, idx, k)  # [1, kv_heads, s, head_dim]
            vc = v_cache[i].scatter(2, idx, v)
            new_k.append(kc)
            new_v.append(vc)
            qg = q.reshape(1, self.kv_heads, self.groups, n, self.head_dim)
            w = torch.softmax(torch.matmul(qg, kc[:, :, None].transpose(3, 4)) * a.scaling + mask, dim=-1)
            o = torch.matmul(w, vc[:, :, None]).reshape(1, self.heads, n, self.head_dim)
            x = x + a.o_proj(o.transpose(1, 2).reshape(1, n, -1))
            ca = layer.encoder_attn
            h = rms(layer.post_attention_layernorm, x)
            q = rms(ca.q_norm, ca.q_proj(h).view(1, n, -1, ca.head_dim)).transpose(1, 2)
            ck = cross_k[i].view(1, cross_k.shape[2], -1, ca.head_dim).transpose(1, 2)
            cv = cross_v[i].view(1, cross_v.shape[2], -1, ca.head_dim).transpose(1, 2)
            w = torch.softmax(torch.matmul(q, ck.transpose(2, 3)) * ca.scaling, dim=-1)
            x = x + ca.o_proj(torch.matmul(w, cv).transpose(1, 2).reshape(1, n, -1))
            mlp = layer.mlp
            h = rms(layer.final_layernorm, x)
            x = x + mlp.down_proj(F.silu(mlp.gate_proj(h)) * mlp.up_proj(h))
        logits = self.proj_out(rms(self.d.norm, x[:, -1:]))
        return logits, torch.stack(new_k), torch.stack(new_v)


def enc_frames(t: int) -> int:
    """Encoder frames for t feature frames: three stride-2 convolutions (kernel 3, padding 1)."""
    for _ in range(3):
        t = (t + 1) // 2
    return t


def load_model(src: Path):
    from transformers import AutoModelForSpeechSeq2Seq

    return AutoModelForSpeechSeq2Seq.from_pretrained(src, dtype=torch.float32, attn_implementation="eager").eval()


def source_of(src: Path) -> tuple[str, str, str, str]:
    """(model name, repo, revision, model.safetensors sha256) of a snapshot, told apart by its encoder depth."""
    cfg = json.loads((src / "config.json").read_text())
    key = "cohere-transcribe-2.0-nano" if cfg["encoder_config"]["num_hidden_layers"] == 24 else "cohere-transcribe-2.0"
    return (key, *SOURCES[key])


def write_tokens(src: Path, out: Path) -> dict:
    vocab = json.loads((src / "tokenizer.json").read_text())["model"]["vocab"]
    assert sorted(vocab.values()) == list(range(len(vocab))), "vocab ids aren't dense"
    assert not any(any(c.isspace() for c in p) for p in vocab), "a piece contains whitespace"
    out.write_text("".join(f"{p} {i}\n" for p, i in sorted(vocab.items(), key=lambda kv: kv[1])), encoding="utf-8")
    # sherpa's SymbolTable turns only a leading "▁" into a space; tokenizer.json's decoder replaces every one.
    inner = [p for p in vocab if "▁" in p[1:]]
    return {"tokens": len(vocab), "pieces_with_inner_space_mark": len(inner), "examples": inner[:10]}


def add_metadata(path: Path, meta: dict) -> None:
    import onnx

    m = onnx.load(str(path), load_external_data=False)
    set_metadata(m, meta)
    onnx.save(m, str(path))  # external data (if any) stays where it is, not loaded, not rewritten


def set_metadata(m, meta: dict) -> None:
    del m.metadata_props[:]
    for k, v in meta.items():
        p = m.metadata_props.add()
        p.key, p.value = k, str(v)


def attach_weights(graph_path: Path, dst: Path, module: nn.Module, keep: set[str], meta: dict) -> None:
    """A graph exported with export_params=False has every parameter and buffer as a graph input named after it.
    Turn those inputs into initializers, written one tensor at a time to dst.data (no second copy of the weights
    in memory), then fold small models (< 2 GB) into one file."""
    import onnx
    from onnx.helper import np_dtype_to_tensor_dtype

    m = onnx.load(str(graph_path))
    tensors = dict(module.named_parameters()) | dict(module.named_buffers())
    data = dst.parent / (dst.name + ".data")
    total = 0
    unknown = [i.name for i in m.graph.input if i.name not in keep and i.name not in tensors]
    assert not unknown, f"graph inputs that are no parameter or buffer: {unknown[:10]}"
    with data.open("wb") as f:
        for inp in list(m.graph.input):
            if inp.name in keep:
                continue
            a = tensors[inp.name].detach().contiguous().numpy()
            t = onnx.TensorProto()
            t.name = inp.name
            t.data_type = np_dtype_to_tensor_dtype(a.dtype)
            t.dims.extend(a.shape)
            t.data_location = onnx.TensorProto.EXTERNAL
            for k, v in (("location", data.name), ("offset", str(f.tell())), ("length", str(a.nbytes))):
                e = t.external_data.add()
                e.key, e.value = k, v
            f.write(a.tobytes())
            total += a.nbytes
            m.graph.initializer.append(t)
            m.graph.input.remove(inp)
    set_metadata(m, meta)
    onnx.save(m, str(dst))
    if total < 2_000_000_000:
        onnx.save(onnx.load(str(dst)), str(dst))  # weights inline
        data.unlink()


def export(args) -> None:
    key, repo, revision, _ = source_of(args.src)
    model = load_model(args.src)
    cfg = model.config
    out = args.out
    out.mkdir(parents=True, exist_ok=True)
    enc_cfg, dec_cfg = cfg.encoder_config, cfg.decoder_config
    cross_dim = dec_cfg.num_attention_heads * dec_cfg.head_dim
    meta = {
        "model_type": "cohere-transcribe-2.0", "model_name": key, "source": f"huggingface.co/{repo}@{revision}",
        "license": "Apache-2.0", "version": "1",
        "vocab_size": dec_cfg.vocab_size, "n_layers": dec_cfg.num_hidden_layers,
        "n_heads": dec_cfg.num_attention_heads, "n_kv_heads": dec_cfg.num_key_value_heads,
        "head_dim": dec_cfg.head_dim, "cross_dim": cross_dim, "max_seq_len": args.max_seq_len,
        "feature_dim": enc_cfg.num_mel_bins, "subsampling_factor": enc_cfg.subsampling_factor,
        "eos": "<|endoftext|>", "eos_id": cfg.eos_token_id,
        "prompt": "▁ <|startofcontext|> <|startoftranscript|> <|pnc|> <|{verbatim|clean}|> <|{language|unklang}|>",
        "languages": ",".join(C.LANGUAGES), "auto_language": "unklang", "transcript_modes": ",".join(C.TRANSCRIPT_MODES),
        "normalize_type": "per_feature", "window": "hann (symmetric)", "high_freq": 8000, "preemph": 0.97,
        "frames": "centred at 160 t, n // 160 of them",
    }
    layers = dec_cfg.num_hidden_layers
    t_feat = 1000
    with torch.no_grad():
        if not args.skip_decoder:  # first: the encoder wrapper takes the model apart
            dec = Decoder(model).eval()
            cache = torch.zeros(layers, 1, dec_cfg.num_key_value_heads, args.max_seq_len, dec_cfg.head_dim)
            cross = torch.randn(layers, 1, enc_frames(t_feat), cross_dim)
            path = out / "decoder.onnx"
            torch.onnx.export(
                dec, (torch.tensor([[13764, 7, 4, 5, 221, 62]]), cache, cache.clone(), cross, cross.clone(),
                      torch.tensor(0)),
                str(path), dynamo=False, opset_version=17,
                input_names=["tokens", "in_n_layer_self_k_cache", "in_n_layer_self_v_cache", "n_layer_cross_k",
                             "n_layer_cross_v", "offset"],
                output_names=["logits", "out_n_layer_self_k_cache", "out_n_layer_self_v_cache"],
                dynamic_axes={"tokens": {1: "n_tokens"}, "n_layer_cross_k": {2: "T_enc"},
                              "n_layer_cross_v": {2: "T_enc"}},
                external_data=False)
            add_metadata(path, meta)
            del dec
        if not args.skip_encoder:
            # Drop what the encoder doesn't use before the big export.
            for layer in model.model.decoder.layers:
                del layer.self_attn, layer.mlp
            del model.model.decoder.embed_tokens, model.proj_out
            if not args.alignment:
                del model.alignment_head
            gc.collect()
            enc = Encoder(model, alignment=args.alignment).eval()
            del model
            gc.collect()
            names = ["n_layer_cross_k", "n_layer_cross_v"] + (["ctc_logits", "boundary_logits"] if args.alignment else [])
            dyn = {"mel": {2: "T"}, "n_layer_cross_k": {2: "T_enc"}, "n_layer_cross_v": {2: "T_enc"}}
            if args.alignment:
                dyn |= {"ctc_logits": {1: "T_enc"}, "boundary_logits": {1: "T"}}
            name = "encoder-ts.onnx" if args.alignment else "encoder.onnx"
            graph = out / f".graph-{name}"
            t0 = time.perf_counter()
            # The graph alone (weights as inputs): the exporter's own copies of 6.8 GB of weights would not fit.
            # Constant folding would turn the alignment heads' GroupNorm and Linear weights into new tensors
            # that export_params=False leaves out; ONNX Runtime folds them at load instead.
            torch.onnx.export(enc, (torch.randn(1, enc_cfg.num_mel_bins, t_feat),), str(graph), dynamo=False,
                              opset_version=17, input_names=["mel"], output_names=names, dynamic_axes=dyn,
                              export_params=False, do_constant_folding=not args.alignment)
            attach_weights(graph, out / name, enc, {"mel"}, meta)
            graph.unlink()
            print(f"encoder exported in {time.perf_counter() - t0:.0f} s, "
                  f"peak RSS {resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 2**20:.1f} GB", flush=True)
    print(json.dumps(write_tokens(args.src, out / "tokens.txt"), ensure_ascii=False))
    for p in sorted(out.iterdir()):
        print(f"{p.name}  {p.stat().st_size:_}", flush=True)
    print(f"peak RSS {resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024 / 1024:.1f} GB")


def check(args) -> int:
    """ONNX Runtime first (all clips, logits kept), sessions freed, then PyTorch on the same features."""
    engine = C.Cohere2Engine("check", encoder=args.encoder, decoder=args.decoder)
    clips = test_clips(args.src)
    rng = np.random.default_rng(199)
    base = np.concatenate([c["samples"] for c in clips[8:10]])  # the two English clips
    lengths = [1_600, 16_000, 16_000 + 160 * 7 + 3, 40_000, 16_000 * 12 + 77, 16_000 * 35]
    edge = [{"sample_id": f"len{n}", "language": "en", "samples": np.resize(base, n) +
             rng.standard_normal(n).astype(np.float32) * 1e-4} for n in lengths]

    rec = C.Cohere2Transcriber(engine, args.model_dir, num_threads=args.threads, frontend=args.frontend)
    runs = []  # (clip, mode, feats, prompt, ort ids, ort logits)
    t0 = time.perf_counter()
    for c in clips + edge:
        feats = C.features(c["samples"], args.frontend)
        k, v = rec.encode(feats)
        for mode in (("set", "auto") if not c["sample_id"].startswith("len") else ("set",)):
            prompt = rec.vocab.prompt(c["language"] if mode == "set" else "", args.transcript_mode)
            ids, logits = rec.greedy(k, v, prompt, rec.max_seq_len, keep_logits=True)
            runs.append((c, mode, feats, prompt, ids, np.stack(logits)))
    print(f"ORT {len(runs)} decodes in {time.perf_counter() - t0:.0f} s", flush=True)
    # Prompts of 1..6 tokens at offset 0, then the rest one by one: the same logits as the whole prompt at once.
    c, _, feats, prompt, ids, logits = runs[0]
    k, v = rec.encode(feats)
    split_diff = 0.0
    for first in range(1, len(prompt)):
        kc = np.zeros(rec.cache_shape, np.float32)
        vc = np.zeros(rec.cache_shape, np.float32)
        out = rec.decoder.run(None, {rec.dec_in[0]: np.array([prompt[:first]], np.int64), rec.dec_in[1]: kc,
                                     rec.dec_in[2]: vc, rec.dec_in[3]: k, rec.dec_in[4]: v,
                                     rec.dec_in[5]: np.array(0, np.int64)})
        for j in range(first, len(prompt)):
            out = rec.decoder.run(None, {rec.dec_in[0]: np.array([[prompt[j]]], np.int64), rec.dec_in[1]: out[1],
                                         rec.dec_in[2]: out[2], rec.dec_in[3]: k, rec.dec_in[4]: v,
                                         rec.dec_in[5]: np.array(j, np.int64)})
        split_diff = max(split_diff, float(np.abs(out[0][0, -1] - logits[0]).max()))
    vocab = rec.vocab
    del rec, k, v
    gc.collect()

    model = load_model(args.src)
    worst = 0.0
    text_diff = 0
    rows = []
    for c, mode, feats, prompt, ids, logits in runs:
        x = torch.from_numpy(feats)[None]
        with torch.no_grad():
            gen = model.generate(input_features=x, attention_mask=torch.ones(x.shape[:2], dtype=torch.long),
                                 decoder_input_ids=torch.tensor([prompt]), max_length=MAX_SEQ_LEN)
            t_ids = [i for i in gen[0, len(prompt):].tolist()]
            if t_ids and t_ids[-1] == model.config.eos_token_id:
                t_ids = t_ids[:-1]
            full = torch.tensor([prompt + ids])
            ref = model(input_features=x, attention_mask=torch.ones(x.shape[:2], dtype=torch.long),
                        decoder_input_ids=full).logits[0, len(prompt) - 1:].numpy()
        diff = float(np.abs(ref - logits).max())
        worst = max(worst, diff)
        same = t_ids == ids
        text_diff += not same
        rows.append({"id": c["sample_id"], "mode": mode, "frames": len(feats), "tokens": len(ids),
                     "max_logit_abs_diff": diff, "same": same, "text": vocab.decode(ids)})
        if not same:
            print(f"DIFF {c['sample_id']} {mode}\n  torch: {vocab.decode(t_ids)}\n  onnx:  {vocab.decode(ids)}")
    summary = {"decodes": len(rows), "text_differs": text_diff, "max_logit_abs_diff": worst,
               "prompt_split_max_abs_diff": split_diff, "frontend": args.frontend,
               "peak_rss_gb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024 / 1024, 1)}
    print(json.dumps(summary, indent=1))
    if args.out:
        args.out.write_text(json.dumps({"summary": summary, "rows": rows}, ensure_ascii=False, indent=1))
    return 1 if text_diff else 0


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    e = sub.add_parser("export")
    e.add_argument("--src", type=Path, required=True)
    e.add_argument("--out", type=Path, required=True)
    e.add_argument("--max-seq-len", type=int, default=MAX_SEQ_LEN)
    e.add_argument("--skip-encoder", action="store_true")
    e.add_argument("--skip-decoder", action="store_true")
    e.add_argument("--alignment", action="store_true",
                   help="encoder-ts.onnx: the encoder plus both timestamp heads' logits as two more outputs")
    e.add_argument("--no-hash", action="store_true", help="skip the model.safetensors sha256 check")
    c = sub.add_parser("check")
    c.add_argument("--src", type=Path, required=True)
    c.add_argument("--model-dir", type=Path, required=True)
    c.add_argument("--encoder", default="encoder.onnx")
    c.add_argument("--decoder", default="decoder.onnx")
    c.add_argument("--frontend", default="cohere", choices=C.FRONTENDS)
    c.add_argument("--transcript-mode", default="verbatim", choices=C.TRANSCRIPT_MODES)
    c.add_argument("--out", type=Path)
    for p in (e, c):
        p.add_argument("--threads", type=int, default=8)
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    if args.cmd == "export":
        if not args.no_hash:
            key, repo, revision, want = source_of(args.src)
            got = sha256(args.src / "model.safetensors")
            if got != want:
                raise SystemExit(f"model.safetensors sha256 {got}, expected {want} ({repo}@{revision})")
        export(args)
    else:
        sys.exit(check(args))


if __name__ == "__main__":
    main()
