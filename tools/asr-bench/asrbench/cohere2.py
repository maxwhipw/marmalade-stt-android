"""Cohere Transcribe 2.0 and 2.0 Nano (#199): our ONNX export run the way sherpa-onnx would run it.

The export (`tools/cohere2/export_onnx.py`) fits sherpa-onnx's existing Cohere
Transcribe (v1) recognizer: an encoder that takes log-mel features and
returns every decoder layer's cross-attention keys and values, and a decoder
step with a fixed-size self-attention cache. This module is that recognizer
in Python, three pieces a sherpa patch maps one for one:

1. `features`: kaldi-native-fbank, then per-feature normalisation. The
   default, `cohere`, matches Cohere's own feature extractor (symmetric Hann
   window, mel bins up to 8 kHz, zero-padded frames centred on multiples of
   10 ms, log(power + 2^-24), sample variance) to about 1e-5: what the sherpa
   patch should set up. `sherpa` is knf as sherpa-onnx v1.13.8's
   OfflineRecognizerCohereTranscribeImpl configures it today, `fixed` only its
   options changed; see tools/cohere2/README.md for what each difference does
   to the text.
2. The prompt: "▁ <|startofcontext|> <|startoftranscript|> <|pnc|>
   <|verbatim|>|<|clean|> <|lang|>", the language `<|unklang|>` when none is
   given (auto-detect). v1's nine-token prompt is not used by v2.
3. `Cohere2Transcriber.greedy`: the prompt in one decoder call, then one token per call
   until `<|endoftext|>` or the token budget, then sherpa's SymbolTable
   detokenisation (leading "▁" to a space, `<0xNN>` byte fallback), special
   tokens dropped.

The exported files live in $WORK/models/<engine id>/ (encoder.onnx,
decoder.onnx, tokens.txt); they are not downloaded by `fetch_models`.

The `-gguf-<quant>` engines run the same model through transcribe.cpp instead
(tools/cohere2/RUNTIMES.md): `Cohere2GgufTranscriber` keeps one
`cohere2_serve` process (tools/cohere2/ggml/, path in $COHERE2_SERVE) with the
GGUF memory-mapped and sends it each decode, so they go through the same VAD
session. transcribe.cpp has its own front-end, token budget and repetition stop.
Their files are $WORK/models/cohere2-gguf/<file>.gguf (`make_ggufs.sh`).
"""

import math
import os
import re
import subprocess
from dataclasses import dataclass
from pathlib import Path

import numpy as np

from .engines import ENGINES_REPO, ModelFile

SAMPLE_RATE = 16_000
FEATURE_DIM = 128
HOP = 160
LANGUAGES = ("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh")
TRANSCRIPT_MODES = ("verbatim", "clean")
AUTO_LANGUAGE = "unklang"
EOS = "<|endoftext|>"
# sherpa's CohereHasSignal: digital silence is short-circuited to "" before the encoder runs.
SILENCE_FEATURE_ABS_MAX = 1.0
# Token budget per decode: sherpa v1 allows 6 tokens per second of audio, which cuts Greek (6.8 tokens/s
# on FLEURS); the patch should allow this many, capped by the cache.
TOKENS_PER_SECOND = 10.0
EXTRA_TOKENS = 10

COHERE2 = "cohere2"
FRONTENDS = ("sherpa", "fixed", "cohere")
LOG_GUARD = 2.0 ** -24  # CohereAsrFeatureExtractor: log(mel + 2^-24); kaldi-native-fbank floors at FLT_EPSILON instead


@dataclass(frozen=True)
class Cohere2Engine:
    """A Cohere Transcribe 2 export. Not in engines.ENGINES (the sherpa-onnx engines); the app's catalog entries
    are APP_ENGINES."""

    id: str
    encoder: str = "encoder.onnx"
    decoder: str = "decoder.onnx"
    family: str = COHERE2
    languages: tuple[str, ...] = LANGUAGES
    takes_language_hint: bool = True
    streaming: bool = False
    slow: bool = True
    repo: str = ""
    revision: str = ""
    files: tuple = ()
    gguf: str = ""  # transcribe.cpp's file (the -gguf- engines); "" runs encoder + decoder on ONNX Runtime
    model_subdir: str = ""  # the files' directory under $WORK/models when it isn't the id


GGUF_QUANTS = {"q8_0": "Q8_0", "q4_k_m": "Q4_K_M"}
ENGINES = {e.id: e for e in (
    *(Cohere2Engine(f"cohere-transcribe-2-0{size}-{quant}")
      for size in ("", "-nano") for quant in ("fp32", "int8", "int4")),
    *(Cohere2Engine(f"cohere-transcribe-2-0{size}-gguf-{quant}", gguf=f"cohere-transcribe-2.0{size}-{q}.gguf",
                    model_subdir="cohere2-gguf")
      for size in ("", "-nano") for quant, q in GGUF_QUANTS.items()),
)}

# The app's catalog entries (#202), as SttEngineCatalog pins them: the Nano's files (engines repo v24, the one
# recommended engine for its 14 languages: #230's mixed 4/8-bit encoder, `q4c`, with the 8-bit decoder and tokens,
# #240) and the 2B's (v20, behind OFFER_COHERE_2), its encoder's weights sharded in two under GitHub's 2 GiB asset
# limit (shard_external.py). The Nano runs from models/cohere-transcribe-2-0-nano-q4c, which holds these very files
# (the decoder and tokens hard links to cohere-transcribe-2-0-nano-int8's, the 8-bit files); the 2B from the
# -int8 engine's directory, which holds the unsharded encoder (the same tensors in one encoder.onnx.data;
# tools/cohere2/PACKAGING.md). The Nano's 8-bit files stay the cohere-transcribe-2-0-nano-int8 engine.
_TOKENS = ("21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899", 207_432)
APP_ENGINES = [
    Cohere2Engine(
        "cohere-transcribe-2-nano", repo=ENGINES_REPO, revision="v24", model_subdir="cohere-transcribe-2-0-nano-q4c",
        files=(
            ModelFile("encoder", "encoder.onnx", "03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893", 267_999_222),
            ModelFile("decoder", "decoder.onnx", "037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6", 152_201_422),
            ModelFile("tokens", "tokens.txt", *_TOKENS),
        ),
    ),
    Cohere2Engine(
        "cohere-transcribe-2", repo=ENGINES_REPO, revision="v20", model_subdir="cohere-transcribe-2-0-int8",
        files=(
            ModelFile("encoder", "encoder.onnx", "76074ccd0e7757d39f47d6bd894114fcde554b15d7fe00e2a5227b6ab11c2f4d", 1_274_396),
            ModelFile("external_data", "encoder.onnx.data", "dbc97ae7f587fe5405f8359ccecdfaf4f425925677ed91cbcf584cd424fcd10c", 1_899_880_448),
            ModelFile("external_data", "encoder.onnx.data1", "658d54d83708199e5bb26808dcc88dc3ac4b3934fc17d9e5994a3445b0e8e160", 348_438_528),
            ModelFile("decoder", "decoder.onnx", "f891237e171f52e616073bbcd10081f02efac373b362abff06842349ba57b26d", 218_406_018),
            ModelFile("tokens", "tokens.txt", *_TOKENS),
        ),
    ),
]
ENGINES.update({e.id: e for e in APP_ENGINES})


# SttEngineCatalog.kt COHERE_NANO_LANGUAGE_BONUS (#247): what is added to each language token's score when the Nano
# detects among the user's languages. Its scores lean to English when it hears little, by about what they do on noise:
# English's mean score there minus the language's, made by tools/cohere2/language_prior.py on these very files.
NANO_LANGUAGE_BONUS = {"ar": 2.4, "de": 2.5, "el": 3.9, "en": 0.0, "es": 3.1, "fr": 2.6, "it": 2.8, "ja": 2.1,
                       "ko": 2.9, "nl": 3.8, "pl": 4.0, "pt": 2.9, "vi": 3.5, "zh": 3.0}


def language_bonus(engine: "Cohere2Engine") -> dict[str, float]:
    return NANO_LANGUAGE_BONUS if engine.id == "cohere-transcribe-2-nano" else {}


def fbank_options(frontend: str = "cohere"):
    """kaldi-native-fbank options. `sherpa`: OfflineStream with the Cohere recognizer's feat_config (dither 0,
    25/10 ms, no DC removal, preemphasis 0.97 (knf's default), periodic Hann, 128 librosa-style (Slaney) mel
    bins from 0 Hz to high_freq -400 (7600 Hz), log power). `fixed`: symmetric Hann ("hanning") and bins up to
    8 kHz, as CohereAsrFeatureExtractor. `cohere`: as `fixed`, plus snip_edges and power (not log) output, for
    `features` to pad and take the log itself."""
    import kaldi_native_fbank as knf

    if frontend not in FRONTENDS:
        raise ValueError(f"frontend {frontend!r}, expected one of {FRONTENDS}")
    o = knf.FbankOptions()
    o.frame_opts.dither = 0
    o.frame_opts.snip_edges = False
    o.frame_opts.samp_freq = SAMPLE_RATE
    o.frame_opts.frame_shift_ms = 10
    o.frame_opts.frame_length_ms = 25
    o.frame_opts.remove_dc_offset = False
    o.frame_opts.preemph_coeff = 0.97
    o.frame_opts.window_type = "hann" if frontend == "sherpa" else "hanning"
    o.mel_opts.num_bins = FEATURE_DIM
    o.mel_opts.low_freq = 0
    o.mel_opts.high_freq = -400 if frontend == "sherpa" else 0
    o.mel_opts.is_librosa = True
    if frontend == "cohere":
        o.frame_opts.snip_edges = True
        o.use_log_fbank = False
    return o


def nemo_normalize(x: np.ndarray, ddof: int = 0) -> np.ndarray:
    """sherpa's NemoNormalizePerFeature: per mel bin, population variance (ddof 0; CohereAsrFeatureExtractor's
    is the sample variance, ddof 1), (x - mean) / (std + 1e-5)."""
    mean = x.mean(axis=0)
    std = np.sqrt(((x - mean) ** 2).sum(axis=0) / max(len(x) - ddof, 1))
    return ((x - mean) / (std + 1e-5)).astype(np.float32)


def features(samples: np.ndarray, frontend: str = "cohere") -> np.ndarray:
    """16 kHz mono float32 -> normalised log-mel [T, 128]. `sherpa`: T = (n + 80) // 160 (Kaldi frames centred
    at 160 t + 80, edges reflected). `fixed`: 80 zeros in front and the extra last frame dropped, so frame t is
    centred at 160 t like torch.stft(center=True) and T = n // 160, the frames CohereAsrFeatureExtractor keeps.
    `cohere`: CohereAsrFeatureExtractor without dither: 200 zeros on both sides and snip_edges (zero padding,
    frames centred at 160 t), log(power + 2^-24), sample variance."""
    import kaldi_native_fbank as knf

    x = np.asarray(samples, dtype=np.float32)
    if frontend == "fixed":
        x = np.concatenate([np.zeros(HOP // 2, np.float32), x])
    elif frontend == "cohere":
        x = np.pad(x, 200)
    fb = knf.OnlineFbank(fbank_options(frontend))
    fb.accept_waveform(SAMPLE_RATE, x.tolist())
    fb.input_finished()
    n = fb.num_frames_ready
    if frontend != "sherpa":
        n = min(n, len(samples) // HOP)
    if n <= 0:
        return np.zeros((0, FEATURE_DIM), np.float32)
    f = np.array([fb.get_frame(i) for i in range(n)], np.float32)
    if frontend == "cohere":
        return nemo_normalize(np.log(f + LOG_GUARD), ddof=1)
    return nemo_normalize(f)


def has_signal(feats: np.ndarray) -> bool:
    return feats.size > 0 and float(np.abs(feats).max()) > SILENCE_FEATURE_ABS_MAX


_BYTE = re.compile(r"^<0x([0-9A-F]{2})>$")


class Vocab:
    """tokens.txt ("<symbol> <id>" per line) read and detokenised like sherpa's SymbolTable."""

    def __init__(self, symbols: list[str]):
        self.symbols = symbols
        self.ids = {s: i for i, s in enumerate(symbols)}
        self.special = {i for i, s in enumerate(symbols)
                        if (s.startswith("<|") and s.endswith("|>")) or s in ("<unk>", "<pad>")}

    @classmethod
    def load(cls, path: Path) -> "Vocab":
        by_id: dict[int, str] = {}
        for line in Path(path).read_text(encoding="utf-8").splitlines():
            sym, _, i = line.rpartition(" ")
            by_id[int(i)] = sym
        return cls([by_id[i] for i in range(len(by_id))])

    def prompt(self, language: str = "", transcript_mode: str = "verbatim") -> list[int]:
        """The decoder prompt's ids; language "" is auto-detect."""
        if language and language not in LANGUAGES:
            raise ValueError(f"language {language!r} not in {LANGUAGES}")
        if transcript_mode not in TRANSCRIPT_MODES:
            raise ValueError(f"transcript_mode {transcript_mode!r} not in {TRANSCRIPT_MODES}")
        syms = ["▁", "<|startofcontext|>", "<|startoftranscript|>", "<|pnc|>", f"<|{transcript_mode}|>",
                f"<|{language or AUTO_LANGUAGE}|>"]
        return [self.ids[s] for s in syms]

    def decode(self, ids: list[int]) -> str:
        out = bytearray()
        for i in ids:
            if i in self.special:
                continue
            s = self.symbols[i]
            m = _BYTE.match(s)
            if m:
                out.append(int(m.group(1), 16))
                continue
            if s.startswith("▁"):
                s = " " + s[1:]
            out += s.encode("utf-8")
        return out.decode("utf-8", errors="replace").strip()


def token_budget(num_samples: int, max_tokens: int) -> int:
    return min(max_tokens, math.ceil(num_samples / SAMPLE_RATE * TOKENS_PER_SECOND) + EXTRA_TOKENS)


_SESSIONS: dict = {}


def session(path: Path, num_threads: int):
    """One ONNX Runtime session per file and thread count, reused: run.py makes a transcriber per language, and
    the language only changes the prompt (a fresh 2B session per language left the freed ones' memory in the
    process: 3.4 GB grew to 6.3 GB over eight languages)."""
    key = (str(Path(path).resolve()), num_threads)
    if key not in _SESSIONS:
        _SESSIONS[key] = _new_session(path, num_threads)
    return _SESSIONS[key]


def release_sessions() -> None:
    """Drop the cached sessions (a script that loads one model after another)."""
    _SESSIONS.clear()


def _new_session(path: Path, num_threads: int):
    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = num_threads
    opts.inter_op_num_threads = 1
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    return ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])


class Cohere2Transcriber:
    """The OfflineTranscriber interface (`transcribe(samples) -> str`) over ONNX Runtime."""

    def __init__(self, engine: Cohere2Engine, model_dir: Path, language: str = "", num_threads: int = 2,
                 transcript_mode: str = "verbatim", frontend: str = "cohere", among: list[str] | None = None):
        model_dir = Path(model_dir)
        self.encoder = session(model_dir / engine.encoder, num_threads)
        self.decoder = session(model_dir / engine.decoder, num_threads)
        self.vocab = Vocab.load(model_dir / "tokens.txt")
        self.language, self.transcript_mode, self.frontend = language, transcript_mode, frontend
        self.prompt_ids = self.vocab.prompt(language, transcript_mode)
        bonus = language_bonus(engine)
        # #247 (sherpa patch 0018): {language: what is added to its token's score}; empty: free detection.
        self.among = {x: bonus.get(x, 0.0) for x in among or []}
        self.eos = self.vocab.ids[EOS]
        self.dec_in = [i.name for i in self.decoder.get_inputs()]
        self.dec_out = [o.name for o in self.decoder.get_outputs()]
        self.cache_shape = tuple(self.decoder.get_inputs()[1].shape)  # [layers, 1, kv heads, max_seq_len, head_dim]
        self.max_seq_len = int(self.cache_shape[3])

    def encode(self, feats: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
        """[T, 128] -> cross keys, values [layers, 1, T', H]."""
        k, v = self.encoder.run(None, {self.encoder.get_inputs()[0].name: np.ascontiguousarray(feats.T[None])})
        return k, v

    def greedy(self, cross_k, cross_v, prompt: list[int], max_new: int, keep_logits: bool = False):
        """Token ids after the prompt (no EOS); with keep_logits, also each step's logits."""
        k_cache = np.zeros(self.cache_shape, np.float32)
        v_cache = np.zeros(self.cache_shape, np.float32)
        max_new = min(max_new, self.max_seq_len - len(prompt))
        tokens = np.array([prompt], np.int64)
        offset = 0
        ids, logits = [], []
        while True:
            out = self.decoder.run(self.dec_out, {
                self.dec_in[0]: tokens, self.dec_in[1]: k_cache, self.dec_in[2]: v_cache,
                self.dec_in[3]: cross_k, self.dec_in[4]: cross_v, self.dec_in[5]: np.array(offset, np.int64)})
            step, k_cache, v_cache = out[0][0, -1], out[1], out[2]
            if keep_logits:
                logits.append(step)
            offset += tokens.shape[1]
            best = int(step.argmax())
            if best == self.eos:
                break
            ids.append(best)
            if len(ids) >= max_new:
                break
            tokens = np.array([[best]], np.int64)
        return (ids, logits) if keep_logits else ids

    def language_scores(self, k: np.ndarray, v: np.ndarray) -> list[float]:
        """The decoder's score for each of LANGUAGES' tokens, after the prompt up to the language."""
        z = self.greedy(k, v, self.prompt_ids[:-1], 1, keep_logits=True)[1][0]
        return [float(z[self.vocab.ids[f"<|{x}|>"]]) for x in LANGUAGES]

    def transcribe(self, samples: np.ndarray) -> str:
        feats = features(samples, self.frontend)
        if not has_signal(feats):
            return ""
        k, v = self.encode(feats)
        prompt = self.prompt_ids
        if self.among:
            z = dict(zip(LANGUAGES, self.language_scores(k, v)))
            best = max(self.among, key=lambda x: z[x] + self.among[x])
            prompt = [*prompt[:-1], self.vocab.ids[f"<|{best}|>"]]
        ids = self.greedy(k, v, prompt, token_budget(len(samples), self.max_seq_len))
        return self.vocab.decode(ids)


class NativeCohere2Transcriber:
    """The same through the venv's sherpa-onnx, as SherpaBackends.kt sets it up: patches 0013 and 0018."""

    def __init__(self, engine: Cohere2Engine, model_dir: Path, language: str = "", num_threads: int = 2,
                 transcript_mode: str = "verbatim", among: list[str] | None = None):
        from .backends import native, require_language_set

        s, d = native(), Path(model_dir)
        self.transcript_mode = transcript_mode
        self.stream_options = {"transcript_mode": transcript_mode}
        if among:
            require_language_set()
            bonus = language_bonus(engine)
            self.stream_options["languages"] = ",".join(f"{x}:{bonus.get(x, 0.0)}" for x in among)
        self.recognizer = s.OfflineRecognizer(s.OfflineRecognizerConfig(
            feat_config=s.FeatureExtractorConfig(sampling_rate=SAMPLE_RATE, feature_dim=80, dither=0.0),
            model_config=s.OfflineModelConfig(
                cohere_transcribe=s.OfflineCohereTranscribeModelConfig(
                    encoder=str(d / engine.encoder), decoder=str(d / engine.decoder), language=language),
                tokens=str(d / "tokens.txt"), num_threads=num_threads),
            decoding_method="greedy_search"))

    def transcribe(self, samples: np.ndarray) -> str:
        stream = self.recognizer.create_stream()
        for k, v in self.stream_options.items():
            stream.set_option(k, v)
        stream.accept_waveform(SAMPLE_RATE, samples)
        self.recognizer.decode_stream(stream)
        return stream.result.text.strip()


class Cohere2GgufTranscriber:
    """`transcribe(samples) -> str` through transcribe.cpp: one `cohere2_serve` process per transcriber, the
    GGUF loaded once. Decodes that transcribe.cpp stopped early (status 18, the token budget; 19, a repeating
    block cut to one copy) keep their text and count in `loops_stopped`, which run.py records per clip."""

    TRUNCATED, REPETITION, TOO_SHORT = 18, 19, 21

    def __init__(self, engine: Cohere2Engine, model_dir: Path, language: str = "", num_threads: int = 2,
                 transcript_mode: str = "verbatim"):
        exe = os.environ.get("COHERE2_SERVE")
        if not exe:
            raise SystemExit("set COHERE2_SERVE to the cohere2_serve binary (tools/cohere2/ggml/build.sh)")
        if language and language not in LANGUAGES:
            raise ValueError(f"language {language!r} not in {LANGUAGES}")
        if transcript_mode not in TRANSCRIPT_MODES:
            raise ValueError(f"transcript_mode {transcript_mode!r} not in {TRANSCRIPT_MODES}")
        self.language, self.transcript_mode = language, transcript_mode
        self.loops_stopped = 0
        self.proc = subprocess.Popen([exe, str(Path(model_dir) / engine.gguf), str(num_threads)],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        if self.proc.stdout.readline() != b"ready\n":
            raise RuntimeError(f"cohere2_serve failed to load {engine.gguf}")

    def transcribe(self, samples: np.ndarray) -> str:
        x = np.ascontiguousarray(samples, dtype="<f4")
        if not len(x):
            return ""
        self.proc.stdin.write(f"{self.language or '-'} {self.transcript_mode} {len(x)}\n".encode() + x.tobytes())
        self.proc.stdin.flush()
        status, size = map(int, self.proc.stdout.readline().split())
        text = self.proc.stdout.read(size).decode("utf-8", errors="replace").strip()
        if status in (self.TRUNCATED, self.REPETITION):
            self.loops_stopped += 1
        elif status not in (0, self.TOO_SHORT):
            raise RuntimeError(f"transcribe.cpp status {status}")
        return text

    def close(self) -> None:
        if hasattr(self, "proc") and not self.proc.stdin.closed:
            self.proc.stdin.close()
            self.proc.wait(timeout=30)
            self.proc.stdout.close()

    def __del__(self):
        self.close()


def transcriber(engine: Cohere2Engine, model_dir: Path, language: str = "", num_threads: int = 2,
                transcript_mode: str = "verbatim", among: list[str] | None = None, native: bool = False):
    """The engine's transcriber: transcribe.cpp for the -gguf- engines, sherpa-onnx with `native`, else ONNX Runtime."""
    if engine.gguf:
        if among or native:
            raise SystemExit("transcribe.cpp can't detect among a set, nor is it sherpa-onnx")
        return Cohere2GgufTranscriber(engine, model_dir, language, num_threads=num_threads, transcript_mode=transcript_mode)
    cls = NativeCohere2Transcriber if native else Cohere2Transcriber
    return cls(engine, model_dir, language, num_threads=num_threads, transcript_mode=transcript_mode, among=among)
