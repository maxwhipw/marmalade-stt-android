# asr-bench: host WER benchmark of the app's engines

Measures word error rate for every engine in `SttEngineCatalog.kt` on public
test sets, on a desktop CPU, with the same int8 files and the same sherpa-onnx
configuration the app uses. Accuracy doesn't depend on the device, so these
numbers carry over to phones; speed does, so the RTF here is only relative.
Results from the first run: `docs/benchmarks/2026-09-host-wer.md`.

## What "the same as the app" means here

| App (Kotlin) | Harness (Python) |
|---|---|
| sherpa-onnx v1.13.8 built from source, TTS off, with `third_party/patches/sherpa-onnx` applied, and kaldi-native-fbank v1.22.3 with `third_party/patches/kaldi-native-fbank` (#53) | the same tags and patches, built from source by `setup.sh`, TTS/diarization/binaries off |
| ONNX Runtime 1.28.0 (Android AAR); Arm int8 kernels are exact | ONNX Runtime 1.28.2 (linux-x64, what sherpa v1.13.8's CMake pins). On an x86 CPU without VNNI (AVX2, AVX-512 without VNNI) its int8 kernels saturate, and Whisper turbo looped on half of FLEURS Hebrew there (#104); `backends.exact_int8` turns on `session.x64quantprecision` on such CPUs for the sherpa-onnx recognizers (not Granite's or Smart Turn's own ONNX Runtime sessions) |
| `SttEngineCatalog.kt` files, pinned by revision + sha256 | `asrbench/engines.py` `ENGINES`; `tests/test_engines.py` fails if it drifts from the catalog. `CANDIDATES` are comparison-only engines the app doesn't ship (#25: Parakeet 110M's CTC head, Parakeet v3 fp32, Parakeet Ultra fp32; #29: SenseVoice-Small; `RETIRED`: the engines that left the catalog in #45, with the files and configs the app had). Engines marked `converted` (Parakeet Ultra; the #102 and #107 candidates) are built by `tools/parakeet-ultra/convert.py` (or `tools/transcribepsy/`, `tools/bark/`, `tools/fluid/`, `tools/gigaam/` for #207's GigaAM-v4 and Multilingual-v2, `int8_206.py` for X-ASR's int8 copy), not downloaded: copy its output into `$WORK/models/<id>/` and `fetch_models` only checks the hashes |
| `SherpaBackends.kt` configs: greedy search (`--beam N`: `modified_beam_search` with N paths for a streaming transducer, #245, tags `@beamN`), no input gain (`--input-gain G` multiplies every offline decode's samples, #245; `kulak-tdt-hf`'s default is kulak's card's 8, the app's `kulak-tdt` has none, tags `@gainG`), 2 threads (`--threads`; the app uses 2–4 by device since #20), Whisper tail padding 1000, its per-language token budget (#54; `--no-whisper-budget` turns it off, tags `@nobudget`) and its loop guard (`loop_guard=1`, #104; `--whisper-option loop_guard=0` turns it off), `Phantoms.cutRestart` on every Whisper decode the loop guard stopped (#77, patch 0012's `loop` event; a venv built without 0012 refuses Whisper runs, #159; `--no-restart-trim` gives the model's own text, tags `@norestart`; each clip records `loops_stopped`), 0.3 s of zeros after every Parakeet decode (#25), Canary PnC on, Qwen3's output cap per decode (16 tokens a second + 30, at least 128) and 896-position cache (#50; results before #305 ran on sherpa's fixed 128 and 512, which cut dense languages after about 11 s) | `asrbench/backends.py`, field for field |
| `AudioPreprocessor`: 100 Hz Butterworth high-pass | `session.HighPass` (tested against a port of the Kotlin loop) |
| `SoftAgc` after the high-pass, only without a platform AGC | `session.SoftAgc` with `--soft-agc` |
| Silero VAD: threshold 0.5, min speech 0.25 s, min silence 1.2 s (`SessionOptions.DEFAULT_MIN_SILENCE_SECONDS`; 0.9 s before #43, so results from before #37's review used 0.9), max 28 s, 512-sample windows, a fresh model state after each segment (`SpeechVad.feed` with sherpa patch 0014's `resetModel`, #239; the early VAD reset with the main one) | `backends.silero_vad` + `session.feed_vads`, with the app's bundled `silero_vad.onnx`; a venv built without patch 0014 (no `reset_model`) is refused unless `ASRBENCH_VAD_WITHOUT_RESET=1` (to measure the app before #239) |
| `StreamingSession` (offline families): Final = decode of 0.6 s pre-roll + each VAD segment; stop flushes the VAD; an utterance still going at `UtteranceCap`'s cap (28.6 s; Whisper in Hindi 21 s, #54) is cut at its quietest window (#48); the cut's rest is decoded only if it holds speech (`UtteranceCap.restHasSpeech`: a window or more, not near-silent, its loudest window within 20 dB of the 1.5 s before the cut, #77) | `session.offline_session`, `session.max_decode_samples`, `session.rest_has_speech`; `run.py --max-decode S` tries another cap (tags `@capSs`); every rest is logged as `"rests"`, and `--decode-all-rests` also decodes those only the level rules out |
| `OnlineSession` (Nemotron): 100 ms hops into an OnlineRecognizer stream per VAD utterance, started 1 s before the onset (silence-padded near mic open), `inputFinished` at the segment end | `session.online_session` |

Differences, on purpose:
- Audio comes from files. Each clip gets one gain as a stand-in for the
  platform AGC (RMS to −25 dBFS, at most +30 dB, peak ≤ −1 dBFS), 0.5 s of
  −70 dBFS noise before it (a user taps the mic, then speaks) and 1 s after
  it before "stop" (a user pauses, then taps stop), cut into 100 ms hops. No
  NoiseSuppressor. Why the gain: FLEURS is recorded at about −40 dBFS peak,
  and at that level Silero finds onsets late (dropping first words) and
  holds segments open for seconds after speech ends. `--no-agc` measures
  that; `--no-agc --soft-agc` is a phone without a platform AGC, where the
  app runs its own gain control (`SoftAgc.kt`, ported as `session.SoftAgc`)
  before the VAD. Why the lead-in: a user taps the mic, then speaks.
  `--lead-silence 0` measures speech from the mic's first sample, which the
  app clipped before #15.
- The app's trim at stop (`SpeedKnobs.trimAtStop`, #91) isn't mirrored. The
  VAD needs 1.2 s of silence and a clip gets 1 s after it, so a clip with
  little silence of its own ends by the stop's flush, and its trailing room
  noise, which the app would trim, is decoded too: 0-4 % of the clips in most
  FLEURS sets, about 20 % in LibriSpeech, 60 % in AMI, 57-99 % in VoxPopuli.
  Those columns are slightly pessimistic (the trim gained Parakeet Ultra 0.63
  points on AMI), and `score.py`'s "flushed" counts these clips.
- Live partials are skipped in WER runs; they never change a Final.
  `offline_session(partials=True)` runs StreamingSession's partial
  schedule (#20) on a `SimClock` for `latency.py` (below).
- Near-silence is judged as the app judges it, on the audio before
  `SoftAgc` (#20), and written per Final as `near_silent`, with the level it
  judged as `rms_db` (#57; a `--direct` text gets the whole clip's level);
  scoring doesn't use it. Each Final's own text is in `finals` (#57); `hyp`
  joins them with spaces.
- Engines that take a language hint get the test set's language (as a user who
  picked it). `--auto` runs measure the app's default of auto-detect.
- The sherpa-onnx Python package's `__init__` imports TTS classes, so the
  harness imports the native `_sherpa_onnx` module directly.

## Data

All fetched without an account, from fixed seeded subsets
(`random.Random(14)`). All CC-BY-4.0 except AISHELL-1 (Apache-2.0) and
VoxPopuli (CC0):

| Set | What | n |
|---|---|---|
| `ls-clean`, `ls-other` | LibriSpeech test-clean / test-other (openslr.org) | 200 each |
| `fleurs-en` | FLEURS en_us test (google/fleurs): many speakers, varied mics | 200 |
| `ami-ihm` | AMI meetings, headset mics, test split, utterances ≥ 2 s and ≥ 4 words (edinburghcstr/ami): spontaneous speech, many non-native accents | 200 |
| `ami-long` | the same, utterances ≥ 8 s (#43): long spontaneous turns with pauses inside, for the end-of-turn benchmark | 200 |
| `ami-multi` | turns of 2+ sentences, 8–20 s, rebuilt by joining a speaker's contiguous AMI segments (#43; every AMI segment is one sentence) | 200 |
| `fleurs-es`, `fleurs-de`, `fleurs-fr` | FLEURS es_419 / de_de / fr_fr test | 50 each |
| `fleurs-ja`, `fleurs-zh`, `fleurs-ko` | FLEURS ja_jp / cmn_hans_cn / ko_kr test (#29): punctuated, numbers as digits | 200 / 100 / 100 |
| `fleurs-it`, `fleurs-pt` | FLEURS it_it / pt_br test (#64: the last two UI languages) | 100 each |
| `fleurs-pl`, `-nl`, `-sv`, `-cs`, `-uk`, `-ru`, `-fi`, `-ro`, `-el`, `-hu` | FLEURS test in ten more of Parakeet's European languages (#102: TranscribePsy against Ultra where Canary has no model) | 100 each |
| `fleurs-bg`, `-hr`, `-da`, `-et`, `-lv`, `-lt`, `-mt`, `-sk`, `-sl` | FLEURS test in the last nine of the 25 European languages (#109: Canary 1B v2 against Ultra) | 100 each |
| `fleurs-kk`, `-ky`, `-uz`, `-be`, `-tg`, `-az` | FLEURS test in GigaAM-Multilingual-v2's CIS languages (#207); FLEURS has no Bashkir, Tatar or Turkmen | 100 each |
| `fleurs-he` | FLEURS he_il test (#104: Whisper turbo's Hebrew) | 200 |
| `fleurs-fa`, `-ur`, `-sw`, `-ta` | FLEURS fa_ir / ur_pk / sw_ke / ta_in test (#104: languages only turbo transcribes) | 50 each |
| `vox-de`, `vox-es`, `vox-fr`, `vox-it`, `vox-en`, `vox-pl`, `vox-ro` | VoxPopuli test (`facebook/voxpopuli`, pinned revision, #64; pl and ro #207: a check outside FLEURS for GigaAM): European Parliament speeches, gold transcripts that are one whole sentence. Spontaneous and half-read speech with real hesitation pauses | 100 each |
| `aishell1` | AISHELL-1 test, 20 speakers (openslr SLR33; files from the ungated per-file mirror `shenyunhang/AISHELL-1` at a pinned revision, since the original is one 15 GB tarball): read Mandarin, no punctuation, numbers spelled out | 200 |
| `zeroth-ko` | Zeroth-Korean test (openslr SLR40, via `kresnik/zeroth_korean`): read Korean, no punctuation, numbers spelled out | 100 |
| `kokoro-speech-ja` | Kokoro Speech Dataset v1.3 (kaiidams, public domain; #52): one LibriVox reader of 14 Meiji–Shōwa novels, Aozora Bunko text, automatically aligned. Literary read speech | 200 |
| `homophones-ja` | 76 sentences whose target words share a reading with other words (`homophones-ja.tsv`), read by two Kokoro-82M voices (#52). **Synthetic**: a kanji-choice check | 152 |
| `dictation` | 40 dictation sentences (`dictation.tsv`: names, numbers, dates, times, money, file names, emails, URLs), synthesised with Kitten TTS. **Synthetic**: a formatting check, not an accuracy truth | 40 |
| `bgspeech-10db`, `-5db`, `-0db` | the first 100 `ls-clean` utterances with another voice in the room (#107, `make_bgspeech.py`): a LibriSpeech test-other speaker talking from 0.5 s before to 0.5 s after the target, 10 / 5 / 0 dB below it. **Mixed**: words from the other voice count as insertions | 100 each |
| `svq-bgspeech`, `svq-clean` | Google's Simple Voice Questions (google/svq 2.0.0, CC-BY-4.0, no account; #107, `make_bgspeech.py --svq`), en_US: short spoken questions recorded on phones while a podcast, talk radio or video played on another device nearby, and in quiet | 300 each |
| `disfl` | DisfluencySpeech test (amaai-lab/DisfluencySpeech, Apache-2.0, no account; #110, `python -m asrbench.disfluency prepare`): one voice actor re-performing Switchboard utterances with their fillers, false starts and repeats. Reference: every word spoken (transcript A); the manifest also holds the cleaned transcript C and the annotation | 250 |
| `noise` | six 10 s clips without speech (silence, white/pink noise, clicks, mains hum) | 6 |
| `noise-short` | 1, 2 and 4 s clips without speech (#57): digital silence, the −70 dBFS mic floor, room tone, a breath, a tap, clicks, hum. The length of a VAD false trigger plus the pre-roll, for `--direct` runs | 21 |

**Japanese real speech is FLEURS plus the Kokoro Speech Dataset** (#52).
JSUT and JVS audio is licensed for non-commercial research and personal use
only. ReazonSpeech is limited to analysis under Article 30-4 of Japan's
copyright act, and its HF repo is gated behind a click-through that needs an
account; an ungated mirror of its test split exists, but using it would skip
the licensor's acceptance step, so it isn't used (head's ruling on #52).
FLEURS-ja gets 200 utterances. The Kokoro Speech Dataset is one speaker
reading old novels, so it complements FLEURS rather than replacing a
dictation set. **AISHELL-1** is Apache-2.0 on
openslr.org, but the same page also says "The data is free for academic use";
it is kept in its own column so it can be dropped.

**Common Voice is not included.** Mozilla moved it to the Mozilla Data
Collective, which needs an account, and the `mozilla-foundation` datasets are
gone from HuggingFace. Ungated third-party mirrors exist, but re-hosting goes
against Common Voice's download terms, so they aren't used. `fleurs-en` and
`ami-ihm` cover speaker, accent and mic variety instead.

## Run it

Everything big lives in a scratch directory `$WORK` outside the repo (models
~5.5 GB, downloaded test sets ~6.5 GB). Nothing there is committed.

```sh
export WORK=/path/to/asr-bench-work            # any scratch dir with ~15 GB free
tools/asr-bench/setup.sh                               # venv + patched sherpa-onnx from source (GPL guard included)
cp app/src/main/assets/vad/silero_vad.onnx "$WORK/"
cd tools/asr-bench
$WORK/venv/bin/python -m asrbench.fetch_models --work $WORK     # every catalog engine, sha256-checked
$WORK/venv/bin/python -m asrbench.prepare_data --work $WORK     # LibriSpeech, FLEURS, AMI
$WORK/venv/bin/python -m asrbench.make_synthetic --work $WORK noise noise-short dictation   # needs marmalade-tts kitten
# decode the English sets with every engine the app rates on them, then print the tables
WORK=$WORK PHASE=en GAME_CHECK=/bin/false ./run_261.sh
$WORK/venv/bin/python -m asrbench.score --work $WORK --results results-261
```

`run_261.sh` made the app's current ratings ("Full rerun of every shipped engine" below, with the other languages'
phases and the scorer that reproduces the ratings). It runs up to 4 jobs at a time (`P`) within a memory budget
(`MEM_BUDGET`, GB), each one recognizer with 2 ONNX Runtime threads, and is resumable. `DRY=1` prints a phase's jobs,
and so the sets to give `prepare_data`. `GAME_CHECK` is a command that holds the jobs back while a game runs;
`/bin/false` means never (without one, they wait). Per-utterance hypotheses land in
`$WORK/results-261/<engine>/<set>.jsonl`, the tables in `$WORK/results-261/summary.md` and `summary.json`.

Single runs: `python -m asrbench.run --work $WORK --engine <id> [--auto|--direct] <sets...>`.
`--direct` skips the VAD and feeds each clip straight to the model (what a VAD
false trigger would hand it). Variants are tagged in the file name next to
the default run: `--preroll 1.0` (seconds kept before Silero's onset; the
app's 0.6 s offline / 1.0 s streaming otherwise) → `@preroll1s`,
`--lead-silence 0` → `@lead0s`, `--no-agc` → `@noagc`, `--soft-agc` →
`@softagc`, `--tail-padding 0.5` (seconds of zeros after each offline decode;
the app's 0.3 s for Parakeet, none otherwise) → `@tail0.5s`. `--limit N`
decodes only the first N utterances of each set, for engines too slow for the
full set (#25's streaming Parakeet Unified). `--hint LANG` gives the engine
that language hint instead of the set's (→ `@hint-LANG`; #57 runs the noise
sets once per language), and `--auto` with `--direct` tags `@direct@auto`.
A set in a language the engine isn't scored on is skipped. Whisper turbo is
scored on every language the app offers its hint for
(`engines.WHISPER_TURBO_HINTS`, `SttEngineCatalog.WHISPER_TURBO_HINTS`, #159),
so such a set runs hinted, as for a user who picked the language; any other
language runs with `--auto`, the app's Auto. `score.py` adds a comparison table per variant. `--results DIR`
writes to another directory under `$WORK`, and `score.py --results DIR
--baseline OTHER` compares a variant with another run's defaults (the app
before a fix vs after it).

**Regression check after a pre-roll or session change** (#18):
`python -m asrbench.regress --work $WORK [--preroll 0.8]`. It decodes the 16
AMI clips on which Parakeet returned nothing in #15 (silence before an abrupt,
mid-word start) with every offline NeMo engine, after 0.5 s and 1 s of
lead-in, and exits 1 when an engine has more empty results than at the app's
settings (Parakeet v3 1 and 2 since #25's tail padding, the other Parakeets
and Canary 0). A few minutes. At a 0.8 s pre-roll Parakeet v3 had 14 and 9
(#15, before the padding). Run it after changing the pre-roll or the tail
padding too.

**Regression check after a VAD change** (#239):
`python -m asrbench.level_jump prepare --work $WORK` builds the `level-jump`
set from `fleurs-en` once: 20 pairs of sentences, the first at −25 dBFS and
the second 0, 10, 20 or 30 dB quieter straight after it, with no pause.
`python -m asrbench.level_jump check --work $WORK` runs the app's VAD alone
over it (with the AGC stand-in and with SoftAgc) and exits 1 when its
segments cover less of the quieter sentence than `level_jump.BUDGET` on
average, or any pair below `PAIR_FLOOR` (0.5). Before
sherpa patch 0014 (a fresh Silero state after each segment) the cover fell
to 0.57 at 20 dB and 0.22 at 30 dB; with it, 0.86 and 0.81. A minute; no
engine. `run.py … level-jump` decodes the set, and `level_jump score` counts
the quieter sentence's words kept. Results: `docs/benchmarks/2026-12-level-jump.md`.

**End of speech → Final latency** (#20):
`python -m asrbench.latency --work $WORK [--set ls-clean] [--scale 0.79]`.
Runs the offline loop with live partials on virtual time: hops arrive in
real time and each decode takes what a cost model says (default: distil-small-en
at 2 threads on the Pixel 8a, fitted to the #11 `SttTiming` logs; `--engine
<id>` uses the host's wall time instead; `--scale` multiplies either). Prints
median / p90 / max latency and the first-partial delay for 5, 10 and 22 s
clips. A few seconds with the cost model: only Silero runs.
Since #30 it also prints how far the session fell behind the mic (median
and max over clips of each clip's worst lag) and how many clips the
session's `LagMonitor` called too slow. `--scale 3` is a phone three times
slower than the Pixel 8a; `--no-catch-up` is the app before #30.
`--streaming` runs `online_session` (Nemotron's loop) with an illustrative
per-call cost (`--overhead` s + `--rtf` × audio; no phone measurement of
Nemotron's per-call cost exists yet).

**Partial quality** (#28):
`python -m asrbench.partials --work $WORK --engine <id> [--limit N] [--scale S] [--host-cost] <sets...>`.
Runs the same offline loop with live partials on virtual time, with the real
model decoding, so the partial texts are real and arrive on the Pixel's
schedule (the `pixel-distil-2t` cost model × a per-engine scale from the host
RTFs, `SCALE_VS_DISTIL`; `--host-cost` uses host wall time instead). One run
scores three display policies over the same decodes:
`before` (the #19/#20 app: committed + latest decode, `cleanPartial` without
the tail-repeat cut), `tailcut` (the same text through #28's `cleanPartial`)
and `after` (the #28 app: `PartialStabilizer`, then `cleanPartial`). Per set,
a table per policy: partials shown; partials showing a word or 2–3 word block
repeated 3+ times; flicker (words shown and then taken back, per utterance
and in total); median time from VAD onset to the first word and to the first
word that stays first; and the last partial's WER against the utterance's
Final (what stabilizing must not cost). Partial texts go to
`$WORK/results-28/<engine>/partials-<set>.jsonl` (`--results` to change;
resumable), and `--rescore` prints the tables from those files without
decoding. `--no-agc --soft-agc` feeds the clip at its recorded level
through the app's `SoftAgc`, as on a phone without a platform AGC (the
Pixel 8a); use another `--results` directory for it. The text functions in
`asrbench/partials.py` are ports of
`Phantoms`, `TextPipeline.cleanPartial` and `PartialStabilizer` and must
change with them.

**End of dictation: Pause vs Smart Turn** (#43):
`python -m asrbench.turn --work $WORK [--engine parakeet-tdt-0-6b-v3] ami-ihm ami-long ami-multi`.
Runs every clip through the app's two ways of ending a dictation, on virtual
time: Pause (Silero's minimum silence ends the utterance; 0.2 / 0.5 / 0.9 /
1.5 s) and Smart Turn (a 0.2 s pause proposes the end, pipecat's smart-turn
v3.2 decides, re-checked every 0.5 s, 3 s ceiling; plus threshold, propose
and ceiling variants, `turn.MODES`; `--modes` also takes any
`pause-<s>` or `smart-p<propose>-t<threshold>-c<ceiling>` name, e.g.
`smart-p0.4-t0.6-c1.5`, via `turn.mode_config`; `-e<p>-n<s>` adds an early
check at the propose point that ends the turn only above `e`, the next check
coming at `n` s with the usual threshold, e.g. `smart-p0.5-e0.95-n1.2-t0.7-c2.5`,
#91). `TurnGate` is the rule on its own and
`turn_session` the loop around it; like the app, it cuts a turn still going
at 28.6 s with no segment boundary to end at (#48, mirrored in #54), and
decodes the rest only if it holds speech (`turn.decodable`); a turn in which
a further segment closed after the rest is decoded whatever its level, as the
app's `TurnState.restOnly` (#159; before, a soft speaker's next words after a
cut were dropped with the rest). Ground truth
is AMI's manual word timings and punctuation (`asrbench/ami_words.py` fetches the 23 MB
annotation zip, CC-BY-4.0, into `$WORK/raw/ami/`): a turn ended before the
clip's last word starts is a false cut-off, charged to the pause it happened
in; latency runs from Silero's end of the last speech to the turn end.
Prints per mode: clips cut off, pauses cut by length and by kind
(mid-sentence or after a sentence end), latency, how the last turn ended
(model or ceiling), model checks and their host time, and with `--engine`
the WER of each mode's turns decoded once each. Per-clip turns go to
`$WORK/results-43/turn/<set>.jsonl`; `--rescore` reprints the tables.
`--bench-threads 1,2,4` times one model check per thread count. The model
(`smart-turn-v3.2-cpu.onnx`, BSD-2-Clause, sha256-checked) is copied into
`$WORK/models/smart-turn-v3.2/` from marmalade-stt-cli; it isn't
downloaded. Its features come from `asrbench/whisper_features.py`, pipecat's
numpy port of Whisper's log-mel (matches `transformers`'
`WhisperFeatureExtractor` to 1e-6). Results:
`docs/benchmarks/2026-09-smart-turn-ami.md`. Like StreamingSession, the
gate's "now" is where the VAD is (whole 512-sample windows), not the hop's
end: the model's window ends there and the silence is counted there (#64).

**Smart Turn defaults across languages and silence** (#64):
`python -m asrbench.turn_defaults --work $WORK <sets>`, then `--rescore`
(`--max-speech 5` keeps short requests only). The same gate on the app's
three Patience levels (`turn_defaults.PATIENCE`), Pause 1.2 s and two
in-between candidates, on AMI, FLEURS (`fleurs-it`/`fleurs-pt` added for
the UI languages) and VoxPopuli (`vox-de/es/fr/it/en`: parliament speeches,
CC0, one-sentence segments; `prepare_data.one_sentence`). Each clip runs
once per silence model (`--silence room,n70,n90,zero`): as recorded, or
with every pause and the lead/tail replaced (`quieten`, a noise-suppression
stand-in) by white noise at -70 / -90 dBFS or by digital zeros. Sets
without word timings are scored on Silero's segments
(`segment_reference`). Results in `$WORK/results-64/turn-defaults/`;
write-up `docs/benchmarks/2026-10-smart-turn-defaults.md`.

Tests: `python -m unittest discover -s tests` from this directory
(`test_engines` and `test_partials` need only the standard library;
`test_session`, `test_turn`, `test_turn_defaults`, `test_granite`, `test_cer`
and `test_homophones` need the venv). The merge gate (`tools/dev/test-gate.sh`)
runs the whole suite in the venv `ASRBENCH_VENV` names when anything in
`tools/dev/asr-bench-paths.txt` changed since `origin/main`: the harness and
the app files it reads or ports (`GATE_ASRBENCH=1` forces it,
`tools/dev/test-gate.sh --plan` says whether it would run, and
`tools/dev/gate-plan-selftest.sh` checks that choice). It fails when a test
skips for a missing repo file, since the gate runs in a full checkout.
`test_gate_paths` fails when the harness reads or names a repo file that list
doesn't cover.

**Stale venvs (#250).** Nothing rebuilds a venv when `third_party/patches`
changes, so the shared one ran the pre-#177 loop guard for a month (#256).
`python -m asrbench.venv_check` compares the venv's recorded patch set (the
first line of `$VENV/sherpa-patches`) with the repo's, by setup.sh's rule
(`patch-record.sh`), and prints both hashes and the rebuild command on a
mismatch. `test_venv_check` fails the suite on such a venv, `run.py` refuses
one unless `--allow-stale-venv`, every other bench warns when it loads
sherpa-onnx, and the merge gate fails without rebuilding it. Rebuild the
shared venv when a patches change merges; a branch that changes the patches
is gated with a venv built for it (`VENV=<another name>`).

## Granite Speech 5.0 470M TurboCTC (#26)

A harness-only engine family, not in the app's catalog. sherpa-onnx can't run
Granite, so `asrbench/granite.py` is a plain ONNX Runtime pipeline: a numpy
front-end (log-mel + deltas, 2× frame stacking), the ONNX model, then a CTC
greedy decode with byte-level BPE. It plugs into the same offline session as
the sherpa engines (`transcribe(samples) -> str`), so the VAD, the pre-roll
and scoring are unchanged. Engine ids (`granite.ENGINES`):
`granite-speech-5-470m-ctc` (int8), `-fp32`, and `-qwertz92` (a community
int8 export, checked as a download source). Results and the recommendation
are in `docs/benchmarks/2026-09-granite-spike.md`.

The model files come from an export, not `fetch_models`. The export needs its
own venv with torch and transformers (`granite/requirements.txt`, build time
only, no GPL):

```sh
hf download ibm-granite/granite-speech-5.0-470m-turboctc --revision 286456107c8ba1161f5c22dfe85466402c88333b \
  --local-dir $WORK/models/granite-speech-5-470m-src
cd $WORK/harness-<n>
../venv-granite-export/bin/python granite/export_onnx.py --src ../models/granite-speech-5-470m-src --work ..
```

It writes `$WORK/models/granite-speech-5-470m-ctc{,-fp32}/`, then checks the
numpy front-end against transformers', the fp32 ONNX logits and text against
PyTorch (the model card's path), and int8 against fp32. It exits 1 if the
fp32 text differs. The harness venv needs `onnxruntime` (in
`requirements.txt`). Set `OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1`, or
numpy's BLAS spreads the front-end over every core.

`granite/rtf_ab.py` compares decode speed on the same clips, with the engines
taking turns clip by clip, so load from other jobs lands on all of them. It
takes any engine (streaming ones decode each clip in one stream) and, with
`--lang`, gives each engine the set's language (#29).

## SenseVoice-Small and the CJK sets (#29)

SenseVoice-Small (FunAudioLLM) is a harness-only engine
(`engines.CANDIDATES`, id `sense-voice-small`): sherpa-onnx runs it
natively, so it goes through `backends.OfflineTranscriber` like the catalog's
offline engines (VAD, 0.6 s pre-roll, ITN on for punctuation and digits). The
language hint is the set's language; `--auto` passes "auto". Nemotron 3.5,
Whisper turbo and Qwen3 are also scored on ja/zh/ko.

```sh
cd $WORK/harness-<n>
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-ja fleurs-zh fleurs-ko aishell1 zeroth-ko
../venv/bin/python -m asrbench.fetch_models --work .. sense-voice-small
../venv/bin/python -m asrbench.run --work .. --results results-29 --engine sense-voice-small \
  fleurs-ja fleurs-zh aishell1 fleurs-ko zeroth-ko
../venv/bin/python -m asrbench.score --work .. --results results-29
```

`score.py` scores these sets by character error rate (`asrbench/cer.py`):
NFKC, lower case, Traditional to Simplified for Chinese, punctuation, symbols
and spaces removed. Numbers are left alone, so a second table scores only the
utterances where no reference and no engine's output has a digit (the same
utterances for every engine). Punctuation is scored against FLEURS's
punctuated references as F1 over marks after aligned characters (all
classes, commas, sentence ends).

First visible words: `latency.py --engine <id> --lang <l>` also runs
streaming engines (`online_session` with the real model, each decode costing
its host wall time) and prints a first-text column: from the onset of the
utterance that first shows a word (a letter or digit, not a stray ".") to
that partial or Final. Its end-of-speech column is unreliable on FLEURS,
whose low-SNR padded clips make the speech-end estimate late.

## Does Nemotron 3.5 stay? (#37)

`run_37.sh` decodes the CJK sets and FLEURS Hindi, Arabic, Turkish,
Vietnamese and Norwegian (`fleurs-hi/ar/tr/vi/nb`, 100 each: the most-spoken
languages Nemotron 3.5 covers and Parakeet doesn't) with Whisper turbo,
Nemotron 3.5 560 / 1120 ms and Qwen3-ASR, hinted and with `--auto`. Whisper
turbo needs the byte-level BPE patch (`setup.sh` applies it); results from a
venv built before #37 lose CJK characters.

```sh
cd $WORK/harness-<n>
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-hi fleurs-ar fleurs-tr fleurs-vi fleurs-nb
WORK=$WORK RESULTS=results-37 ./run_37.sh
```

- Whisper turbo takes the hint in the app since #37's review, with Norwegian
  as Whisper's `no` (`WHISPER_LANGUAGE_CODES`, as in `SherpaBackends.kt`),
  and Qwen3 since #88 (`QWEN3_LANGUAGE_NAMES`; it has no Norwegian).
- `score.py` scores these sets by WER after `normalise_world()`. Whisper's
  basic normaliser turns combining marks into spaces, which splits Hindi
  words at every vowel sign. Arabic also drops short vowels and folds alif,
  alif maqsura and taa marbuta forms.

## Japanese engines and the homophone set (#52)

Harness-only Japanese candidates (`engines.JAPANESE`): `parakeet-ja-ctc`
(NVIDIA's Parakeet TDT_CTC 0.6B ja, k2-fsa's CTC export), `reazonspeech-k2-v2`
(icefall offline Zipformer, family `transducer`), `funasr-nano` (Fun-ASR-Nano:
an encoder feeding a Qwen3-0.6B LLM; family `funasr_nano`, prompted with
Chinese language names, "日文"), `qwen3-asr-1-7b` (a community int8 export,
for its memory) and `kotoba-whisper-v2-0` (Kotoba-Whisper v2.0, our own
conversion, below). Results: `docs/benchmarks/2026-10-japanese.md`.

```sh
cd $WORK/harness-<n>
../venv/bin/python -m asrbench.prepare_data --work .. kokoro-speech-ja
../venv/bin/python -m asrbench.fetch_models --work .. parakeet-ja-ctc reazonspeech-k2-v2 funasr-nano qwen3-asr-1-7b
WORK=$WORK RESULTS=results-52 ./run_52.sh
```

**Kotoba-Whisper** is published only as a transformers checkpoint.
`kotoba/convert.py` renames its tensors to openai-whisper's, runs k2-fsa's
`scripts/whisper/export-onnx.py` on it unchanged and writes the int8 files
into `$WORK/models/kotoba-whisper-v2-0/` (its docstring has the command; its
own venv, `kotoba/requirements.txt`, build time only). `--check` compares
transformers and openai-whisper on five FLEURS clips.

**The homophone set** (`homophones-ja.tsv`: id, text, targets as
`word:reading:competitor,…`, `|` between targets) is synthesised by
`homophones/synth.py` with Kokoro-82M in its own venv
(`homophones/requirements.txt`): two voices, jf_alpha and jm_kumo. Kokoro's
package imports its English pipeline, which needs espeak-ng (GPL-3.0); the
script imports `kokoro.model` without it, so espeak-ng is never installed.
It stops if UniDic's reading of a target differs from the TSV's, since the
clip would then test a different word.

```sh
python homophones/synth.py --work $WORK   # in the homophones venv
```

`asrbench/homophones.py` locates each target in the hypothesis (character
alignment) and scores it **correct** (the right kanji), **homophone** (a
listed same-reading word), **kana** (the reading, no kanji) or **other**
(misheard, dropped, or an unlisted form). `score.py` adds that table, and
the list of every target an engine missed, to the CJK section; the set's CER
is scored like any CJK set. Targets come from the TSV, so a corrected
competitor list rescores old results without new audio.

## Whisper turbo speed (#46, #53)

`setup.sh` builds side-by-side venvs for comparing builds: `VENV=venv-x
PATCH_ROOT=<dir with sherpa-onnx/ and kaldi-native-fbank/ patch dirs>`
builds `$WORK/venv-x` from those patches (one build directory per venv,
`$WORK/patched-<venv>`), leaving the shared `venv` alone. Each venv's
`sherpa-patches` records its set (the hash, then the patch names). A Whisper
run needs patch 0012 in it, since the restart trim waits for 0012's loop flag
and would otherwise never fire; without it `OfflineTranscriber` stops with a
message (#159). `--no-restart-trim` runs on such a build, but its
`loops_stopped` counts stay 0 there.

`run.py --whisper-tail-paddings N` (tags `@wtailN`) and `partials.py
--whisper-tail-paddings N` set how many zero feature frames (10 ms each)
sherpa-onnx appends after the speech in Whisper's encoder input; the app's
is 1000 (`SherpaBackends.kt`). The encoder runs on speech + padding, capped
at 30 s, so this is the "shorter encoder window" knob: sherpa's Whisper
export already takes any length. `tail_table.py` lists tail variants (or any
result directories) side by side per set, also re-scored with a repeated
block cut off (`cut_repeats`), and `decode_speed.py` times features and
model per decode against utterance length, with the variants taking turns:

```sh
cd $WORK/harness-<n>
../venv/bin/python -m asrbench.run --work .. --results results-46 --engine whisper-turbo \
  --whisper-tail-paddings 300 fleurs-en fleurs-zh ami-ihm
../venv/bin/python -m asrbench.tail_table --work .. results-46: results-46:@wtail300 fleurs-en fleurs-zh ami-ihm
../venv/bin/python -m asrbench.decode_speed --work .. --engine whisper-turbo --threads 4 \
  --lengths 2,5,10,20 --whisper-tail-paddings 1000,600,300 --out ../results-46/speed.jsonl
```

`engines.DRAFTS` are multilingual Whisper tiny and base, measured as hidden
drafts for turbo's live partials. Results: `docs/benchmarks/2026-10-turbo-speed.md`.

## Re-quantised and fine-tuned turbo variants (#55)

A variant is a directory holding the engine's three files under their
catalog names (symlinks are fine). `run.py --model-dir DIR --variant TAG`
decodes with it and tags the output `@TAG`; `--no-arena` turns ONNX
Runtime's CPU memory arena off as the app's `OrtTuning` `-noarena` does
(tags `@noarena`). `decode_speed.py --variant LABEL=dir:DIR,arena:off,
threads:N,mnt:N,tail:N` (repeatable) times named variants taking turns;
`mnt:1` stops every decode after one token, so it times the encoder plus one
decoder step (the decoder's share is the full decode minus that).
`paired.py` compares tagged runs against a baseline per set: the error-rate
difference with a 95 % paired bootstrap interval, utterances worse/better,
hypotheses changed, and runaways (a repeated block, `cut_repeats`):

```sh
cd $WORK/harness-<n>
../venv-54/bin/python -m asrbench.run --work .. --results results-55 --engine whisper-turbo \
  --model-dir ../models-55/v-int8-h8 --variant int8-h8 --limit 100 fleurs-ja ami-ihm
../venv-54/bin/python -m asrbench.paired --work .. --results results-55 --engine whisper-turbo \
  --variants @int8-h8 fleurs-ja ami-ihm
../venv-54/bin/python -m asrbench.decode_speed --work .. --engine whisper-turbo --threads 4 \
  --variant int8 --variant 'enc=mnt:1' --variant 'h8=dir:../models-55/v-int8-h8'
```

`paired.py --base-engine OTHER` takes the baseline from another engine's
results instead (#102), to compare two engines on the same utterances.
`memory.py` measures one offline engine's own memory in a fresh process:
resident after load and peak while decoding a 27 s piece, both minus the
process's baseline (the speed bench's peak − baseline rule, #47); `--no-arena`
measures it lean, as the app runs an engine on a phone it fits only that way.

`turbo/quantize.py` re-quantises turbo's files with ONNX Runtime's
`MatMulNBits` quantiser (its own venv, `turbo/requirements.txt`, build time
only): k2-fsa's export leaves the decoder's LM head fp32 (a MatMul on a
transposed weight that `quantize_dynamic` skips); `--head 8 --gather8` makes
it and the token embedding 8-bit, and `--bits 4` re-quantises every MatMul of
the fp32 export. Its docstring has the commands; `tests/test_turbo_quantize.py`
runs in that venv.

`kotoba/convert.py --model acft-whisper-turbo` converts Mahmoud Ashraf's
audio-context fine-tune of turbo (`MODELS` pins it) the same way as Kotoba:
turbo's shape, exported as `turbo`. Its `--check` borrows turbo's
`generation_config.json`, which the fine-tune's repo lacks. Results:
`docs/benchmarks/2026-10-turbo-faster.md`.

## TranscribePsy-250M-EU (#102)

`transcribepsy-250m-eu` and `transcribepsy-250m-eu-en` are harness-only
candidates, exported by `tools/transcribepsy/export.py`: the same model with
Tether's language adapters folded into the encoder (every language but English)
and without them (its English path). `transcribepsy-250m-eu-sub` is the
8-language variant (`export.py --model eu-sub`, one encoder). `run_102.sh` runs
them against Ultra, 110M and Canary (`SUB=1` adds the 8-language variant), and
`python -m asrbench.report_102` prints the report's tables and writes its JSON. Results:
`docs/benchmarks/2026-10-transcribepsy.md`.

## `<unk>` and Greek (#105)

`python -m asrbench.report_105` re-reads #109's, #112's and two Whisper turbo runs on FLEURS-el
(`results-105`, its docstring has the commands) and prints `docs/benchmarks/2026-10-unk-greek.md`'s
tables: Greek as the app writes it (`<unk>` handled as `TextPipeline.normalize` does, word-final
ones as ς for the engines the catalog marks), `<unk>` per engine and set, and Canary's leaked
`<|…|>` tokens.

## Canary 1B v2 (#109)

`canary-1b-v2` is a harness-only candidate, exported by `tools/canary-1b-v2/export.py`
(k2-fsa publishes no export). It needs two of the app's sherpa-onnx patches, which
#109 found and #111 shipped (`third_party/patches/sherpa-onnx/`; `run_109.sh` has the
recipe for #109's two venvs):

- `0008-canary-vocab-languages-3962.patch`, upstream sherpa-onnx PR #3962: v1.13.8
  maps only en/es/de/fr to Canary language tokens and decodes every other language
  with `<|en|>`, so the model translates into English.
- `0009-canary-nemo-decoder-positions.patch` (our own): sherpa fed Canary's generated
  tokens at positions 1, 2, 3… where NeMo continues after the prompt, and left out the
  `▁` that NeMo's prompt formatter puts first for canary-1b-v2 (from the encoder's
  `prompt_prefix` metadata). This changes Canary 180M Flash's decoding too
  (`run_111.sh`, `report_111.py`: `docs/benchmarks/2026-10-canary-decoder-fix.md`).

`run_109.sh` runs Canary 1B v2 against Ultra, Canary 180M (English and es/de/fr) and
Whisper turbo (`--hint` with each set's language) on 33 sets, the fp32 and per-channel
int8 controls, and the speed and memory probes; `FIX=1` reruns both Canary models with
the position patch (tags `@nemopos`), plus the int8 split (`SPLIT`: one file int8, the
other fp32), the MatMul-only encoder (`C1B_MM`, `export.py --matmul-only`) and the
export-fidelity runs (`--direct --limit 50 fleurs-lv`, against
`tools/canary-1b-v2/nemo_reference.py`'s NeMo transcripts of the same clips).
`decode_speed.py --variant LABEL=engine:ID` puts another engine in the same turns. `python -m asrbench.report_109` prints the report's
tables and writes its JSON. Results: `docs/benchmarks/2026-10-canary-1b-v2.md`.

Both Canary engines since #117 compute the decoder's cross-attention keys and values once per
utterance, in the encoder (`tools/canary-1b-v2/cross_kv.py`, read by sherpa patch 0011).
`run_117.sh` decodes each engine's sets with the old files (`@base`), the moved K/V (`@kv`) and
the moved K/V plus the int8 output projection (`@kv8`) in one venv; `python -m asrbench.report_117`
prints the paired tables. Results: `docs/benchmarks/2026-10-canary-decoder-speed.md`.

## Decoder loops (#104)

`run.py --whisper-option KEY=VALUE` sets a sherpa stream option on every
Whisper decode (tags `@KEYVALUE`), e.g. `loop_guard=0` for a run without
the loop guard; `--whisper-budget K,C` gives the run's language the token
budget ceil(K·s) + C (tags `@budgetK-C`). `--auto` also runs Whisper on a
set whose language the harness doesn't list for it (#104: Hebrew on
auto-detect). `python -m asrbench.loops --base TAG --variants TAG,...
SETS` prints, per run, the hypotheses holding a loop and ending in one, the
strict and light WER (`loops.light`: Hebrew points and in-word quotes
dropped), the WER of the text the app shows (`loops.cut_loops`, a port of
`Phantoms.cutLoops`) against the base with a paired bootstrap, and the
decode time. Results: `docs/benchmarks/2026-10-whisper-loops.md`.

`python -m asrbench.loop_guard [--old N] [--new N]` (#177) replays the
loop guard's rule (`loop_guard.first_stop`, a port of patch 0007's
`FindWhisperTailLoop` run after every token) on every distinct Final of the
saved Whisper turbo runs (`results*/`), re-encoded with turbo's BPE
(`WhisperBpe.encode`), with two longest blocks (0: any length), and lists
the Finals only the new rule stops or stops earlier. `python -m
asrbench.report_177 --before DIR --after DIR [--show]` compares the same
runs made with two builds (here the old and new patch 0007): texts changed,
guard stops, runaways, decode time and the paired error rate per set.
Results: `docs/benchmarks/2026-11-whisper-sentence-loops.md`.

## Stray words at the end of Whisper decodes (#77)

`python -m asrbench.report_77 restart --results DIR [--tag TAG] SETS` puts
each Final of runs made with `--no-restart-trim` through
`restart.cut_restart` (the port of `Phantoms.cutRestart`) without the loop
condition, an upper bound on what the app trims, and prints the Finals it
changes and the paired WER/CER difference (CER for ja/zh/ko, or every set
with `--cer`). `report_77 rests` reads runs made with `--decode-all-rests`
(tagged `@allrests`; the probe decodes count in `decode_s`) and prints the cut rests, how many the rule before and
after #77 decodes, their level against the speech before the cut, and the
paired difference, listing every rest the level drop skips with its text.
Results: `docs/benchmarks/2026-11-whisper-tail-repeats.md`.

## Token rates and budgets per language (#108)

`python -m asrbench.token_rate [LANGS]` prints Whisper turbo's tokens per
second of speech for every FLEURS language turbo knows: each test reference
re-encoded with turbo's byte-level BPE (`WhisperBpe`, from
`turbo-tokens.txt`) over its speech (5 % of peak), or over the whole clip
where the audio isn't on disk (`--audio LANGS` fetches it). It flags the
languages whose sentences pass Whisper's 224 tokens. Whisper runs now log
each decode as `"decodes": [[seconds, token limit, tokens, language], ...]`
(the tokens re-encoded from the text, as sherpa's Python result can't hand
them back), so a run shows cut decodes and what auto-detect picked.
`python -m asrbench.report_108 --base TAG --variants TAG,... SETS` prints
per run the detected languages, the script of each text, token rates, cut
decodes, WER and CER (`normalise_world`; CER without spaces) with paired
differences; `--samples N` prints texts. Sets: `fleurs-ta-200`, `fleurs-bn`
and 50 clips in each of the other flagged languages (`prepare_data`).
Results: `docs/benchmarks/2026-10-whisper-token-rates.md`.

## Underdog Bark 3.0 and Fluid Speech Mini (#107)

Harness-only candidates built from Parakeet Ultra for English. `bark-3-0-pro`,
`bark-3-0-plus` and `bark-3-0` come from `tools/bark/convert.py` (Conway's Pro
checkpoint, and the Plus and base `.bark` files decoded with Conway's loader), in
Ultra's int8 recipe with a per-channel joiner. `fluid-speech-mini` is FluidVoice's
2/4-bit ONNX build wrapped for sherpa-onnx by `tools/fluid/wrap.py`, weights
unchanged. `run_107.sh` runs them against Ultra and 110M on every English set, the
background-speech sets (`make_bgspeech.py`) and the noise clips, plus three
controls (Bark Pro fp32, a Fluid variant for ONNX Runtime's packed int8 kernels, and
FluidVoice's own `transcribe.py`), then the speed and memory probes.
`python -m asrbench.report_107` prints the report's tables and writes its JSON.
Results: `docs/benchmarks/2026-10-bark-fluid.md`.

## Disfluency removal: Bark 3.0 Clean (#110)

`python -m asrbench.disfluency prepare` builds the `disfl` set from DisfluencySpeech's test split
(`amaai-lab/DisfluencySpeech`, Apache-2.0, no account: 250 clips of one voice actor re-performing Switchboard
utterances, with Switchboard's disfluency annotation). `score` counts, per kind of word (fillers, discourse
markers and editing terms, false starts and repeats, everything else), what each engine left out, with and without
the app's "Remove filler words" list; `fillers --set ami-ihm` is the out-of-domain count on a set whose
references keep fillers. Bark 3.0 Clean runs as `--engine bark-3-0-plus --model-dir <tools/bark/convert.py
--model clean output> --variant clean`. Results: `docs/benchmarks/2026-10-bark-clean.md`.

## 4-bit encoders (#114)

Candidates from `tools/quant4/` (4-bit `MatMulNBits` encoders for Parakeet Ultra and Canary 1B v2, and Moondream's
ternary Parakeet Redux repacked exactly), run as variants of their base engine: each a directory with the base
engine's file names, the encoder linked to the 4-bit file. `ENGINE=<id> VARIANTS="<tag>=<dir> …" ./run_114.sh`
decodes the English sets, the SVQ sets and #112's 28 European sets with the base engine (`BASE=0` skips it) and every
variant; `ENGINE=parakeet-ultra-fp32` gives Ultra's full-precision reference. `python -m asrbench.report_114` pairs
the variants with the base (`--base-engine` takes it from another engine, `--base <tag>` from a variant, and a
variant written `<engine>/<tag>` comes from another engine's results), per set and pooled per group, and writes its
JSON. Results: `docs/benchmarks/2026-10-4bit.md`.

#106 ran Ultra's joiner variants the same way (`tools/parakeet-ultra/joiner.py`): every joiner, the shipped one
included, as a variant directory with `BASE=0`, then `report_114 --base <shipped tag> --variants …`, once with
`ENGINE=parakeet-ultra` (the 4-bit encoder) and once with `ENGINE=parakeet-ultra-int8`. A variant directory can link
everything but the file that changes. Results: `docs/benchmarks/2026-11-ultra-joiner.md`.

## Vocabulary rescoring after the greedy decode (#149)

Can a user's list of names and rare words ("Forgejo", "Siobhan", "metoprolol") fix how our TDT engines write
them, without writing them where they weren't said? `asrbench/vocab.py` re-implements hex's vocabulary rescoring
(anomalyco/hex and anomalyco/transcribe.cpp at `7045d1c`, both MIT; method only, credit in the module's docstring):
the greedy decode is left alone, a candidate finder picks spans of 1–4 written words that look or sound like a
listed term (at most 16 per Final), and each is scored by the transducer on the same encoder frames from the same
predictor state, once as written and once as the term. The term replaces the span when
log P(term) + boost × pieces ≥ log P(heard).

`vocab.TdtModel` runs the engine's own sherpa-onnx files with ONNX Runtime 1.28.0: kaldi-native-fbank features as
sherpa-onnx configures them for NeMo, and sherpa-onnx's `DecodeOneTDT` step for step, keeping the predictor state
before every token. `--parity` decodes each Final with the harness's sherpa-onnx recognizer too. Parakeet Ultra
(the app's 4-bit encoder) writes the same text on 97 % of Finals; the int8 encoders of Parakeet 110M and Bark 3.0
Clean on 81–85 %, because an int8 encoder flips borderline words on float-rounding differences in its input (one
decode in 12 flips under 1e-6 relative noise on the features, with no sherpa-onnx involved). `score` prints
sherpa-onnx's own WER per set next to the Python decode's, so the baselines can be compared as paired numbers.
Window scores are one joiner call per predictor row over the window's frames, as transcribe.cpp does; the int8
joiner quantizes activations over a whole call, so `--exact-columns` (one call per frame and row, the greedy
decode's own rounding) is there to show the decisions don't depend on it.

Terms are encoded with SentencePiece BPE from `tokens.txt` alone (`vocab.Bpe`: merge the adjacent pair whose union
has the lowest id), which matched the sentencepiece package on Parakeet v3's model for 2,100 of 2,100 words.

```sh
cd $WORK/harness-<n>                       # one level under $WORK: the FLEURS manifests use ../raw paths
python -m asrbench.vocab_bench prepare --work $WORK         # vocab.tsv → vocab-terms (200), vocab-lookalike (60)
python -m asrbench.vocab_bench run --work $WORK --engine parakeet-ultra --model-dir <dir with encoder.q4.onnx> \
    --encoder encoder.q4.onnx --parity vocab-terms vocab-lookalike ls-clean fleurs-en ami-ihm
python -m asrbench.vocab_bench score --work $WORK [--boosts 0,1,2,2.5,3,4,5] [--show-new] [--redact]
python -m asrbench.vocab_bench cost --model-dir <dir> [--encoder …]   # joiner: per call vs per column in a row
```

`vocab.tsv` holds 50 listed terms (product names, names from many languages, medications, places) in two carrier
sentences each, and 30 look-alike sentences with ordinary words close to a term ("llamas", "Christopher", "the sink",
lowercase "marmalade"). `prepare` has each read by a Pocket TTS and a Kitten TTS voice through `marmalade-tts`.
**Synthetic**: the voices pronounce a rare name as their text front end guesses. `run` decodes through the app's
offline session with every term active and stores each candidate's two scores, so `score` applies any boost
without decoding again: term recall on `vocab-terms`, wrong term insertions on every set (a listed term written
more often than the reference has it; `--show-new` prints each one), normalised WER per set, and the cost per
Final (candidates, host time, joiner columns with transcribe.cpp's early stop, against the Final's greedy joiner
calls). `run --terms FILE` makes another list the active one (one term per line), and `prepare`/`run --table` take
another sentence table, so a user's own list and sentences can live outside the repo; `score --redact` numbers the
terms instead of printing them. Host time here is mostly
Python and NumPy overhead around the lattice; the joiner columns and predictor steps are what a native port would
run.

**A user's own recordings (phase B).** Real speech has no hand-made reference, and a big model's text is not one
either: Qwen3-ASR 1.7B with the term list as context recited the list back on long segments and dropped words
elsewhere, so it was dropped as a reference. What was said is instead settled per spot. `spots` lists every
(clip, term) where some text writes the term (the set's own text, any `--ref` run, each engine at boost 0 and at
`--max-boost`) or a candidate would win at a boost up to `--weak`; a person confirms how often the term was said in
each, and every other (clip, term) counts as not said. `lab` builds the confirmation page (audio linked in place,
each system's text, a pick pre-filled from `--guess`; the labs server's state file holds clip ids and term numbers,
no terms), `lab-truth` turns the saved state into `--truth` lines, and `score --truth` counts recall and wrong
insertions from them, with `--ref-run`'s text as the WER reference. On clips where no listed term was said, every
change the boost makes is a wrong one, so `score` also prints the WER of those clips alone. A term no text writes
and no candidate reaches stays unseen: recall is over the spots found. `run.py --hotwords FILE` passes a list to
Qwen3-ASR as context (sherpa-onnx's `hotwords` stream option); keep the list short, or it fills the 896-token
context.

```sh
python -m asrbench.run --work $PRIV --results results-ref --engine whisper-turbo --threads 6 <set>
python -m asrbench.vocab_bench run --work $PRIV --results results-149b --engine parakeet-ultra --model-dir <dir> \
    --encoder encoder.q4.onnx --terms $PRIV/terms.txt --threads 2 <set>          # and the other engines
python -m asrbench.vocab_bench spots --work $PRIV --results results-149b --set <set> \
    --ref whisper=$PRIV/results-ref/whisper-turbo/<set>.jsonl --out $PRIV/spots.jsonl
python -m asrbench.vocab_bench lab --spots $PRIV/spots.jsonl --guess $PRIV/guess.jsonl --key <name> --out <dir>
python -m asrbench.vocab_bench lab-truth --spots $PRIV/spots.jsonl --guess $PRIV/guess.jsonl --state <labs state file> --out $PRIV/truth.jsonl
python -m asrbench.vocab_bench score --work $PRIV --results results-149b --truth $PRIV/truth.jsonl \
    --ref-run $PRIV/results-ref/whisper-turbo/<set>.jsonl --redact
```

`$PRIV` is one scratch directory outside any git checkout, deleted when the measurement is done.

## Spoken-command reliability (#153)

How often do the spoken commands ("new line", "scratch that", "period", …) fire where nobody meant one, and how
often do they fail when someone does say one? `asrbench/commands.py` asks the app's own code, not a port:
`commands/build-probe.sh` compiles `:textproc`'s Kotlin sources together with `commands/Probe.kt`, using the
Kotlin compiler a Gradle build has already put in the Gradle cache (no Gradle run), and the probe runs
`Commands.split` and `TextPipeline.process` three ways: commands off, the app's default (editing commands on,
spoken punctuation off), and both on. A command fired when turning its switch on changed the text. Python only
names the phrase (`commands.PHRASES`, which `tests/test_commands.py` checks against `Commands.kt`) and where it
sat; `falsefires` reports any utterance where that naming disagrees with `Commands.split`.

```sh
cd $WORK/harness-<n>                                         # one level under $WORK
commands/build-probe.sh $WORK/cmd-probe                      # needs a JDK; prints the jar's path
python -m asrbench.commands corpus --work $WORK              # reference transcripts → $WORK/data/cmd-text/
python -m asrbench.commands prepare --work $WORK             # commands.tsv → cmd-miss (208 TTS clips)
WORK=$WORK ULTRA=<dir with encoder.q4.onnx> ./run_153.sh     # Ultra, 110M, turbo: cmd-miss + 8 real-speech sets
python -m asrbench.commands falsefires --work $WORK --runs parakeet-ultra@q4,parakeet-tdt-110m-en,whisper-turbo
python -m asrbench.commands misses --work $WORK --runs parakeet-ultra@q4,parakeet-tdt-110m-en,whisper-turbo
```

`corpus` gathers text only, no audio: every LibriSpeech test-clean and test-other transcript (5,559), FLEURS
en_us train, dev and test with each sentence once (1,976), VoxPopuli English (`asr_en.tsv.gz`, the
`original_text` of its train, dev and test segments, 180,504) and the whole AMI corpus's manual transcripts, one
line per annotated segment (83,483). `falsefires` runs them, and the engines' Finals on `ls-clean`, `ls-other`,
`fleurs-en`, `ami-ihm`, `ami-long`, `vox-en`, `svq-clean` and `disfl`, through the probe one utterance at a time
and prints fires per 10k utterances per phrase; where they sat (anywhere, the app's rule; at the start or end;
the whole utterance), which is what a stricter rule would keep; and near misses, phrases a word away from a
command ("scratched that", "periods") that don't fire today.

`commands.tsv` has each of the 13 spoken commands alone (after text already in the field, `before`), at the end of
an utterance, and twice inside one; `prepare` has every row read by two Pocket TTS and two Kitten voices.
**Synthetic**: TTS says a command clearly and without the pause a person might leave around it, and a TTS voice
can mispronounce a short word on its own. `misses` feeds each clip's Finals through the pipeline in order,
starting from `before`, with the command's switch on, and counts per engine whether the command fired, whether
the engine wrote the mark itself instead (it heard "comma" and wrote ","), or neither, listing every miss with the
engine's text.

## Phantom phrases per language (#57)

`run_57.sh` collects what each app engine that writes free text invents for
noise, per language. Every engine decodes the `noise` and `noise-short`
clips whole (`--direct`), once for each language hint the app offers it
(Qwen3: the developer list), with and without the AGC stand-in. Then each
engine reads the first 100 clips of the FLEURS sets it is offered for, with
that language picked, through the app's VAD session: a lead-in that becomes
a segment of its own shows the engine's phrase for the quiet before speech.
`ACFT=<model dir>` adds #55's ACFT turbo.

```sh
cd $WORK/harness-<n>
WORK=$WORK RESULTS=results-57 PY=$WORK/venv-54/bin/python ACFT=$WORK/models-55/v-acft-h8g8 ./run_57.sh
```

`phantoms.py` prints the tables: per engine, hint and text, on how many
clips it came with and without the AGC, and the levels the app would judge
(`rms_db`; below −50 dBFS is near-silent). Texts are compared as the app's
phrase lists compare them (`restart.phrase_key`), and copies of one block
count as that block, with the copy counts in "Copies"; "Clips" counts
distinct clips, digital silence once (#159: 「प्रवाद प्रवाद」 and four
「प्रवाद」 were two texts on 2 clips each, one word on 6 clips). `--mine DIR...` lists the texts
that recur as the first or last Final of a clip in speech runs (also older
runs: for ja/zh/ko it splits the joined hypothesis on spaces). The app's
lists are `Phantoms.WHISPER`, `QWEN3` and `CANARY` in `:textproc`;
results: `docs/benchmarks/2026-10-phantoms.md`.

## Audio cleanup before the VAD and the model (#165, #166)

`asrbench/cleanup.py` asks whether cleaning the mic audio helps the app: DeepFilterNet3 noise
suppression (uncapped, or its attenuation capped at 6 or 12 dB), GTCRN as a comparator, and VoxLock
voice isolation (live mode, or locked to an in-memory sample of the same speaker), each after the
high-pass and SoftAgc, where the app would run it. The cleaned stream feeds the app's offline loop
(`offline_session(hops=...)`) and its end-of-dictation gate (`turn_session(stream=...)`), so a
cleanup that moves where Silero starts or closes an utterance shows up in the WER, the clipped
endings and the turn ends. Noise, a room or a second talker cover the whole mic stream, lead and
tail included. The module docstring lists the cells, candidates and sources; results and the
recommendation: `docs/benchmarks/2026-11-audio-cleanup.md`.

```sh
C=<scratch dir>; NOISE=<openwakeword data dir: backgrounds_test/, eval/tv_room/, rirs/, raw/fsd50k/>
python -m asrbench.cleanup corpus --work $WORK --out $C --noise-root $NOISE [--krisp <Krisp benchmark dir>]
python -m asrbench.cleanup prep --work $WORK --out $C --cands none,softagc,df3-al6,df3-al12,df3,gtcrn \
  --deep-filter <deep-filter 0.5.6 binary> --gtcrn <gtcrn_simple.onnx> --voxlock <dir with enroll.onnx, chunk_int8.onnx>
python -m asrbench.cleanup prep ... --cands vl-live,vl-sample,vl-live+df3-al6     # after vl-live's base exists
WORK=$WORK C=$C JOBS=jobs.txt ./run_166.sh         # decode + turn jobs, paused while a game runs
python -m asrbench.cleanup score --work $WORK --out $C > report.md
```

`run_166.sh` runs the decode and turn jobs a few at a time and stops them whenever its
`GAME_CHECK` says a game is running; every job resumes where it stopped. It also keeps to a memory
budget: at most `P` jobs (6), whose estimated sizes (turbo, Canary 1B and Qwen3 ~3 GB, Ultra ~1.5 GB)
add up to at most `MEM_BUDGET` GB (12), and none starts while less than `MIN_AVAIL` GB (20) is
available. Start it with a raised OOM score so the OOM killer takes the bench before the desktop
(jobs started over ssh can inherit a score that protects them):
`choom -n 500 -- taskset -c <cores> nice -n 19 ./run_166.sh`. `voxlock-parity` checks
`asrbench/voxlock.py` (a port of voxlock 1.3.0's streaming loop) against the package, installed
`--no-deps` on `PYTHONPATH`: the output is identical. The phone cost comes from
`tools/cleanup-phone/` (DF3's and VoxLock's ONNX graphs on the app's ONNX Runtime 1.28, with a
speech engine's encoder decoding alongside).

### DF3 at 6 dB across languages (#172)

`asrbench/df3_langs.py` runs today's pipeline and DF3 at 6 dB in the app's other languages, on the
engines the app recommends for each (`LANGS`, checked against `recommender-snapshot.txt` by the
tests) plus Whisper turbo as the fallback. Its cells are FLEURS test clips clean, with road noise at
0 and 5 dB, kitchen noise at 5 dB and a TV in the speaker's own language at 5 dB, plus SVQ's real
noisy phone recordings where SVQ has the language. The module docstring states the decision rule;
results: `docs/benchmarks/2026-11-df3-languages.md`.

```sh
WORK=$WORK C=<scratch dir> NOISE=<as above> DF=<deep-filter 0.5.6> [LANGS=es,pt,...] \
  choom -n 500 -- \
  taskset -c <cores> nice -n 19 ./run_172.sh      # corpus, prep, references, decode + turn, score
```

`run_172.sh` runs each phase through `run_166.sh`'s queue (paused while a game runs, every step
resumable) and writes `$C/tables.md`. SVQ's parquet files go in `$C/svq-raw/` first (google/svq at
commit 74f17ec9, CC-BY-4.0). `MORE="--more es-road0=400"` adds clips to a cell for a rerun.
`decode` takes an engine's language hint as the app would: Whisper turbo runs Auto in languages it
is offered without a hint, and streaming engines (Nemotron) go through `online_session`.

#169 reran it for Tamil, Gujarati, Kannada and Telugu on Omnilingual ASR, their engine since #184
(`docs/benchmarks/2026-11-df3-omnilingual.md`). `score` judges Omnilingual's texts after the app's
Indic script fold (`app_rows`). Omnilingual decodes on one thread, so `jobs` gives each of its cells a
job of its own, as for the slow engines.

### DF3 at 6 dB under Cohere Nano (#203)

`asrbench/df3_nano.py` asks #172's question again on Cohere Transcribe 2.0 Nano, the app's pick in most of its 14
languages since #202: #172's cells and rule, plus a `quiet` cell (the clean clips at -45 dBFS) and, for English, the
cells #186 used. `cleanup decode` runs the Nano through the venv's own sherpa-onnx (patch 0013), told the language, in
clean mode, as the app does. Results: `docs/benchmarks/2026-12-df3-nano.md`.

```sh
WORK=$WORK C=<scratch dir> NOISE=<as above> SVQ=<#172's svq-raw/> DF=<deep-filter 0.5.6> [MORE="--more es-clean=400"] \
  choom -n 500 -- taskset -c <cores> nice -n 19 ./run_203.sh      # corpus, one job per cell, score -> $C/tables.md
```

Each cell's job makes its cleaned streams, decodes them, runs the end-of-dictation gate and deletes them, so the run
needs about 3 GB at a time instead of 60. `touch $C/pause` stops the jobs as a game does; removing it resumes them.

### Whisper turbo's language hint in #172's cells (#173)

`asrbench/turbo_hint.py` reruns #172's clips with another hint: Indonesian hinted (every cell),
Urdu on Auto (FLEURS clean and SVQ), and 100 FLEURS English clips hinted Indonesian, on Auto and
hinted English. `decode --hint <code|auto>` forces a hint and writes `results/<engine>@hint-<hint>/`;
Whisper rows record the language each Final was decoded in (`langs`). Results:
`docs/benchmarks/2026-11-turbo-id-hint.md`.

```sh
$PY -m asrbench.turbo_hint corpus --work $WORK --out $C --c172 $C172
$PY -m asrbench.cleanup prep --work $WORK --out $C --cands softagc,df3-al6 --deep-filter $DF --workers 6
$PY -m asrbench.turbo_hint jobs --work $WORK --out $C > $C/jobs.txt   # then run_166.sh with JOBS=$C/jobs.txt
$PY -m asrbench.turbo_hint score --out $C --c172 $C172 > $C/report.md
```

### SoftAgc variants (#170)

SoftAgc lifts a quieter background talker along with the user (#166's side finding). The `agc-*`
candidates (`AGC_VARIANTS` in `cleanup.py`) replace today's SoftAgc with a variant, through
`session.SoftAgc`'s keyword arguments: a slower release, a lower maximum gain, or a cap on how far
the gain in a pause may rise over the gain the user's speech got (`below_speech`). They run through
the same `prep`, `decode`, `turn` and `score` steps as the cleanup candidates; `agc-b6+df3-al6` runs
DF3 after a variant. Results: `docs/benchmarks/2026-11-softagc-background.md`. #176 made
`agc-r03m20` SoftAgc's defaults (0.3 dB/s release, +20 dB ceiling), so `softagc` now means that, and
`agc-r3m30` is the gain #170 compared against.

`session.SoftAgc` with no arguments is the app's SoftAgc.kt bit for bit. `softagc-parity/build.sh`
compiles the Kotlin file with the compiler any Gradle build leaves in the Gradle cache (a JDK is the
only other need), and `asrbench.softagc_parity` compares the two on synthetic streams and on any
`--npy` streams you give it (a bench's `prep/_pre/*/*.npy`). `--write` records the Kotlin outputs'
hashes, which `tests/test_softagc_parity.py` checks without a JDK.

```sh
softagc-parity/build.sh $CLASSES
python -m asrbench.softagc_parity --classes $CLASSES [--npy $C/prep/_pre/fleurs/*.npy]
```

### Voice isolation: VoxLock's students and Alkove Focus (#186)

Two cheaper voice isolators against VoxLock, on the same cells and pipeline. `asrbench/voxlock.py` also
runs YamiSukkehirho/voxlock-distill's students (HF revision 5fe7d0f2, plain ONNX from each student's `onnx/`
folder): `x7-live` / `x7q-live` (x7-longcall int8 / q8-mlp, a 256-sample hop), `x5-live` (x5 int8, hop 128)
and `x7-sample`. `voxlock.CHUNKS` pins each chunk file with its enrol graph and hop. `voxlock-parity
--voxlock <student folder> --precision q8-mlp` checks the port against voxlock 1.3.0 with the students'
`voxlock_core_hop256.patch` applied: identical output. `asrbench/alkove_focus.py` runs
alkove-focus-1-preview through Alkove's Python SDK: `alk-none` (no print), `alk-learn` (a print learned
live, a port of the web SDK's learning rule) and `alk-print` (a print from 8 s of the same speaker, held in
memory). Each also runs before DF3 at 6 dB (`<candidate>+df3-al6`). Results:
`docs/benchmarks/2026-11-voice-isolation.md`.

The SDK isn't in `requirements.txt`. Build its wheel from github.com/alkove-ai/alkove (Apache-2.0, a Rust
toolchain and maturin) and unpack it on `PYTHONPATH`; no other package is needed:

```sh
(cd alkove/python && maturin build --release -i $WORK/venv/bin/python -o $WHEELS)
python -m zipfile -e $WHEELS/alkove-0.4.0-*.whl $ALKOVE_PY
WORK=$WORK C=<scratch dir> NOISE=<as above> DF=<deep-filter 0.5.6> MODELS=<dir> ALKOVE_PY=$ALKOVE_PY \
  ULTRA=<Parakeet Ultra's 4-bit files> [KRISP=<Krisp dir>] choom -n 500 -- taskset -c <cores> nice -n 19 ./run_186.sh
```

`run_186.sh`'s header says what `MODELS` holds. The phone cost comes from `tools/cleanup-phone/`:
`ort_hop_bench voxlock ... --hop 256` for the students, and `alkbench/`, a small Rust program that times
Focus and Cue as the SDK's chain runs them, built against Alkove's crates for arm64 Android.

### Owner check for a stored voice print (#187)

With a stored voice print, the app passes the sound through until x7 would lock on, then checks whether the
voice so far is the owner's: a match locks to the print (`x7-lsample`, `voxlock.LiveStream(print_sample=)`),
a mismatch to the voice it just heard (`x7-live`). `x7-lsother` is the same with someone else's print.
`asrbench/speaker_check.py` scores the check with small speaker-verification models (shortlist from
data-curator #113, files pinned by sha256 in `speaker_check.MODELS`): the trial is everything heard up to the
lock (`voxlock.lock_point`, the lock found without running the isolator), the enrolment is the setup sample
the print came from. `report` picks a threshold on one fold of speakers and applies it to the other, then
mixes the decoded `x7-lsample` / `x7-lsother` / `x7-live` outputs as that threshold decides. Results:
`docs/benchmarks/2026-11-speaker-check.md`.

```sh
python -m asrbench.cleanup prep ... --cands softagc,x7-live,x7-lsample,x7-lsother   # then decode, as above
python -m asrbench.speaker_check fetch --models-dir $SV
python -m asrbench.speaker_check score --out $C --models-dir $SV --cells '^(clean|road-5|road-0|talker-near|room|fan-0)$'
python -m asrbench.speaker_check report --out $C [--fa 0.03]
python -m asrbench.speaker_check quantize --models-dir $SV --models campplus   # a venv with onnx
```

sherpa-onnx's `SpeakerEmbeddingExtractor` computes the 3D-Speaker and NeMo features. The WeSpeaker files get
`wespeaker_fbank` (kaldi-native-fbank plus per-utterance mean subtraction): sherpa-onnx 1.13.8 skips that
mean subtraction for WeSpeaker models, which put ResNet34 at about 30 % EER here. Phone cost:
`ort_hop_bench embed <model.onnx> --frames 400` (4 s, fbank not timed).

### Owner check for barge-in (#194)

How fast can the owner check tell the owner talking over a voice assistant from someone else? `asrbench/bargein.py`
scores CAM++ (the app's file, front end and 0.29 threshold) on the first 0.5–3 s after a speaker starts talking
over the assistant's echo, and x7 locked to a stored print on the same streams. The assistant is one track
synthesised by `bargein/synth.py` (Kokoro-82M's `ff_siwis`, the only Kokoro voice the TTS app's consent audit
found consented, through misaki's English G2P without espeak-ng; its own venv, `bargein/requirements.txt`). The
raw echo levels come from the voice lab's own echo meter (`echo_r`, a port of its `echo.ts`): `calibrate` finds
the echo-to-speech ratios at which it reads r 0.6 and 0.88. Results: `docs/benchmarks/2026-11-bargein.md`.

```sh
python bargein/synth.py --out $C --voices-dir $D                 # in the bargein/ venv
python -m asrbench.bargein trials --work $WORK --out $C --noise-root $NOISE
python -m asrbench.bargein calibrate --out $C
python -m asrbench.bargein score --out $C --campplus $SV/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx \
  --x7 $MODELS/x7-longcall-fd64x4-h256 --workers 6                # resumes per trial
python -m asrbench.bargein report --out $C > tables.md
```

### Barge-in onset through x7 (#195)

The barge-in watch's trigger, on #194's streams: x7 locked to the owner's stored print in front, then the voice
lab's onset rule (Silero VAD v5, 100 ms blocks voiced at 0.5, 300 ms of sustained speech; `bargein_onset.py`
ports it from the hub ear's endpointer). It measures the owner's voice-to-trigger latency, triggers from the echo
alone, from a stranger at 0 and −6 dB, and from the owner's own backchannels (short AMI "yeah" / "mm-hmm"
segments), each through x7 and on the raw audio. Phase 2 (`run2`) swaps #194's echo levels for residuals shaped
from a Pixel 6a loudspeaker run (the media path's and the call path's first reply), turns the owner's voice down
0–20 dB during the reply, scores CAM++ on the raw audio as #194 does, and runs the rule before SoftAgc too. It
needs the voice lab's Silero v5 file (`silero_vad.onnx`, SHA-256 `2623a295…`, checked). Results:
`docs/benchmarks/2026-11-bargein-onset.md`.

```sh
python -m asrbench.bargein_onset backchannels --work $WORK --out $C --noise-root $NOISE   # after bargein trials
python -m asrbench.bargein_onset run --out $C --silero $SILERO_V5 \
  --x7 $MODELS/x7-longcall-fd64x4-h256 --workers 6                # resumes per trial
python -m asrbench.bargein_onset report --out $C > tables.md
python -m asrbench.bargein_onset run2 --out $C --silero $SILERO_V5 --x7 $MODELS/x7-longcall-fd64x4-h256 \
  --campplus $SV/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx --workers 6
python -m asrbench.bargein_onset report2 --out $C > tables2.md
```

### Inworld Voice Isolator v1 (#196)

Inworld's dominant-talker isolator against today's pipeline, DF3 at 6 dB and x7-longcall, on #186's cells
(clean, road 5 and 0 dB, fan, TV at 0 dB, a second talker at 0 dB, AMI meetings 10 dB under, Krisp's telephone
recordings), Parakeet Ultra only. `asrbench/inworld.py` runs Inworld's official PyTorch package
(`inworld-voice-isolation` 1.0.0) with its released weights (Hugging Face `inworld/voice-isolator` @ 9b0285b3,
checked against the package registry's sha256), in its own venv because it needs torch: `prep` turns the
`softagc` streams into `inw-rt` (the realtime checkpoint streamed with 20 ms look-ahead) and `inw-off` (the
offline one), `speed` times the realtime stream pushed 20 ms at a time, `macs` counts a forward pass. cleanup.py
then chains DF3 on them (`inw-rt+df3-al6`) and decodes them like any candidate. Only the part a WER decode reads is
processed (the turn tail is copied through), so `cleanup turn` doesn't apply. Results:
`docs/benchmarks/2026-11-inworld-isolator.md`.

```sh
uv venv $IVENV && VIRTUAL_ENV=$IVENV uv pip install inworld-voice-isolation==1.0.0 torch torchaudio \
  --extra-index-url https://download.pytorch.org/whl/cpu --index-strategy unsafe-best-match
$IVENV/bin/python -m asrbench.inworld speed --weights $W --threads 1,2,4,8 --seconds 12
$IVENV/bin/python -m asrbench.inworld macs --weights $W --seconds 24
WORK=$WORK C=<scratch dir> NOISE=<as above> DF=<deep-filter 0.5.6> STUDENTS=<dir with x7-longcall-fd64x4-h256/> \
  ULTRA=<Parakeet Ultra's 4-bit files> KRISP=<Krisp dir with phone_calls/> IVENV=$IVENV WEIGHTS=$W W=8 T=2 \
  [INW="inw-rt inw-off"] choom -n 500 -- taskset -c <cores> nice -n 19 ./run_196.sh
```

The model is slow on a CPU: on the Ryzen AI Max+ 395, 8 workers of 2 threads make about 0.66 s of audio per
second, so the realtime checkpoint's 15,600 s of streams take about 6.6 h and the offline one longer.
`run_196.sh` makes the cells one at a time (voice cells first) and scores only the cells a checkpoint finished.
Batching clips through `isolate_many` gives the same output (max difference 2e-7) but no speed.

## New engines from the November screen (#175)

Four candidates, harness only (`engines.CANDIDATES`), each pinned to the revision its vetting record names:
Udgam Labs' Shruti (`SHRUTI`: one engine per Indic language, `shruti-<lang>`, run through sherpa-onnx's
Moonshine path, family `moonshine`), the oayk Turkish Zipformer (`zipformer-tr-streaming-640ms`, `-320ms`,
and `zipformer-tr-offline` for its full-context export), Orukeet (`orukeet`, a Parakeet v3 post-train in the
same layout) and Omnilingual ASR 300M CTC v2 (`omnilingual-300m-ctc-v2`, family `omnilingual_ctc`, no
language option). Omnilingual's sherpa-onnx export exists only as a tarball in sherpa-onnx's `asr-models`
release: `Engine.archive` names it (URL, sha256, size), and `fetch_models` downloads it, extracts the files by
name and checks each. Results: `docs/benchmarks/2026-11-trending-engines.md`. Since #184 it is the app's engine (re-hosted as engines-repo release v17; the harness still extracts the
tarball, the same bytes). `asrbench.report_184` scores its texts before and after the app's Indic script fold
(textproc `IndicScripts`), from `asrbench.run` results or from a phone's speed-bench JSON.

```sh
WORK=$WORK PHASE='tr tr400 indic omni eu' choom -n 500 -- taskset -c <cores> nice -n 19 ./run_175.sh
python -m asrbench.report_175 --work .. --results results-175 \
    --runs 'whisper-turbo/,shruti-{lang}/,omnilingual-300m-ctc-v2/' fleurs-gu fleurs-kn ...
```

`run_175.sh` writes a job list per phase and runs it through `run_166.sh`'s queue (`asrbench/queued_run.py`
turns the queue's `--out` into run.py's `--results`), Whisper turbo jobs alternating with the small ones so the
memory budget doesn't hold the queue. `report_175.py` takes a baseline per language (`{lang}` in a run
name; a run missing for a set is left out of it), and adds the script check (`report_108.script_class`, now
also for ur/or/en/es/tr), the share of words in Latin script, `--no-digits` (only references without a digit:
these engines spell numbers out) and `--join-apostrophes` (Turkish suffixes after an apostrophe, see the
report). Rows marked ⚑ are engines that trained on FLEURS's train split. Orukeet is scored against Ultra with
`report_114 --engine parakeet-ultra --base q4 --variants orukeet/,parakeet-tdt-0-6b-v3/` on Ultra's
`--model-dir <4-bit files> --variant q4` runs. `fleurs-tr-400` is FLEURS tr_tr test's seeded 400 (the 100 of
`fleurs-tr` among them).

## Cohere Transcribe 2.0 and 2.0 Nano (#199)

A harness-only engine family until sherpa-onnx is patched for it. Our ONNX export
(`tools/cohere2/`, where the export, quantisation, parity checks and host speed are documented) fits
sherpa-onnx's Cohere Transcribe (v1) recognizer; `asrbench/cohere2.py` is that recognizer in Python
with the v2 changes the patch needs (prompt, `<|unklang|>` for auto, token budget, special tokens
dropped, Cohere's own front-end). Engine ids (`cohere2.ENGINES`): `cohere-transcribe-2-0-{fp32,int8,int4}`
and `cohere-transcribe-2-0-nano-{fp32,int8,int4}`, files in `$WORK/models/<id>/` (`encoder.onnx`,
`decoder.onnx`, `tokens.txt`), made by `tools/cohere2/export_onnx.py` and `quantize.py`, not
`fetch_models`. They take the set's language as a hint; `--auto` sends none (`<|unklang|>`);
`--transcript-mode clean` asks for the clean transcript instead of the verbatim one (tags `@clean`). The harness
venv has everything they need (onnxruntime, kaldi-native-fbank, numpy).

The `cohere-transcribe-2-0[-nano]-gguf-{q8_0,q4_k_m}` engines run transcribe.cpp's GGUFs of the same models
(`tools/cohere2/RUNTIMES.md`) through the same session: `cohere2.Cohere2GgufTranscriber` keeps one
`cohere2_serve` process (`tools/cohere2/ggml/cohere2_serve.c`, built by `ggml/build.sh`; its path in
`$COHERE2_SERVE`) with the GGUF loaded and sends it each decode. Files: `$WORK/models/cohere2-gguf/`.
transcribe.cpp has its own front-end and stops a decode at its token budget or on a repeating block (counted per
clip as `loops_stopped`). `run_199.sh` runs #199's accuracy bench through `run_166.sh`'s queue: the quant ladder
(fp32, 8-bit and 4-bit ONNX of both models), the GGUFs, auto-detect, the app's recommended engine per language,
and both 8-bit models in verbatim and clean mode on `disfl` and `ami-ihm`; `run_166.sh` counts the 2B's fp32
files as 9.5 GB, so two never run at once. `tools/cohere2/timestamp_survival.py` times one transcript's words
from the fp32, 8-bit and 4-bit alignment encoders (`export_onnx.py export --alignment`, then `quantize.py
encoder`) and from PyTorch on 100 `ls-clean` and 56 FLEURS clips. `python -m asrbench.report_199 --work ..
--bark results-107 --ts Nano=<json>,2B=<json>` prints every table (`report_199`'s docstring lists them, and how
it decides a text is in another language). Results: `docs/benchmarks/2026-12-cohere-transcribe-2-tables.md`.

```sh
WORK=$WORK PHASE='ladder gguf auto today disfl' COHERE2_SERVE=<build-native>/bin/cohere2_serve \
  taskset -c <cores> nice -n 19 choom -n 500 -- ./run_199.sh
```

## Chinese candidates (#206)

Harness-only engines (`engines.CHINESE`), each pinned to the revision its data-curator record names, scored on
`fleurs-zh` and `aishell1` against Cohere Nano 8-bit and Qwen3-ASR 0.6B:

- `xasr-zh-en-streaming-960ms`: X-ASR-zh-en's own 960 ms streaming Zipformer2 files (fp32);
  `xasr-zh-en-int8-streaming-960ms` is our int8 copy (`int8_206.py`: ONNX Runtime's dynamic MatMul QInt8, the
  recipe icefall uses, model metadata kept), the app's Chinese engine since #234 and so in `ENGINES` (engines-repo
  release v25, `converted` until it is published: copy `int8_206.py`'s output into `$WORK/models/<id>/`).
- `paraformer-zh-streaming-600ms`: k2-fsa's int8 export of FunASR's streaming Paraformer-large, family
  `streaming_paraformer` (sherpa-onnx's online paraformer config).
- `fire-red-asr2-ctc-int8`: FireRedASR2-AED's encoder and CTC branch, k2-fsa's int8 export (family `fire_red_ctc`).
- `auden-asr-zh-streaming-320ms` and `auden-asr-zh-en`, with int8 copies `auden-asr-zh-int8-streaming-320ms` and
  `auden-asr-zh-en-int8`: our exports of AudenAI's Zipformer
  transducers (`auden_206/`); zh-en's int8 set keeps its decoder and joiner in fp32 (their int8 copies end decodes
  after a character or two).
- `dolphin-cn-base-streaming-640ms`, `dolphin-cn-base`, `dolphin-cn-small`, with int8 copies (`-int8` after the model
  name, e.g. `dolphin-cn-base-int8-streaming-640ms`, `dolphin-cn-small-int8`): our WeNet CTC
  exports of Dolphin-CN-Dialect (`dolphin_206/`; families `streaming_wenet_ctc`, `wenet_ctc`).

```sh
WORK=$WORK PHASE='cand base' taskset -c <cores> nice -n 19 choom -n 500 -- ./run_206.sh
WORK=$WORK PHASE=extra EXTRA='auden-asr-zh-en dolphin-cn-small ...' ... ./run_206.sh
python -m asrbench.report_206 --work .. [--runs engine/tag,...]
```

`report_206` prints CER, CER without digits (these engines write numbers as characters), the paired difference
against both baselines, dropped first and last characters, RTF and peak RSS. Results:
`docs/benchmarks/2026-12-chinese-candidates.md`.

## Full rerun of every shipped engine (#261)

`run_261.sh` decodes every `EngineQuality.SCORES` cell again in one run: every engine the app ships, on its shipped
files, on exactly the sets its rows use (phases `en eu cjk world indic cis tr`), plus `qwen3x` (Qwen3-ASR against
Whisper turbo in yue th id fil fa ms mk), `detect` (the Cohere Nano detecting the language on FLEURS el en pl) and
`phrases` (#204's short Polish phrases, the Nano told and detecting). `report_261` reads SCORES back from
`EngineRatings.kt` and scores each cell one way per language, on the text the app shows (word-final Greek `<unk>`
as ς for Ultra and Canary 1B v2, `<unk>` stripped, `Phantoms.cutLoops`, the Indic fold for Omnilingual ASR; Turkish
through the app's cleanup, `report_181`'s `@itn` files). It prints old against new per cell, every quality marker
that changes (`EngineQuality.stars`, ported; `tests/test_report_261.py` checks the bars against the Kotlin),
Parakeet Ultra minus Canary 1B v2 paired (the rule behind `CANARY_1B_V2_RECOMMENDED`), the new rows with a
Qwen3-against-turbo verdict, and the new SCORES cells. `--drop-brackets` scores as before #261 (below).

```sh
WORK=$WORK PHASE='en eu cjk world indic cis tr qwen3x detect' P=4 \
  choom -n 500 -- taskset -c <cores> nice -n 19 ./run_261.sh
WORK=$WORK RES=results-261-pl PHASE=phrases ./run_261.sh
python -m asrbench.report_181 --work .. --results results-261 --probe $PROBE \
  --engines whisper-turbo,nemotron-3-5-streaming-1120ms,qwen3-asr-0-6b,kulak-tdt fleurs-tr-400
python -m asrbench.report_261 --work .. --ratings <repo>/app/src/main/java/app/marmalade/stt/install/EngineRatings.kt \
  --extra tr:kulak-tdt --json out.json [--drop-brackets]
$LID_VENV/bin/python -m asrbench.report_261_detect label --work ..      # lingua-language-detector==2.1.1
python -m asrbench.report_261_detect table --work ..
$LID_VENV/bin/python -m asrbench.report_204 label --work .. --results results-261-pl
python -m asrbench.report_204 table --work .. --results results-261-pl --kind c \
  --runs cohere-transcribe-2-nano cohere-transcribe-2-nano/@auto@noagc@softagc
```

Results: `docs/benchmarks/2026-12-full-rerun.md`.

That run decoded Qwen3-ASR with sherpa-onnx's 128-token cap, not the app's. Phase `qwen3` (#305) runs every Qwen3 cell
again, and `report_305` counts the clips the old cap cut, compares each cell with `SCORES` and lists the stars that
change. Results: `docs/benchmarks/2026-12-qwen3-uncapped.md`.

```sh
WORK=$WORK RES=results-305 LOGROOT=$WORK/logs-305 PHASE=qwen3 ./run_261.sh
python -m asrbench.report_181 --work .. --results results-305 --probe $PROBE --engines qwen3-asr-0-6b fleurs-tr-400
python -m asrbench.report_305 --work .. --ratings <repo>/app/src/main/java/app/marmalade/stt/install/EngineRatings.kt
```

## Scoring

See the docstring of `asrbench/score.py`. In short: corpus WER; Whisper's
English normaliser for English, its basic normaliser for es/de/fr, both with
the words inside ( ) and [ ] kept (#261: Whisper's normalisers delete them,
and FLEURS references hold spoken words there, "80 км (50 миль)"; that cost
every engine 0.5–3 points per FLEURS set, and runs scored before #261 carry
it; `score.KEEP_BRACKETS = False` scores as they did); raw WER
(case and punctuation count) for the dictation set; 95 % bootstrap intervals;
counters for empty output, runaway output, dropped last words, VAD flushes,
and any text on the noise clips.

## Quiet and whispered Polish (#204)

GitHub #36/#37: with Polish set, Parakeet Ultra wrote quiet speech as Hungarian, Slovak, English or Russian.
`asrbench/quiet_sets.py` makes copies of a set: each clip at a phone's normal level (`session.agc`, RMS
−25 dBFS), turned down by L dB, with pink room noise at −70 dBFS (`<set>-q<L>`); `--whisper` replaces the voice
with noise under the same spectral envelope (LPC, a pseudo-whisper; `<set>-w<L>`); `--chunks` cuts each clip at
its pauses into the short phrases (0.6–3 s) a user dictating a few words at a time says (`<set>-c<L>`, `-v<L>`
whispered; no reference text per piece). Run them with `--no-agc --soft-agc`, so only the app's SoftAgc lifts
them; `--soft-agc-1-2-3` is SoftAgc as released up to 1.2.3 (+30 dB, 3 dB/s, before #176; tags `@softagc123`).
`report_204.py label` labels every text with lingua (Apache-2.0, in its own venv), `report_204.py table` prints
WER and how many texts are not Polish, by lingua and by letter (a letter Polish doesn't write; the robust check
on short texts). Short pieces are scored against the Nano's (Polish set) text at normal level.

```sh
python -m asrbench.quiet_sets --work .. fleurs-pl --levels 0 20 30 40        # and --whisper, --chunks
python -m asrbench.run --work .. --results results-204 --no-agc --soft-agc --engine parakeet-ultra fleurs-pl-c30
$LID_VENV/bin/python -m asrbench.report_204 label --work .. --results results-204   # lingua-language-detector==2.1.1
python -m asrbench.report_204 table --work .. --kind c --runs parakeet-ultra cohere-transcribe-2-nano
```

Results: `docs/benchmarks/2026-12-polish-quiet-speech.md`.

## Held to the user's languages (#247)

`run.py --among pl,en` detects among those languages only, as the app does for someone who speaks both (sherpa patches
0018: Whisper, Qwen3-ASR, Cohere Transcribe 2, and 0019: Canary 1B v2; tag `@among-pl-en`), next to the default (told
the set's language) and `--auto`. `--native` runs Cohere Transcribe 2 through the venv's sherpa-onnx, as the app does, instead of
`cohere2.py`. A venv built without the patch is refused for `--among`: sherpa-onnx ignores an option it doesn't know.

```sh
python -m asrbench.quiet_sets --work .. --chunks fleurs-it --limit 40 --levels 0 30     # and --whisper: short phrases
python -m asrbench.run --work .. --results results-247 --no-agc --soft-agc --engine whisper-turbo --among it,en fleurs-it-c0
python -m asrbench.report_247 modes --work .. --engine whisper-turbo      # told, free, held to a set
python -m asrbench.cohere_set_study decode --work .. --out study-247 --among it,en,fr,pt fleurs-it-c0
python -m asrbench.cohere_set_study table --work .. --out study-247   # the Nano's rules on the same decodes
python -m asrbench.language_sessions partials --work .. --engine cohere-transcribe-2-nano --among it,en fleurs-it-q0
python -m asrbench.language_sessions switch --work .. --engine cohere-transcribe-2-nano --among it,en fleurs-it-c0 fleurs-en-c0
$LID_VENV/bin/python -m asrbench.report_204 label --work .. --results results-247
python -m asrbench.report_247 drift --work .. bg cs hr hu sk pl            # Ultra next to Canary 1B v2
```

`asrbench/language_probe.py` reads the language tokens' scores of the Nano and the Canarys: which of them name the
language they hear. The Nano's bonuses come from `tools/cohere2/language_prior.py`. Results:
`docs/benchmarks/2026-12-language-lock.md`.

### Canary 1B v2 among a set (#316)

`canary_set_study.py` makes the choice in Python, so that one decode shows what every rule and set would write, on
#247's kind of sets. `run.py --among` runs what the app does (sherpa patch 0019), and `native` compares it with being
told:

```bash
python -m asrbench.canary_set_study prior --work ..                       # the correction, from noise
python -m asrbench.canary_set_study decode --work .. fleurs-sl-c0 fleurs-en-c0
python -m asrbench.run --work .. --results results-316 --no-agc --soft-agc --engine parakeet-ultra fleurs-sl-c0 fleurs-en-c0
python -m asrbench.canary_set_study table --work ..                       # told against choosing
python -m asrbench.canary_set_study pairs --work .. --bonus bonus.json    # against Parakeet Ultra
python -m asrbench.canary_set_study sets --work ..                        # among two, three and four languages
python -m asrbench.run --work .. --results results-316 --no-agc --soft-agc --engine canary-1b-v2 --among sl,en fleurs-sl-c0 fleurs-en-c0
python -m asrbench.canary_set_study native --work .. --results results-316
python -m asrbench.language_sessions partials --work .. --engine canary-1b-v2 --modes told,among --partial-budget 0 --rtf 0.2 --among sl,en fleurs-sl-q0
```

The bonuses (`CANARY_1B_V2_LANGUAGE_BONUS` in `engines.py`, a copy of the app's) come from `prior`: run it again when
the encoder or decoder changes. Results: `docs/benchmarks/2026-12-canary-language-set.md`.

## Licenses of what the harness pulls in

sherpa-onnx and ONNX Runtime: Apache-2.0 / MIT. Python packages: see
`requirements.txt` (MIT, BSD, Apache-2.0; `opencc-python-reimplemented` is
pure Python, so none of OpenCC's C++ or its bundled marisa-trie) and, for the Granite export venv,
`granite/requirements.txt` (BSD, Apache-2.0, MIT). No GPL or LGPL code is built or
imported: `setup.sh` never fetches espeak-ng and fails if an `espeak`/`piper`
string shows up in the built libraries. Audio is decoded with miniaudio's
public-domain dr_libs, not libsndfile.

#43 adds `asrbench/whisper_features.py`, copied from marmalade-stt-cli, which
ported it from pipecat (BSD-2-Clause, Daily; the license text is in the file's
header), and uses pipecat's smart-turn v3.2 model (BSD-2-Clause) and AMI's
manual annotations (CC-BY-4.0) from `$WORK`, neither committed. Harness only:
none of it is in the APK.

#52 adds three build-time venvs outside the harness's, none of them
reaching the APK: `kotoba/requirements.txt` (torch, openai-whisper, onnx,
onnxruntime, transformers: BSD, MIT, Apache-2.0), and
`homophones/requirements.txt` (Kokoro-82M's code and weights, Apache-2.0;
misaki, Apache-2.0; fugashi with MeCab under its BSD option; unidic-lite,
whose UniDic 2.1.2 is GPL/LGPL/BSD triple-licensed and used under BSD;
pyopenjtalk-plus, MIT, with OpenJTalk under BSD). kokoro and misaki are
installed without their dependencies so that espeak-ng (GPL-3.0) is never
pulled in. The Kokoro Speech Dataset's audio (LibriVox) and text (Aozora
Bunko) are public domain; its clips stay in `$WORK`.

One GPL tool is used at arm's length: the dictation audio comes from
`marmalade-tts kitten`, a separate local program whose Kitten engine
(Apache-2.0 weights) phonemises text with espeak-ng (GPL-3.0). The harness
only runs it as a subprocess and reads its WAV output, which stays in `$WORK`
and is never committed. Using a different TTS means changing
`make_synthetic.dictation`.

#149's `vocab_bench prepare` runs the same `marmalade-tts` program the same way, with its Kitten and Pocket TTS
engines (Kyutai's Pocket TTS weights, CC-BY-4.0); the clips stay in `$WORK`. `asrbench/vocab.py` re-implements
the vocabulary rescoring of anomalyco/transcribe.cpp (MIT, Copyright (c) 2026 The transcribe.cpp authors) and
follows its candidate-finder rules; no code is copied. If the method reaches the app, NOTICE.md needs an entry
crediting transcribe.cpp and hex.

#153's `commands.py` reads text only: FLEURS (CC-BY-4.0), AMI's manual annotations (CC-BY-4.0), LibriSpeech
(CC-BY-4.0) and VoxPopuli's English transcripts (CC0), all kept in `$WORK`. Its miss clips come from
`marmalade-tts` (Kitten and Pocket) as #149's do. `commands/build-probe.sh` runs the Kotlin compiler (Apache-2.0)
from the Gradle cache; the probe it builds is a harness tool and never part of the APK.

#165/#166's cleanup bench runs DeepFilterNet3 through its `deep-filter` 0.5.6 release binary (MIT OR
Apache-2.0, Copyright (c) 2021 Hendrik Schröter) as a subprocess, GTCRN (`gtcrn_simple.onnx`, MIT) through the
harness's own sherpa-onnx, and VoxLock's ONNX files (Apache-2.0, HF arbazsiddiqui/voxlock at 1df3074a) through
`asrbench/voxlock.py`, a port of voxlock 1.3.0's `core.py` (Apache-2.0, Copyright Arbaz Siddiqui). No model file,
mix or cleaned audio is committed. The noise is licence-filtered FSD50K (CC0 / CC-BY), People's Speech (CC-BY 4.0)
and test RIRs (CC-BY 4.0), with per-file credits in the noise set's `attributions/`. The Krisp Voice
Isolation Benchmark (Krisp Technologies, CC BY-NC 4.0) is used for internal evaluation only: its audio and every
output made from it stay in the scratch directory, and nothing is trained or tuned on it. VoxLock saw it
during development, so its Krisp numbers may be optimistic.

#172 adds no code from elsewhere. It reads FLEURS test splits (CC-BY-4.0), Google's Simple Voice Questions
(google/svq, CC-BY-4.0; audio kept in the scratch directory, never committed) and MUSAN's licence-filtered
music test files (public domain / CC-BY, OpenSLR 17) as the bed under its same-language TV.

#175 adds no code from elsewhere. Its models are downloaded into `$WORK` only, never committed: Shruti
(Apache-2.0, Udgam Labs, a modified Cactus Whistle by Cactus Compute), the oayk Turkish Zipformer
(Apache-2.0, per its card), Orukeet (weights CC-BY-SA-4.0 over NVIDIA's CC-BY-4.0) and Omnilingual ASR 300M
CTC v2 (Apache-2.0, Meta; k2-fsa's export). Test data: FLEURS test splits (CC-BY-4.0).

#186 adds YamiSukkehirho/voxlock-distill's student models (Apache-2.0, distilled from VoxLock; HF revision
5fe7d0f2, plain ONNX), run through `asrbench/voxlock.py`, whose hop-256 changes follow the students'
`voxlock_core_hop256.patch` (Apache-2.0); and Alkove (Apache-2.0, Copyright 2026 Eddy Bordi): its Python SDK
built from source (Rust, with pyo3 and its MIT / Apache-2.0 dependencies; no copyleft) and its models
alkove-focus-1-preview (Apache-2.0, with GTCRN's MIT notice), alkove-timbre-1-preview and alkove-cue-1-preview
(Apache-2.0). `tools/cleanup-phone/alkbench` links Alkove's crates at build time. The enrol graphs of VoxLock and
its students carry WeSpeaker's VoxCeleb ECAPA (CC BY 4.0). No model file, wheel or cleaned audio is committed.

#187 adds no code from elsewhere. `asrbench/speaker_check.py` downloads speaker-verification models into the
scratch directory only, never committed, each pinned by sha256: 3D-Speaker CAM++ VoxCeleb (Apache-2.0,
Alibaba's 3D-Speaker; sherpa-onnx's export), WeSpeaker ResNet34 and ResNet34-LM VoxCeleb (CC BY 4.0, WeSpeaker;
sherpa-onnx's export), NeMo TitaNet-S (Apache-2.0, NVIDIA; sherpa-onnx's export) and ReDimNet2 B1 and B2 `vox2-lm`
(MIT, Copyright (c) 2026 Palabra.ai; a community ONNX export, HF lzrhahahahaha/ReDimNet2-ONNX at 04f41495,
which matched the official v1.0.0 weights to 2e-6 here). They run through the harness's own sherpa-onnx, ONNX
Runtime and kaldi-native-fbank (Apache-2.0). All were trained on VoxCeleb, TitaNet-S also on telephone corpora (VoxCeleb: YouTube interviews collected
without the speakers' consent; a provenance note for a recognition model, per data-curator #113).

#196 adds no code from elsewhere. `asrbench/inworld.py` imports Inworld's `inworld-voice-isolation` 1.0.0 package
(Apache-2.0, Copyright 2026 Inworld AI; with torch and torchaudio, BSD-style) from a separate venv, never vendored,
and runs Inworld Voice Isolator v1's released weights (Apache-2.0, with Inworld's NOTICE; Hugging Face
inworld/voice-isolator at 9b0285b3), downloaded into the scratch directory only, never committed. Data-curator's
vetting: usable-with-conditions (ship LICENSE and NOTICE if it is ever bundled).

#204 labels transcripts with lingua-language-detector 2.1.1 (Apache-2.0, Peter M. Stahl), installed alone in
its own venv; it reads text only. The quiet, whispered and short-piece copies of FLEURS (CC-BY-4.0) stay in
`$WORK`.

#245 adds two Turkish candidates, downloaded into the scratch directory only, never committed or re-hosted:
mihu's turkish-stt-66m-v2 (custom mihu Community License 1.0, HF revision e93f4b62; its use in the app is Max's
call, so it is bench-only) and ufak AI's ufakzeka-kulak (Apache-2.0, HF revision 886194bb, credits in its
`ATTRIBUTION.md`). `asrbench/report_245.py` is our own. kulak is the app's Turkish engine for phones turbo doesn't
fit since #259: `kulak-tdt` is now its files re-hosted on engines-repo release v26, run without a gain as the app
runs them, and #245's HF candidate at gain 8 is `kulak-tdt-hf` (until v26 is published, fetch that one and copy its
four files into `$WORK/models/kulak-tdt/`). #245's `kulak-tdt` runs are `kulak-tdt-hf`'s.

## A requantized build against the shipped files (#267)

`report_267.py` pairs a build decoded with `--model-dir --variant` with the shipped files on the same clips: per set and
pooled differences with 95 % intervals, empty, runaway and wrong-script texts, and the lossless rule fixed before the
runs. The results and the commands are in `docs/benchmarks/2026-12-quant-audit.md`.
