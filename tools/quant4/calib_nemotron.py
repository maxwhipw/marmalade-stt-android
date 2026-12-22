"""Per-layer input statistics of Nemotron 3.5's streaming encoder for quant4.py's `--imatrix` (#267).

    python calib_nemotron.py list $WORK [--per-language 8] > clips.tsv
    python calib_nemotron.py run ENCODER_FP32.onnx clips.tsv OUT.npz [--threads 8]

calib.py's counterpart for a cache-aware streaming export: the encoder runs chunk by chunk with its caches and the
clip's language prompt, on the features sherpa-onnx computes for it (OnlineRecognizerTransducerNeMoImpl::PostInit),
so the statistics are of what the app feeds it. `list` picks FLEURS test clips whose sentence no harness manifest
uses, "<prompt key> <wav>" per line; each clip gets sherpa's 0.6 s of leading silence and 1 s of trailing silence.
Needs onnx, onnxruntime 1.28.0, numpy, kaldi-native-fbank. Build time only.
"""
import argparse
import json
import os
import random
import sys
from pathlib import Path

import numpy as np

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
sys.path.insert(0, str(Path(__file__).resolve().parent))
RATE = 16000
# prompt key -> FLEURS config: the twelve languages EngineQuality.SCORES rates Nemotron in
FLEURS = {"en": "en_us", "es": "es_419", "de": "de_de", "fr": "fr_fr", "ja-JP": "ja_jp", "zh-CN": "cmn_hans_cn",
          "ko": "ko_kr", "hi": "hi_in", "ar": "ar_eg", "vi-VN": "vi_vn", "nb": "nb_no", "tr": "tr_tr"}


def pick(work: Path, per_language: int, seed: int) -> None:
    raw, used = work / "raw" / "fleurs", set()
    for manifest in (work / "data").glob("*/manifest.jsonl"):
        for line in manifest.read_text(encoding="utf-8").splitlines():
            audio = json.loads(line).get("audio", "")
            if "/fleurs/" in audio:
                used.add(audio.split("/fleurs/", 1)[1])
    rng = random.Random(seed)
    for key, d in FLEURS.items():
        rows = [r.split("\t") for r in (raw / d / "test.tsv").read_text(encoding="utf-8").splitlines() if r]
        sentences = {r[0] for r in rows if f"{d}/test/{r[1]}" in used}
        free = sorted({r[1] for r in rows if r[0] not in sentences})
        print(f"{key}: {len(free)} unused clips", file=sys.stderr)
        for name in rng.sample(free, min(per_language, len(free))):
            print(f"{key}\t{(raw / d / 'test' / name).resolve()}")


def features(path: str) -> np.ndarray:
    """[128, T] log-mel as sherpa-onnx's NeMo streaming transducer computes it (no normalisation)."""
    import kaldi_native_fbank as knf
    import miniaudio

    a = miniaudio.decode_file(path, output_format=miniaudio.SampleFormat.FLOAT32, nchannels=1, sample_rate=RATE)
    x = np.concatenate([np.zeros(int(0.6 * RATE), np.float32), np.asarray(a.samples, np.float32), np.zeros(RATE, np.float32)])
    o = knf.FbankOptions()
    o.frame_opts.dither, o.frame_opts.snip_edges, o.frame_opts.samp_freq = 0, False, RATE
    o.frame_opts.remove_dc_offset, o.frame_opts.window_type = False, "hann"
    o.mel_opts.num_bins, o.mel_opts.low_freq, o.mel_opts.high_freq, o.mel_opts.is_librosa = 128, 0, 8000, True
    fb = knf.OnlineFbank(o)
    fb.accept_waveform(RATE, x.tolist())
    fb.input_finished()
    return np.stack([fb.get_frame(i) for i in range(fb.num_frames_ready)]).T.astype(np.float32)


def run(src: Path, clips: Path, dst: Path, threads: int) -> None:
    import onnx
    import onnxruntime as ort
    from onnx import helper

    from quant4 import conv_to_matmul

    m = onnx.load(str(src))
    meta = {p.key: p.value for p in m.metadata_props}
    assert meta["normalize_type"] == "", meta["normalize_type"]
    prompts = json.loads(meta["prompt_dictionary"])
    window, shift = int(meta["window_size"]), int(meta["chunk_shift"])
    inits = {i.name: i for i in m.graph.initializer}
    conv_to_matmul(m.graph, inits)
    layers = {n.name: n.input[0] for n in m.graph.node
              if n.op_type == "MatMul" and n.input[1] in inits and len(inits[n.input[1]].dims) == 2}
    for name in sorted(set(layers.values())):
        m.graph.output.append(helper.make_tensor_value_info(name, onnx.TensorProto.FLOAT, None))
    tmp = dst.with_suffix(".calib.onnx")
    data = Path(str(tmp) + ".data")
    data.unlink(missing_ok=True)
    onnx.save(m, str(tmp), save_as_external_data=True, location=data.name)
    del m, inits
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    sess = ort.InferenceSession(str(tmp), so, providers=["CPUExecutionProvider"])
    outs = [o.name for o in sess.get_outputs()]
    names = sorted(set(layers.values()))
    dims = lambda k: [1] + [int(meta[f"{k}_dim{i}"]) for i in (1, 2, 3)]
    sums, rows = {}, {}
    lines = [line.split("\t") for line in clips.read_text().splitlines() if line]
    for i, (key, path) in enumerate(lines):
        f = features(path)
        state = [np.zeros(dims("cache_last_channel"), np.float32), np.zeros(dims("cache_last_time"), np.float32),
                 np.zeros(1, np.int64)]
        for t in range(0, f.shape[1] - window + 1, shift):
            res = dict(zip(outs, sess.run(None, {
                "audio_signal": f[None, :, t:t + window], "length": np.array([window], np.int64),
                "cache_last_channel": state[0], "cache_last_time": state[1], "cache_last_channel_len": state[2],
                "prompt_index": np.array([prompts[key]], np.int64)})))
            state = [res["cache_last_channel_next"], res["cache_last_time_next"], res["cache_last_channel_next_len"]]
            for n in names:
                x = res[n].reshape(-1, res[n].shape[-1]).astype(np.float64)
                sums[n] = sums.get(n, 0) + (x * x).sum(0)
                rows[n] = rows.get(n, 0) + x.shape[0]
        print(f"{i + 1}/{len(lines)} {key} {Path(path).name}", flush=True)
    np.savez(dst, **{layer: (sums[n] / rows[n]).astype(np.float32) for layer, n in layers.items()})
    tmp.unlink()
    data.unlink()
    print(f"{len(layers)} layers, {min(rows.values())}-{max(rows.values())} rows per input -> {dst}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("list")
    p.add_argument("work", type=Path)
    p.add_argument("--per-language", type=int, default=8)
    p.add_argument("--seed", type=int, default=267)
    p = sub.add_parser("run")
    p.add_argument("encoder", type=Path)
    p.add_argument("clips", type=Path)
    p.add_argument("out", type=Path)
    p.add_argument("--threads", type=int, default=8)
    a = ap.parse_args()
    if a.cmd == "list":
        pick(a.work, a.per_language, a.seed)
    else:
        run(a.encoder, a.clips, a.out, a.threads)
