"""The app's engines, mirrored from SttEngineCatalog.kt and SherpaBackends.kt.

Same pinned files (release assets of our engines repo, + sha256; a HuggingFace
commit for the candidates) and the same
sherpa-onnx configs the app builds. `tests/test_engines.py` fails if a hash
here is missing from the Kotlin catalog, so a catalog change can't silently
leave the benchmark on old files.

`CANDIDATES` are engines the harness can run that the app doesn't ship:
comparison runs (#25: the 110M model's CTC head against the TDT head the app
ships, and Parakeet v3 in fp32 against the int8 export), SenseVoice-Small
(#29), the Japanese candidates of #52 (JAPANESE), multilingual Whisper tiny
and base as drafts for turbo's partials (#46, DRAFTS), TranscribePsy-250M-EU
(#102), and the engines that left the app in #45 (RETIRED).
"""

import re
from dataclasses import dataclass, field, replace

WHISPER, NEMO_TRANSDUCER, NEMO_CTC, CANARY, QWEN3_ASR, STREAMING_TRANSDUCER, SENSE_VOICE = (
    "whisper", "nemo_transducer", "nemo_ctc", "canary", "qwen3_asr", "streaming_transducer", "sense_voice",
)
# #52: icefall's offline Zipformer transducer (ReazonSpeech k2) and Fun-ASR-Nano.
TRANSDUCER, FUNASR_NANO = "transducer", "funasr_nano"
# #175: Moonshine-layout models (Udgam Labs' Shruti) and Omnilingual ASR's CTC models.
MOONSHINE, OMNILINGUAL_CTC = "moonshine", "omnilingual_ctc"
# #206: FunASR's streaming Paraformer (sherpa-onnx OnlineParaformer) and FireRedASR2's CTC-only export.
STREAMING_PARAFORMER, FIRE_RED_CTC = "streaming_paraformer", "fire_red_ctc"
# #206: WeNet CTC exports (Dolphin-CN-Dialect, dolphin_206/export.py), offline and streaming.
WENET_CTC, STREAMING_WENET_CTC = "wenet_ctc", "streaming_wenet_ctc"

# Languages the multilingual engines are scored on: FLEURS es/de/fr (#14), ja/zh/ko (#29).
MULTILINGUAL = ("en", "es", "de", "fr", "ja", "zh", "ko")
# #37: the most-spoken languages Nemotron 3.5 covers and Parakeet doesn't
# (EngineRatings.kt). Whisper turbo has all five; Qwen3-ASR has no Norwegian.
WORLD = ("hi", "ar", "tr", "vi", "nb")
# Parakeet v3's 25 European languages (#102 scores Ultra and TranscribePsy on the ones with test sets).
EU25 = ("bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt", "pl", "pt",
        "ro", "ru", "sk", "sl", "es", "sv", "uk")

# SttEngineCatalog.kt WHISPER_TURBO_HINTS without Auto (#159): the languages the app offers Whisper turbo's
# hint for, so a set in one of them runs hinted, as for a user who picked it. Others run with --auto (the
# app's Auto, turbo detecting the language; --spoken adds the spoken language's token budget, #127) or --hint.
# Tamil, Armenian and Thai detect since #127, so they run with --auto/--spoken.
WHISPER_TURBO_HINTS = ("en", "de", "es", "fr", "it", "pt", "nl", "pl", "ru", "ja", "ko", "zh",
                       "hi", "ar", "tr", "vi", "nb", "he", "ur", "kn", "te", "gu", "mr", "id")

# SherpaBackends.kt NUM_THREADS: the same for every engine.
NUM_THREADS = 2


@dataclass(frozen=True)
class ModelFile:
    role: str
    path: str  # path inside the HF repo; the app installs it flat under its basename
    sha256: str
    size: int
    # Our engines repo: the release holding this file when it isn't the engine's `revision` (#119: Ultra's
    # 4-bit encoder is v15's, its decoder, joiner and tokens v1's).
    release: str | None = None

    @property
    def name(self) -> str:
        return self.path.rsplit("/", 1)[-1]


@dataclass(frozen=True)
class Engine:
    id: str
    family: str
    repo: str
    revision: str
    files: list[ModelFile]
    languages: tuple[str, ...]  # what the harness scores it on
    takes_language_hint: bool = False  # catalog languageOptions != null
    slow: bool = False
    tags: dict = field(default_factory=dict)
    # Built locally by tools/parakeet-ultra/convert.py (#25) or tools/transcribepsy/export.py (#102) rather
    # than downloaded:
    # repo and revision then name the source checkpoint, and fetch_models only checks.
    converted: bool = False
    # The app's files (#39, #75): assets of GitHub release `revision` of `repo` (or the file's own
    # `release`), named `<asset_id or id>-<file name>`, as SttEngineCatalog's asset() pins them.
    github_release: bool = False
    asset_id: str | None = None
    # (url, sha256, size) of a tarball holding the files, for exports published only as one (#175: Omnilingual
    # ASR's sherpa-onnx release); fetch_models extracts the files by name and checks each.
    archive: tuple[str, str, int] | None = None
    # #207: GigaAM-Multilingual-v2's hint. `encoder.<lang>.int8.onnx` are graph-only copies of the encoder whose
    # language_vector default is that language (tools/gigaam/export.py); a hinted run loads that one, --auto the
    # plain encoder (the "auto" slot), as a sherpa-onnx patch feeding the hint would.
    language_encoders: bool = False
    # #208: SttEngineDescriptor.trimsTrailingQuiet: offline decodes keep 0.2 s of the quiet after the last word
    # (backends.trim_trailing_quiet), as the app does for GigaAM.
    trims_trailing_quiet: bool = False

    @property
    def streaming(self) -> bool:
        return self.family in (STREAMING_TRANSDUCER, STREAMING_PARAFORMER, STREAMING_WENET_CTC)

    @property
    def chunk_ms(self) -> int | None:
        """A streaming export's chunk size (the catalog's chunkMs), from the id ("…-560ms")."""
        m = re.search(r"-(\d+)ms$", self.id)
        return int(m.group(1)) if self.streaming and m else None

    def url(self, f: ModelFile) -> str:
        if self.github_release:
            return f"https://github.com/{self.repo}/releases/download/{f.release or self.revision}/{self.asset_id or self.id}-{f.name}"
        return f"https://huggingface.co/{self.repo}/resolve/{self.revision}/{f.path}"

    def file(self, role: str) -> ModelFile:
        return next(f for f in self.files if f.role == role)


_EN_TOKENS = ("306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930", 835_554)


def _whisper(id, repo, rev, prefix, enc, dec, tokens=_EN_TOKENS, multilingual=False, slow=False,
             languages=None, converted=False, github_release=False):
    return Engine(
        id=id, family=WHISPER, repo=repo, revision=rev, slow=slow, converted=converted, github_release=github_release,
        languages=languages or (MULTILINGUAL + WORLD if multilingual else ("en",)),
        takes_language_hint=multilingual,
        files=[
            ModelFile("encoder", f"{prefix}-encoder.int8.onnx", *enc),
            ModelFile("decoder", f"{prefix}-decoder.int8.onnx", *dec),
            ModelFile("tokens", f"{prefix}-tokens.txt", *tokens),
        ],
    )


def _nemotron(id, repo, rev, enc, dec, joiner, tokens, multilingual, github_release=False):
    return Engine(
        id=id, family=STREAMING_TRANSDUCER, repo=repo, revision=rev, github_release=github_release,
        languages=MULTILINGUAL + WORLD if multilingual else ("en",),
        takes_language_hint=multilingual,
        files=[
            ModelFile("encoder", "encoder.int8.onnx", *enc),
            ModelFile("decoder", "decoder.int8.onnx", *dec),
            ModelFile("joiner", "joiner.int8.onnx", *joiner),
            ModelFile("tokens", "tokens.txt", *tokens),
        ],
    )


def _nemo_transducer(id, repo, rev, enc, dec, joiner, tokens, languages=("en",), family=NEMO_TRANSDUCER,
                     encoder_path="encoder.int8.onnx", decoder_path="decoder.int8.onnx",
                     joiner_path="joiner.int8.onnx", extra=(), converted=False, github_release=False):
    return Engine(
        id=id, family=family, repo=repo, revision=rev, languages=languages, converted=converted,
        github_release=github_release,
        files=[
            ModelFile("encoder", encoder_path, *enc),
            ModelFile("decoder", decoder_path, *dec),
            ModelFile("joiner", joiner_path, *joiner),
            ModelFile("tokens", "tokens.txt", *tokens),
            *extra,
        ],
    )


# Parakeet TDT_CTC 110M (#25). k2-fsa publishes its int8 exports only as
# tarballs in the sherpa-onnx `asr-models` GitHub release; their HuggingFace
# repos of the same name are empty. These HuggingFace mirrors hold the same
# bytes (sha256 checked against the extracted official tarballs), which lets
# the app install them file by file like every other engine.
_P110_TOKENS = ("450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10", 9_953)
# The unified model shares Nemotron EN's vocabulary file.
_UNIFIED_TOKENS = ("dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff", 8_952)
_UNIFIED_JOINER = ("869f43f7d24595c55581ad3bf249a935fb8a71389fbdaa7504b9f46f93140f8a", 1_735_860)

# The app downloads every engine from our engines repo (#75): one release per engine, the
# third-party files re-hosted byte for byte from the HuggingFace commits named next to each.
ENGINES_REPO = "maxwhipw/marmalade-stt-engines"

_N35_DEC = ("19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0", 14_978_075)
_N35_JOIN = ("4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce", 9_504_438)
_N35_TOK = ("729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a", 131_440)

# Parakeet Ultra's int8 files (release v1, #39): the app's until #119, which kept their decoder, joiner and tokens.
_ULTRA_INT8 = [
    ModelFile("encoder", "encoder.int8.onnx", "7ef3ca4ffb49d60d4faa757b2930c8cec9927e73c24f6155d5b23a00229a7ed6", 652_282_526),
    ModelFile("decoder", "decoder.int8.onnx", "1fab98fe6c12aded87d2da66272cc9e148d0a0044ce3850a12fe56302ec4a922", 11_845_274),
    ModelFile("joiner", "joiner.int8.onnx", "8ba94c6919c17a6bd27368fb89533628a72ffc81d4acedebf3cdcb2cae331dbb", 6_355_277),
    ModelFile("tokens", "tokens.txt", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939),
]

ENGINES: list[Engine] = [
    _whisper(
        "distil-small-en", "csukuangfj/sherpa-onnx-whisper-distil-small.en",
        "0492324bca9e12a6fca0089bb846f2dd723b50d8", "distil-small.en",
        ("397a76d2308c2c1ec91a4ecc12f20fede69bb17be41a1cef050993520328beca", 102_961_431),
        ("3074092bca078786ecda9c9e88449f14e9ebde1d60be4d41de8cacda55e065e0", 195_079_097),
    ),
    _whisper(
        "whisper-tiny-en", "csukuangfj/sherpa-onnx-whisper-tiny.en",
        "d026532c022fa99fd789d6b32446a1df7b6bfc43", "tiny.en",
        ("0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6", 12_937_772),
        ("06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527", 89_853_865),
    ),
    _whisper(
        "whisper-base-en", "csukuangfj/sherpa-onnx-whisper-base.en",
        "59eea950fc76df2453efb57e6c0fd334548e8ffe", "base.en",
        ("ef6b936f4c9b1d90a3b68634b60c4ed8576b26172b33c2535ec0e933c9edb823", 29_120_534),
        ("f7162ad6db2dbef16cfaeaa7f945b9d7dd9c1b8d472f6aca82f2273d185e4d41", 130_669_978),
    ),
    _whisper(
        "whisper-small-en", "csukuangfj/sherpa-onnx-whisper-small.en",
        "d9533f69affd85061aee349af7fea5cb2996dbbe", "small.en",
        ("8bdac288f369aa94ee2194059238c465ed82ea9d47ee8fa4a8c0a891873e462f", 112_442_483),
        ("710ccf890e10f3faa15f51ec346081a2723c9f3adb6e4da81c6573a5a6f877fb", 262_223_042),
    ),
    # Re-hosted (#75) from csukuangfj/sherpa-onnx-whisper-turbo at 2ca6ff69fc878651b770880507669577ac41c2ff.
    _whisper(
        "whisper-turbo", ENGINES_REPO, "v6", "turbo",
        ("b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b", 674_716_297),
        ("20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547", 361_080_764),
        tokens=("b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816_730),
        multilingual=True, slow=True, github_release=True, languages=WHISPER_TURBO_HINTS,
    ),
    Engine(
        id="parakeet-tdt-0-6b-v3", family=NEMO_TRANSDUCER,
        repo="csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
        revision="2bda32ec70b097a55adaa07d9a7173915b43cc78",
        languages=EU25,  # auto-detects; no hint in the app
        files=[
            ModelFile("encoder", "encoder.int8.onnx", "acfc2b4456377e15d04f0243af540b7fe7c992f8d898d751cf134c3a55fd2247", 652_184_281),
            ModelFile("decoder", "decoder.int8.onnx", "179e50c43d1a9de79c8a24149a2f9bac6eb5981823f2a2ed88d655b24248db4e", 11_845_275),
            ModelFile("joiner", "joiner.int8.onnx", "3164c13fc2821009440d20fcb5fdc78bff28b4db2f8d0f0b329101719c0948b3", 6_355_277),
            ModelFile("tokens", "tokens.txt", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939),
        ],
    ),
    # Since #117 (v13): k2-fsa's files below (canary-180m-flash-v4) through tools/canary-1b-v2/cross_kv.py
    # --logits int8, the decoder's cross-attention K/V computed once in the encoder; needs sherpa patch 0011.
    Engine(
        id="canary-180m-flash", family=CANARY, repo=ENGINES_REPO, revision="v13",
        languages=("en", "es", "de", "fr"), takes_language_hint=True, github_release=True,
        files=[
            ModelFile("encoder", "encoder.kv.int8.onnx", "8f01c71c1ba938227e67a960d8da221a2fd99a084a2fd0aef25c532ad99b34c5", 141_187_689),
            ModelFile("decoder", "decoder.kv.int8.onnx", "7e338b6178851066a87338402556cc39722f30b13bcb8cc2b2c978c8642e9ea9", 65_911_312),
            ModelFile("tokens", "tokens.txt", "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77", 53_555),
        ],
    ),
    _nemo_transducer(
        "parakeet-tdt-0-6b-v2", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8",
        "1ab9323565ddb038682214b292f588070a538ce2",
        ("a32b12d17bbbc309d0686fbbcc2987b5e9b8333a7da83fa6b089f0a2acd651ab", 652_184_296),
        ("b6bb64963457237b900e496ee9994b59294526439fbcc1fecf705b31a15c6b4e", 7_257_753),
        ("7946164367946e7f9f29a122407c3252b680dbae9a51343eb2488d057c3c43d2", 1_739_080),
        ("ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d", 9_384),
    ),
    _nemo_transducer(
        "parakeet-unified-en-0-6b", "csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-non-streaming",
        "8c3a10fb13408c7a7054f6898958bf1c64a8d6c7",
        ("6716910b7a0833997fec7a410494c995d70124001a0e9b66d6370d6aced577e0", 654_040_552),
        ("a5e223392c90e75f8144cdb5eb95af7625db389e39edef2bd1a9c872b3298fe6", 7_257_753),
        _UNIFIED_JOINER, _UNIFIED_TOKENS,
    ),
    # Re-hosted (#75) from punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8 at
    # 66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d. The app downloads the .ort conversions (v9) of these files.
    _nemo_transducer(
        "parakeet-tdt-110m-en", ENGINES_REPO, "v2",
        ("0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657", 131_113_202),
        ("f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19", 3_955_863),
        ("bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6", 1_411_403),
        _P110_TOKENS, github_release=True,
    ),
    # Moondream's Parakeet Ultra, converted by tools/parakeet-ultra/convert.py (#25) and hosted on our
    # engines repo (#39): since #119 the calibrated 4-bit encoder of tools/quant4 (#114, release v15)
    # with v1's int8 decoder, joiner and tokens. Results of runs before #119 under this id are the
    # int8 encoder's; `parakeet-ultra-int8` (CANDIDATES) runs those files now.
    Engine(
        id="parakeet-ultra", family=NEMO_TRANSDUCER, repo=ENGINES_REPO, revision="v1", languages=EU25,
        github_release=True,
        files=[
            ModelFile("encoder", "encoder.q4.onnx", "e92dbb55a9620d8fac62e6cdea5e46e9aa142bc59fbdc28c26f2d34c15f11003",
                      383_757_142, release="v15"),
            *_ULTRA_INT8[1:],
        ],
    ),
    # The Japanese engine (#60): #52's parakeet-ja-ctc (JAPANESE below, whose results keep that id), the
    # same files re-hosted (#75) under the app's id. A plain fetch_models downloads them again into this id's
    # directory: copy or link parakeet-ja-ctc's first.
    Engine(
        id="parakeet-ja", family=NEMO_CTC, repo=ENGINES_REPO, revision="v3", languages=("ja",), github_release=True,
        files=[
            ModelFile("model", "model.int8.onnx", "3addd00ef5bd1742078389e540b77394e4a508bdf2f4c9ad1b4a76d93e76598e", 655_542_604),
            ModelFile("tokens", "tokens.txt", "732f64c53909f2620c713f4106b487d92e6f54a6915b3cd3d1dbd32f9f4f392a", 28_557),
        ],
    ),
    # Buffered streaming: sherpa-onnx recognises the export from its metadata
    # and re-runs the encoder over a window of left context for every chunk.
    _nemo_transducer(
        "parakeet-unified-en-streaming-560ms",
        "csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms",
        "7551fd26fc810cc1e4e043e608db4d13b59be31e",
        ("e566c3f014598a41724f2df028779a2d4cf7943cbefa324964f6a72e8ee255fb", 654_046_389),
        ("34fea72425d2506600772ba191a6d3f99c0710abdb68d9a3dc89fa8cb2aa473a", 7_257_777),
        _UNIFIED_JOINER, _UNIFIED_TOKENS, family=STREAMING_TRANSDUCER,
    ),
    _nemotron(
        "nemotron-3-5-streaming-320ms",
        "csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-320ms-int8-2026-06-11",
        "424ce58898995b713f84341f2e1492f9207a26aa",
        ("f79c3fcc149f268b54b7d5754bdc2ba5c47c16b1fc70d15728a56f6efbf60ca5", 657_601_518),
        _N35_DEC, _N35_JOIN, _N35_TOK, multilingual=True,
    ),
    _nemotron(
        "nemotron-3-5-streaming-560ms",
        "csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11",
        "ab43d895f5985b1bbab8b6eac8607fcdc05343f3",
        ("012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68", 657_601_403),
        _N35_DEC, _N35_JOIN, _N35_TOK, multilingual=True,
    ),
    # The same checkpoint exported with a 1120 ms chunk: decoder, joiner and
    # tokens are byte-identical to the 560 ms export's. Re-hosted (#75) from
    # csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-1120ms-int8-2026-06-11 at
    # cba1c96ca5ef0e8393b50584ae153a79145dc492; the app downloads their .ort conversions (v10).
    _nemotron(
        "nemotron-3-5-streaming-1120ms", ENGINES_REPO, "v5",
        ("2fff2166acaa535bd969fb223c1f0783d71029f143cb298bc54c2afe85abf772", 657_601_521),
        _N35_DEC, _N35_JOIN, _N35_TOK, multilingual=True, github_release=True,
    ),
    _nemotron(
        "nemotron-en-streaming-560ms",
        "csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-560ms-int8-2026-04-25",
        "52056fdc070914a48dcd68b31b44d6a6f5b85902",
        ("7d932213491ad355c6e5576705dc3494731a52af87d7a1b954559340147909d8", 652_916_849),
        ("0be9702c2f427a2b6bb241d298e0d3836a558de1f5b9fd3018f1cce6e2b3fa98", 7_257_753),
        ("a35eac38a22ebceb04d230ed7afe0d68f446ba6914a036b97f14fece95967e23", 1_735_862),
        ("dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff", 8_952),
        multilingual=False,
    ),
    # Re-hosted (#75) from csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25 at
    # 68818b2313fe77bd06f6a7c5068ff3ef59d02b8a; the app downloads their .ort conversions (v11).
    Engine(
        id="qwen3-asr-0-6b", family=QWEN3_ASR, repo=ENGINES_REPO, revision="v8",
        # #261: also the seven of its 30 that Whisper turbo was the only measured choice in (Max, 2026-12-20).
        # #247: Polish, for #204's short phrases.
        languages=MULTILINGUAL + ("hi", "ar", "tr", "vi") + ("yue", "th", "id", "fil", "fa", "ms", "mk", "pl"),
        takes_language_hint=True, slow=True, github_release=True,
        files=[
            ModelFile("conv_frontend", "conv_frontend.onnx", "d22dc4423e0940e49884e903d2ea2f7e5567c14fc1aed97e4e26d6b8f208ef9e", 44_148_281),
            ModelFile("encoder", "encoder.int8.onnx", "60748d3e6744a57c9c91e1b17424a6c2990567e8adceb0783940c03ed98fa9d9", 182_491_662),
            ModelFile("decoder", "decoder.int8.onnx", "4f6885be5959ae26af3089d38ee7972c5fafbeeb1cf8d5e76eab6d8b61ca5771", 755_914_231),
            ModelFile("tokenizer_vocab", "tokenizer/vocab.json", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2_776_833),
            ModelFile("tokenizer_merges", "tokenizer/merges.txt", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1_671_853),
            ModelFile("tokenizer_config", "tokenizer/tokenizer_config.json", "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c", 12_487),
        ],
    ),
]

CANDIDATES: list[Engine] = [
    Engine(
        id="parakeet-tdt-ctc-110m-en", family=NEMO_CTC,
        repo="VocaHQ/sherpa-onnx-nemo-parakeet-tdt-ctc-110m-en-int8",
        revision="43869f73831659dd8b0ccee617ee42474b7aa974",
        languages=("en",),
        files=[
            ModelFile("model", "model.int8.onnx", "9177a9146cf32ee0cc8152276ef95116f312018d316be37ccf57f7efea81fc1a", 131_652_171),
            ModelFile("tokens", "tokens.txt", *_P110_TOKENS),
        ],
    ),
    # The fp32 export of the app's Parakeet v3, for the German gap (#25).
    _nemo_transducer(
        "parakeet-tdt-0-6b-v3-fp32", "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3",
        "1a468a35cbba69418f126de829e75261dea4a4e4",
        ("3eed7ce424bf8339ad09233533c687e2dbd07e74ccf5027b5e7344019ea373b0", 41_766_257),
        ("d593cdb0e571f5a457ec2219af9968cbf6b0e8198e8f7839b40a8754593bf68c", 47_233_743),
        ("b9b0bcf88ac571902e69a6536223ed2d94885e981b85045410f1403d53121a63", 25_286_330),
        ("d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939),
        languages=EU25,
        encoder_path="encoder.onnx", decoder_path="decoder.onnx", joiner_path="joiner.onnx",
        extra=(ModelFile("encoder_weights", "encoder.weights",
                         "3af3f51af5f2d01dbbf5af47d42c7962a2c205f11004254bb4f2b979862f39a8", 2_435_420_160),),
    ),
]

CANDIDATES.append(
    # Ultra's int8 files (release v1), the app's until #119: what phones that haven't taken the update run.
    Engine(id="parakeet-ultra-int8", family=NEMO_TRANSDUCER, repo=ENGINES_REPO, revision="v1", languages=EU25,
           github_release=True, asset_id="parakeet-ultra", files=_ULTRA_INT8),
)
CANDIDATES.append(
    # Ultra's fp32 export from the same conversion run, to measure what int8 costs it.
    _nemo_transducer(
        "parakeet-ultra-fp32", "moondream/parakeet-ultra", "73175eb7aeb0d82f1e2a6b53b3aabc10a90bcd0b",
        ("e207af4517f3bc4cba780728edaa08d9453b736a3997bf9cbce14324c8762a6c", 41_838_577),
        ("f0b644799b0a26286aecf82d4922ea344e8a6b782aedc846c2c8be29a2236403", 47_233_744),
        ("bc3008fe589aa8667e38080b52b7e661eda76ded4644ef79273446d2f0079123", 25_286_331),
        ("d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939),
        languages=EU25, converted=True,
        encoder_path="encoder.onnx", decoder_path="decoder.onnx", joiner_path="joiner.onnx",
        extra=(ModelFile("encoder_weights", "encoder.weights",
                         "35014118835d0efb8423246e118c18ab5bd386f334d6d8860560bda840ac04f1", 2_435_420_160),),
    ),
)

# TranscribePsy-250M-EU (#102), exported by tools/transcribepsy/export.py: Tether's pruned and
# distilled Parakeet v3 (Apache-2.0 on CC-BY-4.0). The first has the language adapters folded into
# the encoder (every language but English); `-en` is the bare trunk, Tether's English path. Decoder,
# joiner and tokens are shared; the tokens are v3's.
_TP_DECODER = ("c7ad379795b9fed4c575c50e0da7a6ecaa8103052a3cf52d5821ce99f32efdd6", 8_543_385)
_TP_JOINER = ("187ba54c8dbb3a94ad4401cecb124a3858332328e938121cb25a7f191b6fee3d", 6_156_924)
_V3_TOKENS = ("d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939)
CANDIDATES += [
    _nemo_transducer(
        "transcribepsy-250m-eu", "qvac/TranscribePsy-250M-EU", "49d2b21e72018798a755c0cbe5ebb4fefe2384a1",
        ("ce9f86b8e9d4f408c62edd07d9c90a069a6bb92a30b413c26ce03ded8854596d", 269_930_373),
        _TP_DECODER, _TP_JOINER, _V3_TOKENS, languages=EU25, converted=True,
    ),
    _nemo_transducer(
        "transcribepsy-250m-eu-en", "qvac/TranscribePsy-250M-EU", "49d2b21e72018798a755c0cbe5ebb4fefe2384a1",
        ("5df99e6ef262742a1244627ff255a091be38eb32e313a51c7a3eb47fd40b5971", 267_934_962),
        _TP_DECODER, _TP_JOINER, _V3_TOKENS, converted=True,
    ),
    # TranscribePsy-250M-EU-sub: the same architecture trained on the eight MLS languages, no adapters
    # (export.py --model eu-sub).
    _nemo_transducer(
        "transcribepsy-250m-eu-sub", "qvac/TranscribePsy-250M-EU-sub", "ccf70de9ff9848f5cd5975adda1370ce4addf6f1",
        ("25ae1dfc714be69f246ae0c029ec626721657cfa07562e3739b09e80a1e32e1b", 267_934_984),
        ("bbc8d5a03d0f203707cfdbd96f0ddbd453965da15776719e2f8383b512cdbf08", 8_543_385),
        ("ba8eedbb161609616e35985bb257fa02a56f741f730dfd3f54e2c6e5006ff702", 6_156_924),
        _V3_TOKENS, languages=("en", "de", "nl", "pl", "es", "fr", "it", "pt"), converted=True,
    ),
]

# English models built from Parakeet Ultra (#107). Underdog Bark 3.0 Pro (Conway Research, CC-BY-4.0),
# converted by tools/bark/convert.py: Ultra's recipe with a per-channel joiner. Fluid Speech Mini
# (FluidVoice, CC-BY-4.0): FluidVoice's 2/4-bit MatMulNBits ONNX graphs wrapped for sherpa-onnx by
# tools/fluid/wrap.py, weights unchanged; its decoder and joint are Ultra's, in fp32 as published.
CANDIDATES += [
    _nemo_transducer(
        "bark-3-0-pro", "ConwayResearch/Underdog-Bark-3.0-Pro", "4b5c51e04aa8d16dda9ecdff71bc29f7360149e4",
        ("8361e62c6f8e55e1b28d9b2548abdcdc090fc49aa8394d7c3b23cbabb4ac5059", 652_282_563),
        ("82307c73329dff745bfbd30aa6b7f4c889154600567e146f61bd6f9a6f98e8a9", 11_845_274),
        ("f32fc8dcf8518603eed34150e1496abc8bb4b33f69de56bde5d9843c38674489", 6_402_684),
        _V3_TOKENS, converted=True,
    ),
    # Bark 3.0 Plus and Bark 3.0: Conway's low-bit model.bark files decoded by their bark_loader.py
    # (convert.py --model plus / base). They share one decoder and joiner.
    _nemo_transducer(
        "bark-3-0-plus", "ConwayResearch/Underdog-Bark-3.0-Plus", "d4fab2f8b95681e5ad3cfb4e8c5f4e0c009b3deb",
        ("3c4fec6013a570b88908329d6f9cfd5ef3e3e783a3c4bb33841f54b58f1ad2fb", 652_282_658),
        ("029808e807791b40032ccf28df9353f4d217b3b1c94e94f799b7ca1711f8458f", 11_845_274),
        ("d40c4fef1db13a165fed0933c95757dcf641599e6449dfca02e96dbfc2fd2fa8", 6_402_684),
        _V3_TOKENS, converted=True,
    ),
    _nemo_transducer(
        "bark-3-0", "ConwayResearch/Underdog-Bark-3.0", "85db2ad18ab41e534a222ee253c29191d77ed919",
        ("d3847bdd53e70c7b83ba0bfdcab565f0ab7720608fb06befee177fa554680fde", 652_282_651),
        ("029808e807791b40032ccf28df9353f4d217b3b1c94e94f799b7ca1711f8458f", 11_845_274),
        ("d40c4fef1db13a165fed0933c95757dcf641599e6449dfca02e96dbfc2fd2fa8", 6_402_684),
        _V3_TOKENS, converted=True,
    ),
    _nemo_transducer(
        "fluid-speech-mini", "FluidVoice-Labs/fluid-speech-mini-onnx", "fc592620325027419883cf272e70588d8a788c0a",
        ("184c5001426bef55cae9398e801d9bf36d9691c15a03cab8eb973438b87acc26", 262_455_904),
        ("d3960d66c41a25a11da8e513a806643eb1b315950c6384ad3084e0f3677d0b7e", 24_461_964),
        ("e2c4697c9447de00d3101512eb0e07a47eed08b28c4d93ac036b9cc117f4dc73", 11_840_650),
        _V3_TOKENS, converted=True,
        encoder_path="encoder.onnx", decoder_path="decoder.onnx", joiner_path="joiner.onnx",
    ),
]

CANDIDATES.append(
    # SenseVoice-Small (#29): Alibaba's official iic/SenseVoiceSmall, exported by
    # k2-fsa. Not the int8-2025-09-09 export: that is a third-party Cantonese
    # fine-tune trained on CC-BY-NC data (docs/model-reviews/sensevoice-small.md).
    Engine(
        id="sense-voice-small", family=SENSE_VOICE,
        repo="csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        revision="2365baeacb507f821a0c8120fcee3d484dba7a07",
        languages=("en", "ja", "zh", "ko", "yue"), takes_language_hint=True,
        files=[
            ModelFile("model", "model.int8.onnx", "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", 239_233_841),
            ModelFile("tokens", "tokens.txt", "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", 315_894),
        ],
    ),
)

# Japanese candidates (#52), harness only. All but Qwen3-ASR 1.7B and Fun-ASR-Nano were
# trained on ReazonSpeech (Japanese TV); see docs/benchmarks/2026-10-japanese.md.
_QWEN3_TOKENIZER = [
    ModelFile("tokenizer_vocab", "tokenizer/vocab.json", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2_776_833),
    ModelFile("tokenizer_merges", "tokenizer/merges.txt", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1_671_853),
    ModelFile("tokenizer_config", "tokenizer/tokenizer_config.json", "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c", 12_487),
]
JAPANESE: list[Engine] = [
    # NVIDIA's Japanese Parakeet (CC-BY-4.0), k2-fsa's export of its CTC head (the TDT head isn't exported).
    Engine(
        id="parakeet-ja-ctc", family=NEMO_CTC,
        repo="csukuangfj/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8",
        revision="bef18eb066808c90bd0f5df5be685767b0732de8",
        languages=("ja",),
        files=[
            ModelFile("model", "model.int8.onnx", "3addd00ef5bd1742078389e540b77394e4a508bdf2f4c9ad1b4a76d93e76598e", 655_542_604),
            ModelFile("tokens", "tokens.txt", "732f64c53909f2620c713f4106b487d92e6f54a6915b3cd3d1dbd32f9f4f392a", 28_557),
        ],
    ),
    # Reazon's own sherpa-layout export (Apache-2.0): 159M, characters, no punctuation.
    _nemo_transducer(
        "reazonspeech-k2-v2", "reazon-research/reazonspeech-k2-v2", "291488c8151be24d7da4bf7af26e533fad96e407",
        ("2c7bd08a8a99f9ddd0d9e458456577b1f6279214e51426f114f9eced44c54e1d", 154_670_139),
        ("8f0bff94d38797b03b762634ed03211a8e303d06cc4603cdd0cf4199d6eb1485", 2_959_337),
        ("49cc7ea1d3d35a40a27442db5e89996da64bf0e683a903dce76e99e57a12e4de", 2_696_970),
        ("2c3ac659818a48a0c04010e0593bbc4d7c8a24a054340b01131499c05fd52def", 45_754),
        languages=("ja",), family=TRANSDUCER,
        encoder_path="encoder-epoch-99-avg-1.int8.onnx", decoder_path="decoder-epoch-99-avg-1.int8.onnx",
        joiner_path="joiner-epoch-99-avg-1.int8.onnx",
    ),
    # Fun-ASR-Nano-2512 (FunAudioLLM): audio encoder + adaptor into a Qwen3-0.6B LLM. k2-fsa's int8 export.
    Engine(
        id="funasr-nano", family=FUNASR_NANO,
        repo="csukuangfj/sherpa-onnx-funasr-nano-int8-2025-12-30",
        revision="6f16bd378457e13f36ccf3910df9017f96c346fb",
        languages=("ja", "zh", "en"), takes_language_hint=True, slow=True,
        files=[
            ModelFile("encoder_adaptor", "encoder_adaptor.int8.onnx", "f36dea2e30fbc33b5db1d7a7265cc976c5e5586c77b042d5adb1ad27c72db422", 237_792_748),
            ModelFile("llm", "llm.int8.onnx", "dfbf9aa3be41bccc257587f151e15c63fbe1b549f2b517f5ccd5bdce3bf4322a", 600_356_593),
            ModelFile("embedding", "embedding.int8.onnx", "95e61cd0c9c3b9543339a4cf973c95c116815e745ccc1e0285cbd81f76d18644", 155_584_380),
            ModelFile("tokenizer_vocab", "Qwen3-0.6B/vocab.json", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2_776_833),
            ModelFile("tokenizer_merges", "Qwen3-0.6B/merges.txt", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1_671_853),
            ModelFile("tokenizer_json", "Qwen3-0.6B/tokenizer.json", "aeb13307a71acd8fe81861d94ad54ab689df773318809eed3cbe794b4492dae4", 11_422_654),
        ],
    ),
    # Kotoba-Whisper v2.0 (kotoba-tech, Apache-2.0): Whisper large-v3 distilled on ReazonSpeech, 2 decoder
    # layers. No sherpa-onnx export exists: built by tools/asr-bench/kotoba/convert.py (our own conversion,
    # not published). Its tokens file is byte-identical to Whisper turbo's.
    _whisper(
        "kotoba-whisper-v2-0", "kotoba-tech/kotoba-whisper-v2.0", "7eb575277d18909a4af8a24e3ae8cce2e99794ae",
        "kotoba-whisper-v2-0",
        ("dc62d0bd9ebbe35ebe41da73ec91fd9ece8dfaf6ea3a81e6fdab79c421e795af", 668_053_558),
        ("2e9c8edd673335d6235fe580491b290ea5747e558dbb640286548f44d883c5aa", 314_866_022),
        tokens=("b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816_730),
        multilingual=True, slow=True, languages=("ja",), converted=True,
    ),
    # Qwen3-ASR 1.7B: no k2-fsa export; a community int8 export in sherpa's layout (its exporter,
    # Wasser1462/Qwen3-ASR-onnx, has no licence: fine to measure, not to ship). Measured for the memory.
    Engine(
        id="qwen3-asr-1-7b", family=QWEN3_ASR,
        repo="thieunv-asilla/sherpa-onnx-qwen3-asr-1.7B-int8",
        revision="69eb686fd94a4a865bb5340a3d6ac0d7f1fec0d5",
        languages=MULTILINGUAL, takes_language_hint=True, slow=True,
        files=[
            ModelFile("conv_frontend", "conv_frontend.onnx", "3cb27a9fe94d95c938e476f2012b21aba2ec0bfceef33b0e58acd208946bafdd", 48_080_441),
            ModelFile("encoder", "encoder.int8.onnx", "a5deedae034ece715de8ed204378d8c77f889af3a60c2566581135e84cced7cd", 314_222_162),
            ModelFile("decoder", "decoder.int8.onnx", "c43c853fa6e97d08365cb8a5502b360b595cd43c00dc60e4d8ca7cc18cad460b", 2_037_458_645),
            *_QWEN3_TOKENIZER,
        ],
    ),
]
CANDIDATES += JAPANESE

# #46: small multilingual Whispers as possible hidden drafts for Whisper turbo's live partials.
# Same tokens file as turbo; 80 mel bins (turbo: 128).
DRAFTS = [
    _whisper(
        "whisper-tiny", "csukuangfj/sherpa-onnx-whisper-tiny", "65176e2deb88badc814a94058666cadccc29b61c", "tiny",
        ("d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434", 12_937_772),
        ("d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925", 89_855_401),
        tokens=("b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816_730),
        multilingual=True,
    ),
    _whisper(
        "whisper-base", "csukuangfj/sherpa-onnx-whisper-base", "bb53ee204431c90d314c1cc08d28d23e5b7927cc", "base",
        ("0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11", 29_120_534),
        ("9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d", 130_672_026),
        tokens=("b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816_730),
        multilingual=True,
    ),
]
CANDIDATES += DRAFTS

# Canary 180M Flash as the app had it before #117 (its previousFiles: phones holding them keep running
# them), re-hosted (#75) from csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8 at
# 9077164e0d3dd1d5353743e89ceaa1d3a770838c. Every result before #117 is these files.
CANDIDATES.append(
    Engine(
        id="canary-180m-flash-v4", family=CANARY, repo=ENGINES_REPO, revision="v4",
        languages=("en", "es", "de", "fr"), takes_language_hint=True, github_release=True,
        files=[
            ModelFile("encoder", "encoder.int8.onnx", "7a75b4e2a5857a6dcc0819503bbe3fad66943db4a3ccf21d3f27c633667d303f", 132_678_643),
            ModelFile("decoder", "decoder.int8.onnx", "e41a2ab9c0c2fe81a1e8ade5a45fb02a74bc4db7d1f91b89a54a25e2cf79cba2", 74_437_848),
            ModelFile("tokens", "tokens.txt", "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77", 53_555),
        ],
    )
)
# Catalog engine -> the candidate holding its previousFiles (SttEngineDescriptor.replacingFiles).
PREVIOUS = {"canary-180m-flash": "canary-180m-flash-v4", "parakeet-ultra": "parakeet-ultra-int8"}

# #109: NVIDIA's Canary 1B v2 (CC-BY-4.0), 25 European languages, exported by tools/canary-1b-v2/export.py
# (k2-fsa publishes none). Its 21 languages beyond en/es/de/fr need sherpa patch 0008 (upstream #3962);
# without it sherpa-onnx v1.13.8 decodes them as English. Patch 0009 feeds the decoder NeMo's positions and
# the prompt_prefix in the encoder's metadata. Both are the app's since #111, so the shared venv has them.
# A user engine since #112, on our engines repo (v12): export.py --matmul-only's files (the encoder's MatMul
# nodes QUInt8, its Conv layers fp32; the decoder as k2-fsa's 180M recipe). #109's main grid ran the k2-fsa
# recipe's encoder (encoder.int8.onnx 51f0451335e73a7258f5d716e606a15f0cb305f6499c884cae70316632650789,
# 857_210_672 B; the same decoder and tokens) from $WORK/models/canary-1b-v2; the fp32, per-channel and
# MatMul-only files ran through --model-dir variants. #112's results are v12's MatMul-only files
# (canary-1b-v2-v12 below). Since #117 (v14): #114's calibrated 4-bit encoder (tools/quant4, blocks of 32,
# --imatrix) and v12's decoder through tools/canary-1b-v2/cross_kv.py --logits int8 (sherpa patch 0011).
# results-117's @kv8 runs are v12's own int8 encoder through the same script (encoder.kv.int8.onnx d893e913…,
# 1_177_174_725 B; the same decoder), never released.
ENGINES.append(
    Engine(
        id="canary-1b-v2", family=CANARY, repo=ENGINES_REPO, revision="v14",
        languages=EU25, takes_language_hint=True, github_release=True,
        files=[
            ModelFile("encoder", "encoder.kv.q4.onnx", "5f192f972dbcfcb19f41eaf65cfc5ae4161ddc117c7170cc661ef6a631ec010d", 529_955_468),
            ModelFile("decoder", "decoder.kv.int8.onnx", "5aeae1bbbe18df605d89e0c9220f299a8f13e7df6c78e8eeed5f4540c89108d0", 136_043_113),
            ModelFile("tokens", "tokens.txt", "2c9efe6104fd29522ea27ce0e3aef5d37c690af4e5a4232e643e23ca403ffea3", 208_022),
        ],
    )
)

# SttEngineCatalog.kt CANARY_1B_V2_LANGUAGE_BONUS (#316): what is added to each language token's score when Canary 1B v2
# chooses among the user's languages, made on v14's files by `canary_set_study.py prior`.
CANARY_1B_V2_LANGUAGE_BONUS = {
    "bg": 2.5, "cs": 0.6, "da": 1.5, "de": 2.0, "el": 2.1, "en": 0.0, "es": 1.3, "et": 2.7, "fi": 2.4, "fr": 1.5,
    "hr": 2.3, "hu": 2.0, "it": 1.9, "lt": 2.8, "lv": 1.8, "mt": 2.2, "nl": 1.4, "pl": 0.5, "pt": 1.7, "ro": 2.4,
    "ru": 0.8, "sk": 0.8, "sl": 2.7, "sv": 2.4, "uk": 1.6}

# Canary 1B v2's files before #117 (v12, a draft release that never shipped): #112's results.
_CANARY_1B_V12 = Engine(
    id="canary-1b-v2-v12", family=CANARY, repo=ENGINES_REPO, revision="v12",
    languages=EU25, takes_language_hint=True, github_release=True,
    files=[
        ModelFile("encoder", "encoder.int8.onnx", "3415ee5bb10f467672ea09c771191bf8be36f76bed10c2e8e695b6f3984328e7", 1_160_309_381),
        ModelFile("decoder", "decoder.int8.onnx", "f16dee4ee81538ed8b22bd7ab61859dd1c26938f38252de91182d9437c5e2ee1", 152_955_046),
        ModelFile("tokens", "tokens.txt", "2c9efe6104fd29522ea27ce0e3aef5d37c690af4e5a4232e643e23ca403ffea3", 208_022),
    ],
)
CANDIDATES.append(_CANARY_1B_V12)

# #175: models screened in data-curator #81, harness only (bench; none is in the app).
# Udgam Labs' Shruti (Apache-2.0): one ~54 MB model per Indic language (each also writes English and the two
# mixed), Cactus Whistle retrained with 4-bit QAT, exported for sherpa-onnx "as a Moonshine model" (v1 layout:
# preprocessor, encoder, uncached and cached decoders). Files from udgamlabs/Shruti-ONNX `<lang>/sherpa-onnx/`,
# hashes from its MANIFEST.json. Only the languages with a FLEURS set on the bench host (no Odia).
SHRUTI_REPO, SHRUTI_REV = "udgamlabs/Shruti-ONNX", "a464a502cc732e4335313869e1ccf393ff8ba56b"
_SHRUTI_ROLES = (("preprocessor", "preprocess.onnx"), ("encoder", "encode.onnx"),
                 ("uncached_decoder", "uncached_decode.onnx"), ("cached_decoder", "cached_decode.onnx"),
                 ("tokens", "tokens.txt"))
# Language -> (sha256, size) of each file in _SHRUTI_ROLES' order.
_SHRUTI_FILES = {
    'as': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("f58a4b721a9f9f9a9ab091439a94a697497e8661ffdc3990b3993cb4f1919a01", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("1caff26f3d2aa5e463a579086c5b438fafb4375ff60d03385aeb93affe910678", 32_801_767), ("99df0ecac0bda668351f1d0346e9931b9769719b5673f675c9772585e72c6a8b", 120_560)),
    'bn': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("dc451f40803254e0fcb9b34ed283815fe9a2227e9ef829b1c2670a3a51e7ba5a", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("d049b91287aeead337275060724e429969bf8035de7e0c5ad783b9537e87df70", 32_801_767), ("5cf9207d7d1a3e2c8fff6eb319b7578b811f586b72935991ae9db555824d7738", 120_578)),
    'gu': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("6316ef8a3bae0aa7edb5cfd06595d7d7615da1162f62a10d254ee4c9d00c004a", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("633218648ef48becead66029ca5d840dca4dc3f04a906a7094a4da41a7247817", 32_801_767), ("28cba5bf919581329b6760e2d261d4a9970ba558e4655c1870d1bbc11954c9e8", 120_164)),
    'hi': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("7ea1ff910d43a70463bc1938cc8dc75438df851787de9bd0ada84c9d6e427754", 19_637_087), ("e28312e760ac79dad7e28046ba4dabfb9b1adb6d8b01bef8059bd9c71b5242be", 418_654), ("5bf4a6cd95a15bea7506f1bc6c159a42c4ef9a8ed3fc1239e66ee19de4e1b0b3", 32_241_067), ("7dde32df5c450b1cc7440bd614625d9ba57aaedcb9c6d4dc0e3fedbca2f116c8", 110_114)),
    'kn': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("4be8e5843618d0a796b9ea5525953987aa236e2a7a71bfd9d8975e4b27f95530", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("d49dc270241b62633b6d0d61c4499d5de3daf91cb3051283df5f3bca4cc88022", 32_801_767), ("4d9c05146181d93227fcad8b32badb055f6085945aaec080088ac6709fedcaf5", 120_566)),
    'ml': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("39aae36fb9fc4bccd0246db192d4a3cc057b525cb88a8d94057c8ffb6e12a91c", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("8c7dfe229cc4ec5e5d15414b98fa99c3f6082976d47d68d814d21b74ddf7eadd", 32_801_767), ("2a0b9674e6f57fe3371e120de8c0eef47b5b0e7e02b8db2cdae8f2ddc9e89559", 121_184)),
    'mr': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("179edda289cdd4838618d5facde07263176d05faa5c62ea71db1e24840200386", 19_637_087), ("82cb00111e05332580eb344d9b499c9cf7f273cba9b9cc101e2c0d95b1914f03", 420_254), ("d28128a7eea3dd6f55974149cfbd128cd7e720177600ea23312c1601132de2de", 32_561_467), ("a4ecd77c4958512cc100caa290e0767df8bea818e711b7cca4474de22db583a7", 117_032)),
    'ne': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("c2501509d61b71e616b333ba18e8a968cdc95f2bd91c4d5128b889b03c7ad9af", 19_637_087), ("82cb00111e05332580eb344d9b499c9cf7f273cba9b9cc101e2c0d95b1914f03", 420_254), ("c772c0b0939110bb71937b815a4a0c4c85a3ca7ad2a08f3b5c42890d525d18e5", 32_561_467), ("6ac01da188789830a4c96271a90dd35cb1f5e9d93f5f460ad99603e72cc33e3d", 117_026)),
    'pa': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("7ef7cb7ce7b01a3557a9928970ae6430c60ee501fd63ad9953c985769edb4752", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("cc4d7e0c1fa434eeda67f42e150ba9741d48435c164554037b46f576001ab941", 32_801_767), ("c2a62ba8bf229a8f37ea3ddd40e6c9b0abe804483354bdfe984deab7c2e3a951", 120_422)),
    'sd': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("37d8a0dabd5094e08ba29654c97af8ac6a56b14ecffb01caa2ea12f9b75d0eba", 19_637_087), ("82cb00111e05332580eb344d9b499c9cf7f273cba9b9cc101e2c0d95b1914f03", 420_254), ("4d672965f86a5339b715b4711e86453da8c9fc4fcc6c555cc7f04894968e01d0", 32_561_467), ("eae5101ce603cb36700dc88cbbb8eedc4df19f6e841386871fac4f060139a932", 116_834)),
    'ta': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("2c3f3fbb837292a7cc5889ae21f89b95f6b2bc9a9047935eabfa8a796c2ce01f", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("c82febe2c16763540866ce20dfc5e73e59b2eeee8aad8cad0c109aad1f7d09a3", 32_801_767), ("2fed263e159fd4bda1553336545f2cc38042ee9b8ff6fb90f20afefee6900fa1", 121_454)),
    'te': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("2bd36f1170a42b0a842c81a1e8118811b166488a686223d0a195b57e7fb71642", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("695e071dc484120457cec7cabf6d78addafe7b7d63ba64301af3a278c3744701", 32_801_767), ("aead59cb98514cdc031c51ca0ed3dd2375e85fe81c05844bdbbf4f4b20505e32", 120_752)),
    'ur': (("859b1bac985a6c0a9bff5b0ee520779e5ed14adbdcbe9188c664d3e918fb2203", 912_310), ("2e9954cbe5eb84efa2c0a492fd630848d4052d75032e23515ec2243d9c5ad736", 19_637_087), ("bb50aaeffa579692be00448ec51ba24b73589864fe7e2c42cf3f1c6cf991b510", 421_454), ("112b8f6c848e842d7f1bb4435d8810ab6e08303911946c53c8b9da15afccb3bc", 32_801_767), ("59613996b916de8b84eb0fa0c90b0b4956c2a1bc75a8d648719ecd7438c99b86", 118_676)),
}
SHRUTI = [
    Engine(id=f"shruti-{lang}", family=MOONSHINE, repo=SHRUTI_REPO, revision=SHRUTI_REV, languages=(lang,),
           files=[ModelFile(role, f"{lang}/sherpa-onnx/{name}", *h) for (role, name), h in zip(_SHRUTI_ROLES, hashes)])
    for lang, hashes in _SHRUTI_FILES.items()
]
CANDIDATES += SHRUTI

# oayk/zipformer-asr-turkish-v1 (Apache-2.0, card prose): an icefall causal Zipformer2 (~20M) trained on mixed
# chunk sizes, exported for sherpa-onnx as streaming 640 ms and 320 ms and as full context, int8. The decoder,
# joiner and tokens are the same file in all three folders. Lower case, no punctuation, numbers spelled out.
_TR_REPO, _TR_REV = "oayk/zipformer-asr-turkish-v1", "adc8d7e604ee6aabd96ee3d67d7f41332547f478"
_TR_DECODER = ("f856a1dc35983cb9090d7f1db9b39c1d38e8ff0b5838f37f6d1f05975c8f8e1d", 278_030)
_TR_JOINER = ("560df254116a1c614c427626774ef66d6bb3fbda3eaa0d3d602ce3eae3a04980", 163_417)
_TR_TOKENS = ("d76b4d3fed0e7a6cd9f3d1f294a86dd8e1eb0fdc92454577d3d8b9ca30a01557", 5_739)


def _zipformer_tr(id, folder, encoder, family):
    return Engine(id=id, family=family, repo=_TR_REPO, revision=_TR_REV, languages=("tr",), files=[
        ModelFile("encoder", f"{folder}/encoder.int8.onnx", *encoder),
        ModelFile("decoder", f"{folder}/decoder.int8.onnx", *_TR_DECODER),
        ModelFile("joiner", f"{folder}/joiner.int8.onnx", *_TR_JOINER),
        ModelFile("tokens", f"{folder}/tokens.txt", *_TR_TOKENS),
    ])


# The 640 ms export was the app's Turkish engine from #183 until #240 dropped it before any release (Max's ruling 16;
# its engines-repo tag v16 was never published), so it is a candidate again, from the HF commit above.
CANDIDATES += [
    _zipformer_tr("zipformer-tr-streaming-640ms", "streaming-640ms",
                  ("a6f846d2907f208c662997dac66d94e0a896047d11cd0f4e2305d9163214042c", 23_081_809), STREAMING_TRANSDUCER),
    _zipformer_tr("zipformer-tr-streaming-320ms", "streaming-320ms",
                  ("d6ce7ce217d49af94bb0572921cf81693bc07422a76be61c2c2f85e73aaeb3a0", 23_083_956), STREAMING_TRANSDUCER),
    _zipformer_tr("zipformer-tr-offline", "offline-full-context",
                  ("f997550f7db7da936efdb636d4de8f698dde94673541bfc00d582799276d1646", 28_150_751), TRANSDUCER),
]

# #245: small Turkish engines for phones where turbo doesn't fit (data-curator #231), harness only.
# mihu's turkish-stt-66m-v2 (custom mihu Community License 1.0, Max's call; bench only, never re-hosted or
# shipped): an icefall streaming Zipformer2 transducer, 320 ms chunks, cased and punctuated, numbers as words.
# Its card decodes with modified_beam_search, 4 paths (run.py --beam 4); the app decodes greedily.
CANDIDATES.append(Engine(
    id="mihu-tr-v2-streaming-320ms", family=STREAMING_TRANSDUCER, repo="mihuai/turkish-stt-66m-v2",
    revision="e93f4b6269d2b13329e0c031c9fdb6d1f2b29e7a", languages=("tr",), files=[
        ModelFile("encoder", "encoder.int8.onnx", "bb045300f990cd17216f21213069e40e494d9f997b39276efdc74df5a0c25ea5", 70_489_381),
        ModelFile("decoder", "decoder.int8.onnx", "9aabfabc289ce9ae738c1a0d77b7105d26678e75651bf9b696f52d6eb2e33a51", 540_688),
        ModelFile("joiner", "joiner.int8.onnx", "ce373faa5d418a66f853406282a247c352e03f00c4d24a8a60bc73e310066757", 259_417),
        ModelFile("tokens", "tokens.txt", "fc8914b269d37890a06052c7e63cb096e80edf66e63eb73d3409b05e13267f75", 4_236),
    ],
))
# ufak AI's ufakzeka-kulak (Apache-2.0): a 31.6M FastConformer TDT, offline, cased and punctuated, numbers as
# words. Its card runs the sherpa-onnx files at input gain 8 (a front-end difference from NeMo's log guard), so
# that is this candidate's default (`input_gain`; run.py --input-gain tries others). #245 ran it under the id
# kulak-tdt; that id is the app's engine since #259 (below).
_KULAK = "sherpa-onnx-tdt"
_KULAK_HF = Engine(
    id="kulak-tdt-hf", family=NEMO_TRANSDUCER, repo="ufakai/ufakzeka-kulak",
    revision="886194bb06f71460169cd741e1fd8ed515fd9d1c", languages=("tr",), tags={"input_gain": 8.0}, files=[
        ModelFile("encoder", f"{_KULAK}/encoder.int8.onnx", "8b19aa33674fc55ef6a37f01569be19e1b7fed5057ec1bea483c19d3ef07e4ea", 37_776_818),
        ModelFile("decoder", f"{_KULAK}/decoder.int8.onnx", "ef9ae1cc76112970f959da1351b702436ace8a3c94e7631952ba54cb4c806919", 3_955_864),
        ModelFile("joiner", f"{_KULAK}/joiner.int8.onnx", "526499204410eb962dac609aed2140dbeff8d5f7e98037c187d735031ef80664", 1_247_562),
        ModelFile("tokens", f"{_KULAK}/tokens.txt", "af3092629f214e420ee9a4b563663227cd1998cdd23e1a08a41d489142499c03", 10_138),
    ],
)
CANDIDATES.append(_KULAK_HF)
# The app's Turkish engine for phones too slow or small for turbo since #259 (SttEngineCatalog.KULAK_TR): the same
# four files re-hosted byte for byte as engines-repo release v26, run as the app runs them, without a gain (#245:
# gains 1-16 within 0.3 points at the app's levels). Until v26 is published (Max's yes), fetch kulak-tdt-hf and
# copy its files to models/kulak-tdt.
ENGINES.append(Engine(
    id="kulak-tdt", family=NEMO_TRANSDUCER, repo=ENGINES_REPO, revision="v26", languages=("tr",),
    github_release=True, files=[ModelFile(f.role, f.name, f.sha256, f.size) for f in _KULAK_HF.files],
))

# Oruk AI's Orukeet r3 (weights CC-BY-SA-4.0 over NVIDIA's CC-BY-4.0): Parakeet TDT 0.6B v3 with half its
# encoder's depthwise conv filters replaced by fitted, frozen Gabor kernels, then retrained. Its own sherpa-onnx
# int8 export, in Parakeet v3's layout; run as the app runs Parakeet (0.3 s tail padding).
_ORUKEET = "onnx/sherpa-v0.1.0-int8"
CANDIDATES.append(Engine(
    id="orukeet", family=NEMO_TRANSDUCER, repo="oruk/orukeet", revision="d16ded2f365a5d58aca5cebab3da2afe52d49b15",
    languages=EU25, files=[
        ModelFile("encoder", f"{_ORUKEET}/encoder.int8.onnx",
                  "7b55f2a504a20a8e462899f5befd45f4a1784948d76ed0127902d9cf39405487", 653_182_378),
        ModelFile("decoder", f"{_ORUKEET}/decoder.int8.onnx",
                  "c185c2afb4c77c94bb1314807ecb3dc1623057a3dc540b83e10301af9bf4cfca", 11_845_332),
        ModelFile("joiner", f"{_ORUKEET}/joiner.int8.onnx",
                  "1a7e90abf7172d926dd7e2edac2a5d5035c24dfb641a15e131d57b6a5f63cdd3", 6_355_335),
        ModelFile("tokens", f"{_ORUKEET}/tokens.txt",
                  "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939),
    ],
))

# Meta's Omnilingual ASR 300M CTC v2 (Apache-2.0, 1,600+ languages), k2-fsa's int8 sherpa-onnx export, published
# only as a tarball in sherpa-onnx's `asr-models` GitHub release (its HF repo is empty). CTC: no language
# option, lower case, no punctuation; Meta's pipeline takes clips under 40 s (the VAD's segments are shorter).
# Scored on the Indic sets (beside Shruti), the languages turbo can't write, and a few the app serves well
# (#175), and on every language turbo is recommended for (#180). The app's engine since #184: its two files
# extracted from the tarball and re-hosted byte for byte as engines-repo release v17, as SttEngineCatalog pins
# them. The harness still fetches the tarball (the same bytes), so it runs before v17 is published.
_OMNI = "sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05"
ENGINES.append(Engine(
    id="omnilingual-300m-ctc-v2", family=OMNILINGUAL_CTC, repo=ENGINES_REPO, revision="v17", github_release=True,
    languages=("as", "bn", "gu", "hi", "kn", "ml", "mr", "ne", "pa", "sd", "ta", "te", "ur",
               "am", "ka", "km", "lo", "my", "en", "es", "tr",
               # #180: the other languages Whisper turbo is recommended for, with FLEURS or SVQ sets.
               "nb", "he", "fa", "sw", "th", "hy", "id",
               # #207: GigaAM-Multilingual-v2's languages that only turbo serves today.
               "kk", "ky", "uz", "be", "tg", "az"),
    files=[
        ModelFile("model", f"{_OMNI}/model.int8.onnx",
                  "e3042b2f3b3ef0af2211bf99d2b4bf94a21f5ac0e9898827e7dd6d003a860e91", 365_841_453),
        ModelFile("tokens", f"{_OMNI}/tokens.txt",
                  "7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6", 90_630),
    ],
    archive=(f"https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/{_OMNI}.tar.bz2",
             "951b32409aade32bd525310bb39e9666773ba3fc611a39e817f620936d76c631", 292_313_120),
))

# Chinese candidates (#206; data-curator research/asr-zh-and-trending-2026-12.md §1), harness only, scored on
# fleurs-zh and aishell1 against Cohere Nano and Qwen3-ASR 0.6B. docs/benchmarks/2026-12-chinese-candidates.md.
# X-ASR-zh-en (GilgameshWind, Apache-2.0): icefall cache-aware streaming Zipformer2 RNN-T, 0.16B, one model
# trained for 160–1920 ms chunks, exported by its authors per chunk size in fp32 only. Punctuation and casing.
_XASR_REPO, _XASR_REV = "GilgameshWind/X-ASR-zh-en", "689ff18c584d29910da37b6fe904db0c1489c9d1"
_XASR = "deployment/models/chunk-960ms-model"
CHINESE: list[Engine] = [
    Engine(id="xasr-zh-en-streaming-960ms", family=STREAMING_TRANSDUCER, repo=_XASR_REPO, revision=_XASR_REV,
           languages=("zh", "en"), files=[
        ModelFile("encoder", f"{_XASR}/encoder-960ms.onnx",
                  "dd9484b7c34c951495f3420f26f9f2ab706e748bc087cd14dfe0b90d3156264f", 592_966_960),
        ModelFile("decoder", f"{_XASR}/decoder-960ms.onnx",
                  "3658368d274a5d5fd39a7ac20c46bed0ad9cfea1f0feddef30d5d89797c1f499", 11_309_084),
        ModelFile("joiner", f"{_XASR}/joiner-960ms.onnx",
                  "03781c98165a2385024c9cecdd2b6b13310d81db23a62c7da420782c2915cf81", 10_260_467),
        ModelFile("tokens", f"{_XASR}/tokens.txt",
                  "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c", 58_806),
    ]),
    # k2-fsa's int8 export of FunASR's streaming Paraformer-large (220M, vocab 8404; its README: converted from
    # ModelScope damo/speech_paraformer_asr_nat-zh-cn-16k-common-vocab8404-online). Apache-2.0. Characters for
    # Chinese, lower-case English words, no punctuation. The id's 600 ms is FunASR's online chunk ([0, 10, 5]
    # frames of 60 ms); it sets the zeros fed before input_finished, as for the transducers.
    Engine(id="paraformer-zh-streaming-600ms", family=STREAMING_PARAFORMER,
           repo="csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en",
           revision="8e40c43232a1c5c66c82111efc5820d3accca11b", languages=("zh", "en"), files=[
        ModelFile("encoder", "encoder.int8.onnx",
                  "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a", 165_462_184),
        ModelFile("decoder", "decoder.int8.onnx",
                  "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f", 71_664_561),
        ModelFile("tokens", "tokens.txt", "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6", 75_756),
    ]),
    # FireRedASR2-AED (FireRedTeam, Apache-2.0), k2-fsa's int8 export of the encoder and its CTC branch only (no
    # attention decoder). The accuracy ceiling, host only: 1.15B, not streaming, inputs up to 60 s.
    Engine(id="fire-red-asr2-ctc-int8", family=FIRE_RED_CTC,
           repo="csukuangfj2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25",
           revision="423be1acfdc5d8aaa5a485fb6263fe4ea8570b06", languages=("zh", "en"), slow=True, files=[
        ModelFile("model", "model.int8.onnx", "ca3dbabd82170110cc0b343c2890866d449984bc9cd92b9a18371ff80a81bb99",
                  775_861_420),
        ModelFile("tokens", "tokens.txt", "1bc613de2112d257e61a349c3e72d1b1a9cf19c33d3ca954197ad2171e5ea07b", 79_172),
    ]),
]

# Our own exports (#206), converted=True: AudenAI's Zipformer transducers (Apache-2.0; auden_206/export.py) and
# Dataocean AI's Dolphin-CN-Dialect CTC branch (Apache-2.0; dolphin_206/export.py), each in fp32 and an int8 copy
# (int8_206.py). The parity checks against PyTorch are in those READMEs and the benchmark doc.
_AUDEN_ZH = ("AudenAI/auden-asr-zh-stream", "60c031ae7be9b3219ebc22388fd22a65ab069c7f")
_AUDEN_ZH_EN = ("AudenAI/auden-asr-zh-en", "ffaa81cfb7c70bc51e897c8eb27b971257ad54ba")
_DOLPHIN_BASE = ("DataoceanAI/dolphin-cn-dialect-base-streaming", "73b8a58aafbe4dbf0fbdc2c8aeadaec2e177200e")
_DOLPHIN_SMALL = ("DataoceanAI/dolphi-cn-dialect-small", "6a9c336e935cb359dcc351f5f5e65c5d075bb855")
_DOLPHIN_TOKENS = ModelFile("tokens", "tokens.txt", "1325172a696c68215206057f74be3fd527f54413173fad55dca04349e5070699",
                            204_074)


def _auden(id, family, src, languages, enc, dec, joiner, tokens):
    return Engine(id=id, family=family, repo=src[0], revision=src[1], languages=languages, converted=True, files=[
        ModelFile("encoder", "encoder.onnx", *enc), ModelFile("decoder", "decoder.onnx", *dec),
        ModelFile("joiner", "joiner.onnx", *joiner), ModelFile("tokens", "tokens.txt", *tokens)])


def _dolphin(id, family, src, model, **tags):
    return Engine(id=id, family=family, repo=src[0], revision=src[1], languages=("zh",), converted=True, tags=tags,
                  files=[ModelFile("model", "model.onnx", *model), _DOLPHIN_TOKENS])


_AUDEN_ZH_TOKENS = ("67352babdf908352d3ce19c4496cb05ca173805616c23b520927117b2c2e2ffa", 18_610)
_AUDEN_ZH_EN_TOKENS = ("d49a754471f998441fc483aa8ecc3ad34ab12c3ea41b5cc6f418232b0d9bba99", 106_689)
CHINESE += [
    # zh-stream at chunk 16 (320 ms; 450 ms of audio per step with its look-ahead), left context 128.
    _auden("auden-asr-zh-streaming-320ms", STREAMING_TRANSDUCER, _AUDEN_ZH, ("zh",),
           ("ca8ed4906f0de600763bb02eec543461516d3fa8295a40002a2bf217bfd70122", 459_664_464),
           ("5020d27feb2ea126228c2da3d2e5bfa487924c63dbeeb93196397108206fc67e", 5_165_085),
           ("9d9dbc64d6bc8762f5c1e902ef7af8904a33d4d8568144a6a8997eb19b137015", 4_104_466), _AUDEN_ZH_TOKENS),
    _auden("auden-asr-zh-int8-streaming-320ms", STREAMING_TRANSDUCER, _AUDEN_ZH, ("zh",),
           ("ad112c8177242e77291386682ea96378659fc83998fa5103c84f6cb43cc8b2ad", 120_581_644),
           ("f41b5d9658cc146add0c2def1a6f656627fabc85220080ad93dbbc787e4d908a", 4_380_352),
           ("385916a2bfa3ce0735b27fa5b3db6a7fc749d5474d73e27de616f95ae872b6a8", 1_033_417), _AUDEN_ZH_TOKENS),
    _auden("auden-asr-zh-en", TRANSDUCER, _AUDEN_ZH_EN, ("zh", "en"),
           ("28a8c8d08a05ed07b5713959f1c502c92a67e2ac055ebd2baa6ec7226aeca492", 613_809_718),
           ("fe5cb775adacb2164658af8152770443cd8e338673fc28119d61e44c8015f606", 21_291_037),
           ("062a872651d1a730bc72604cd3c8ffee946c4c61d6f0c7c904a720858026e456", 20_261_916), _AUDEN_ZH_EN_TOKENS),
    # int8 encoder, fp32 decoder and joiner: their int8 copies end decodes after a character or two.
    _auden("auden-asr-zh-en-int8", TRANSDUCER, _AUDEN_ZH_EN, ("zh", "en"),
           ("e8465b9c2d292a230040c80759beb307032c6d4a1cf85b2074b3bade7f572682", 157_804_444),
           ("fe5cb775adacb2164658af8152770443cd8e338673fc28119d61e44c8015f606", 21_291_037),
           ("062a872651d1a730bc72604cd3c8ffee946c4c61d6f0c7c904a720858026e456", 20_261_916), _AUDEN_ZH_EN_TOKENS),
    # Dolphin base: the streaming checkpoint at chunk 16 (640 ms) with 16 chunks of left context, and the same
    # checkpoint at full context; small (0.4B) at full context only (it has no streaming checkpoint on HF).
    _dolphin("dolphin-cn-base-streaming-640ms", STREAMING_WENET_CTC, _DOLPHIN_BASE,
             ("f1ffc11d3cfaa4a95baed843bef075035080ea992e97bbc69b32251060e6a97b", 261_530_463), left_chunks=16),
    _dolphin("dolphin-cn-base-int8-streaming-640ms", STREAMING_WENET_CTC, _DOLPHIN_BASE,
             ("e18e504355872592eb32844e6960c0daee99b37c83d2bf3b50e3571d95fbb3e2", 81_961_797), left_chunks=16),
    _dolphin("dolphin-cn-base", WENET_CTC, _DOLPHIN_BASE,
             ("f463909a091cb1dda13bcd4a87f667bf87aa9ccb10345939b2fb48c3936e0174", 261_626_289)),
    _dolphin("dolphin-cn-base-int8", WENET_CTC, _DOLPHIN_BASE,
             ("2ee8e5df0b90b2ac6571434694765511bdc737e9e9052d5c15bc3472e7d70fca", 82_117_951)),
    _dolphin("dolphin-cn-small", WENET_CTC, _DOLPHIN_SMALL,
             ("18c4ae8376739cb8f8e2e9ff8bbdd4de058e99176daad68c5227b7b1b2528cbc", 964_838_487)),
    _dolphin("dolphin-cn-small-int8", WENET_CTC, _DOLPHIN_SMALL,
             ("d01c7611f25021b59f68605526053f3ab80aeee98d4fe8e815f4fa7cafddfc27", 273_910_914)),
]
CANDIDATES += CHINESE
# The same files in int8, made by us (int8_206.py, icefall's recipe: MatMul weights to signed 8-bit). The authors'
# card times "sherpa-onnx int8" on a Jetson Nano but publishes no int8 files. The app's Chinese engine since #234
# (SttEngineCatalog.XASR_ZH_EN), on engines-repo release v25; until that is published (Max's yes) the files come
# from int8_206.py (`converted`: fetch_models only checks them). Source: the fp32 engine above (HF commit 689ff18c).
ENGINES.append(Engine(
    id="xasr-zh-en-int8-streaming-960ms", family=STREAMING_TRANSDUCER, repo=ENGINES_REPO, revision="v25",
    languages=("zh", "en"), converted=True, github_release=True, files=[
        ModelFile("encoder", "encoder-960ms.onnx",
                  "ef5189e4971ef590ec38331d55319d7f9f4e92045840bbaaef28e6abbf2b7a13", 154_891_398),
        ModelFile("decoder", "decoder-960ms.onnx",
                  "e8cc7b0f3ab24e28d6cd02be76d06d5a396236202654ab1802547b25445fa1af", 10_524_352),
        ModelFile("joiner", "joiner-960ms.onnx",
                  "c0815405d1721f5b4e54998d1d12fb1bb3543639d830ce350edbc00c930b61f8", 2_581_422),
        ModelFile("tokens", "tokens.txt",
                  "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c", 58_806),
    ],
))

# GigaAM (#207; Sber / salute-developers, MIT): Zapformer encoders with RNN-T heads, exported in sherpa-onnx's
# NeMo-transducer layout by tools/gigaam/export.py, `e2e` head (cased, punctuated). sherpa-onnx runs them as GigaAM
# (`is_giga_am`: Kaldi fbank with 25 ms frames; the models were trained on 20 ms ones, tools/gigaam/parity.py).
# GigaAM-v4: Russian and English. Multilingual-v2: the 21 languages it was fine-tuned on (config.json). App engines
# since #208, on engines-repo releases v22 and v23; until those are published (Max's yes) the files come from
# export.py (`converted`: fetch_models only checks them). Their source checkpoints: ai-sage/GigaAM-v4 @ 180301a1,
# ai-sage/GigaAM-Multilingual-v2 @ c9d7aee4 (NOTICE.md).
GIGAAM_ML_V2_LANGUAGES = ("ru", "en", "kk", "ky", "uz", "be", "fr", "es", "ba", "ka", "hy", "ro", "tk", "az",
                          "tg", "de", "it", "nl", "pl", "pt", "tt")
# The app's hints (#208, SttEngineCatalog's FileRole.LANGUAGE_ENCODER): an encoder graph each, set to that language,
# all reading encoder.int8.weights. export.py writes one for each of the 21 languages, so the harness can also hint
# the rest, which the app runs on the auto slot (encoder.int8.onnx; `--auto`).
GIGAAM_ML_V2_HINT_GRAPHS = {
    "kk": "66009907ff2323dd0d590c9a0897c52af56447078ce205dbdbb69f9c3458d886",
    "ky": "f7718d5aa5fe8b9c8f88642d20a7045ebfc3454d183e0d43c8a2cf4b80f3207d",
    "uz": "d665df954d0ae3cc996c07fbee0a2e90464d0bf4adf7349e9febce9ea7648b65",
    "be": "8210ae99512f4f2d3d373f818fa64aad0f76500013b2f276d0810d67e245e621",
    "tg": "465498298376a1db7eac75308c6ffd8351bd46297b39e8152777a5809cebed05",
    "az": "cf2204bfa9adcbb6d431abff144fe77a4c6d5a3a0561c003ed4b29d1052997ec",
    "hy": "4bac53787d01e39328c21e68b798863f9e189b3e426b723ae001f1bab5e8c87e",
    "ka": "7866683e69dcbef4ba82e2ed8d0c65b41c30f66227f80248a8330bf9ed37de27",
    "ru": "88a9cb94919f28399b49c641d771103c87673702c20b18536287e9b39f1781b6",
}
ENGINES += [
    replace(_nemo_transducer(
        "gigaam-v4-rnnt", ENGINES_REPO, "v22",
        ("a145051019e8a69590f84deba3c957aef3730ccdbead8024eb820610dcd15e89", 240_076_304), ("983746f279073a3da09d397564f64e08c09ad9939298f656cbe0340f711f3177", 1_159_410), ("a3746e1aa426631cd39a5ab48d4e297a966067d306889ff338d131ca1ce2b27e", 696_278), ("4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923", 9_982),
        languages=("ru", "en"), converted=True, github_release=True,
    ), trims_trailing_quiet=True),
    replace(_nemo_transducer(
        "gigaam-multilingual-v2-rnnt", ENGINES_REPO, "v23",
        ("5114ca00f92e86077edb812cc0f3f56ce02e17c2e266a8548183c8856fd32cf5", 2_975_800), ("98bc2d2f0e2a303eb37ec1e1d4e3289dd4e7ec5bb61210a54b43ee8685ad0ed5", 2_120_052), ("3eac418ce92bacd974da2c82ebff913d01a85a68de43147ea3b11c78ad0dbe22", 1_765_856), ("0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1", 40_401),
        languages=GIGAAM_ML_V2_LANGUAGES, converted=True, github_release=True,
        extra=(ModelFile("encoder_weights", "encoder.int8.weights", "7388e251ab0f2ac7cd9f309ce35f3a050f7233b6bf68d3d9ca5eba1d296f2233", 775_085_056),
               *(ModelFile("language_encoder", f"encoder.{lang}.int8.onnx", sha, 2_975_800)
                 for lang, sha in GIGAAM_ML_V2_HINT_GRAPHS.items())),
    ), takes_language_hint=True, language_encoders=True, trims_trailing_quiet=True),
]

# Left the app's catalog in #45 (the v1 lineup) or later. Their files and configs are
# as the app had them, so earlier results stay reproducible.
RETIRED = {
    "distil-small-en", "whisper-tiny-en", "whisper-base-en", "whisper-small-en", "parakeet-tdt-0-6b-v3",
    "parakeet-tdt-0-6b-v2", "parakeet-unified-en-0-6b", "parakeet-unified-en-streaming-560ms",
    "nemotron-3-5-streaming-320ms", "nemotron-en-streaming-560ms",
    # #37 (Max, option A): Nemotron 3.5 stays only as its 1120 ms export, for hi/ar/vi.
    "nemotron-3-5-streaming-560ms",
}
CANDIDATES = [e for e in ENGINES if e.id in RETIRED] + CANDIDATES
ENGINES = [e for e in ENGINES if e.id not in RETIRED]

BY_ID = {e.id: e for e in ENGINES + CANDIDATES}

# SherpaBackends.kt: Qwen3 takes an English language name, Nemotron 3.5 a
# prompt-dictionary key (only ja/zh/vi need a region; the app offers Nemotron
# only hi/ar/vi since #37, so its map has just vi).
# The app's Qwen3 names: one per language it offers Qwen3 for, all 30 since #88.
QWEN3_LANGUAGE_NAMES = {
    "zh": "Chinese", "en": "English", "yue": "Cantonese", "ar": "Arabic", "de": "German",
    "fr": "French", "es": "Spanish", "pt": "Portuguese", "id": "Indonesian", "it": "Italian",
    "ko": "Korean", "ru": "Russian", "th": "Thai", "vi": "Vietnamese", "ja": "Japanese",
    "tr": "Turkish", "hi": "Hindi", "ms": "Malay", "nl": "Dutch", "sv": "Swedish",
    "da": "Danish", "fi": "Finnish", "pl": "Polish", "cs": "Czech", "fil": "Filipino",
    "fa": "Persian", "el": "Greek", "ro": "Romanian", "hu": "Hungarian", "mk": "Macedonian",
}
NEMOTRON_LANGUAGE_KEYS = {"ja": "ja-JP", "zh": "zh-CN", "vi": "vi-VN"}
# Fun-ASR-Nano's prompt takes Chinese language names ("语音转写成日文"), as upstream Fun-ASR does.
FUNASR_LANGUAGE_NAMES = {"ja": "日文", "zh": "中文", "en": "英文"}
# SherpaBackends.kt WHISPER_LANGUAGE_CODES: Whisper's own code where it differs from the app's (Cantonese: #247).
WHISPER_LANGUAGE_CODES = {"nb": "no", "fil": "tl", "jv": "jw", "yue": "zh"}
