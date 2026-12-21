# LibriSpeech clips

Two utterances of speaker 2830 from LibriSpeech test-clean, unchanged:

| file | text |
|---|---|
| `2830-3980-0040.flac` | THE GREETING OF THE APOSTLE IS REFRESHING |
| `2830-3980-0018.flac` | I DID NOT THEN REALIZE THE IMPORTANCE OF THE MINISTRY |

LibriSpeech ASR corpus (c) 2014 by Vassil Panayotov, licensed under the
Creative Commons Attribution 4.0 International License
(https://creativecommons.org/licenses/by/4.0/). Source: https://www.openslr.org/12.
The audio comes from LibriVox public-domain audiobook recordings.

`tests/test_vad_reset_silero.py` joins them, the second 30 dB quieter, to check
that the VAD detects quieter speech straight after louder speech (#239).
