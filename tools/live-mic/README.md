# Live-mic pass kit (#169)

Plays pre-mixed speech-plus-noise clips through a phone's own speaker while the app listens with the
real microphone, and compares DeepFilterNet3 on/off with the platform noise suppressor on/off. The
results and the setup are in `docs/benchmarks/2026-11-df3-live-mic.md`.

1. **Clips:** `make_clips.py` (see its docstring) builds 50 WAVs and `clips.json` from #166's corpus.
2. **Build:** a debug APK with its own package (`-PdebugIdSuffix=.<name>`) and `level-log.patch`
   applied (uncommitted: it logs each mic hop's level before SoftAgc, after it, and after DF3 under
   the `C169Lvl` tag). Install it, grant `RECORD_AUDIO`, copy the clips into its `files/test-audio/`
   and the stateful DF3 export (`tools/df3-export`) to `files/df3_stream.onnx` with `run-as`, install an
   engine (`tools/speed-bench/push-models.sh`), select it (`SpeedBenchmarkService --es cmd use --es
   engine <id> --ez keep true --ez setupDone true`) and open the debug `SpeechTestActivity`.
3. **Run:** `driver.py` (see its docstring). Each trial sets the condition through `DebugKnobs`
   (`noiseReduction=df3_stream.onnx`, `platformNs=false`, `platformAec=false`), taps "Listen: ours",
   starts the clip once the session is ready, and records the result, its timing and the levels.
   The echo canceller is off in every condition: the source is the phone's own speaker, which it
   would otherwise cancel. **Since #169 step 3 the app never runs DF3 with the platform suppressor**
   (a session with DF3 opens the mic without it), so `df3` now plays as `df3nsoff`, and a
   `noiseReduction` model runs only where the dictation language's default is on (English is).
   Building the step-2 matrix again needs a test patch that drops that interlock.
4. **Score:** `analyze.py run-*.jsonl` with the asr-bench harness on `PYTHONPATH`.

Set the media volume so clean speech reaches about −45 dBFS before SoftAgc (the `C169Lvl` log's
second column), and restore it afterwards.

## Voice enrolment and the owner check (#189)

`make_enrol_clips.py` builds owners' setup readings and dictations (`plan.json`); `driver.py --plan clips/plan.json
--conds x7,x7e --clipmic` enrols each owner through the debug `VoiceEnrolmentPrototypeActivity`, runs their
dictations with and without the owner check, and deletes the stored voice at the end; `owner_summary.py` scores it.
The phone needs a measured speed (`SpeedBenchmarkService --es cmd probe --ez store true`) or voice isolation stays
off. Results: `docs/benchmarks/2026-11-voice-enrolment-device.md`.

## Which cpuset each entry point gets (#191)

`cpuset_pass.py --entry dictate|ime-own|ime-app|futo-key|svc-app` runs silent ClipMic sessions with DF3 + x7 through
one entry point and records, per session, the process's and every thread's cpuset, ActivityManager's scheduling
group and process state, the screen state, and the session's `Voice isolation:` line (`--watch-warmup` also catches
the warm-up thread; `--knobs` changes the DebugKnobs, e.g. DF3 alone for an A/B). `svc-app`, `ime-app` and `futo-key`
use the recognizer probe (`tools/recognizer-probe`) as the other app; `futo-key` needs FUTO Keyboard's "Disable
built-in voice input" on and our keyboard as the only enabled voice keyboard, set up and restored by hand.
`cpuset_summary.py` makes the table. Results: `docs/benchmarks/2026-11-voice-isolation-cpuset.md`.

## Thread priority and stops on the service path (#193)

`service-path-test.patch` (debug build only, never merged) adds two knobs: `isolationPriority=<nice>` overrides the
priority of x7's capture-thread calls and warm-up thread (the app uses urgent audio, −19; 0 gives the thread its own),
and `isolationStopWindow=<n>` makes the load guard stop x7 at its nth 2 s window after the switch. `cpuset_pass.py
--entry svc-app --alt-knobs "<A>;<B>"` alternates two knob sets session by session, paired by clip, and records the
caller's result; `driver.py --conds df3,x7,x7stop --clipmic` forces a stop mid-utterance. `service_path_summary.py ab`
and `stop` make the tables (with the asr-bench harness on `PYTHONPATH`). Results:
`docs/benchmarks/2026-11-voice-isolation-service-path.md`.
