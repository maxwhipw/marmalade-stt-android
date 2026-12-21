# long-dictation: does a long session cost more per minute as it goes? (#152)

A 2, 5 or 10-minute dictation (LibriSpeech speech with natural pauses) runs
through the debug app in real time: the debug `ClipMic` plays the clip as
the microphone. The scripts measure how each window of the session behaves:

- end of speech → Final latency, from the session's `SttTiming` lines;
- the process's CPU and main-thread CPU, and its memory (`dumpsys meminfo`)
  every ~10 s, before, during and for 60 s after the session;
- for 10-minute runs, the app's frame stats (`dumpsys gfxinfo`) over minutes
  1–2 and 8–9.5.

A cost that grows with the session's length, rather than with the
utterance's, shows as a later window costing more than an earlier one.
Results: `docs/benchmarks/2026-11-long-dictation.md`. The unit-level check is
`app/src/test/.../speech/LongDictationTest.kt`.

## Setup

```sh
python3 make_clips.py <LibriSpeech>/test-clean clips/     # long2.wav, long5.wav, long10.wav (+ long10.tsv)
```

The device needs a debug build (any `-PdebugIdSuffix` package: set `PKG`)
with the engines installed (`tools/speed-bench/push-models.sh`, or the
`SpeedBenchmarkService` install command), and the microphone granted:
`adb shell pm grant $PKG android.permission.RECORD_AUDIO`. The `service`
surface needs the recognizer probe (`tools/recognizer-probe/`), installed and
granted the microphone too; `keyboard-futo` needs FUTO Keyboard.

## Run

```sh
export SERIAL=<adb serial> PKG=app.marmalade.stt.debug
./run.sh keyboard parakeet-tdt-110m-en clips/long10.wav out/kb-110m-long10
./run.sh service parakeet-ultra clips/long10.wav out/svc-ultra-long10
./run.sh keyboard parakeet-tdt-110m-en clips/long10.wav out/kb-110m-noarena tuning=cpu-noarena
python3 analyze.py out/*/          # --series for every sample and every Final
```

Surfaces:

- `keyboard`: the voice keyboard in Tap to stop (set by `run.sh`; Smart Turn is the default since #235),
  dictating into the debug `SpeechTestActivity`'s field, with Done tapped
  after the clip. Its field is in the app's own process, so the frame stats
  count the field's layout too.
- `keyboard-futo`: the same into FUTO Keyboard's "Try typing here" field,
  another app's process: the app's frame stats are then the panel's alone.
- `service`: the recognizer probe's RecognitionService session, segmented by
  complete silence (8 s), as another app's long dictation (other apps get
  Smart Turn by default).

The taps assume a 1080×2400 screen. Hold the phone's lock for each run, and
keep the screen awake (the script wakes it every 10 s): asleep, the app runs
on the slow cores.

## Reading the numbers

- **Latency** is the mic's lag behind the end of speech when the Final's
  decode began, plus the decode (0 ms when the Final was decoded ahead,
  `speculativeFinal`). An engine slower than real time on the device falls
  behind, whatever the session's length: look at the trend, not the level.
- **Memory**: with the model loaded, the native heap includes ONNX Runtime's
  arena and caches. A phone with 6 GB or more keeps the model for 5 minutes
  after the session (the warm hold, `WarmHold`); the 60 s after-samples then
  still include it. On a 4 GB device or emulator the model goes at once.
- The `keyboard` runs' Java heap includes the clip itself (~57 MB for 10
  minutes, read whole by `ClipMic`), freed after the session.
