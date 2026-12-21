"""#206: export AudenAI's two Chinese Zipformer transducers to sherpa-onnx files, with int8 copies and a parity check.

    python export.py stream  --auden AUDEN/src --model SRC --out MODELS [--chunk 16] [--left-context 128] [WAV ...]
    python export.py offline --auden AUDEN/src --model SRC --out MODELS [WAV ...]
    (add --check-only to re-run the parity check on files already exported)

- `stream`: auden-asr-zh-stream (causal Zipformer2, pruned RNN-T, 2000 tokens) as a sherpa-onnx streaming
  zipformer2 transducer, one chunk size per export: `--chunk` encoder frames (50 Hz) of new audio per step,
  i.e. decode_chunk_len = 2 x chunk feature frames, 20 x chunk ms (16 -> 320 ms; the card's "450 ms" is the
  45-frame window sherpa feeds, the chunk plus 13 frames of look-ahead), `--left-context` frames of attention
  history. Writes MODELS/auden-asr-zh-streaming-320ms/ and MODELS/auden-asr-zh-int8-streaming-320ms/.
- `offline`: auden-asr-zh-en (non-causal, 9874 tokens) as a sherpa-onnx offline zipformer2 transducer
  (model_type "transducer" in sherpa's config). Writes MODELS/auden-asr-zh-en/ and MODELS/auden-asr-zh-en-int8/.

Each dir holds encoder.onnx, decoder.onnx, joiner.onnx and tokens.txt, named as the asr-bench engine ids, so
`--out $WORK/models` puts them where the harness looks. The int8 copies come from ../int8_206.py (ONNX Runtime
dynamic quantisation of MatMul weights to signed 8-bit, icefall's recipe; the metadata is kept).

How:
- Auden's asr/model.py imports k2 and transformers, so this builds its ZipformerEncoderModel, Decoder and
  Joiner directly (Auden on sys.path via --auden) and loads model.safetensors by prefix (encoder., decoder.,
  joiner.; simple_am_proj/simple_lm_proj only train the pruned loss). Auden's scaling.py imports k2 for its
  CUDA Swoosh kernels; a stub module with the same formulas in torch stands in (nothing else of k2 runs at
  inference).
- The export wrappers, metadata and dynamic axes follow icefall's zipformer/export-onnx-streaming.py and
  export-onnx.py, with two changes for Auden's copy of the Zipformer: its masks must be bool (icefall's casts
  int32 masks back to bool; Auden's doesn't), and the offline encoder loop is written out here because Auden's
  Zipformer2.forward also builds a per-block output (`x_full`) with shape-dependent code. As icefall's
  scaling_converter.py does for an offline export, Balancer/Whiten/Dropout3/ScaleGrad become identities and,
  offline only, SwooshL/R their ONNX forms and the positional encoding and downsampling scripted modules (here
  rewritten so the positional encoding is computed per call: no length limit).
- tokens.txt is the tokenizer.json SentencePiece (Unigram, byte fallback) vocab in id order, "<piece> <id>".
  sherpa-onnx turns a leading U+2581 into a space and, since <0x00>..<0xFF> are consecutive ids, byte pieces
  into bytes. Blank is <blk> = id 0 = the tokenizer's pad id, which sherpa's greedy search assumes; <unk>
  (id 2) is skipped, as sherpa does.
- Parity, for each WAV (16 kHz; kaldi fbank as sherpa computes it: 80 bins, dither 0, snip_edges false,
  high_freq -400): torch greedy decode vs ONNX Runtime greedy decode of the fp32 files (token ids must be
  identical; exit 1 if not) and of the int8 files (reported). Streaming runs chunk by chunk on both sides,
  sherpa's way (T-frame windows every decode_chunk_len frames, the harness's tail padding of chunk + 200 ms of
  zeros, decoder context [-1, blank]); the ONNX side builds its states from the metadata as sherpa does.
  Streaming also prints torch's whole-utterance decode with the training chunk mask, for reference. Texts:
  torch via the Hugging Face tokenizer, ONNX via tokens.txt the way sherpa joins pieces.

Inputs are pinned (SOURCES, AUDEN_REV) and the weights checked by sha256. Nothing here downloads or uploads.

Adapted from icefall (https://github.com/k2-fsa/icefall, Apache-2.0, Copyright Xiaomi Corp.) at
3cc6a2f99e8e8283ea7ace58837cfcb1e212ada2: egs/librispeech/ASR/zipformer/export-onnx-streaming.py,
export-onnx.py, onnx_pretrained-streaming.py and scaling_converter.py. Uses Auden
(https://github.com/AudenAI/Auden, Apache-2.0) at AUDEN_REV, imported at run time, not copied.
"""

import argparse
import hashlib
import json
import math
import shutil
import subprocess
import sys
import types
from pathlib import Path

import numpy as np
import torch
from torch import Tensor, nn

AUDEN_REV = "d02ac3f47be35a9f7dc38903d5c93fbada43fad3"
# mode: (Hugging Face repo, revision, model.safetensors sha256)
SOURCES = {
    "stream": ("AudenAI/auden-asr-zh-stream", "60c031ae7be9b3219ebc22388fd22a65ab069c7f",
               "a4334d4c5b16493390526111335a1eaa275a861b869cd6625cdc23c4bf7e9320"),
    "offline": ("AudenAI/auden-asr-zh-en", "ffaa81cfb7c70bc51e897c8eb27b971257ad54ba",
                "df7787fd4a0e605955b2f53dce5563ed97f7bccef29e3510f0f29f46a948978a"),
}
SAMPLE_RATE = 16000
BLANK, UNK = 0, 2  # <blk>, <unk> in both tokenizers (checked in write_tokens)
OPSET = 13  # icefall's
ONNX_EXPORT = {"opset_version": OPSET, "dynamo": False}  # the TorchScript exporter: dynamic_axes, scripted parts
INT8_SCRIPT = Path(__file__).resolve().parent.parent / "int8_206.py"


def engine_ids(mode: str, chunk: int, left: int) -> tuple[str, str]:
    """(fp32, int8) engine ids = output dir names. The harness reads a streaming chunk from the -<ms>ms suffix."""
    if mode == "offline":
        return "auden-asr-zh-en", "auden-asr-zh-en-int8"
    tag = "" if left == 128 else f"-left{left}"
    return f"auden-asr-zh{tag}-streaming-{20 * chunk}ms", f"auden-asr-zh{tag}-int8-streaming-{20 * chunk}ms"


# ---------------------------------------------------------------------------------------------------- model


def import_auden(src: Path) -> types.SimpleNamespace:
    def swoosh_l(x: Tensor) -> Tensor:
        return torch.logaddexp(torch.zeros_like(x), x - 4.0) - 0.08 * x - 0.035

    def swoosh_r(x: Tensor) -> Tensor:
        return torch.logaddexp(torch.zeros_like(x), x - 1.0) - 0.08 * x - 0.313261687

    k2 = types.ModuleType("k2")  # only its Swoosh kernels are reached at inference (scaling.py)
    k2.swoosh_l = k2.swoosh_l_forward = swoosh_l
    k2.swoosh_r = k2.swoosh_r_forward = swoosh_r
    sys.modules.setdefault("k2", k2)
    sys.path.insert(0, str(src))
    from auden.models.asr.asr_decoder.decoder import Decoder
    from auden.models.asr.asr_decoder.joiner import Joiner
    from auden.models.zipformer.model import ZipformerEncoderModel
    from auden.models.zipformer.model_config import ZipformerConfig
    from auden.models.zipformer.modules import zipformer
    from auden.models.zipformer.utils import scaling
    from auden.models.zipformer.utils.padding import make_pad_mask

    return types.SimpleNamespace(Decoder=Decoder, Joiner=Joiner, ZipformerEncoderModel=ZipformerEncoderModel,
                                 ZipformerConfig=ZipformerConfig, zf=zipformer, scaling=scaling,
                                 make_pad_mask=make_pad_mask)


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while b := f.read(1 << 24):
            h.update(b)
    return h.hexdigest()


def load_model(A, mode: str, model_dir: Path, chunk: int, left: int):
    want = SOURCES[mode][2]
    assert sha256(model_dir / "model.safetensors") == want, f"model.safetensors is not {SOURCES[mode][:2]}"
    from safetensors.torch import load_file

    cfg = json.loads((model_dir / "config.json").read_text())
    enc_cfg = dict(cfg["encoder_config"])
    assert enc_cfg["causal"] == (mode == "stream"), enc_cfg["causal"]
    if mode == "stream":
        # The streaming export is built for one chunk size and left context (icefall's --chunk-size,
        # --left-context-frames). Every stack downsamples by up to 8, and a chunk must fill whole frames there.
        assert chunk % 8 == 0 and left % 8 == 0, "chunk and left context must be multiples of 8 frames"
        enc_cfg["chunk_size"], enc_cfg["left_context_frames"] = [chunk], [left]
    encoder = A.ZipformerEncoderModel(A.ZipformerConfig(**enc_cfg))
    weights = load_file(str(model_dir / "model.safetensors"))
    vocab = weights["decoder.embedding.weight"].shape[0]
    decoder = A.Decoder(vocab, cfg["decoder_dim"], blank_id=BLANK, context_size=cfg["context_size"])
    joiner = A.Joiner(encoder.encoder_out_dim, cfg["decoder_dim"], cfg["joiner_dim"], vocab)
    for module, prefix in ((encoder, "encoder."), (decoder, "decoder."), (joiner, "joiner.")):
        module.load_state_dict({k[len(prefix):]: v for k, v in weights.items() if k.startswith(prefix)}, strict=True)
    for m in (encoder, decoder, joiner):
        m.eval()
    s = A.scaling
    training_only = (s.Balancer, s.Whiten, s.Dropout3, s.ScaleGrad)  # no-ops in eval; identities for export
    for m in (encoder, decoder):
        replace(m, lambda m: nn.Identity() if isinstance(m, training_only) else None)
    return encoder, decoder, joiner, vocab, cfg["context_size"]


def replace(model: nn.Module, fn) -> None:
    """Swap every submodule m for fn(m) when that isn't None (icefall's convert_scaled_to_non_scaled)."""
    for name, m in list(model.named_modules()):
        new = fn(m)
        if name and new is not None:
            parent, _, child = name.rpartition(".")
            setattr(model.get_submodule(parent), child, new)


class RelPositionalEncoding(nn.Module):
    """CompactRelPositionalEncoding for an offline ONNX export: extend_pe's table computed per call (scripted)."""

    def __init__(self, m):
        super().__init__()
        self.embed_dim = m.embed_dim
        self.compression_length = m.embed_dim ** 0.5
        self.length_scale = m.length_factor * m.embed_dim / (2.0 * math.pi)

    def forward(self, x: Tensor, left_context_len: int = 0) -> Tensor:
        n = x.size(0)
        # Relative positions -(n + left - 1) .. n - 1, the rows the original slices out of its table.
        pos = torch.arange(-(n + left_context_len - 1), n, device=x.device).to(torch.float32).unsqueeze(1)
        c = self.compression_length
        x_compressed = c * pos.sign() * ((pos.abs() + c).log() - math.log(c))
        x_atan = (x_compressed / self.length_scale).atan()
        freqs = 1 + torch.arange(self.embed_dim // 2, device=x.device)
        # Columns cos, sin, cos, sin, ... and the last one 1.0, for bias.
        pe = torch.stack([(x_atan * freqs).cos(), (x_atan * freqs).sin()], dim=-1).reshape(pos.size(0), self.embed_dim)
        pe = torch.cat([pe[:, :-1], torch.ones_like(pe[:, :1])], dim=1)
        return pe.to(x.dtype).unsqueeze(0)


class Downsample(nn.Module):
    """SimpleDownsample (non-causal) for an offline ONNX export, scripted so the padding follows the length."""

    def __init__(self, m):
        super().__init__()
        self.bias = m.bias
        self.downsample = m.downsample

    def forward(self, src: Tensor) -> Tensor:
        (seq_len, batch_size, in_channels) = src.shape
        ds = self.downsample
        d_seq_len = (seq_len + ds - 1) // ds
        pad = d_seq_len * ds - seq_len
        if pad > 0:  # right-pad by repeating the last frame
            src = torch.cat([src, src[src.shape[0] - 1:].expand(pad, src.shape[1], src.shape[2])], dim=0)
        src = src.reshape(d_seq_len, ds, batch_size, in_channels)
        weights = self.bias.softmax(dim=0).unsqueeze(-1).unsqueeze(-1)
        return (src * weights).sum(dim=1)


def prepare_offline_export(A, encoder: nn.Module) -> None:
    """scaling_converter.py's is_onnx swaps: the traced graph must work for any input length."""
    s, zf = A.scaling, A.zf

    def swap(m: nn.Module) -> nn.Module | None:
        if isinstance(m, s.SwooshL):
            return s.SwooshLOnnx()
        if isinstance(m, s.SwooshR):
            return s.SwooshROnnx()
        if isinstance(m, zf.CompactRelPositionalEncoding):
            return torch.jit.script(RelPositionalEncoding(m))
        if isinstance(m, zf.SimpleDownsample):
            return torch.jit.script(Downsample(m))
        return None

    replace(encoder, swap)


class StreamingEncoder(nn.Module):
    """icefall's OnnxEncoder (export-onnx-streaming.py): one chunk of T frames + the states -> encoder_out."""

    def __init__(self, encoder_model, encoder_proj: nn.Module):
        super().__init__()
        self.encoder = encoder_model.encoder
        self.encoder_embed = encoder_model.encoder_embed
        self.encoder_proj = encoder_proj
        self.chunk_size = self.encoder.chunk_size[0]
        self.left_context_len = self.encoder.left_context_frames[0]
        self.decode_chunk_len = 2 * self.chunk_size
        self.T = self.decode_chunk_len + 7 + 2 * 3  # Conv2dSubsampling needs 7 more; ConvNeXt 3 after it

    def forward(self, x: Tensor, states: list[Tensor]):
        N = x.size(0)
        x_lens = torch.tensor([self.T] * N, device=x.device)
        x, x_lens, new_embed_states = self.encoder_embed.streaming_forward(
            x=x, x_lens=x_lens, cached_left_pad=states[-2])
        assert x.size(1) == self.chunk_size, (x.size(1), self.chunk_size)
        processed_lens = states[-1]
        # Mask the cached frames not yet filled (the stream's start); Auden's Zipformer wants bool masks.
        processed_mask = torch.arange(self.left_context_len, device=x.device).expand(N, self.left_context_len)
        processed_mask = (processed_lens.unsqueeze(1) <= processed_mask).flip(1)
        src_key_padding_mask = torch.cat(
            [processed_mask, torch.zeros(N, self.chunk_size, dtype=torch.bool, device=x.device)], dim=1)
        encoder_out, _, new_states = self.encoder.streaming_forward(
            x=x.permute(1, 0, 2), x_lens=x_lens, states=states[:-2], src_key_padding_mask=src_key_padding_mask)
        encoder_out = self.encoder_proj(encoder_out.permute(1, 0, 2))
        return encoder_out, new_states + [new_embed_states, (processed_lens + x_lens).to(processed_lens.dtype)]

    def get_init_states(self) -> list[Tensor]:
        return self.encoder.get_init_states(1) + [self.encoder_embed.get_init_states(1),
                                                  torch.zeros(1, dtype=torch.int64)]


class OfflineEncoder(nn.Module):
    """icefall's OnnxEncoder (export-onnx.py), with Zipformer2.forward's traced path written out."""

    def __init__(self, A, encoder_model, encoder_proj: nn.Module):
        super().__init__()
        self.encoder = encoder_model.encoder
        self.encoder_embed = encoder_model.encoder_embed
        self.encoder_proj = encoder_proj
        self.make_pad_mask = A.make_pad_mask
        self.convert_num_channels = A.scaling.convert_num_channels

    def forward(self, x: Tensor, x_lens: Tensor):
        x, x_lens = self.encoder_embed(x, x_lens)
        mask = self.make_pad_mask(x_lens, x.shape[1])
        x = x.permute(1, 0, 2)
        enc, outputs = self.encoder, []
        for i, module in enumerate(enc.encoders):
            ds = enc.downsampling_factor[i]
            x = module(self.convert_num_channels(x, enc.encoder_dim[i]), chunk_size=-1, feature_mask=1.0,
                       src_key_padding_mask=mask[..., ::ds], attn_mask=None)
            outputs.append(x)
        x = enc.downsample_output(enc._get_full_dim_output(outputs))
        return self.encoder_proj(x.permute(1, 0, 2)), (x_lens + 1) // 2


class DecoderStep(nn.Module):
    """icefall's OnnxDecoder: (N, context) token ids -> (N, joiner_dim)."""

    def __init__(self, decoder: nn.Module, decoder_proj: nn.Module):
        super().__init__()
        self.decoder = decoder
        self.decoder_proj = decoder_proj

    def forward(self, y: Tensor) -> Tensor:
        return self.decoder_proj(self.decoder(y, need_pad=False).squeeze(1))


class JoinerStep(nn.Module):
    """icefall's OnnxJoiner: projected encoder and decoder frames -> logits."""

    def __init__(self, output_linear: nn.Module):
        super().__init__()
        self.output_linear = output_linear

    def forward(self, encoder_out: Tensor, decoder_out: Tensor) -> Tensor:
        return self.output_linear(torch.tanh(encoder_out + decoder_out))


# --------------------------------------------------------------------------------------------------- export


def add_meta(path: Path, meta: dict[str, str]) -> None:
    import onnx

    m = onnx.load(str(path))
    for k, v in meta.items():
        p = m.metadata_props.add()
        p.key, p.value = k, v
    onnx.save(m, str(path))


def export_streaming(enc: StreamingEncoder, out: Path) -> None:
    """The input/output names, batch axes and metadata of icefall's export_encoder_model_onnx."""
    states = enc.get_init_states()
    names = [f"{kind}_{i}" for i in range(len(states[:-2]) // 6)
             for kind in ("cached_key", "cached_nonlin_attn", "cached_val1", "cached_val2", "cached_conv1",
                          "cached_conv2")] + ["embed_states", "processed_lens"]
    axes = {"x": {0: "N"}, "encoder_out": {0: "N"}}
    for n in names:  # key, nonlin_attn and val caches are (left, N, ...) / (1, N, ...); the rest batch-first
        axes[n] = axes[f"new_{n}"] = {1 if n.startswith(("cached_key", "cached_nonlin", "cached_val")) else 0: "N"}
    torch.onnx.export(enc, (torch.rand(1, enc.T, 80), states), str(out / "encoder.onnx"),
                      input_names=["x"] + names, output_names=["encoder_out"] + [f"new_{n}" for n in names],
                      dynamic_axes=axes, **ONNX_EXPORT)
    z = enc.encoder
    join = lambda v: ",".join(map(str, v))  # noqa: E731
    add_meta(out / "encoder.onnx", {
        "model_type": "zipformer2", "version": "1", "model_author": "AudenAI",
        "comment": "streaming zipformer2",
        "decode_chunk_len": str(enc.decode_chunk_len), "T": str(enc.T),
        "num_encoder_layers": join(z.num_encoder_layers), "encoder_dims": join(z.encoder_dim),
        "cnn_module_kernels": join(z.cnn_module_kernel),
        "left_context_len": join(enc.left_context_len // ds for ds in z.downsampling_factor),
        "query_head_dims": join(z.query_head_dim), "value_head_dims": join(z.value_head_dim),
        "num_heads": join(z.num_heads),
    })


def export_offline(enc: OfflineEncoder, out: Path) -> None:
    x, x_lens = torch.zeros(1, 300, 80), torch.tensor([300], dtype=torch.int64)
    torch.onnx.export(torch.jit.trace(enc, (x, x_lens)), (x, x_lens), str(out / "encoder.onnx"),
                      input_names=["x", "x_lens"], output_names=["encoder_out", "encoder_out_lens"],
                      dynamic_axes={"x": {0: "N", 1: "T"}, "x_lens": {0: "N"}, "encoder_out": {0: "N", 1: "T"},
                                    "encoder_out_lens": {0: "N"}}, **ONNX_EXPORT)
    add_meta(out / "encoder.onnx", {"model_type": "zipformer2", "version": "1", "model_author": "AudenAI",
                                    "comment": "non-streaming zipformer2"})


def export_decoder_joiner(dec: DecoderStep, joiner: JoinerStep, out: Path, context: int, vocab: int) -> None:
    torch.onnx.export(torch.jit.script(dec), (torch.zeros(1, context, dtype=torch.int64),), str(out / "decoder.onnx"),
                      input_names=["y"], output_names=["decoder_out"],
                      dynamic_axes={"y": {0: "N"}, "decoder_out": {0: "N"}}, **ONNX_EXPORT)
    add_meta(out / "decoder.onnx", {"context_size": str(context), "vocab_size": str(vocab)})
    dim = joiner.output_linear.weight.shape[1]
    torch.onnx.export(joiner, (torch.rand(1, dim), torch.rand(1, dim)), str(out / "joiner.onnx"),
                      input_names=["encoder_out", "decoder_out"], output_names=["logit"],
                      dynamic_axes={"encoder_out": {0: "N"}, "decoder_out": {0: "N"}, "logit": {0: "N"}},
                      **ONNX_EXPORT)
    add_meta(out / "joiner.onnx", {"joiner_dim": str(dim)})


def write_tokens(model_dir: Path, out: Path, vocab_size: int) -> None:
    tok = json.loads((model_dir / "tokenizer.json").read_text(encoding="utf-8"))
    conf = json.loads((model_dir / "tokenizer_config.json").read_text(encoding="utf-8"))
    m = tok["model"]
    assert m["type"] == "Unigram" and m["byte_fallback"], (m["type"], m.get("byte_fallback"))
    pieces = [p for p, _score in m["vocab"]]
    assert len(pieces) == vocab_size, (len(pieces), vocab_size)
    # sherpa-onnx's transducer search takes blank = 0 and skips "<unk>"; Auden's blank is the pad token.
    assert conf["pad_token"] == pieces[BLANK] == "<blk>" and pieces[UNK] == "<unk>", (conf["pad_token"], pieces[:3])
    assert all(pieces[a["id"]] == a["content"] for a in tok["added_tokens"])
    assert pieces.index("<0xFF>") - pieces.index("<0x00>") == 255  # sherpa's byte-fallback test
    assert not any(c in " \t\n\r\v\f" for p in pieces for c in p)  # sherpa splits lines on ASCII space
    (out / "tokens.txt").write_text("".join(f"{p} {i}\n" for i, p in enumerate(pieces)), encoding="utf-8")


# --------------------------------------------------------------------------------------------------- decode


def load_audio(path: str) -> np.ndarray:
    import soundfile as sf

    x, sr = sf.read(path, dtype="float32", always_2d=True)
    assert sr == SAMPLE_RATE, f"{path}: {sr} Hz, need {SAMPLE_RATE}"
    return x[:, 0]


def fbank(samples: np.ndarray) -> np.ndarray:
    """(frames, 80): sherpa-onnx's default features, which Auden trained on (kaldifeat, same options)."""
    import kaldi_native_fbank as knf

    o = knf.FbankOptions()
    o.frame_opts.dither = 0
    o.frame_opts.snip_edges = False
    o.frame_opts.samp_freq = SAMPLE_RATE
    o.mel_opts.num_bins = 80
    o.mel_opts.high_freq = -400
    fb = knf.OnlineFbank(o)
    fb.accept_waveform(SAMPLE_RATE, samples.tolist())
    fb.input_finished()
    return np.array([fb.get_frame(i) for i in range(fb.num_frames_ready)], np.float32)


class TorchBackend:
    def __init__(self, encoder_model, encoder_proj: nn.Module, stream: StreamingEncoder | None, dec: DecoderStep,
                 joiner: JoinerStep, context: int):
        self.encoder_model, self.encoder_proj, self.stream = encoder_model, encoder_proj, stream
        self.dec, self.joiner, self.context = dec, joiner, context
        if stream is not None:
            self.T, self.decode_chunk_len = stream.T, stream.decode_chunk_len

    def init_states(self) -> list[np.ndarray]:
        return [s.numpy() for s in self.stream.get_init_states()]

    def encode_chunk(self, x: np.ndarray, states: list[np.ndarray]):
        out, new = self.stream(torch.from_numpy(x), [torch.from_numpy(s) for s in states])
        return out.numpy(), [s.numpy() for s in new]

    def encode(self, feats: np.ndarray) -> np.ndarray:
        """Auden's own whole-utterance forward (with the training chunk mask for the causal model)."""
        out = self.encoder_model(torch.from_numpy(feats[None]), torch.tensor([feats.shape[0]]))["encoder_out"]
        return self.encoder_proj(out)[0].numpy()

    def decoder(self, y: np.ndarray) -> np.ndarray:
        return self.dec(torch.from_numpy(y)).numpy()

    def join(self, e: np.ndarray, d: np.ndarray) -> np.ndarray:
        return self.joiner(torch.from_numpy(e), torch.from_numpy(d)).numpy()


class OrtBackend:
    def __init__(self, d: Path, threads: int):
        import onnxruntime as ort

        so = ort.SessionOptions()
        so.intra_op_num_threads, so.inter_op_num_threads = threads, 1
        s = lambda name: ort.InferenceSession(str(d / name), so, providers=["CPUExecutionProvider"])  # noqa: E731
        self.enc, self.dec, self.joiner = s("encoder.onnx"), s("decoder.onnx"), s("joiner.onnx")
        self.meta = self.enc.get_modelmeta().custom_metadata_map
        self.context = int(self.dec.get_modelmeta().custom_metadata_map["context_size"])
        self.names = [i.name for i in self.enc.get_inputs()]
        if "T" in self.meta:
            self.T, self.decode_chunk_len = int(self.meta["T"]), int(self.meta["decode_chunk_len"])

    def init_states(self) -> list[np.ndarray]:
        """Zeros of the shapes sherpa-onnx derives from the metadata (OnlineZipformer2TransducerModel)."""
        ints = lambda k: [int(v) for v in self.meta[k].split(",")]  # noqa: E731
        layers, dims, kernels, left = (ints(k) for k in ("num_encoder_layers", "encoder_dims", "cnn_module_kernels",
                                                          "left_context_len"))
        qd, vd, heads = ints("query_head_dims"), ints("value_head_dims"), ints("num_heads")
        shapes = []
        for i, n in enumerate(layers):
            key, val = (left[i], 1, qd[i] * heads[i]), (left[i], 1, vd[i] * heads[i])
            conv = (1, dims[i], kernels[i] // 2)
            shapes += [key, (1, 1, left[i], 3 * dims[i] // 4), val, val, conv, conv] * n
        states = [np.zeros(s, np.float32) for s in shapes] + [np.zeros((1, 128, 3, 19), np.float32),
                                                              np.zeros(1, np.int64)]
        graph = [tuple(v if isinstance(v, int) else 1 for v in i.shape) for i in self.enc.get_inputs()[1:]]
        assert [s.shape for s in states] == graph, "encoder metadata doesn't describe its state inputs"
        return states

    def encode_chunk(self, x: np.ndarray, states: list[np.ndarray]):
        out = self.enc.run(None, dict(zip(self.names, [x] + states)))
        return out[0], out[1:]

    def encode(self, feats: np.ndarray) -> np.ndarray:
        return self.enc.run(None, {"x": feats[None], "x_lens": np.array([feats.shape[0]], np.int64)})[0][0]

    def decoder(self, y: np.ndarray) -> np.ndarray:
        return self.dec.run(None, {"y": y})[0]

    def join(self, e: np.ndarray, d: np.ndarray) -> np.ndarray:
        return self.joiner.run(None, {"encoder_out": e, "decoder_out": d})[0]


class Greedy:
    """sherpa-onnx's greedy transducer search: one symbol per frame, context starts [-1, ..., blank]."""

    def __init__(self, b):
        self.b = b
        self.hyp = [-1] * (b.context - 1) + [BLANK]
        self.dec = b.decoder(np.array([self.hyp], np.int64))

    def __call__(self, enc: np.ndarray) -> None:
        for t in range(enc.shape[0]):
            y = int(self.b.join(enc[t:t + 1], self.dec)[0].argmax())
            if y not in (BLANK, UNK):
                self.hyp.append(y)
                self.dec = self.b.decoder(np.array([self.hyp[-self.b.context:]], np.int64))

    @property
    def tokens(self) -> list[int]:
        return self.hyp[self.b.context:]


def decode_streaming(b, feats: np.ndarray) -> list[int]:
    g, states = Greedy(b), b.init_states()
    for start in range(0, feats.shape[0] - b.T + 1, b.decode_chunk_len):
        enc, states = b.encode_chunk(np.ascontiguousarray(feats[None, start:start + b.T]), states)
        g(enc[0])
    return g.tokens


def decode_offline(b, feats: np.ndarray) -> list[int]:
    g = Greedy(b)
    g(b.encode(feats))
    return g.tokens


def sherpa_text(ids: list[int], tokens_txt: Path) -> str:
    """Text as sherpa-onnx joins tokens.txt pieces: leading U+2581 -> space, <0xNN> -> that byte."""
    pieces = {}
    for line in tokens_txt.read_text(encoding="utf-8").splitlines():
        p, i = line.rsplit(" ", 1)
        pieces[int(i)] = p
    out = bytearray()
    for i in ids:
        p = pieces[i]
        if len(p) == 6 and p.startswith("<0x") and p.endswith(">"):
            out.append(int(p[3:5], 16))
        else:
            out += (" " + p[1:] if p.startswith("▁") else p).encode()
    return out.decode("utf-8", errors="replace").strip()


def print_hashes(d: Path) -> None:
    for f in sorted(d.iterdir()):
        print(f"{d.name}/{f.name} {sha256(f)} {f.stat().st_size}")


# ----------------------------------------------------------------------------------------------------- main


@torch.no_grad()
def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("mode", choices=SOURCES)
    ap.add_argument("--auden", type=Path, required=True, help=f"the src/ dir of an Auden checkout at {AUDEN_REV}")
    ap.add_argument("--model", type=Path, required=True, help="the Hugging Face repo files (config.json, ...)")
    ap.add_argument("--out", type=Path, required=True, help="parent dir; writes <engine id>/ and its int8 twin")
    ap.add_argument("--chunk", type=int, default=16, help="stream: encoder frames per chunk (16 = 320 ms)")
    ap.add_argument("--left-context", type=int, default=128, help="stream: left-context encoder frames")
    ap.add_argument("--check-only", action="store_true", help="skip the export, only run the parity check")
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("wavs", nargs="*", help="16 kHz clips for the parity check")
    args = ap.parse_args()
    torch.set_num_threads(args.threads)
    stream = args.mode == "stream"

    A = import_auden(args.auden)
    encoder, decoder, joiner, vocab, context = load_model(A, args.mode, args.model, args.chunk, args.left_context)
    dec, join = DecoderStep(decoder, joiner.decoder_proj), JoinerStep(joiner.output_linear)
    stream_enc = StreamingEncoder(encoder, joiner.encoder_proj) if stream else None
    tb = TorchBackend(encoder, joiner.encoder_proj, stream_enc, dec, join, context)
    fp32_id, int8_id = engine_ids(args.mode, args.chunk, args.left_context)
    fp32_dir, int8_dir = args.out / fp32_id, args.out / int8_id

    # Torch references first: the offline export swaps modules in place.
    tail = np.zeros((20 * args.chunk + 200) * SAMPLE_RATE // 1000 if stream else 0, np.float32)
    feats = [fbank(np.concatenate([load_audio(w), tail])) for w in args.wavs]
    decode = decode_streaming if stream else decode_offline
    ref = [decode(tb, f) for f in feats]
    full = [decode_offline(tb, f) for f in feats] if stream else None

    if not args.check_only:
        fp32_dir.mkdir(parents=True, exist_ok=True)
        if stream:
            export_streaming(stream_enc, fp32_dir)
        else:
            prepare_offline_export(A, encoder)
            export_offline(OfflineEncoder(A, encoder, joiner.encoder_proj), fp32_dir)
        export_decoder_joiner(dec, join, fp32_dir, context, vocab)
        write_tokens(args.model, fp32_dir, vocab)
        print_hashes(fp32_dir)
        subprocess.run([sys.executable, str(INT8_SCRIPT), str(fp32_dir), str(int8_dir)], check=True)
        if not stream:
            # zh-en's int8 decoder and joiner stop decodes after a character or two (#206); its int8 set keeps
            # them in fp32 (41 MB together) and quantises only the encoder, where the size is.
            for name in ("decoder.onnx", "joiner.onnx"):
                shutil.copy(fp32_dir / name, int8_dir / name)
            print_hashes(int8_dir)

    if not args.wavs:
        return
    # Parity is on token ids; texts are joined from the exported tokens.txt, as sherpa-onnx joins them.
    hf_text = lambda ids: sherpa_text(ids, fp32_dir / "tokens.txt")  # noqa: E731
    onnx_hyps = {}
    for d in (fp32_dir, int8_dir):
        ob = OrtBackend(d, args.threads)
        onnx_hyps[d] = [decode(ob, f) for f in feats]
    same = {d.name: 0 for d in onnx_hyps}
    for i, wav in enumerate(args.wavs):
        text = hf_text(ref[i])
        print(f"== {wav}\n  torch [{len(ref[i])}] {text}")
        for d, hyps in onnx_hyps.items():
            ok = hyps[i] == ref[i]
            same[d.name] += ok
            print(f"  {'same' if ok else 'DIFF'}  {d.name} [{len(hyps[i])}] {sherpa_text(hyps[i], d / 'tokens.txt')}")
        if full:
            print(f"  ref   torch whole utterance, chunk mask [{len(full[i])}] "
                  f"{hf_text(full[i])}")
    for name, n in same.items():
        print(f"{name}: {n}/{len(args.wavs)} clips decode to torch's tokens")
    sys.exit(0 if same[fp32_id] == len(args.wavs) else 1)


if __name__ == "__main__":
    main()
