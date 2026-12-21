# meeting-pilot: transcription + diarisation of a long recording (#197)

A pilot for a possible meeting-notes companion app: transcribe a long multi-speaker recording, split it by
speaker with two diarisers, and score both against a hand-built reference on a few excerpts. Desktop CPU
only. Nothing here ships in the app.

| ID | Pipeline | Licences |
|---|---|---|
| ASR | Parakeet TDT 0.6B v3 int8 through the asr-bench sherpa-onnx harness, the app's Silero VAD settings and 0.6 s pre-roll, word times from the model's token timestamps | CC-BY-4.0 model; Apache-2.0 sherpa-onnx; MIT Silero |
| N | NVIDIA Nemotron 3 Diarization, NVIDIA's q8_0 GGUF, run by NeMo-Speech.cpp's CPU build (`--preset v3-offline`) | OpenMDW-1.1 weights; Apache-2.0 runtime (bundles MIT llama.cpp/ggml); Apache-2.0 SentencePiece |
| P | pyannote speaker-diarization-community-1, from a local copy of its gated files, telemetry off | CC-BY-4.0 weights; MIT pyannote.audio |
| P0 | a stand-in in pyannote's style, **not pyannote**: Silero VAD regions, CAM++ (VoxCeleb) embeddings on 1.5 s windows every 0.75 s, spectral clustering with an eigengap speaker count after 3D-Speaker's recipe; no overlap handling | MIT, Apache-2.0 |

Each word goes to the speaker turn that overlaps it most, or else to the nearest turn within 0.5 s, or
else to nobody (`assign`). No speaker counts are given to any diariser.

## Files

- `pilot.py`: `asr`, `p0`, `assign`, `ref` (hand labels → reference turns), `score` (excerpt metrics).
- `nemotron.sh`: N, with GNU time's wall clock and peak RSS.
- `pyannote_run.py` + `setup-pyannote.sh`: P and its CPU-only venv (pyannote.audio 4.0.7, PyTorch CPU wheels).
- `tests/test_pilot.py`: the pure parts (word building, windows, turns, assignment, scoring, reference
  building, answers, clustering on synthetic embeddings).

## Run

From this directory, with the asr-bench venv (`../asr-bench/setup.sh`; it has numpy, scipy, miniaudio,
kaldi-native-fbank and the from-source sherpa-onnx). Pin each stage to the same cores for comparable speed.

```bash
python pilot.py asr rec.mp3 out --model-dir MODELS/parakeet-tdt-0-6b-v3
python pilot.py p0  rec.mp3 out --campplus MODELS/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx
ffmpeg -i rec.mp3 -ac 1 -ar 16000 -c:a pcm_s16le rec.wav
NEMO_SPEECH=.../nemo-speech NEMOTRON_GGUF=.../Nemotron-3-Diarization.q8_0.gguf ./nemotron.sh rec.wav out
./setup-pyannote.sh venv-pyannote
PYANNOTE_METRICS_ENABLED=0 venv-pyannote/bin/python pyannote_run.py rec.mp3 out --pipeline-dir DIR
python pilot.py assign out --rttm out/n.rttm          # -> out/n.words.jsonl, likewise p0, p
python pilot.py ref    out --spec labels.json --ref ref.json [--answers state.json]
python pilot.py score out --ref ref.json --rttm out/n.rttm --rttm out/p0.rttm --rttm out/p.rttm
python -m unittest discover -s tests
```

File pins: the Parakeet files as in `../asr-bench/asrbench/engines.py`; CAM++ sha256 `98daf9bc…a88bb5`
(sherpa-onnx's `speaker-recongition-models` release, as `asrbench/speaker_check.py`); the GGUF from
`nvidia/Nemotron-3-Diarization` at revision `52a43267` (sha256 `08456d9e…c7a3a1`); NeMo-Speech.cpp at
`e790e463`, built with `scripts/configure.sh cpu-diar` and `cmake --build --preset cpu-diar` after placing a
static SentencePiece (v0.2.0 needs `#include <cstdint>` added to `sentencepiece_processor.h` on GCC 15)
under `.deps/sentencepiece`. pyannote's files come from `pyannote/speaker-diarization-community-1` at
revision `3533c8cf`; only a person who accepts its gate can fetch them.

## The reference and the scores

`ref` reads a label spec: per excerpt, time spans that give each ASR word a speaker (later spans win;
`music` marks sung words), music spans, and excluded spans the labeller couldn't settle. A word with no
label is an error. A speaker's words become turns, bridging gaps under 0.5 s. `snippets` in the spec plus
a lab's saved answers (`--answers`) fold confirmations back in. The spec can be a JSON file or a lab page
holding it in `<script type="application/json" id="spec">`.

`score` is DER-style on 10 ms frames over the excerpts only: no collar, overlapping speech scored, labels
matched one to one (Hungarian), excluded spans left out. It also reports false alarms on music, music given
any speaker and music given a host's label, whether each clip voice was kept apart from the hosts, merged
into one, or given no speaker, and the speaker counts.

## Results (2026-12)

One 2 h 19 min podcast episode with two hosts, inserted clips, drops, jingles and music; three excerpts,
16 minutes, 646 s of scored speech and 260 s of music. The episode-specific labels and transcript excerpts
stay internal.

| | N | P0 |
|---|---|---|
| DER (no collar) | 20.8 % | 29.3 % |
| speaker confusion | 1.6 s (0.2 %) | 75.6 s (11.7 %) |
| missed / false alarm | 28.0 s / 105.0 s (46.9 s of it on music) | 64.5 s / 49.2 s |
| music given a host | 0.2 s | 26.3 s |
| clip voices (9) | 6 kept apart, 3 given no speaker | 9 merged into a host |
| speakers found, whole episode | 8 (its cap) | 2 |

Speed on 8 pinned cores of a Ryzen AI Max+ 395, whole episode, CPU only (two runs each, within 2 %):

| Stage | Wall time | × real time | Peak RSS |
|---|---|---|---|
| N | 1:53 | 74× | 2.5 GB |
| P0 | 1:28–1:32 | ~92× | 2.1 GB |
| ASR | 3:21–3:23 | 41× | 2.0 GB |

N's false alarms are mostly padded turn edges and bridged pauses against a word-tight reference. N never
labels music as music: it parks music on a spare slot or on nobody. Its 8 slots filled over the episode, and
one slot held several different clip voices. The reference was built from the transcript (nobody listened):
most uncertain spans are excluded and a few are scored with a stated guess until someone confirms them. It
gives one speaker per word, so it holds almost no overlapping speech, and a diariser that marks real
crosstalk (N does; P0 can't) is charged false alarm for it. A clip voice counts as merged only when a host
also speaks in the same excerpt. P was not run: its files need a person's account.
