"""sherpa-onnx recognizers and Silero VAD, configured exactly as SherpaBackends.kt does
(SenseVoice, which the app doesn't have, as sherpa-onnx's own examples do).

Uses the native module directly: the from-source build has TTS off, and the
`sherpa_onnx` package's __init__ imports TTS classes unconditionally.
"""

import hashlib
import math
import os
import platform
import re
import sys
import tempfile
from pathlib import Path

import numpy as np

from . import engines as E
from . import venv_check
from .restart import cut_restart

SAMPLE_RATE = 16_000  # MIC_SAMPLE_RATE
VAD_WINDOW_SIZE = 512  # StreamingSession.VAD_WINDOW_SIZE
MAX_UTTERANCE_SECONDS = 28.0  # SherpaBackends.kt
# SherpaBackends.kt NEMO_TAIL_PADDING_SAMPLES: zeros after every Parakeet decode (#25). The
# app has no NeMo CTC engine; the harness pads the CTC candidate the same way.
NEMO_TAIL_PADDING_SAMPLES = 4_800

# SherpaBackends.kt OfflineWhisperModelConfig.tailPaddings: feature frames (10 ms) of zeros after the
# speech in Whisper's encoder input. The encoder runs on speech + this, capped at 3000 frames (#46).
WHISPER_TAIL_PADDINGS = 1000

# SherpaBackends.kt WHISPER_TOKEN_BUDGETS (#54, sherpa patch 0005): (k, c) per language; a Whisper
# decode of s seconds gets ceil(k * s) + c tokens instead of Whisper's own 224.
WHISPER_TOKEN_BUDGETS = {"en": (6, 10), "ja": (10, 10), "hi": (20, 10),
                         "ta": (22, 10), "hy": (24, 10), "kn": (29, 10), "te": (38, 10), "mr": (20, 10),
                         "gu": (52, 10), "th": (18, 10)}

# Whisper's own token limit (OpenAI's sample_len, n_text_ctx / 2), where no budget is set.
WHISPER_SAMPLE_LEN = 224
# SherpaBackends.kt WHISPER_MAX_TOKENS: what one decode holds (n_text_ctx 448, the 4-token prompt, one short).
WHISPER_MAX_TOKENS = 443

# SherpaBackends.kt qwen3MaxNewTokens and QWEN3_MAX_TOTAL_LEN (#50): sherpa's own max_new_tokens for Qwen3-ASR, which
# the app never goes below, and the KV cache's length (prompt + audio + output). Until #305 the harness ran on
# sherpa's 128 and 512, which cut what a dense language says in about 11 s.
QWEN3_SHERPA_MAX_NEW_TOKENS = 128
QWEN3_MAX_TOTAL_LEN = 896


# SherpaBackends.kt WHISPER_LOOP_STOPPED (#77, sherpa patch 0012): a Whisper result's `event` when
# the loop guard stopped the decode.
WHISPER_LOOP_STOPPED = "loop"
# SherpaBackends.kt WHISPER_LOOP_GUARD (#104, sherpa patch 0007): the stream option "loop_guard" for
# every Whisper decode; 1 stops a decoder loop at its first copy. `run.py --whisper-option loop_guard=0`
# measures without it.
WHISPER_LOOP_GUARD = "1"
# The patch whose `event` flag the restart trim waits for. Without it the trim never fires, silently, so a
# Whisper run with the trim on refuses a build that setup.sh didn't record it in (#159).
LOOP_FLAG_PATCH = "sherpa-onnx/0012-whisper-loop-stopped-flag.patch"


def build_patches(venv: Path | None = None) -> list[str]:
    """The patches setup.sh built this venv's sherpa-onnx with ($VENV/sherpa-patches: the set's hash,
    then one name per line, then the source commits; builds before #159 recorded the hash only)."""
    record = (venv or Path(sys.prefix)) / "sherpa-patches"
    return [x for x in record.read_text().splitlines() if x.endswith(".patch")] if record.is_file() else []


def require_loop_flag(venv: Path | None = None) -> None:
    if LOOP_FLAG_PATCH not in build_patches(venv):
        raise SystemExit(
            f"{venv or sys.prefix}: this sherpa-onnx build doesn't record {LOOP_FLAG_PATCH}, so the restart trim "
            "(#77) would never fire. Rebuild it with setup.sh (VENV=<this venv's name>), or pass "
            "--no-restart-trim for the model's own text.")


# Patch 0018 (#247) reads the stream option "languages", 0019 (#316) for Canary; a build without it ignores the option,
# silently.
LANGUAGE_SET_PATCH = "sherpa-onnx/0018-language-set.patch"
CANARY_LANGUAGE_SET_PATCH = "sherpa-onnx/0019-canary-language-set.patch"


def require_language_set(venv: Path | None = None, patch: str = LANGUAGE_SET_PATCH) -> None:
    if patch not in build_patches(venv):
        raise SystemExit(f"{venv or sys.prefix}: this sherpa-onnx build doesn't record {patch}, so it would not choose "
                         "among the set. Rebuild it with setup.sh (VENV=<this venv's name>).")


# Patch 0014 (#239) adds VoiceActivityDetector.reset_model: the sessions reset the main VAD's model, and the early
# one's with it, whenever the main VAD closes a segment (session.feed_vads, as SpeechVad.feed in SttFacades.kt).
# Without it, speech 20 dB or more quieter straight after louder speech is never detected, so a VAD from a build
# without reset_model is refused; ASRBENCH_VAD_WITHOUT_RESET=1 skips the resets instead, to measure the app before #239.
VAD_RESET_PATCH = "sherpa-onnx/0014-vad-fresh-state-per-segment.patch"
VAD_WITHOUT_RESET_ENV = "ASRBENCH_VAD_WITHOUT_RESET"


def vad_resets() -> bool:
    """Whether the sessions reset the VAD models at each main segment end, as the app does since #239."""
    return os.environ.get(VAD_WITHOUT_RESET_ENV) != "1"


def require_vad_reset(module=None) -> None:
    if vad_resets() and not hasattr((module or native()).VoiceActivityDetector, "reset_model"):
        raise SystemExit(
            f"{sys.prefix}: this sherpa-onnx build has no VoiceActivityDetector.reset_model (patch 0014, #239), so its "
            "VAD would miss quieter speech straight after louder speech, unlike the app. Rebuild it with setup.sh "
            f"(VENV=<this venv's name>), or set {VAD_WITHOUT_RESET_ENV}=1 to measure the app before #239.")


def whisper_max_new_tokens(language: str, seconds: float, budget_language: str = "") -> int | None:
    """SherpaBackends.kt whisperMaxNewTokens: the hint's token budget; on auto-detect ("") the spoken
    language's (`budget_language`, #127) where it passes 224; None for Whisper's own 224."""
    if language:
        return _whisper_budget(language, seconds)
    budget = _whisper_budget(budget_language, seconds)
    return budget if budget is not None and budget > WHISPER_SAMPLE_LEN else None


def _whisper_budget(language: str, seconds: float) -> int | None:
    if language not in WHISPER_TOKEN_BUDGETS:
        return None
    k, c = WHISPER_TOKEN_BUDGETS[language]
    return min(math.ceil(k * seconds) + c, WHISPER_MAX_TOKENS)


def qwen3_max_new_tokens(seconds: float) -> int:
    """SherpaBackends.kt qwen3MaxNewTokens (#50): the output cap for one Qwen3-ASR decode of `seconds`."""
    return max(QWEN3_SHERPA_MAX_NEW_TOKENS, math.ceil(16 * seconds) + 30)


def streaming_tail_padding_samples(chunk_ms: int | None) -> int:
    """SherpaBackends.kt streamingTailPaddingSamples: zeros fed before each input_finished, the chunk + 0.2 s."""
    return (chunk_ms + 200) * SAMPLE_RATE // 1000 if chunk_ms else 0


def no_arena_provider(work: Path) -> str:
    """OrtTuning.sherpaProvider for `-noarena` (#47): sherpa-onnx's `cpu:<file>`, the file turning ORT's
    CPU memory arena off. The path must not contain ':' (sherpa splits the string there)."""
    f = work / "ort-noarena.cfg"
    if not f.is_file():
        f.write_text("EnableCpuMemArena=0\n")
    path = str(f.resolve())
    assert ":" not in path, path
    return f"cpu:{path}"


def x64_without_vnni(cpuinfo: Path = Path("/proc/cpuinfo")) -> bool:
    """An x86 CPU without VNNI, where ONNX Runtime's int8 (U8S8) matrix multiply saturates (#104)."""
    if platform.machine().lower() not in ("x86_64", "amd64", "i686", "x86"):
        return False
    return not re.search(r"\b(avx512_vnni|avx_vnni)\b", cpuinfo.read_text())


def exact_int8(provider: str = "cpu", cpuinfo: Path = Path("/proc/cpuinfo")) -> str:
    """`provider` with ONNX Runtime's exact int8 matrix multiply on an x86 CPU without VNNI (#104).

    There ORT's U8S8 kernels (SSE4.1, AVX2, AVX-512 without VNNI) add two u8 x s8 products into
    a saturating int16 (`session.x64quantprecision` in onnxruntime_session_options_config_keys.h).
    Whisper turbo int8 then looped on 4 of 6 FLEURS Hebrew clips on an i7-8750H (AVX2)
    and on none on a Ryzen AI Max+ 395 (AVX-512 VNNI) or with this option: #98's 14-of-30 Hebrew loops. Phones
    (Arm dot-product kernels) and VNNI CPUs are exact without it. Returns sherpa-onnx's
    `cpu:<file>` with the option added to `provider`'s own config lines, or `provider` unchanged.
    """
    if not x64_without_vnni(cpuinfo):
        return provider
    name, _, cfg = provider.partition(":")
    lines = Path(cfg).read_text().splitlines() if cfg else []
    text = "\n".join([*lines, "SessionConfig.session.x64quantprecision=1"]) + "\n"
    f = Path(tempfile.gettempdir()) / f"asrbench-ort-{hashlib.sha256(text.encode()).hexdigest()[:12]}.cfg"
    if not f.is_file():
        # Written aside and renamed: another run may be reading it already.
        with tempfile.NamedTemporaryFile("w", dir=f.parent, suffix=".tmp", delete=False) as tmp:
            tmp.write(text)
        Path(tmp.name).replace(f)
    assert ":" not in str(f), f
    return f"{name}:{f}"


def native():
    """The `_sherpa_onnx` extension module, imported without the package __init__."""
    if "_sherpa_onnx" not in sys.modules:
        import importlib.util
        # Every bench loads the module here, so every bench says when the build is stale (#250);
        # run.py refuses one (venv_check).
        if why := venv_check.problem():
            print(f"WARNING, stale venv: {why}", file=sys.stderr)
        spec = importlib.util.find_spec("sherpa_onnx")
        lib = Path(spec.submodule_search_locations[0]) / "lib"
        sys.path.insert(0, str(lib))
    import _sherpa_onnx
    return _sherpa_onnx


def _paths(engine: E.Engine, model_dir: Path) -> dict[str, str]:
    paths = {f.role: model_dir / f.name for f in engine.files}
    missing = [p.name for p in paths.values() if not p.is_file()]
    if missing:
        raise FileNotFoundError(f"model files missing for {engine.id}: {missing} (in {model_dir})")
    return {role: str(p) for role, p in paths.items()}


# SherpaBackends.kt TRAILING_QUIET_KEEP_SAMPLES (#208): what a decode of a `trims_trailing_quiet` engine keeps
# of the quiet after the last word (GigaAM wrote nothing for short utterances with a pause after them).
TRAILING_QUIET_KEEP_SAMPLES = 3_200


def trim_trailing_quiet(x: np.ndarray, keep: int, drop_db: float = 30.0) -> np.ndarray:
    """NearSilence.trimTrailingQuiet (#208): `x` without its trailing quiet beyond `keep` samples: the 20 ms
    frames after the last one within `drop_db` of the loudest are quiet."""
    frame = SAMPLE_RATE // 50
    n = len(x) // frame
    if n == 0:
        return x
    power = np.mean(np.square(x[:n * frame].reshape(n, frame), dtype=np.float64), axis=1)
    db = np.maximum(10 * np.log10(np.maximum(power, 1e-30)), -100.0)  # NearSilence.FLOOR_DB
    last = int(np.nonzero(db >= db.max() - drop_db)[0][-1])
    return x[:min(len(x), (last + 1) * frame + keep)]


def _language_encoder(engine: E.Engine, model_dir: Path, language: str, p: dict[str, str]) -> None:
    """#207: a hinted GigaAM-Multilingual-v2 run loads the encoder graph whose language default is the hint. As in the
    app (SherpaBackends.languageEncoder, #208), a hint without one runs on the auto-slot encoder: v23 holds the nine
    graphs the app hints; export.py's output has all 21."""
    if engine.language_encoders and language:
        path = model_dir / f"encoder.{language}.int8.onnx"
        if path.is_file():
            p["encoder"] = str(path)
        else:
            print(f"# {engine.id}: no encoder graph for {language}, running the auto slot", file=sys.stderr)


class OfflineTranscriber:
    """SherpaOfflineTranscriber: one stream per call, returns the model's text."""

    def __init__(self, engine: E.Engine, model_dir: Path, language: str, num_threads: int = E.NUM_THREADS,
                 tail_padding: int | None = None, whisper_tail_paddings: int = WHISPER_TAIL_PADDINGS,
                 whisper_token_budget: bool = True, provider: str = "cpu", max_new_tokens: int | None = None,
                 stream_options: dict[str, str] | None = None, whisper_budget: tuple[int, int] | None = None,
                 restart_trim: bool = True, budget_language: str = "", trim_tail: int | None = None,
                 input_gain: float | None = None, among: list[str] | None = None):
        s = native()
        p = _paths(engine, model_dir)
        provider = exact_int8(provider)
        # #245: a factor on every decode's samples (kulak's card asks 8 for its sherpa-onnx files: kulak-tdt-hf's
        # default); the app applies none (#259: within 0.3 points at its levels), nor does the app's kulak-tdt.
        self.family = engine.family
        self.input_gain = engine.tags.get("input_gain", 1.0) if input_gain is None else input_gain
        self.provider = provider  # for run.py's meta
        # Stream options for every decode: Whisper's loop guard, then the caller's (#104).
        self.stream_options: dict[str, str] = (
            {"loop_guard": WHISPER_LOOP_GUARD} if engine.family == E.WHISPER else {}) | (stream_options or {})
        # #247 (sherpa patches 0018, 0019): detect among these languages, in the form the model reads.
        if among and engine.family == E.CANARY:
            require_language_set(patch=CANARY_LANGUAGE_SET_PATCH)
            self.stream_options["languages"] = ",".join(f"{x}:{E.CANARY_1B_V2_LANGUAGE_BONUS[x]}" for x in among)
        elif among:
            require_language_set()
            names = E.QWEN3_LANGUAGE_NAMES if engine.family == E.QWEN3_ASR else E.WHISPER_LANGUAGE_CODES
            self.stream_options["languages"] = ",".join(names.get(x, x) for x in among)
        # (k, c) for this run's language instead of WHISPER_TOKEN_BUDGETS (#104).
        self.whisper_budget = whisper_budget
        # A fixed Whisper token limit for every decode instead of the budget (#55's stage split:
        # 1 = the encoder and one decoder step).
        self.max_new_tokens = max_new_tokens
        # Whisper's per-decode token budget (#54); a build without patch 0005 ignores the option.
        self.budget_language = (language if engine.family == E.WHISPER and engine.takes_language_hint
                                and whisper_token_budget else None)
        # SpeechPrefs.budgetLanguageFor (#127): the spoken language, whose budget applies on auto-detect.
        self.spoken_language = budget_language
        # (seconds, token limit, tokens out, language Whisper decoded in) per Whisper decode, for
        # run.py's "decodes" (#108); per Qwen3-ASR decode too, with "" for the language (#305).
        self.decodes: list[tuple[float, int, int, str]] = []
        # Phantoms.cutRestart on every Whisper decode the loop guard stopped, as the app's whisperText
        # (#77); off: the model's own text.
        self.restart_trim = restart_trim and engine.family == E.WHISPER
        if self.restart_trim:
            require_loop_flag()
        # Whisper decodes the loop guard stopped (sherpa patch 0012), per clip, for run.py.
        self.loops_stopped = 0
        # #208: keep this much of each input's trailing quiet (the app's for trims_trailing_quiet engines by
        # default; -1: all of it, as before #208).
        if trim_tail is None:
            trim_tail = TRAILING_QUIET_KEEP_SAMPLES if engine.trims_trailing_quiet else -1
        self.trim_tail = trim_tail if trim_tail >= 0 else None
        self.bpe = None
        if engine.family == E.WHISPER:
            from .token_rate import WhisperBpe
            self.bpe = WhisperBpe(Path(p["tokens"]))
        if tail_padding is None:
            tail_padding = NEMO_TAIL_PADDING_SAMPLES if engine.family in (E.NEMO_TRANSDUCER, E.NEMO_CTC) else 0
        self.tail = np.zeros(tail_padding, np.float32)
        if engine.family == E.WHISPER:
            model = s.OfflineModelConfig(
                whisper=s.OfflineWhisperModelConfig(
                    encoder=p["encoder"], decoder=p["decoder"],
                    # English-only models take "en"; "" makes a multilingual one detect.
                    language=E.WHISPER_LANGUAGE_CODES.get(language, language) if engine.takes_language_hint else "en",
                    task="transcribe", tail_paddings=whisper_tail_paddings,
                ),
                tokens=p["tokens"], model_type="whisper",
                num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.NEMO_TRANSDUCER:
            _language_encoder(engine, model_dir, language, p)
            model = s.OfflineModelConfig(
                transducer=s.OfflineTransducerModelConfig(p["encoder"], p["decoder"], p["joiner"]),
                tokens=p["tokens"], model_type="nemo_transducer",
                num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.NEMO_CTC:
            model = s.OfflineModelConfig(
                nemo_ctc=s.OfflineNemoEncDecCtcModelConfig(model=p["model"]),
                tokens=p["tokens"], num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.CANARY:
            lang = language or "en"
            model = s.OfflineModelConfig(
                canary=s.OfflineCanaryModelConfig(
                    encoder=p["encoder"], decoder=p["decoder"], src_lang=lang, tgt_lang=lang, use_pnc=True,
                ),
                tokens=p["tokens"], num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.QWEN3_ASR:
            if language in E.QWEN3_LANGUAGE_NAMES:
                self.stream_options["language"] = E.QWEN3_LANGUAGE_NAMES[language]
            model = s.OfflineModelConfig(
                # max_new_tokens is per decode (options_for); temperature 1e-6, top_p 0.8, seed 42 are the defaults.
                qwen3_asr=s.OfflineQwen3ASRModelConfig(
                    conv_frontend=p["conv_frontend"], encoder=p["encoder"], decoder=p["decoder"],
                    tokenizer=str(Path(p["tokenizer_vocab"]).parent), max_total_len=QWEN3_MAX_TOTAL_LEN,
                ),
                num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.TRANSDUCER:
            model = s.OfflineModelConfig(
                transducer=s.OfflineTransducerModelConfig(p["encoder"], p["decoder"], p["joiner"]),
                tokens=p["tokens"], model_type="transducer", num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.FUNASR_NANO:
            # Harness-only (#52). ITN on, as for SenseVoice; other fields at sherpa's defaults.
            nano = s.OfflineFunASRNanoModelConfig()
            nano.encoder_adaptor, nano.llm, nano.embedding = p["encoder_adaptor"], p["llm"], p["embedding"]
            nano.tokenizer = str(Path(p["tokenizer_vocab"]).parent)
            nano.language = E.FUNASR_LANGUAGE_NAMES.get(language, "")
            model = s.OfflineModelConfig(funasr_nano=nano, num_threads=num_threads, provider=provider)
        elif engine.family == E.SENSE_VOICE:
            # Harness-only (#29). ITN on: punctuation and digits, what a dictation user wants.
            model = s.OfflineModelConfig(
                sense_voice=s.OfflineSenseVoiceModelConfig(p["model"], language or "auto", True),
                tokens=p["tokens"], num_threads=num_threads, provider=provider,
            )
        elif engine.family == E.MOONSHINE:
            # Harness-only (#175: Udgam Labs' Shruti, sherpa-onnx's Moonshine v1 layout). No language option:
            # each model is one language plus English.
            moonshine = s.OfflineMoonshineModelConfig()
            moonshine.preprocessor, moonshine.encoder = p["preprocessor"], p["encoder"]
            moonshine.uncached_decoder, moonshine.cached_decoder = p["uncached_decoder"], p["cached_decoder"]
            model = s.OfflineModelConfig(moonshine=moonshine, tokens=p["tokens"], num_threads=num_threads,
                                         provider=provider)
        elif engine.family == E.OMNILINGUAL_CTC:
            # Harness-only (#175). The CTC model takes no language: it writes whatever it hears.
            omni = s.OfflineOmnilingualAsrCtcModelConfig()
            omni.model = p["model"]
            model = s.OfflineModelConfig(omnilingual=omni, tokens=p["tokens"], num_threads=num_threads,
                                         provider=provider)
        elif engine.family == E.WENET_CTC:
            # Harness-only (#206: Dolphin-CN-Dialect's CTC branch, dolphin_206/export.py).
            model = s.OfflineModelConfig(wenet_ctc=s.OfflineWenetCtcModelConfig(p["model"]), tokens=p["tokens"],
                                         num_threads=num_threads, provider=provider)
        elif engine.family == E.FIRE_RED_CTC:
            # Harness-only (#206). No language option; characters for Chinese, words for English.
            model = s.OfflineModelConfig(fire_red_asr_ctc=s.OfflineFireRedAsrCtcModelConfig(p["model"]),
                                         tokens=p["tokens"], num_threads=num_threads, provider=provider)
        else:
            raise ValueError(f"{engine.id} is a streaming model")
        config = s.OfflineRecognizerConfig(
            feat_config=s.FeatureExtractorConfig(sampling_rate=SAMPLE_RATE, feature_dim=80, dither=0.0),
            model_config=model,
            decoding_method="greedy_search",
        )
        self.recognizer = s.OfflineRecognizer(config)

    def options_for(self, samples: np.ndarray) -> dict[str, str]:
        """SherpaBackends.kt offlineStreamOptions for one decode of `samples`."""
        seconds = len(samples) / SAMPLE_RATE
        budget = self.max_new_tokens if self.max_new_tokens is not None else \
            qwen3_max_new_tokens(seconds) if self.family == E.QWEN3_ASR else \
            math.ceil(self.whisper_budget[0] * seconds) + self.whisper_budget[1] if self.whisper_budget else \
            whisper_max_new_tokens(self.budget_language, seconds, self.spoken_language) \
            if self.budget_language is not None else None
        return self.stream_options if budget is None else {**self.stream_options, "max_new_tokens": str(budget)}

    def transcribe(self, samples: np.ndarray) -> str:
        if self.trim_tail is not None:
            samples = trim_trailing_quiet(samples, self.trim_tail)
        if self.input_gain != 1.0:
            samples = (samples * np.float32(self.input_gain)).astype(np.float32)
        stream = self.recognizer.create_stream()
        options = self.options_for(samples)
        for k, v in options.items():
            stream.set_option(k, v)
        stream.accept_waveform(SAMPLE_RATE, np.concatenate([samples, self.tail]) if len(self.tail) else samples)
        self.recognizer.decode_stream(stream)
        if self.bpe is not None:
            # #108: a Whisper decode that used all its tokens was cut off (or ran away).
            limit = int(options.get("max_new_tokens", WHISPER_SAMPLE_LEN))
            # sherpa's Python result can't hand back Whisper's byte-level tokens (not valid UTF-8 one by
            # one), so the text is re-encoded: canonical BPE, at most a few tokens short of what was decoded.
            r = stream.result
            self.decodes.append((round(len(samples) / SAMPLE_RATE, 3), limit, self.bpe.count(r.text), r.lang))
        r = stream.result
        if self.family == E.QWEN3_ASR:
            self.decodes.append((round(len(samples) / SAMPLE_RATE, 3), int(options["max_new_tokens"]), len(r.tokens), ""))
        if r.event != WHISPER_LOOP_STOPPED:
            return r.text
        self.loops_stopped += 1
        return cut_restart(r.text) if self.restart_trim else r.text


_RUNS_OF_SPACES = re.compile(" {2,}")


class StreamingRecognizer:
    """SherpaStreamingRecognizer: OnlineRecognizer, model endpointing off (Silero ends utterances).

    Nemotron (cache-aware) and Parakeet Unified (buffered) use the same config;
    sherpa-onnx tells them apart by the model's metadata. #206's streaming Paraformer takes the paraformer config.
    """

    def __init__(self, engine: E.Engine, model_dir: Path, language: str, num_threads: int = E.NUM_THREADS,
                 tail_padding: int | None = None, beam: int = 0):
        s = native()
        p = _paths(engine, model_dir)
        # Zeros fed before input_finished, as the app does (default: its chunk + 0.2 s). sherpa-onnx
        # v1.13.8 decodes a NeMo stream only in whole windows (`window_size` frames, 121 for
        # the 1120 ms export) and input_finished doesn't pad, so without them up to a window of
        # audio at the end of each utterance is never decoded (the 1120 ms run, 2026-09-27).
        if tail_padding is None:
            tail_padding = streaming_tail_padding_samples(engine.chunk_ms)
        self.tail = np.zeros(tail_padding, np.float32)
        provider_config = s.ProviderConfig()
        provider_config.provider = exact_int8()
        config = s.OnlineRecognizerConfig(
            feat_config=s.FeatureExtractorConfig(sampling_rate=SAMPLE_RATE, feature_dim=80, dither=0.0),
            model_config=s.OnlineModelConfig(
                **({"paraformer": s.OnlineParaformerModelConfig(p["encoder"], p["decoder"])}
                   if engine.family == E.STREAMING_PARAFORMER else
                   # #206: chunk in 40 ms frames (4x subsampling of 10 ms), left context as exported.
                   {"wenet_ctc": s.OnlineWenetCtcModelConfig(p["model"], engine.chunk_ms // 40,
                                                             engine.tags["left_chunks"])}
                   if engine.family == E.STREAMING_WENET_CTC else
                   {"transducer": s.OnlineTransducerModelConfig(p["encoder"], p["decoder"], p["joiner"])}),
                # provider lives in provider_config here.
                provider_config=provider_config,
                tokens=p["tokens"], num_threads=num_threads,
            ),
            enable_endpoint=False,
            # #245: modified_beam_search with `beam` paths (mihu's card decodes with 4); the app is greedy.
            decoding_method="modified_beam_search" if beam else "greedy_search",
            **({"max_active_paths": beam} if beam else {}),
        )
        self.recognizer = s.OnlineRecognizer(config)
        self.language = language if engine.takes_language_hint else ""

    def create_stream(self):
        stream = self.recognizer.create_stream()
        if self.language:
            stream.set_option("language", E.NEMOTRON_LANGUAGE_KEYS.get(self.language, self.language))
        return stream

    def accept(self, stream, samples: np.ndarray) -> None:
        stream.accept_waveform(SAMPLE_RATE, samples)

    def decode(self, stream) -> None:
        while self.recognizer.is_ready(stream):
            self.recognizer.decode_stream(stream)

    def text(self, stream) -> str:
        # Nemotron 3.5 emits a space token before some sentence starts.
        return _RUNS_OF_SPACES.sub(" ", self.recognizer.get_result(stream).text)


# SessionOptions.DEFAULT_MIN_SILENCE_SECONDS (SttEngine.kt): 1.2 s since #43, 0.9 s before.
DEFAULT_MIN_SILENCE_SECONDS = 1.2


def silero_vad(model: Path, min_silence_seconds: float = DEFAULT_MIN_SILENCE_SECONDS):
    """SherpaSileroVad.create: threshold 0.5, min speech 0.25 s, max 28 s. The sessions reset its
    model at each segment end with patch 0014's reset_model (session.feed_vads, #239)."""
    require_vad_reset()
    s = native()
    config = s.VadModelConfig()
    config.silero_vad.model = str(model)
    config.silero_vad.threshold = 0.5
    config.silero_vad.min_silence_duration = min_silence_seconds
    config.silero_vad.min_speech_duration = 0.25
    config.silero_vad.window_size = VAD_WINDOW_SIZE
    config.silero_vad.max_speech_duration = MAX_UTTERANCE_SECONDS
    config.sample_rate = SAMPLE_RATE
    config.num_threads = 1
    config.provider = "cpu"
    # The JNI builds the detector with the C++ default buffer (60 s), as here.
    return s.VoiceActivityDetector(config, buffer_size_in_seconds=60)
