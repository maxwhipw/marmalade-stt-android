#!/usr/bin/env python3
"""A stateful, streaming ONNX export of DeepFilterNet3 for the app (#169).

    python export.py --model-dir DeepFilterNet3 --out df3_stream.onnx [--check]

`--model-dir` is the unpacked `models/DeepFilterNet3.zip` of DeepFilterNet 0.5.6 (`config.ini` and
`checkpoints/`). Needs the `deepfilternet` 0.5.6 and `deepfilterlib` 0.5.6 packages, torch and onnx.

The published ONNX graphs (`DeepFilterNet3_onnx.tar.gz`: encoder, ERB decoder, DF decoder) are whole-
sequence graphs: they keep no GRU or convolution state between calls, and the `deep-filter` binary
streams them through tract, which adds that state itself. ONNX Runtime can't, so this export writes
one graph that does a whole hop, with every state as an input and an output:

    inputs:  audio [n] float32, 48 kHz mono, n a multiple of 480 (one call per 100 ms hop: 4800)
             state [S] float32, all zeros on the first call
             atten_lim_db [1] float32, the attenuation limit (the app: 6)
    outputs: enhanced [n], the cleaned audio, 1440 samples (30 ms) behind `audio`
             new_state [S], to pass to the next call
             lsnr [n / 480], DF3's local SNR estimate per 10 ms frame, in dB

Inside, per 10 ms frame, the same steps as libDF's `DfTract::process` (tract.rs): the 960-point
Vorbis-window STFT; the ERB features (band power in dB, exponential mean norm, alpha 0.99) and the
complex features (unit norm) of the first 96 bins; the encoder, ERB decoder and DF decoder of the
checkpoint, with the first convolutions' past frames and the three GRUs' hidden states carried in
`state`; the ERB gains on the frame two frames back; deep filtering (order 5, two frames of look-
ahead) of its first 96 bins; the attenuation limit (mix back `lim` = 10^(-dB/20) of the noisy frame);
the inverse STFT with overlap-add. The look-ahead and the STFT give the 1440-sample delay, as in
`deep-filter` (it compensates it with -D by cutting the first 1440 samples).

What tract runs and this graph doesn't: libDF's local-SNR stages. With the `deep-filter` binary's
thresholds (-15 / 35 / 35 dB) they never trigger: DF3's lsnr is a sigmoid scaled to [-15, 35], and
the stages need lsnr < -15 or > 35. Its silent-frame rule (a 10 ms frame with mean square below
1e-7 gives zeros and leaves every state as it was) is the caller's: leave such frames out of
`audio` and put zeros in their place (the app's `Df3Denoiser`, parity.py).

The state vector: every state flattened and concatenated in `STATE` order. The two norm states are
stored as offsets from libDF's initial values, so the all-zero vector is the fresh state.
"""

import argparse
import os

import numpy as np
import torch
from torch import nn

SR = 48_000
N_FFT = 960
HOP = 480
N_FREQ = N_FFT // 2 + 1
FFT_A, FFT_B = 32, 30  # N_FFT's four-step factors
NB_ERB = 32
NB_DF = 96
DF_ORDER = 5
DF_LOOKAHEAD = 2
CONV_CH = 64
GRU_H = 256
ALPHA = 0.99  # libDF's calc_norm_alpha(48000, 480, tau 1 s): exp(-0.01) rounded to 0.99
MEAN_NORM_INIT = (-60.0, -90.0)
UNIT_NORM_INIT = (0.001, 0.0001)

# (name, shape): the flat state's parts, in order.
STATE = [
    ("analysis_mem", (HOP,)),  # the previous frame's samples
    ("synthesis_mem", (HOP,)),  # overlap-add tail
    ("erb_norm", (NB_ERB,)),  # offset from linspace(-60, -90)
    ("unit_norm", (NB_DF,)),  # offset from linspace(0.001, 0.0001)
    ("erb_feat_buf", (1, 1, 2, NB_ERB)),  # erb_conv0's two past input frames
    ("spec_feat_buf", (1, 2, 2, NB_DF)),  # df_conv0's two past input frames
    ("enc_h", (1, 1, GRU_H)),  # encoder GRU
    ("erb_h", (2, 1, GRU_H)),  # ERB decoder GRU (2 layers)
    ("df_h", (2, 1, GRU_H)),  # DF decoder GRU (2 layers)
    ("c0_buf", (1, CONV_CH, 4, NB_DF)),  # df_convp's four past input frames
    ("spec_buf", (4, N_FREQ, 2)),  # the last four noisy spectra (DF's past and the look-ahead)
]
STATE_SIZE = sum(int(np.prod(s)) for _, s in STATE)
DELAY = (N_FFT - HOP) + DF_LOOKAHEAD * HOP  # 1440


def _stub_torchaudio() -> None:
    """The `df` package imports torchaudio (and its long-gone `backend.common`) for file I/O only."""
    import sys
    import types

    if "torchaudio" in sys.modules:
        return
    for name in ("torchaudio", "torchaudio.backend", "torchaudio.backend.common", "torchaudio.functional"):
        sys.modules[name] = types.ModuleType(name)
    sys.modules["torchaudio.backend.common"].AudioMetaData = object
    sys.modules["torchaudio.functional"].resample = None


def load_df3(model_dir: str):
    """DeepFilterNet3's DfNet with the checkpoint's weights, in eval mode, and libDF's ERB widths."""
    _stub_torchaudio()
    from df.config import config

    config.load(os.path.join(model_dir, "config.ini"), config_must_exist=True, allow_defaults=True, allow_reload=True)
    from df.checkpoint import load_model
    from df.model import ModelParams
    from libdf import DF

    p = ModelParams()
    state = DF(sr=p.sr, fft_size=p.fft_size, hop_size=p.hop_size, nb_bands=p.nb_erb, min_nb_erb_freqs=p.min_nb_freqs)
    model, epoch = load_model(os.path.join(model_dir, "checkpoints"), state, epoch="best")
    if not epoch:
        raise SystemExit(f"no checkpoint in {model_dir}/checkpoints")
    return model.eval(), state


def _grouped_linear(self, x):
    """GroupedLinearEinsum as a batched MatMul: ONNX Runtime's Einsum is slow on the phone."""
    b, t, _ = x.shape
    x = x.reshape(b * t, self.groups, self.ws).transpose(0, 1)  # [G, BT, I/G]
    return torch.matmul(x, self.weight).transpose(0, 1).reshape(b, t, -1)


def conv_stream(seq: nn.Sequential, x, buf):
    """A causal Conv2dNormAct ([B, C, T, F]) with its zero time padding replaced by `buf`, its past
    input frames. Returns the output and the new buffer (the last frames of buf + x)."""
    layers = list(seq)
    assert isinstance(layers[0], nn.ConstantPad2d), seq
    xx = torch.cat([buf, x], dim=2)
    k = buf.shape[2]
    y = xx
    for layer in layers[1:]:
        y = layer(y)
    return y, xx[:, :, -k:]


def ema(xs, s0, a: float):
    """s_t = x_t (1 - a) + s_(t-1) a over the rows of xs [T, F], from s0 [F]; every s_t, [T, F]."""
    t = torch.arange(xs.shape[0], dtype=torch.float32)
    d = t[:, None] - t[None, :]
    w = torch.where(d >= 0, (1 - a) * torch.pow(torch.tensor(a), d.clamp(min=0)), torch.zeros_like(d))
    return w @ xs + torch.pow(torch.tensor(a), t + 1)[:, None] * s0[None, :]


class StreamDF3(nn.Module):
    def __init__(self, model, erb_widths):
        super().__init__()
        self.enc = model.enc
        self.erb_dec = model.erb_dec
        self.df_dec = model.df_dec
        n = np.arange(N_FFT)
        half = N_FFT // 2
        window = np.sin(0.5 * np.pi * np.sin(0.5 * np.pi * (n + 0.5) / half) ** 2)
        wnorm = 1.0 / (N_FFT ** 2 / (2 * HOP))
        # The 960-point DFT as four-step Cooley-Tukey, 960 = 32 x 30 (FFT_A x FFT_B): small matrices
        # instead of a 960 x 962 one (7 MB, and five times the arithmetic).
        cos_sin = lambda m, k, size: (np.cos(2 * np.pi * ((m * k) % size) / size), np.sin(2 * np.pi * ((m * k) % size) / size))
        a, b = np.arange(FFT_A), np.arange(FFT_B)
        ca, sa = cos_sin(a[:, None], a[None, :], FFT_A)
        cb, sb = cos_sin(b[:, None], b[None, :], FFT_B)
        tc, ts = cos_sin(a[:, None], b[None, :], N_FFT)  # twiddles W^(n1 k2), [k2, n1]
        widths = np.asarray(erb_widths, dtype=np.int64)
        assert widths.sum() == N_FREQ and len(widths) == NB_ERB
        band = np.repeat(np.arange(NB_ERB), widths)
        fb_mean = np.zeros((N_FREQ, NB_ERB))
        fb_mean[np.arange(N_FREQ), band] = 1.0 / widths[band]
        fb_inv = np.zeros((NB_ERB, N_FREQ))
        fb_inv[band, np.arange(N_FREQ)] = 1.0
        f32 = lambda a: torch.from_numpy(np.asarray(a, np.float32))
        self.register_buffer("window", f32(window))
        self.register_buffer("analysis_window", f32(window * wnorm))
        for name, m in (("ca", ca), ("sa", sa), ("cb", cb), ("sb", sb), ("tc", tc), ("ts", ts)):
            self.register_buffer(name, f32(m))
        self.register_buffer("fb_mean", f32(fb_mean))
        self.register_buffer("fb_inv", f32(fb_inv))
        self.register_buffer("erb_norm_init", f32(np.linspace(*MEAN_NORM_INIT, NB_ERB)))
        self.register_buffer("unit_norm_init", f32(np.linspace(*UNIT_NORM_INIT, NB_DF)))

    def _steps(self, re, im):
        """The first two of the four steps on [T, 960] (n = n1 + 30 n2): the 32-point DFTs over n2,
        then the twiddles; [T, 32 (k2), 30 (n1)] each. im None: a real input."""
        re = re.reshape(-1, FFT_A, FFT_B)
        if im is None:
            b_re, b_im = self.ca @ re, -(self.sa @ re)
        else:
            im = im.reshape(-1, FFT_A, FFT_B)
            b_re, b_im = self.ca @ re + self.sa @ im, self.ca @ im - self.sa @ re
        return b_re * self.tc + b_im * self.ts, b_im * self.tc - b_re * self.ts

    def rfft(self, frames):
        """libDF's analysis: window, real DFT, 1/960 normalisation; (re, im) [T, 481]."""
        c_re, c_im = self._steps(frames * self.analysis_window, None)
        x_re = c_re @ self.cb + c_im @ self.sb  # [T, k2, k1]; k = 32 k1 + k2
        x_im = c_im @ self.cb - c_re @ self.sb
        t = frames.shape[0]
        return x_re.transpose(1, 2).reshape(t, N_FFT)[:, :N_FREQ], x_im.transpose(1, 2).reshape(t, N_FFT)[:, :N_FREQ]

    def irfft(self, re, im):
        """realfft's unnormalised inverse (the imaginary parts of DC and Nyquist ignored), then the
        synthesis window; [T, 960]. Re(IDFT(Y)) = Re(DFT(conj Y)) on the Hermitian spectrum Y."""
        zero = torch.zeros_like(im[:, :1])
        y_re = torch.cat([re, re[:, 1:-1].flip(1)], dim=1)
        y_im = torch.cat([zero, im[:, 1:-1], zero, -im[:, 1:-1].flip(1)], dim=1)
        c_re, c_im = self._steps(y_re, -y_im)
        x = c_re @ self.cb + c_im @ self.sb
        return x.transpose(1, 2).reshape(re.shape[0], N_FFT) * self.window

    def unpack(self, state):
        out, i = {}, 0
        for name, shape in STATE:
            n = int(np.prod(shape))
            out[name] = state[i:i + n].reshape(shape)
            i += n
        return out

    def forward(self, audio, state, atten_lim_db):
        s = self.unpack(state)
        # STFT: frame t is [previous 480 | these 480] samples.
        x2 = torch.cat([s["analysis_mem"], audio]).reshape(-1, HOP)  # [T+1, 480]
        frames = torch.cat([x2[:-1], x2[1:]], dim=1)  # [T, 960]
        re, im = self.rfft(frames)
        # Features (libDF feat_erb / feat_cplx).
        erb_db = 10.0 * torch.log10((re * re + im * im) @ self.fb_mean + 1e-10)  # [T, E]
        erb_s = ema(erb_db, s["erb_norm"] + self.erb_norm_init, ALPHA)
        feat_erb = ((erb_db - erb_s) / 40.0)[None, None]  # [1, 1, T, E]
        re_df, im_df = re[:, :NB_DF], im[:, :NB_DF]
        unit_s = ema(torch.sqrt(re_df * re_df + im_df * im_df), s["unit_norm"] + self.unit_norm_init, ALPHA)
        scale = torch.rsqrt(unit_s)
        feat_spec = torch.stack([re_df * scale, im_df * scale])[None]  # [1, 2, T, F']
        # Encoder.
        enc = self.enc
        e0, erb_feat_buf = conv_stream(enc.erb_conv0, feat_erb, s["erb_feat_buf"])
        e1 = enc.erb_conv1(e0)
        e2 = enc.erb_conv2(e1)
        e3 = enc.erb_conv3(e2)
        c0, spec_feat_buf = conv_stream(enc.df_conv0, feat_spec, s["spec_feat_buf"])
        c1 = enc.df_conv1(c0)
        cemb = enc.df_fc_emb(c1.permute(0, 2, 3, 1).flatten(2))
        emb = enc.combine(e3.permute(0, 2, 3, 1).flatten(2), cemb)
        emb, enc_h = enc.emb_gru(emb, s["enc_h"])
        lsnr = enc.lsnr_fc(emb) * enc.lsnr_scale + enc.lsnr_offset  # [1, T, 1]
        # ERB decoder: gains for the frame two frames back.
        dec = self.erb_dec
        b, _, t, f8 = e3.shape
        d, erb_h = dec.emb_gru(emb, s["erb_h"])
        d = d.reshape(b, t, f8, -1).permute(0, 3, 1, 2)
        d3 = dec.convt3(dec.conv3p(e3) + d)
        d2 = dec.convt2(dec.conv2p(e2) + d3)
        d1 = dec.convt1(dec.conv1p(e1) + d2)
        m = dec.conv0_out(dec.conv0p(e0) + d1)  # [1, 1, T, E]
        # DF decoder: order-5 coefficients for the first 96 bins of that frame.
        dfd = self.df_dec
        c, df_h = dfd.df_gru(emb, s["df_h"])
        c = c + dfd.df_skip(emb)
        cp, c0_buf = conv_stream(dfd.df_convp, c0, s["c0_buf"])
        coefs = dfd.df_out(c).reshape(t, NB_DF, DF_ORDER, 2) + cp.permute(0, 2, 3, 1).reshape(t, NB_DF, DF_ORDER, 2)
        # Spectra: the four held + the new T; frame t's target is t + 2, its DF taps t .. t + 4.
        cur = torch.stack([re, im], dim=-1)  # [T, F, 2]
        allspec = torch.cat([s["spec_buf"], cur])  # [T+4, F, 2]
        target = allspec[2:-2]
        gains = m[0, 0] @ self.fb_inv  # [T, F]
        masked = target * gains[..., None]
        taps = torch.stack([allspec[i:i - 4] if i < 4 else allspec[4:] for i in range(DF_ORDER)], dim=2)[:, :NB_DF]
        sr_, si_ = taps[..., 0], taps[..., 1]  # [T, F', 5]
        cr, ci = coefs[..., 0], coefs[..., 1]
        df_re = (sr_ * cr - si_ * ci).sum(-1)
        df_im = (sr_ * ci + si_ * cr).sum(-1)
        enh = torch.cat([torch.stack([df_re, df_im], dim=-1), masked[:, NB_DF:]], dim=1)  # [T, F, 2]
        lim = torch.pow(torch.tensor(10.0), -atten_lim_db / 20.0)
        enh = enh * (1.0 - lim) + target * lim
        # Inverse STFT, overlap-add.
        y = self.irfft(enh[..., 0], enh[..., 1])  # [T, 960]
        tails = torch.cat([s["synthesis_mem"][None], y[:-1, HOP:]])
        enhanced = (y[:, :HOP] + tails).reshape(-1)
        new = {
            "analysis_mem": audio[-HOP:],
            "synthesis_mem": y[-1, HOP:],
            "erb_norm": erb_s[-1] - self.erb_norm_init,
            "unit_norm": unit_s[-1] - self.unit_norm_init,
            "erb_feat_buf": erb_feat_buf,
            "spec_feat_buf": spec_feat_buf,
            "enc_h": enc_h,
            "erb_h": erb_h,
            "df_h": df_h,
            "c0_buf": c0_buf,
            "spec_buf": allspec[-4:],
        }
        new_state = torch.cat([new[name].reshape(-1) for name, _ in STATE])
        return enhanced, new_state, lsnr.reshape(-1)


def build(model_dir: str) -> StreamDF3:
    _stub_torchaudio()
    from df.modules import GroupedLinearEinsum

    GroupedLinearEinsum.forward = _grouped_linear
    model, df_state = load_df3(model_dir)
    return StreamDF3(model, df_state.erb_widths()).eval()


def export(m: StreamDF3, out: str) -> None:
    hop = torch.randn(10 * HOP) * 0.1
    state = torch.zeros(STATE_SIZE)
    lim = torch.tensor([6.0])
    with torch.no_grad():
        torch.onnx.export(
            m, (hop, state, lim), out, dynamo=False, opset_version=17,
            input_names=["audio", "state", "atten_lim_db"], output_names=["enhanced", "new_state", "lsnr"],
            dynamic_axes={"audio": {0: "samples"}, "enhanced": {0: "samples"}, "lsnr": {0: "frames"}},
        )
    import onnx

    g = onnx.load(out)
    meta = {"model": "DeepFilterNet3 (Schroeter et al.), checkpoint model_120.ckpt.best of DeepFilterNet 0.5.6",
            "licence": "MIT OR Apache-2.0", "sample_rate": str(SR), "hop": str(HOP), "delay": str(DELAY),
            "state_size": str(STATE_SIZE), "export": "marmalade-stt-android tools/df3-export (#169)"}
    for k, v in meta.items():
        p = g.metadata_props.add()
        p.key, p.value = k, v
    onnx.save(g, out)


def check(m: StreamDF3, out: str) -> None:
    """The ONNX file against the torch module: one long call vs ten-frame calls carrying the state."""
    import onnxruntime as ort

    so = ort.SessionOptions()
    so.intra_op_num_threads = 1
    sess = ort.InferenceSession(out, so, providers=["CPUExecutionProvider"])
    rng = np.random.default_rng(169)
    x = (rng.standard_normal(60 * HOP) * 0.05).astype(np.float32)
    lim = np.array([6.0], np.float32)
    with torch.no_grad():
        ref, ref_state, _ = m(torch.from_numpy(x), torch.zeros(STATE_SIZE), torch.from_numpy(lim))
    ys, st = [], np.zeros(STATE_SIZE, np.float32)
    for i in range(0, len(x), 10 * HOP):
        y, st, _ = sess.run(None, {"audio": x[i:i + 10 * HOP], "state": st, "atten_lim_db": lim})
        ys.append(y)
    y = np.concatenate(ys)
    print(f"onnx (10-frame calls) vs torch (one call): max |diff| {np.abs(y - ref.numpy()).max():.2e}, "
          f"state max |diff| {np.abs(st - ref_state.numpy()).max():.2e}")


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    torch.set_num_threads(1)
    m = build(args.model_dir)
    export(m, args.out)
    print(f"wrote {args.out}: {os.path.getsize(args.out)} bytes, state {STATE_SIZE} floats, delay {DELAY} samples")
    if args.check:
        check(m, args.out)


if __name__ == "__main__":
    main()
