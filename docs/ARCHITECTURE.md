# Marmalade STT — architecture (stage 1)

Offline, private speech-to-text for Android. It works as the voice-input engine
for FUTO Keyboard, for any keyboard whose mic key uses Android's voice-IME
switch or speech input (the README's "Works with" table lists which, #61), and
for apps that call Android speech recognition. Sibling of
Marmalade TTS (`marmalade-tts-android`, the UI and scaffolding source). The engine is
ported from the Marmalade Android client (the Marmalade monorepo's `apps/android`).
Background research: `docs/RESEARCH-2026-09-22.md`.

## Decisions (settled; change them only deliberately, with the reasons recorded here)

| # | Decision | Why |
|---|---|---|
| D1 | applicationId / package root `app.marmalade.stt` | Matches `app.marmalade.tts`. Can change until first public release. |
| D2 | License **Apache-2.0** (MIT up to 1.2.3; changed in #263, Max 2026-12-20); the APK must stay free of GPL/LGPL. Code contributed under MIT keeps its MIT notice (NOTICE.md). | TTS APK is GPL only because of espeak-ng; STT needs no espeak. Apache-2.0 for its §6 (no rights to the project's name or marks) and its patent grant. |
| D3 | **sherpa-onnx built from source**, linked against `com.microsoft.onnxruntime:onnxruntime-android` from Maven. **Never use the prebuilt sherpa-onnx AAR.** As built (#2): sherpa-onnx v1.13.8 and its 8 FetchContent dependencies are pinned shallow submodules in `third_party/`. `app/src/main/cpp/CMakeLists.txt` builds fully offline (`FETCHCONTENT_FULLY_DISCONNECTED`) with TTS, diarization, the C API and the binaries all off. ORT 1.28.0 headers and .so files come from the Maven AAR (Gradle `extractOnnxRuntime`). **ORT is pinned at 1.28.0 (#138):** from 1.29.0 on, Microsoft's Android AAR declares a ContentProvider (`ai.onnxruntime.TelemetryInitializer`) that starts a 1DS telemetry client at every app launch, merges `ACCESS_NETWORK_STATE` into the manifest, and its `libonnxruntime.so` posts device and session events to `mobile.events.data.microsoft.com` (found by reading the 1.29.0–1.31.1 AARs' manifests and class lists, `strings` on the .so, and the release notes). PRIVACY.md promises no telemetry. A future bump is Max's decision: either stay put, or remove the provider and the permission (`tools:node="remove"`), set `ORT_DISABLE_TELEMETRY=1` before ONNX Runtime starts, call `OrtEnvironment.setTelemetry(false)`, and prove on a phone that nothing reaches Microsoft; the client code would still ship. Since #145, `check<Variant>ApkContents` and `check<Variant>BundleContents` fail the build on any espeak/piper string in a packaged .so, and on the endpoints and package names of ONNX Runtime's telemetry client and the common analytics, crash-reporting and ad SDKs (`events.data.microsoft.com`, `ai.onnxruntime.telemetry`, `TelemetryInitializer`, Firebase, Sentry, App Center, AdMob, AppLovin, …); the bundle check also requires exactly the release ABIs in `base/lib/`, each with `libsherpa-onnx-jni.so`. Since #151 (parity with marmalade-tts-android's #127) they scan every entry but, by exact name, the privacy policy and our licence texts (assets, resources, `resources.arsc` and `META-INF/` too) and every entry's path, lowercased, with `/` read as `.` and NULs dropped outside native libraries and dex (a host needs a word boundary after it only in dex), read R8's mapping (a minified APK's `mapping.txt`, a minified AAB's `proguard.map`, required) for package names R8 renamed and the AAB's `dependencies.pb` for the denylist's Maven groups and Play services artifacts, fail on any entry outside `lib/` and the dex files that is itself an archive, compressed, dex or ELF file, fail when nothing is left to scan, and `assemble<Variant>`/`install<Variant>`/`bundle<Variant>` depend on them instead of being followed by them, so an APK neither counts as built nor installs before its scan. `DependencyDenylistTest` (a unit test, so the merge gate) fails on those SDKs' groups and on ONNX Runtime 1.29+ in `app/gradle.lockfile`, and the merge gate builds the arm64 debug APK (patches, native code, these scans) when the native code or the build changed. Release step R6 (`tools/release/network-smoke.py`) runs the release build on an emulator: no packet from the app's UID through setup, dictation, the keyboard and the RecognitionService, and a user-started download that reaches only GitHub. `check<Variant>TelemetryManifest` fails a variant's APK, install, AAB and unit tests (so the merge gate) when its merged manifest has `onnxruntime_telemetry_initializer`, `ai.onnxruntime.TelemetryInitializer` or `ACCESS_NETWORK_STATE`, and since #151 `check<Variant>ManifestAllowlist` fails the same tasks on any permission, provider, receiver, service, instrumentation, androidx.startup initializer or `<application>` hook (its class, `appComponentFactory`, `backupAgent`, `zygotePreloadName`, `networkSecurityConfig`, the backup and cleartext settings) that `app/manifest-allowlist.txt` doesn't list for the variant, or a listed one that is gone. The scans write a report only on a pass; the merge gate and the F-Droid buildserver check read it instead of the build log. Since #157, `checkNoTrackingGuards` runs these scans, the allowlist, the telemetry check and the APK/bundle mixed-run refusal on inputs crafted at run time (the doctored cases from #145 and #151) before every unit-test run. A task-graph check fails any run where an `assemble<Variant>`, `install<Variant>`, `bundle<Variant>` or `test<Variant>UnitTest` task doesn't depend on its guards, `check` doesn't depend on the debug APK scans, or one of those tasks is gone under its name. Play Billing would trip these gates: it depends on `com.google.android.datatransport` and `com.google.firebase:firebase-encoders*` (BUILDING.md). Kotlin API wrappers are vendored in `com.k2fsa.sherpa.onnx`, unmodified except `OfflineStream.cancel` (patch 0003). Since #37, unreleased upstream fixes are patch files in `third_party/patches/sherpa-onnx/` (upstream #3965, Whisper's byte-level BPE character loss; our own removal of the Whisper decoder's 6-tokens-per-second cap; #49, our cancellable offline decodes; and #54, a cancel that also stops the encoder run, and a per-stream Whisper token budget; and #78, Whisper's, Canary's and Qwen3-ASR's ONNX Runtime sessions and Qwen3's tokenizer created on two threads at once; and #104, a Whisper loop guard; and #111, upstream #3962, Canary's languages read from its vocabulary, and our fix of Canary's decoder positions, which fed generated tokens where the prompt's sit; and #115, one profiler trace per graph; and #117, Canary's decoder fed the cross-attention keys and values our files compute once in the encoder; and #199, Cohere Transcribe 2.0's prompt, front-end, token budget and grouped-query cache, and a cancellable Cohere decode; and #247, language detection among a given set), applied by CMake to a copy of the sources in the build tree (since #145 in a directory named by a hash of the patch set, so a changed or dropped patch recompiles it); the host benchmark's `setup.sh` applies the sherpa-onnx and kaldi-native-fbank patches (not kaldifst's). Since #53, kaldi-native-fbank gets the same treatment (`third_party/patches/kaldi-native-fbank/`: a real FFT for Whisper's log-mel), and sherpa's `FetchContent` builds the patched copy. Since #129, kaldifst too (`third_party/patches/kaldifst/`: its pipe input and output removed, so `libsherpa-onnx-jni.so` imports no `popen`; GitHub #17, a Play Protect block), and the APK ships ORT's `libonnxruntime.so` byte-identical to the AAR's (`keepDebugSymbols`: AGP's strip step rewrote it) and leaves out kotlinx-coroutines' `DebugProbesKt.bin`. | The prebuilt AAR statically links espeak-ng (GPL-3.0); verified 2026-09-22 with `strings` on `libsherpa-onnx-jni.so` from 1.12.32. Building from source is also what F-Droid wants. |
| D4 | Multi-engine from day one: an `SttEngine` interface plus a catalog, as in the TTS app. Stage 1 ships one engine: **Whisper distil-small.en int8** (the proven Marmalade engine). As built in #13: five engine families, the stage-2 candidates as hidden developer engines, and an A/B benchmark (see "Engine families"). #27 made **Parakeet TDT 0.6B v3** the default, with a per-phone recommendation (see "Recommendation"). Since #45 (Max, 2026-10-02) the user engines are **Parakeet Ultra** (the default), Parakeet TDT_CTC 110M (the light one), Parakeet TDT_CTC 0.6B ja (Japanese, since #60: Max accepted ReazonSpeech-trained models, `docs/benchmarks/2026-10-japanese.md`), Canary 180M Flash, Canary 1B v2 (since #112, Max 2026-10-24: 25 European languages, recommended where it is clearly better than Ultra, on phones that carry it: 13 languages in #112, 9 since Ultra's 4-bit encoder, #119), Nemotron 3.5 Streaming (since #37, Max's decision "A" on `docs/benchmarks/2026-10-nemotron-decision.md`: only its 1120 ms export, and only for Hindi, Arabic and Vietnamese; see "Nemotron 3.5 chunk size") Whisper Large v3 Turbo (for the languages the others don't cover; never recommended since #264) and, since Max approved its provenance on 2026-10-02, Qwen3-ASR 0.6B (Chinese and Korean in #50; all 30 of its languages since #88, Max 2026-10-17, still recommended for Chinese and Korean only), and, since #184 (Max's A1, 2026-11-14), Omnilingual ASR 300M CTC v2 (Meta; offered and recommended for ml ne pa as sd am ka my km, which no engine covered, and gu kn ta te, where it beats turbo; mr and sw too since #264, hy went to GigaAM Multilingual); and, since #202 (Max's lineup B, 2026-12-10), Cohere Transcribe 2.0 Nano (our 8-bit ONNX conversion; the one recommended engine for its 14 languages, see "Recommendation"); and, since #208 (Max, 2026-12-18; GitHub #24), Sber's GigaAM v4 (Russian) and GigaAM Multilingual (offered for kk ky uz be tg az hy ka ru), our int8 conversions (`tools/gigaam/export.py`, `docs/benchmarks/2026-12-gigaam.md`); and, since #234 (Max, 2026-12-19), X-ASR-zh-en (streaming 960 ms, our int8 copy; the one recommended engine for Chinese in Simplified characters, `docs/benchmarks/2026-12-chinese-candidates.md`); and, since #259 (Max, 2026-12-20: "kulak, not mihu"), ufak AI's kulak (its own int8 sherpa-onnx TDT files, re-hosted; the one recommended engine for Turkish, on every phone (Max, 2026-12-20), `docs/benchmarks/2026-12-turkish-small.md`). Granite is a developer engine, retired since #240 (Max's ruling 16: kept where installed, not offered elsewhere); Zipformer Turkish (#183) left before any release (#240); Cohere Transcribe 2.0 (the 2B) is ready behind `SttEngineCatalog.OFFER_COHERE_2` (off, Max's call; 8 GB phones only) and a debug-only candidate meanwhile, with its 4-bit build (`DebugEngines`). Every other engine left the app (see "Engines that left the app"). | Max wants multiple engines. Parakeet TDT 0.6b v3 and others come in stage 2. |
| D5 | Models are **downloaded, not bundled**: per-file downloads pinned by revision + sha256. Every engine's files are hosted as release assets on the public `maxwhipw/marmalade-stt-engines` repo: our own conversions (e.g. Parakeet Ultra; Max, 2026-09-28) and, since #75, the third-party exports re-hosted unchanged (no downloads from Hugging Face; Max, 2026-10-08). **Bundled exceptions:** Silero VAD (~0.6 MB, MIT), the Granite formatter (~7.5 MB, #33, Max-approved 2026-09-28), and Smart Turn v3.2 (~8.7 MB, BSD-2; Max-approved 2026-09-28, #44). **The voice-cleanup pack (#192)** downloads the same way, through the same installer (download, resume, SHA-256, atomic install under `models/<id>/`): DeepFilterNet3, x7-longcall and CAM++ (`CleanupModels`, about 71 MB, three installs so a language can fetch DF3 alone), on engines-repo release `v18` (not published yet: Max's yes). Its URLs wait in `tools/release/pack-urls.txt`, outside the #113 gate's `engine-urls.txt`, because no release build can request the pack yet, so app releases don't wait on v18; they join the gate's list in the change that lets a release surface request the pack (`SttEngineCatalogTest` pins both lists). Nothing downloads it unless something asks (`CleanupPack.download`), and a process uses an installed pack only when asked (`CleanupPack.requested`, read before the warm-up): no request, no disk access, no thread otherwise. Only debug builds ask today (`DebugKnobs` `cleanupPack=true`, SpeedBenchmarkService `cleanup`); the setup step and Settings will. A debug knob naming a model's file still wins over its install (`ModelSource`). | Marmalade's bundled model made a ~400 MB APK. VAD is tiny and required for every engine. |
| D6 | Three Android entry points: **voice IME** (`imeSubtypeMode="voice"`, returns via `switchToPreviousInputMethod()`), **RecognizerIntent activity** (`ACTION_RECOGNIZE_SPEECH`), **RecognitionService**. | Voice IME is what FUTO Keyboard's external voice input uses (0.1.30: Voice Input → "Disable built-in voice input"; verified on the emulator in #11), and what nearly every other keyboard's mic key opens (#61: AOSP, HeliBoard, OpenBoard, FlorisBoard, AnySoftKeyboard, Unexpected, Fossify and Thumb-Key verified on the emulator; `docs/RESEARCH-keyboards-2026-10.md`). AnySoftKeyboard falls back to `ACTION_RECOGNIZE_SPEECH` when no voice IME is on (verified, #61). The other two cover everything else. |
| D7 | Text post-processing is **rules only** in stage 1: a pure-Kotlin `:textproc` module. | Private, instant, testable. LLM rewrite = stage 2, opt-in. |
| D8 | Single `:app` module + pure-JVM `:textproc`, plus the shared `:marmalade-ui` library (a submodule). No KMP. Hilt + DataStore + Compose M3. Room only if a feature needs it. Marmalade theme from the TTS app, with its Settings → Appearance (#35). | Mirrors the TTS app. Marmalade's KMP split exists for desktop reasons that don't apply here. |
| D9 | `fdroid` / `play` flavors, versionCode scheme and reproducible-build flags copied from the TTS app. The flavors don't differ today: model import and export (`BuildConfig.MODEL_IMPORT_EXPORT`, #211) was `fdroid`-only (Max on GitHub #8) until Max turned it on for `play` too (#232, 2026-12-19: "I don't see why not"; `ModelImportExportTest` pins it); the flavors and the flag stay, for parity with TTS and a home for a store's difference. See "Model import and export" under `ModelInstaller`. | F-Droid is a target. |
| D10 | INTERNET is used only to download models, plus one opt-in exception being built (#190, debug builds only so far): the in-app notices check, off until the user says yes ("In-app notices"). No analytics, no crash reporting, audio is never stored. `allowBackup=false`. One storage exception (Max, 2026-11-19; not shipped yet): the voice-enrolment print for voice isolation (#189), about as revealing as 3 s of the user's voice, kept in app-private `noBackupFilesDir` with its voice ID, never sent anywhere, deletable and re-recordable, and labelled as a stored voice sample in the app and in PRIVACY.md. A second (Max, 2026-12-19, #222): the text and file name of an audio file that finished while no Dictate screen was in front (app in the background, closed, on another tab or behind a dialog, or Dictate left within a moment of showing it; also a Cancel from the notification or an early stop, with its reason), kept as recognized (raw Finals, before the user's cleanup and replacements) in app-private `noBackupFilesDir` until a Dictate screen has shown it for a moment, which may be never, then deleted; also deleted at a Clear or the done card's ✕, at the next file's start, or when unreadable (text only, never audio; in PRIVACY.md). A third (Max, 2026-12-20, #254): the Dictate box's text and its done card while the Save as file picker is open, in app-private `noBackupFilesDir`, deleted at the picker's result (saved, failed or cancelled); after Android ends the app behind the picker, shown again by the next Dictate screen and deleted at the result, or once shown for a moment if none comes (which may be never), at a Clear, or when unreadable; never logged (in PRIVACY.md). | Privacy is the product. |

## Stage-1 pipeline (ported from Marmalade, `WhisperStreamingEngine.kt`)

As built in #4 (`app/.../speech/StreamingSession.kt`). Its consumer keeps
the utterance's audio and positions in an `UtteranceBuffer` (an index into
the audio and a VAD stream position, converted there; audio leaves only
through its `dropFirst`, which shifts them), the live partials' state in
`PartialState` and a Smart Turn in progress in `TurnState` (#144).

1. **Mic:** `AudioRecord(VOICE_RECOGNITION)` at 16 kHz mono, with platform
   NoiseSuppressor/AGC when available, and the echo canceller (#134) unless
   it is AOSP's software one (it gets no echo reference; WebRTC skips it
   too); an effect that can't be created or enabled is released and left
   out (logged), never failing the recording. A session that runs noise
   reduction (step 2) opens the mic without the noise suppressor
   (`openMicCapture`'s `platformNs`; `PlatformEffects.noiseSuppressorFor`):
   two suppressors in a row would cut past DF3's 6 dB cap. Debug builds can leave the
   noise suppressor or the echo canceller off (`DebugKnobs` `platformNs=false`,
   `platformAec=false` → `PlatformEffects`, #169's live-mic pass); a release
   build ignores that (`PlatformEffectsTest`). On a Pixel 6a the noise
   suppressor attaches but does nothing to this capture (its HAL skips
   non-offload streams; `docs/benchmarks/2026-11-df3-live-mic.md`). 100 ms reads. Each hop also emits a
   `Level` event (dBFS) for meters and `onRmsChanged`. The mic opens the
   moment the engine claims the session, before anything slow (#78): the
   model load (2–3 s for Parakeet Ultra on a Pixel 6a with Keep engine
   ready off, the default), the VAD, a warm-up decode in progress and Smart
   Turn's first load all come after it. `SttEvent.Listening` says so, and
   the surfaces show "listening" with a moving meter. Until the model is
   ready, `EarlyMic` keeps the hops in memory (at most 60 s; the oldest
   dropped past that, counted in the log) and sends their `Level` from the
   raw hop; the session then reads the kept hops first, without repeating
   their levels, and goes on with live ones, so words spoken during the
   load are transcribed. Before #78 the mic opened only after the load and
   those first words were lost (Max, FUTO Keyboard's mic key).
   A cancelled session (the surface closed) closes the mic at once (#283),
   not when the engine unwinds: a native load or a transducer decode can't be
   interrupted, and the claim is given back only after it.
   No input device is chosen: Android routes the recording (AOSP's default
   policy: a wired or USB headset's mic while one is connected, else the
   phone's; a classic Bluetooth headset's only while a call or another app
   has put the communication route on it).
   The one exception is the voice keyboard's Bluetooth key (#246, GitHub #41;
   Max's rulings 22 and the stage-2 answers of 2026-12-20): while a connected
   classic headset (`TYPE_BLUETOOTH_SCO`) is in
   `getAvailableCommunicationDevices()` (Android 12+; LE Audio headsets get no
   key and use the phone's mic, Max 2026-12-20, see below; #274 after 1.3.0),
   the panel shows a key beside Back to keyboard, and when it is on (the
   remembered `SpeechSettings.headsetMic`, off by default) `HeadsetMic.around`
   opens the keyboard's mic, then asks `setCommunicationDevice` for the
   headset, and clears it as that mic closes (the keyboard passes it as
   `ListenRequest.audioInput`). Every platform call runs on the route's own
   thread (one per process, so a capture closing after its keyboard service
   went still gives the route back), never the main or engine thread, and a
   throw (a `SecurityException` on some phone) counts as a refusal; each
   request logs its duration. No call mode: the platform honours a NORMAL-mode
   app's request while that app records, so no `MODIFY_AUDIO_SETTINGS`, and
   `BLUETOOTH_CONNECT` isn't needed either (no device names are read). The key
   is lit between sessions when the headset is the choice, and during one only
   while the platform reports the headset as its communication device (or in
   the first 2 s after the request): lit always means the headset's mic. A tap
   on a lit key goes to the phone's mic and saves that; on an unlit one, to
   the headset (after a fallback: tries it again). A headset that goes away,
   is refused, or isn't the platform's communication device 2 s after a
   request (asked again up to 3 times) is given up for the rest of the
   session: the recording carries on on the phone's mic and the talk line says
   "Switched to the phone mic" (in push to talk and the lock it leads their
   line for 4 s, then sits beside it). A phone call holding the mode isn't
   counted. A repeat request that routes at once starts the retry count again.
   What AOSP's source says (android14-release, android15-release, main;
   2026-12-20): `AudioService.setCommunicationDevice` checks no permission;
   `AudioDeviceBroker.topCommunicationRouteClient` takes the first requester
   when no app holds the audio mode (from Android 15 only while it plays or
   records, any audio source, not silenced); and the default policy engine
   (`enginedefault/src/Engine.cpp`) gives a `VOICE_RECOGNITION` recording the
   SCO headset's mic when the communication device is SCO, but an LE Audio
   headset's mic (`IN_BLE_HEADSET`) only to `VOICE_COMMUNICATION`. So a classic
   headset should work; an LE Audio one would stay on the phone's mic on phones
   using that engine while the key lit. So the key counts classic headsets only
   (Max, 2026-12-20, option a); an LE Audio key needs explicit input routing
   (`AudioRecord.setPreferredDevice`, the key lit from the routed device): #274.
   The classic route is for the real-headset check.
   Ported from the Assistant's `CommunicationDeviceRouter`/`CallAudioRoute`
   (Max's code). Unit-tested (`HeadsetMicTest`, `PlatformHeadsetAudioTest`,
   `SpeechEngineManagerSessionTest`); not yet checked with a real headset.
   Since #131 (GitHub #21, a wired headset unplugged) the mic is a
   `RecoveringMic`: each `AudioRecord` is read on its own thread, and when a
   read fails or no audio arrives for 3 s, a new `AudioRecord` is opened on
   the default route and the capture goes on (a `SttEvent.Error` of kind
   `MIC` only if that fails, or a third reopen comes before a reopened
   recording has delivered 1 s of audio). What was heard until then isn't
   lost (#284): for the session the capture ends as at a stop, so the
   utterance or turn in progress and every kept one come as a Final, and the
   Error after it; a decode that fails sends the kept ones first too. A read that hangs in native code
   is left behind, not waited for; after a stop it gets 300 ms. Hops stay whole
   100 ms across partial reads and reopens. `AudioRecord.stop()`/`release()`
   run on a background thread: `stop()` waits for a hung read, and the stop
   path calls it on the main thread (an ANR before #131).
   Since #134 (GitHub #19) other apps' media pauses while the mic is open
   (`MediaFocus`): when something plays on the media stream
   (`isMusicActive`), the capture asks for `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`
   (usage `ASSISTANT`) before it opens and abandons it when it closes, which
   every session exit path does (stop, cancel, error, a lost mic); Android
   drops a dead process's focus itself. Players pause (or duck: their choice)
   and resume after. Nothing playing, no request: focus would only send a
   loss to whichever app holds it, possibly the RecognitionService caller.
   A caller's `EXTRA_AUDIO_SOURCE` stream takes no focus (Waze records and
   manages focus itself). Pixel 6a (Android 14): Dictate, the popup, the
   voice keyboard and another app's RecognitionService request all paused
   VLC and resumed it at stop, BACK, a speech timeout and our process being
   killed. Android 16 grants focus to target-SDK-35+ apps only while their
   process counts as foreground (the `TAKE_AUDIO_FOCUS` app op, AOSP
   `HardeningEnforcer`): our activities and the shown keyboard (the system
   binds it with `BIND_FOREGROUND_SERVICE`) do, and so does a
   RecognitionService request while Marmalade STT is the phone's speech
   recognition service, as the setup guide makes it: the system binds its
   default recognizer with `BIND_FOREGROUND_SERVICE` as well
   (`SpeechRecognitionManagerServiceImpl.checkPrivilege`; default,
   on-device or preinstalled). Only an app that asks for our component by
   name while another service is the default gets a plain
   `BIND_AUTO_CREATE` bind (`IMPORTANT_FOREGROUND`) and is refused
   ("Audio focus request blocked by hardening"). A microphone foreground
   service started from the recognizer doesn't help there: Android refuses
   to start one (`ForegroundServiceStartNotAllowedException`). All four
   cases seen on an API 36 emulator (#174, `tools/focus-player`). A
   denied request is logged and listening goes on without the pause.
   **Paused media stays paused (#224, GitHub #19/#39).** The players decide
   whether a focus gain resumes them, so #224 measured it on the Pixel 6a
   (Android 14) with Gramophone (Media3), VLC, AntennaPod and YouTube in
   Chromium, through Dictate, the voice keyboard and another app's
   RecognitionService (47 runs, `dumpsys audio` focus stack and
   `media_session` states before, during and after). Playing media paused
   and resumed; media the user had paused, closed, or paused mid-dictation
   with a pause key stayed paused, also with another app playing. All four
   players keep their focus while paused (Chromium drops its session when it
   leaves the screen; Gramophone drops its focus with its notification about
   3 min after a pause). The one path to a paused player is when it still
   holds focus *and* another app plays without taking focus (a game): then
   `isMusicActive` is true, our request gives the paused holder
   `LOSS_TRANSIENT` and the abandon gives it `GAIN`. All four real players
   stayed paused there; the focus player's naive variant (resume on any
   gain) started, as it would after a phone call, which takes focus even
   when nothing plays. An app can't see who holds focus or whether a
   session is paused (that needs notification-listener access), so there is
   no clean guard on our side. VLC once ignored our `LOSS_TRANSIENT` (kept
   playing) after it had lost focus to another player: its own state.
2. **Filtering:** 100 Hz Butterworth high-pass filter. When the platform
   AGC isn't running (`MicCapture.hasPlatformAgc` false), `SoftAgc` follows:
   a hop-RMS envelope sets 0 to +20 dB of gain towards −20 dBFS (instant
   attack, 0.3 dB/s release, peaks ≤ −1 dBFS, full gain at mic open). The
   slow release and the +20 dB ceiling (#176, from #170) keep a quieter
   nearby talker from being lifted to the user's level in the user's pauses. The
   flat VOICE_RECOGNITION path delivers arm's-length dictation around −40 to
   −55 dBFS, where Silero finds onsets late and holds segments open; #15
   measured WER roughly halving on such input with it (FLEURS-en, Parakeet
   16.1 → 8.0). Level, the VAD and the models see the gained audio, as they
   would with a platform AGC. Near-silence does not (step 7): the session
   keeps each hop from before the gain too (`MicHop.preGain`).
   **Noise reduction (#169, not shipped):** after SoftAgc (or the high-pass,
   with a platform AGC), `HopPreprocessor` can run `Df3Denoiser`:
   DeepFilterNet3 with its attenuation capped at 6 dB, the cap #166's bench
   chose (`docs/benchmarks/2026-11-audio-cleanup.md`). Each hop goes up to
   48 kHz (`Resampler`), its whole 10 ms frames through one stateful ONNX
   graph (`tools/df3-export`: STFT, features, the network, deep filtering,
   resynthesis; the state vector carried hop to hop), and back to 16 kHz.
   Frames below −70 dBFS skip the model and come out as zeros, as in the
   `deep-filter` binary the bench used. The cleaned audio runs about 41 ms
   behind (DF3's 30 ms plus buffering); `HopPreprocessor` delays `preGain`
   by the same (`audioDelay`, with the isolator's below; #188), so
   near-silence reads the instants the VAD hears. Each session decides once
   (`SessionOptions.noiseReduction`, from `SpeechPrefs.noiseReduction`):
   only with the model on the phone (`NoiseReduction.modelFile`), then by
   the default for the language the active engine writes
   (`NoiseReduction.onByDefault` of `cleanupLanguage`: the engine's hint,
   else its only language, else the language the user speaks, which on
   Auto is the phone's; a caller's `EXTRA_LANGUAGE` counts for its request;
   old tags iw/in/ji/no count as he/id/yi/nb). The model must also have
   loaded (`NoiseReduction.ready`, started at warm-up): the engine never
   waits for it (#78), so a session that starts before the first load ends,
   or after a load that failed, keeps the platform noise suppressor and runs
   without DF3. A DF3 error mid-session drops it for the rest of that
   session, which carries on with the audio uncleaned. Only the mic gets it: a
   caller's stream (`EXTRA_AUDIO_SOURCE`) may be a file or audio the caller
   already cleaned, so `micSession` leaves non-live captures alone. The default is on for the 32 dictation languages #172,
   #166 and #169 cleared (`docs/benchmarks/2026-11-df3-languages.md`; Tamil
   rechecked and Gujarati added on Omnilingual,
   `docs/benchmarks/2026-11-df3-omnilingual.md`; the ones Cohere Nano serves
   hold on it too, `docs/benchmarks/2026-12-df3-nano.md`, #203), off for fr de ja tr ko
   id sk ur kn te and every untested language. It
   is off for everyone today: nothing in a release asks for the voice-cleanup
   pack that holds the model (D5, #192), so `modelFile` stays null and every
   hop is today's audio, bit for bit (`Df3DenoiserTest`, `CleanupPackTest`;
   debug builds: `DebugKnobs` `noiseReduction=<file>` or `cleanupPack=true`).
   The A/B benchmark's take follows the same rule. The user's switch and
   its wording wait for the design lab.
   **Voice isolation (#188, not shipped):** between SoftAgc and DF3,
   `HopPreprocessor` can run a `VoiceIsolator`: x7-longcall, a distilled
   VoxLock student (int8 ONNX, two graphs: enrol and chunk), which keeps
   the voice that speaks first and quiets other talkers (#186:
   `docs/benchmarks/2026-11-voice-isolation.md`). It runs only beside DF3,
   the pair #186 benched (x7 alone made steady noise worse). The loop is a
   Kotlin port of the harness's `asrbench/voxlock.py` (`LiveVoxLock`,
   `VoxLockStream`; `VoiceIsolationParityTest` checks it against the
   harness on a real clip): the audio passes through until 3 s of speech
   frames (10 ms frames 10 dB over the 2 s floor), those frames are enrolled
   as the voice, the stream warms up on the capture so far (up to 30 s, its
   output dropped) and the isolated audio fades in over 10 ms. The enrol and
   warm-up take up to seconds on a phone, so they run on a thread of their
   own while the audio keeps passing through, and that thread also feeds
   the stream the hops that arrive meanwhile until it has caught up; the
   next hop switches (the stream sees exactly VoxLock's audio; only the
   switch comes later; the parity check runs them inline, where the switch
   is VoxLock's). The capture thread never runs more than one hop through
   the stream. Frames of 512 samples every 256
   (16 ms), overlap-added; one ORT call per hop (6–7 frames), one intra-op
   thread. The output runs a fixed 42 ms behind (`VoiceIsolator.LATENCY`:
   the most the stream trails its input, plus 10 ms for the fade back at a
   stop), so every hop stays whole and both switches are seamless.
   The voice (the enrol graph's output, which #187's round 2 found about
   as revealing as the 3 s of speech it came from, so it is treated as
   audio) lives in memory for that capture only, unless the user recorded
   their voice (below). It stops isolating and
   passes the audio through after a 10 ms crossfade back, still 42 ms
   behind and without losing a sample, when its model throws, when DF3
   stops, or when it is too slow. Too slow is judged twice, on wall-clock
   time (preemption counts: the question is whether it keeps up): the
   warm-up thread gives up once the time since the lock exceeds 2 s plus
   half the audio it has run through the stream, which also frees a
   thread that gets no CPU (it never waits on queued audio, so a burst of
   early-mic hops doesn't count); after the switch, in any 2 s of audio
   from the switch on, the stream may take at most half the audio's time
   (`MAX_LOAD`): x7 never takes more than half of the capture thread,
   which leaves DF3 (under a fifth on a 6a) room to keep up. Each session
   decides once (`SessionOptions.voiceIsolation`, from
   `SpeechPrefs.voiceIsolation`): the model on the phone
   (`VoiceIsolation.modelDir`), noise reduction on, English
   (`EngineLanguages.normalize` of `cleanupLanguage`; Max 2026-11-18: on by
   default for English), and a phone fast enough
   (`VoiceIsolation.MIN_SPEED_FACTOR` of the CPU probe's speed factor; not
   before it is measured). Like DF3 it must have loaded
   (`VoiceIsolation.ready`, never waited for) and runs on the mic only,
   never a caller's stream. It is off for everyone today: nothing in a release
   asks for the voice-cleanup pack (D5, #192), so every hop is today's audio,
   bit for bit (`VoiceIsolationTest`, `CleanupPackTest`; debug builds:
   `DebugKnobs` `voiceIsolation=<folder>` or `cleanupPack=true`). The 6a live-mic pass:
   `docs/benchmarks/2026-11-voice-isolation-device.md`. Where it runs (#191,
   `docs/benchmarks/2026-11-voice-isolation-cpuset.md`): the voice keyboard
   (FUTO Keyboard's mic key included, whatever app is in front), Dictate and
   our own activities run in the top-app cpuset, where x7 never came near the
   load guard on a 6a; only our RecognitionService called by another app runs
   in `/foreground` (cores 0–5 on a 6a), where the guard stopped it in half
   the sessions and those went on with DF3 alone. Since #193 x7's work runs
   at Android's urgent-audio priority (`UrgentAudioPriority`, nice −19): its
   calls on the capture thread, raised per call and given back after (the
   capture coroutine runs on pooled `Dispatchers.IO` threads), and its whole
   warm-up thread. The guard counts wall-clock time, waits for a core
   included, so in that path the stops fell from 26 of 40 sessions to 14 of
   39, with no later results (`docs/benchmarks/2026-11-voice-isolation-service-path.md`).
   A phone that refuses the priority runs it as before. DF3 and the decoder
   keep their priority.
   **Voice enrolment and the owner check (#189, not shipped):** an optional
   setup step (Max, 2026-11-18/19; #187's lab) has the user read for 10 s
   (`VoiceEnrolment.recordReading`: the mic without the platform noise
   suppressor, through a `HopPreprocessor` without DF3 or the isolator, so
   the audio the isolator would hear, held in memory only and zeroed once
   used; through `SessionArbiter`, with a timeout: G3 below). Under 3 s of speech frames by the lock rule is refused; else the
   loudest 3 s within the first 15 s (`loudSample`, the harness's
   `voxlock.loud_sample`) go through x7's enrol graph and through the owner
   check's model, 3D-Speaker CAM++ VoxCeleb fp32 (`SpeakerCheck`, via the
   vendored sherpa-onnx `SpeakerEmbeddingExtractor`, 2 threads, ~80 ms on a
   6a). `VoicePrintStore` keeps the print and the unit-length embedding in
   one file in `noBackupFilesDir` (model ids: the files' SHA-256, G1 below; CRC32, written to a temporary
   file and renamed; a file for other model ids is OUTDATED and ignored, a
   damaged one is deleted and counts as none; the temporary file is synced
   before the rename, removed on a failed write, and a stray one left by a
   kill mid-save is removed at the next read); `VoiceEnrolment.delete`
   removes it, outdated or not, and reports a delete that failed (nothing
   is cached then, so Delete stays offered). The reading and the copies
   made from it are cleared once used (each mic hop, the processed copy, the
   reading itself even when cancelled, the encode/decode bytes, the cached
   voice on delete, the check's copy of the voice ID). One copy is not
   cleared: the print handed to a session whose check matched stays in
   memory until garbage collection after the capture ends, as a print
   learned live does. The store hands out copies, so clearing never reaches
   a running session's print. A print or voice ID that isn't finite, or is all zeros, fails the
   enrolment instead of being stored. Each
   session decides at the lock (#187 round 2: a print used from the first
   word removes ~20 % of someone else's words even with a perfect check):
   `LiveVoxLock` asks its `StoredVoice` (`OwnerCheck`) on the warm-up thread
   with the live sample and everything heard so far (≤ 30 s, after the
   high-pass and SoftAgc, the bench's trial). Cosine ≥ 0.29 (≈ 3 % false
   accepts on held-out speakers, `docs/benchmarks/2026-11-speaker-check.md`)
   locks to the stored print; below it, or when the check throws, the live
   sample is enrolled as without one. Up to 5 s of the check's time is left
   out of the warm-up's allowance (it grows with how long the session took
   to lock, up to 30 s of audio): a slow check delays the switch instead of
   stopping isolation, and a hung one is still given up, so the hops the
   warm-up thread owes stay bounded. The verdict goes to a debug log line
   (`owner=match 0.62 84ms`, Log.d, stripped from release builds: whether
   someone else used the phone mustn't reach a bug report); the info line
   keeps the numbers. Nothing is read before the mic opens (#78): the check
   reads the stored voice at the lock, on the warm-up thread (so a voice
   deleted since the session began isn't used), and the app's warm-up
   (`VoiceEnrolment.prefetch`) reads it ahead; `VoiceIsolation.ready` only
   looks at the store's last read to start CAM++ loading. Without the
   check's model (`SpeakerCheck.modelFile`: the pack's install, D5, or a debug
   knob) or before it has loaded (never waited for) a stored print
   is never used; a model closed under a running check (a debug knob
   swapping the file) throws instead of crashing, and the session learns
   live. Only a debug screen records (`VoiceEnrolmentPrototypeActivity`);
   the setup step and the Settings row ship after Max sees them. The
   Settings row must also offer Delete (and Re-record) for an OUTDATED
   voice: after a model change the store keeps the unused sample on disk
   until the user deletes it.

   **Ship gates** (head review, 2026-11-20). None of this reaches a release
   until all three hold:
   - **G1, model identity (done, #192):** the model ids in the stored file
     are the model files' SHA-256 (`ModelSource.id`: x7's two `+`-joined,
     CAM++'s one). For the pack's install they are the catalog's SHA-256
     values, which the download checked against the bytes before installing;
     the installed files are not hashed again on each read (the same trust as
     an engine's install: its record and file sizes). For a debug knob's
     files they are hashed from the files (once per path, size and mtime), so
     the same bytes get the same id either way. The store asks for them at every read and save
     (`VoiceEnrolment.modelIds`), so a different x7 student or CAM++ export,
     or a model gone, reads as OUTDATED (kept, never used, offered for
     deletion), and with no model nothing can be stored. #189's label ids
     read as outdated.
   - **G2, privacy policy:** PRIVACY.md wording signed off by Max ships in
     the same build as the first enrolment UI.
   - **G3, mic ownership (done, #192):** enrolment records through
     `SessionArbiter.enterExclusive` (`SpeechEngineManager.recordVoice`, the
     one way in): `Result.Busy` at once while any session, the user's or
     another app's, is starting or running (nothing is pre-empted), and until
     the mic closes every session is turned away busy, as is a second
     enrolment (making the voice afterwards holds no mic).
     `recordReading` closes the capture and fails ("the microphone stopped
     sending audio", reading cleared) when the reading isn't done 15 s after
     the mic opened (`READING_TIMEOUT_MS`: 10 s of reading plus 5). Every
     session's mic, the early mic (#78) included, opens inside the engine's
     `listen`, after `SpeechEngineManager.listen` entered the arbiter, so it
     is covered. The one bypass is the A/B benchmark's take recorder
     (`TakeRecorder`, older than #192), which opens the mic itself; routing it
     through the arbiter needs a busy state on the benchmark screen.
     `CleanupPack.uninstall` clears the models' paths before it deletes them,
     so a stored voice then reads as outdated, and each deletion waits while
     that model is loading (`CleanupPack.swapIfNotLoading`, as engines wait
     since #142).
   - **For the shipping UI:** `CleanupPack.requested` lives only in the
     process, and only the debug knob sets it. The setup step or Settings
     must store the user's request and set it at every start (before the
     warm-up, as `DebugKnobs` does), or the models are off after a restart
     and a stored voice reads as OUTDATED.
3. **VAD:** Silero, threshold 0.5, minimum speech 0.25 s. The minimum-silence
   slider runs 0.3–1.5 s, default 1.2 s (0.9 s before #43). Utterances are capped at **28 s**
   (Marmalade used 60 s). sherpa-onnx's Whisper decodes at most 29.5 s and
   drops the rest (`offline-recognizer-whisper-impl.h` truncates the
   features). Silero's `max_speech_duration` is not a hard cut: past it,
   Silero only ends the segment at the next 0.1 s pause at threshold 0.9,
   so continuous speech made a 30.6 s segment (#47). The offline session
   therefore cuts it itself (#48, `UtteranceCap`, shared with the
   benchmarks' splitter `vadUtterances`): an utterance still going at the
   cap (28 s + the 0.6 s pre-roll, `MAX_DECODE_SAMPLES`, less one hop's
   headroom) is decoded up to its quietest VAD window in the last 1.5 s and
   handled as a finished utterance: a Final in Pause, kept in Tap stop; End
   word holds it and matches the end word only at the utterance's real end
   (`FinishedUtterances.cut`), so a cut never ends the dictation. The rest
   goes on as the next one. When Silero closes the segment that was cut,
   only its part after the cut is decoded, unless the VAD saw no speech
   window there, it is near-silent, or its loudest VAD window is more than
   20 dB below the loudest of the 1.5 s before the cut
   (`UtteranceCap.REST_MAX_DROP_DB`, #77: the room's tail after the last
   word, which held a 22.6 s Hindi dictation's segment open past the cap).
   Whisper invents text for such an edge (「प्रवाद प्रवाद」 on the Pixel
   6a); a short word ("…that's it") is still decoded. A later segment,
   even one starting a few windows before the cut, is a new utterance with
   the usual pre-roll. On 36–52 s clips
   this took turbo from 14 to 8 word errors (it had lost the end of a 32 s
   decode) and left Ultra unchanged (`docs/benchmarks/2026-10-utterance-cap.md`).
   Whisper in Hindi is cut at 21 s instead (`UtteranceCap.maxDecodeSamples`,
   #54): there its token budget (step 6) would pass the 443 tokens Whisper's
   decoder holds. A Smart Turn's 28 s shrinks with it.
   **Silero starts each segment from a fresh state** (#239): when the main
   VAD closes a segment, `SpeechVad.feed` resets the model's state (sherpa
   patch 0014 adds `resetModel()` for it). Before, Silero's recurrent state
   carried the level of the speech just ended, and speech 20 dB or more
   quieter straight after it, with no pause, stayed below the threshold: the
   segment closed about a second into it and the rest was never decoded.
   Examples are a far interviewee after a near interviewer in a recording, a
   second speaker, or a user turning away. On its own, the same speech was
   detected and transcribed in full. The early VAD of the speculative Final
   (step 6) is reset in the same window, and never on its own closes: both
   models then hold the same state, so their segment ends still coincide (a
   reset inside the detector, at each detector's own close, lost 41 of 218
   speculation hits on AMI). An early VAD still in a segment is left alone:
   that happens only past the 28 s maximum, where each detector forces its
   split by its own buffer and the two already disagree. The trade-off:
   after every segment the VAD hears as it does at mic open, so a quieter
   background talker right after
   the user's utterance (a TV, in Pause) is as detectable as it is before
   the user's first word, and can become a Final; near the mic floor
   (−60 dBFS and below), a fresh state can also open a segment later or run
   two quiet sentences into one. The first ~1.2 s of the quieter speech can
   still be lost: Silero hears it as the minimum silence that ends the
   louder segment. `tools/asr-bench` `level_jump` is the regression check
   (`docs/benchmarks/2026-12-level-jump.md`).
4. **Pre-roll:** audio from before the VAD's onset is kept: 0.6 s for the
   offline families, 1.0 s for streaming (`PREROLL_SAMPLES` in each session;
   #15 measured both). While nobody is speaking, the buffer is trimmed to
   that pre-roll. Silero's own segment starts only ~0.3 s before it detects
   speech, and at mic open (cold model state) it detects late enough that its
   segment starts up to ~0.3 s into the first word. So a Final never decodes
   the bare segment.
   Don't lengthen the offline pre-roll without the harness's regression
   check (`python -m asrbench.regress`, #18): at 0.8 s, Parakeet returned
   nothing on 14 of 200 AMI clips (see Parakeet under "Engine families").
5. **Partials:** during speech, re-decode the audio since onset: the first
   at the onset itself (#91), then at most every 200 ms and never sooner
   than the last partial's decode took.
   A decode can't be interrupted, so partials must never stand in front of
   a Final (#20: on the Pixel 8a a 22 s utterance's Final came 14.7 s after
   the speech ended). Each hop drains the VAD's closed segments first, and a
   partial decodes at most 6 s: once the utterance is longer, the audio up
   to the quietest VAD window 2.5–0.5 s before its end is transcribed once
   and that text kept in front of later partials. Whisper's
   trailing punctuation is stripped from partials (it punctuates every
   chunk as a finished sentence, so the full stop would flicker). Finals
   keep it. With utterances kept for a later Final (Tap stop, End word)
   only the utterance in progress is stripped.
   Each partial of the utterance in progress then goes through a
   `PartialStabilizer` (#28, LocalAgreement-2 as in whisper_streaming):
   words that two partials in a row agree on become stable and are never
   taken back, and only the latest partial's tail after them can change.
   A partial's last word is never made stable (its audio is usually cut
   mid-word), and a word or 2–3 word block repeated 3+ times at the end
   is cut to one copy first (`Phantoms.cutTailRepeats`), so a small
   Whisper's "test test test" can't become stable. A new partial's tail
   starts where the stable words line up with it by word edit distance.
   The Final replaces the partial, so none of this changes the finished
   text; on screen, a word made stable too early stays until the Final.
   The UI cleans partials of decoder loops and noise captions
   (`TextPipeline.cleanPartial`, #19; not the tail-repeat cut, which would
   take back stable words); the rest of `:textproc` runs on Finals only,
   and Finals keep the 6-repeat loop rule.
6. **Final:** at each VAD segment end, decode the pre-roll followed by that
   segment (`withPreroll`; the segment keeps its clean, trimmed end), then
   reset the buffer. The pre-roll never reaches back past the previous
   utterance. The reset keeps each decode inside Whisper's 30 s window
   (28 s cap + 0.6 s pre-roll); the Marmalade note claiming audio
   accumulates across segments was wrong. On stop, the VAD is flushed so the
   utterance in progress becomes a segment and is decoded the same way.
   Cancelling instead (the collector goes away: Cancel, a dismissed
   keyboard) starts no further decode and stops the one in progress at its
   next decoder step (`OfflineTranscriber.cancel`, sherpa patch 0003, #49:
   Whisper, Canary and Qwen3-ASR), or inside its encoder run (patch 0004,
   #54: ONNX Runtime's terminate flag; 0–72 ms on the host instead of up to
   1.8 s), so the engine is free for the next listen instead of answering BUSY
   while a runaway Whisper decode runs its 224 steps (8–10 s on the host,
   roughly 30–40 s on the Pixel 8a; `docs/benchmarks/2026-10-whisper-runaway.md`).
   Whisper's 224-token limit is replaced per language by a token budget,
   ceil(k·s) + c for s seconds of audio (`whisperMaxNewTokens`, sherpa patch
   0005, #54): English 6/s + 10 and Japanese 10/s + 10, so a runaway after
   Stop ends after a few dozen steps; Hindi 20/s + 10, past 224, so Hindi
   over 13 s no longer loses its end (FLEURS Hindi 31.0 → 30.8 WER, 11–35 s
   Hindi 39.3 → 31.5; `docs/benchmarks/2026-10-whisper-token-budget.md`).
   #108 measured every language turbo knows (`asrbench.token_rate`) and added
   the ones turbo writes usably whose sentences pass 224: Tamil 22, Armenian
   24, Kannada 29, Telugu 38, Marathi 20, Gujarati 52 and Thai 18 tokens a
   second, + 10, none with a decode cap (a cap cost words in Tamil and
   Gujarati). Every budget stops at the 443 tokens a decode holds
   (`docs/benchmarks/2026-10-whisper-token-rates.md`). Other languages keep
   224. With a hint the budget is the hint's; on auto-detect it is the
   spoken language's (`SpeechPrefs.budgetLanguageFor`: Recognition language,
   else the phone's), and only where that passes 224, since detection may
   hear another language (#127). Hindi's 21 s decode cap follows the same
   language. Turbo isn't offered at all for languages it can't write even hinted
   (`EngineLanguages.WHISPER_TURBO_UNUSABLE`, #108; Bengali first); since #184
   Omnilingual ASR covers all of them but Bengali and Lao.
   Every Whisper decode also runs with a **loop guard** (`WHISPER_LOOP_GUARD`,
   sherpa patch 0007, #104): after each token the decoder checks whether its
   output now ends in a loop, a block of tokens repeated at least 4 times and
   over at least 24 tokens, and stops there, keeping the first copy. Blocks
   of any length count: #104 looked for up to 16 tokens, and turbo then wrote
   a 20-token Turkish sentence eleven times (#177).
   Without it a loop runs on to the token limit and `Phantoms.cutLoops` cuts
   the text afterwards; the guard saves those decoder steps (seconds on a
   phone, waited through after Stop) and catches loops of phrases longer
   than cutLoops' 3 words. On 7,911 loop-free turbo Finals from earlier
   benchmarks it fired only on real loops; it changed no FLEURS Hebrew or
   LibriSpeech Final (`docs/benchmarks/2026-10-whisper-loops.md`).
   After its last word turbo sometimes reads the audio again from the top
   and stops a word or two in, or loops and the guard keeps the first copy
   (「…使用しています。昆虫学者は」): `Phantoms.cutRestart` drops such an
   unfinished piece after a sentence end when it is the start of the
   decode's first sentence, per decode before utterances are joined, but
   only when the guard stopped the decode (sherpa patch 0012 sets the
   result's `event` to `loop`; `whisperText`). Without a loop the text
   can't tell a restart from a sentence the speaker began before a pause or
   the decode cap, so it stays (#77,
   `docs/benchmarks/2026-11-whisper-tail-repeats.md`).
   That benchmark also found why #98 saw turbo loop on half of FLEURS
   Hebrew: the run was on an x86 CPU without VNNI (AVX2), where ONNX
   Runtime's int8 kernels saturate. On the phones' Arm kernels and on VNNI
   CPUs turbo didn't loop on Hebrew at all. The host harness now asks ORT
   for exact int8 maths on such CPUs (`backends.exact_int8`), and so does the
   app in an x86 process, i.e. the emulator (`OrtTuning.sessionConfig`,
   `session.x64quantprecision=1`, #108); Arm builds are unchanged.
   Tap stop and End word join the segments, and Smart Turn decodes a whole
   turn at once (see "End of speech" below). The NeMo families (Parakeet) get 0.3 s
   of zeros after every decode (`NEMO_TAIL_PADDING_SAMPLES`, #25), as
   Whisper does through its own `tailPaddings`: without silence after the
   last word, Parakeet v3's int8 export drifted into English partway through
   German and Spanish sentences (see "Parakeet and the end of the audio").
   GigaAM (#208, `SttEngineDescriptor.trimsTrailingQuiet`) first loses all
   but 0.2 s of the quiet after the last word (`TRAILING_QUIET_KEEP_SAMPLES`;
   the last 20 ms frame within 30 dB of the loudest ends the speech,
   `NearSilence.trimTrailingQuiet`): with 0.5–1 s of quiet after a short
   phrase, GigaAM writes nothing at all, Sber's own PyTorch model too. A
   Final stopped before Silero closes the utterance, and every partial taken
   in a pause, carry such quiet (`docs/benchmarks/2026-12-gigaam.md`, "Empty
   texts").
   **The early VAD (#91):** a second Silero whose minimum silence is the
   main one's less whole windows, about 0.6 s (`EarlyVad`), so both end an
   utterance at the same sample (both hear the same windows and reset their
   state together, where the main one closes, step 3). When it closes the utterance first, the
   session decodes at once exactly the audio the Final would decode there,
   and decodes no more partials until speech resumes. A stop in that
   silence (Tap stop) sends that text: the speech without the silence up
   to the tap. Tap stop sessions run it (`SpeedKnobs.earlyVadFor`); the
   streaming family's `OnlineSession` has none, so its engines build none
   (`SherpaSttEngine.usesEarlyVad`, #141). A
   cancelled or pre-empted session (#90) drops it with everything else.
7. **Near-silence:** each Final carries `nearSilent`, true when the RMS of
   the utterance's VAD segment (without the quiet pre-roll), measured
   **before** `SoftAgc`, is below `NearSilence.THRESHOLD_DB` (−50 dBFS,
   calibrated on raw Pixel 8a levels). Judged after the gain, quiet noise
   reads as speech and the phantom filter is off on phones without a
   platform AGC (#20). It also carries `silent`, below
   `NearSilence.SILENT_THRESHOLD_DB` (−58 dBFS: digital silence or the mic
   floor, under the quietest speech measured): only then does `:textproc`
   drop the ordinary phantoms a user may really say ("Thank you.",
   "Gracias.", #57). A Final that joins segments (Tap stop, End word, a
   Smart Turn) is near-silent or silent only if every joined segment was
   (`Quiet.and`). So before the join, Tap stop and End word drop each utterance
   the surface's cleanup would drop as a Final of its own, judged at its
   own level (#158, `FinishedUtterances`; also the text before an end
   word): joined to speech, a noise-only utterance's phantom would be
   neither near-silent nor all phantom phrases. The check is the
   surface's own pipeline (`TextPipeline.isPhantom`, the same stage 1–2
   step as `process`), passed by the keyboard and `OneShotSession` as
   `ListenRequest.isPhantom` → `SessionOptions.isPhantom`; a session
   whose only texts were dropped ends with `NoSpeech`. Pause and Smart
   Turn send every text and leave it to the surface. `OnlineSession` has no decode cap to bound the audio it
   keeps from before the gain, so a segment Silero doesn't close (constant
   speech, or noise near its threshold) is judged in parts: past 30.6 s
   held (`MAX_SEGMENT_PRE_GAIN_SAMPLES`, the most `StreamingSession` holds),
   what it has so far is judged and forgotten, and the segment is
   near-silent only if every part was (#150). Between segments, also inside
   a Smart Turn's open stream, it keeps only the 2 s look-back.
8. **Lag (#30):** an engine slower than real time falls further and
   further behind the speaker (the mic queue is unbounded up to the cap
   below). Each session's
   `LagMonitor` counts 100 ms hops captured against hops dealt with (VAD'd,
   and for `OnlineSession` decoded). Behind by more than 1.5 s it is
   *catching up* (until under 0.5 s): the offline session skips partials,
   and the streaming one only feeds the stream until the queue is drained,
   then decodes the backlog in one go and shows one partial. The UI hears
   of it (`SttEvent.CatchingUp`) only once it has lasted 1 s: any decode
   longer than 1.5 s (a long Final) leaves the session that far behind for
   the few milliseconds the VAD needs to drain the backlog. Still catching up 10 s later and at least 1 s
   further behind (10 % slower than real time), it reports
   `SttEvent.TooSlow` once per session. The Dictate screen shows "Catching
   up…" and a snackbar; `SpeechEngineManager.tooSlow` is the hook for the
   speed budget (#27). Offline, #20's partial gate already drains a backlog
   before the next partial (the `asrbench.latency` sim is the same with and
   without catch-up), so there catch-up is a guarantee rather than a
   change. For a streaming engine at RTF 1.2 (sim, `--streaming`) it cut
   end of speech → Final on ~19 s utterances from 10.2 to 6.6 s (median).
   `SttTiming` logs the lag (numbers only). The audio kept while the model
   loaded (#78) arrives in a burst but counts as captured from the
   session's start (`MicCapture.backlogHops`), so the session starts that
   far behind and catches up, and only a lag that grows from there is
   `TooSlow`; a long load alone never is. A caller's pipe written as it
   records (`EXTRA_AUDIO_SOURCE`, #118) is *paced* (`MicCapture.paced`):
   its lag is the hops waiting in the engine's `EarlyMic` queue
   (`MicCapture.pendingHops`), so the session catches up behind it as
   behind the mic. A regular file isn't paced and never lags. Only the mic
   reports `TooSlow` (`SherpaSttEngine` drops a stream's): a caller's
   timing isn't ours to judge, and must never change the recommendation.
   **The cap (#154, Max's design question 6):** 30 s behind the mic
   (`LagMonitor.MAX_BEHIND_SECONDS`), not counting the audio kept while the
   model loaded (that lag is the load's: one long decode while a fast
   engine drains a long load's backlog mustn't stop the mic), the live
   session stops its mic as a stop would: `micSession`'s producer closes
   the capture, sends `SttEvent.TooFarBehind` and ends the queue, and the consumer still transcribes every hop
   captured until then, then ends as usual. The producer checks it per hop
   against the progress the consumer last reported
   (`LagMonitor.processed`), so the cap holds while the consumer is stuck
   in a long decode. Memory stays bounded (the load's backlog plus 30 s of
   hops, ~1.9 MB per 30 s, twice that with SoftAgc's pre-gain copy), and so
   does the wait for the text.
   Surfaces treat `TooFarBehind` as a stop plus the too-slow message: the
   Dictate screen's snackbar, the keyboard's status line once idle (no
   Final ends listening after it, so the panel stays to show it), the popup
   finishes and returns the text, and `RecognitionService` callers get
   `onEndOfSpeech` as after their own stop. It counts as `TooSlow` for the
   speed budget. A caller's stream is never stopped: the caller paces it (#118).
9. **Text pipeline:** send the final text through `:textproc`
   (`TextPipeline.process(text, before, nearSilent, silent)`) before committing or
   returning it. Its first stage removes what the engines write for what
   their vocabularies lack (`<unk>`; a space between two letters, where it
   stood for a quote or dash) and the special tokens Qwen3-ASR and Canary
   can leak (`<|…|>`), in partials too (#57, #60, #105). Anything that reads
   `<unk>` runs before it, in the transcriber (`offlineEngineText`: the
   Greek final sigma, `unkAsFinalSigma`).
   With "Remove trailing period" (#249) each edit hands back the full stop
   it took off the text's end (`TextEdit.held`, a `HeldStop`). Every surface
   keeps the last one with its text and passes it to the next `process` call,
   which puts the stop back when the text still ends as that edit left it
   (spaces typed after it aside):
   `ImeTextWriter` (across sessions while the app's process lives, in
   `HeldStops.PROCESS`, since each switch to the keyboard makes a new
   service: by field, `EditorInfo.packageName` + `fieldId`, at most 8 fields
   and an hour of `SystemClock.elapsedRealtime`; a password or
   no-personalised-learning field, whose text isn't kept, has no key and
   works as with the switch off, `keepFinalStop`; `HeldStops.fieldOf` can't
   tell every field apart: views without an id (-1), Compose fields (0) and
   a WebView's fields, every tab's, share one key per app, as do windows side
   by side and a chat app's conversations reusing one input, so there the
   text match is the guard; `atEnd`: only with nothing but spaces after the
   cursor before the paragraph's end, read once per utterance and only while
   the switch is on, else nothing comes off and nothing goes back),
   `DictationState.held` (Dictate's sessions; `shownTranscript` shows the
   stop back beside a partial; file runs keep their final stop,
   `keepFinalStop`, a saved transcript not being a chat message, and the
   benchmark's `TakeCleanup`), and `OneShotSession` (the popup and other
   apps' requests, within one request: each request starts afresh, since the
   caller's field can't be read, so two popup results in a row join with no
   stop between them). A segmented session's segments keep their own stops:
   the caller joins them, and any may be the last.

Audio lives only in memory: the utterance in progress, and what the mic
captured while the model loaded until the session has read it.

**End of speech (#43).** `SessionOptions.end` decides when text is
finalised. Each listening surface has its own (`ListenSurface`,
`SpeechPrefs.endFor`, `SpeechPrefs.sessionOptions(surface)`):

| Surface | End of speech | Choices | A Final ends listening? |
|---|---|---|---|
| Voice keyboard (`KEYBOARD`) | `keyboardEnd`, default **Smart Turn** (#235, Max 2026-12-19; Tap to stop before); a stored value is a choice and is kept | Smart Turn, Tap to stop ("only a tap"), Pause, End word; the dialogs mark the default | In the auto modes (all but Tap to stop) the first Final that adds words ends listening, unless locked or the mic is held (#132; then only an end word does): Smart Turn's end stops as a mic tap and the panel stays (#260, Max 2026-12-20); Pause and End word end as Done, switching back |
| Dictate screen (`DICTATE`) | always **Pause** | none | Never: only the mic tap stops |
| Speak-now sheet + RecognitionService (`APPS`) | `appsEnd`, default **Smart Turn**; a short command gets **Pause** until the user chooses (#120) | Smart Turn, Pause, End word | Yes: the request ends at the first end (#41), unless the sheet is locked |

The engine-level mode only decides when Finals come; whether a Final ends
the session is the surface's decision (`VoiceIme.autoEnds`,
`OneShotSession`, `Dictation`), which is what keeps the lock simple. The
Dictate screen runs Pause, not Smart Turn, from the AMI data
(`docs/benchmarks/2026-09-smart-turn-ami.md`): Pause 1.2 s cut 12 % of long
sentences off mid-way, tuned Smart Turn 30 %, and there a cut only commits
text early, it never stops listening. A stored `appsEnd` outside its choices
reads as Smart Turn, so a one-shot request never runs Tap stop (no utterance
would end until the caller stopped, holding the mic). Patient mode (before
#43, never in a release) isn't read. On the keyboard a second tap stops any
mode at once (`VoiceIme.tapCommand`: STOP whenever a session runs, a lock
dropped), and a hold is push to talk whatever the mode (#132):
`KeyboardTapEndTest` pins both with the Smart Turn default.

Other apps' short commands (#120, `RecognitionRequest.shortCommand`) end
with Pause while the user hasn't chosen an end for other apps
(`SpeechPrefs.appsEndChosen`: only a choice made in Settings is stored,
choosing Smart Turn included): a caller's own live audio
(`EXTRA_AUDIO_SOURCE` over a pipe or socket, not a regular file; Waze, car
and assistant apps send commands this way; also a session segmented by that
stream, as Waze's is, #124, but not one segmented by a pause or a minimum
length)
and a `LANGUAGE_MODEL_WEB_SEARCH` request, from the mic, a stream or the
speak-now sheet. Max, 2026-10-25: "for the waze short commands I think
auto-stop is better. Longer speech yes smart turn". A finished sentence
ends at about the same time under both (1.3 vs 1.25 s,
`docs/benchmarks/2026-10-smart-turn-defaults.md`), but a command has no
pause to think in that Smart Turn would protect, so its extra check at the
end of each command gains nothing, and it costs more on slower phones (on a
Pixel 6a 0.23 s with the screen on, 0.9 s with it off, #118). A chosen end always
wins; Settings says so under the Other apps row until the user chooses. The
`listen apps …` timing line logs each session's `end=`. The pause slider's default is **1.2 s**
(`SessionOptions.DEFAULT_MIN_SILENCE_SECONDS`; it was 0.9 s): only a moved
slider is stored, so everyone else follows the default and a stored value
is kept.

`FinishedUtterances` holds the per-mode text rules and `SmartTurnGate` the
Smart Turn schedule; both sessions (`StreamingSession`, `OnlineSession`)
use them.
- **Pause:** a Final per VAD segment; the VAD's minimum silence is the
  slider's.
- **Smart Turn:** the hybrid gate ported from marmalade-stt-cli
  (`streaming.py`), with its numbers from the user's **Patience**
  (`speech/SmartTurnGate.kt`, `enum class Patience(proposeSeconds,
  threshold, ceilingSeconds)`, Settings, default Normal). The AMI
  benchmark (#43) replaced the CLI's 0.2 s / 0.5 / 3 s (54 % of long
  sentences cut off) and its patience sweep picked Quick = 0.5 s / 0.7 /
  1.5 s and 1.2 s / 0.7 / 2.5 s as the patient end. #64
  (`docs/benchmarks/2026-10-smart-turn-defaults.md`) checked the defaults on
  FLEURS in the UI languages plus ko and ar, VoxPopuli in de/es/fr/it/en,
  and phone-like quiet pauses: asking the model after a 0.5 s pause cut off
  11-41 % of single sentences in every language, so **Normal = 1.2 s / 0.7
  / 2.5 s** (only pauses Pause 1.2 s would end, and only if the sentence
  sounds finished: Pause 1.2 s's cut-off rate or lower, finished sentences
  end at about 1.3 s), **Quick = 0.5 s / 0.7 / 1.5 s** (ends a finished
  sentence at about 0.6 s, cuts off more), **Relaxed = 1.5 s / 0.7 / 3 s**
  (for long thinking pauses). The VAD's minimum silence is the patience's propose pause, and
  a closed segment only *proposes* the end of the turn; it isn't decoded.
  The turn's audio stays in the session buffer from its onset minus the
  pre-roll. pipecat's smart-turn v3.2 (`speech/turn/OnnxTurnDetector`)
  scores the last 8 s of the turn up to now, trailing silence included (the
  model is trained on windows that end in silence, and each re-check then
  sees a longer pause). Probability above the threshold ends the turn;
  otherwise it is checked again after every further 0.5 s of silence, and
  the ceiling's silence ends it regardless. Speech first: the turn goes on
  (a new `SpeechStarted`, partials continue). An ended turn sends
  `SpeechEnded` (#124: once per turn, as Pause sends it once per segment,
  before the decode), is decoded once, pre-roll to the end of its last
  segment, and sent as one Final, as Pause sends one utterance. A turn that grows to 28 s ends at its last
  segment boundary and the speech in progress starts the next turn
  (Whisper's window): no `SpeechEnded`, otherwise decoded as any turn end
  (`finishTurn`; a turn that is only a cut's near-silent rest is skipped,
  #144). One with no closed segment yet is cut at the cap as in step 3. No partials are decoded while a turn only waits in
  silence. `OnlineSession` keeps one stream open for the whole turn (fed
  the pause too) and flushes it when the turn ends; there a turn that has
  lasted 28 s ends at its next segment end. The check runs on the
  session's consumer thread (logged under `SttTiming`). If the model fails
  to load, `turnDetector` is null and the session is exactly Pause, with
  the slider's silence; a detector that fails mid-session ends turns at the
  slider's silence.
- **End word:** utterances are kept (as Tap stop) until one ends with an
  end word standing alone (`EndWords.match`, on each VAD segment's own
  text): the segment is just the word or phrase plus punctuation (a
  separate utterance after a pause, the path for engines that write no
  punctuation: Granite before its formatter, Nemotron), or the word comes
  right after sentence-final punctuation (. ! ? । ؟ and the like) and only punctuation
  follows ("…the bridge. Over."). Case-insensitive, whole words, phrases
  allowed. Then one Final (`endWord = true`) carries the kept text plus the
  text before the word, what is kept is cleared, and listening goes on.
  The word alone gives an empty end-word Final. Partials never trigger it:
  "over" at the end of a partial may be "over there" still being spoken.
  The VAD's minimum silence is the slider's.
- **Tap stop** (voice keyboard only): utterances are kept, shown as a
  Partial, and joined into one Final at stop. An utterance the cleanup
  would drop alone (a phantom from noise) isn't kept (#158, step 7 of
  "Stage-1 pipeline").

Per surface, in detail. The **voice keyboard** commits every Final. In Tap
to stop the mic stays on until the user taps it and there is no 30 s idle
pause. In the auto modes the first Final that added words to the editor
(`ImeTextWriter.commitFinal` returns it, `TextEdit.addsWords`: a letter or
digit; a filtered hallucination doesn't count, nor do commands alone, #163:
"scratch that", "new line", a spoken "comma" are applied and listening goes
on), or any end-word Final, ends listening, and the idle pause runs
(`VoiceIme.autoEnds`, `VoiceIme.idlePauses`). In Pause and End word that
end takes the Done path (stop, then switch back once the session has
ended). In Smart Turn it is the mic tap's stop and the panel stays, with
the text typed and the mic idle (`VoiceImeState.staysOnAutoEnd`,
`VoiceIme.autoEnded`; #260, Max 2026-12-20: "when it cuts someone off
early, being thrown back to the normal keyboard would be really
annoying"): a tap goes on, ✓ or the keyboard key (Cancel) switches back. The
30 s idle pause also stays, in every mode. The Final a mic tap flushes
never ends listening by itself. **One-shot** requests end at the first Final
that adds words after `:textproc` (the same `TextEdit.addsWords` rule), or at an end-word Final even when empty (the
request then ends with no match).

**A rotation or theme change on the keyboard (#290).** Android rebuilds the
shown panel inside `onConfigurationChanged` and starts the same field as a new
one (`onStartInputView`, `restarting` false), with the selection from when it
was focused. The service doesn't take that for the user asking to talk: a
session goes on, a paused panel stays paused, and `ImeTextWriter` keeps the
selection it has followed. After a rotation Android 15 also finishes the input
0.3 s later and attaches the field again over a new connection, as an app that
rebuilds its screen does. If the panel was paused at the change, the same
field (package and field id) coming back within 3 s leaves it paused. A
session still running then goes on in it (#306): `onFinishInputView` doesn't
abort it but makes its events wait (`VoiceInputService.waitForField`), and when
the field is back `KeyboardText.inputReattached` puts the partial the field kept
back under composing, as after a restart, and the waiting text is written. A
field that comes back empty lost its text in the rotation; nothing was sent, so
nothing counts as taken. An app that makes its screen anew closes the old field
about 0.2 s before the keyboard hears of it (measured on the emulator), so in
those 3 s each write first checks that the field answers a read, and waits if it
doesn't. Another field or app, the panel hiding (but see the next paragraph), or
no field within the 3 s drops the session as before, without touching the new
field.

**Android 16 hides the keyboard itself after a rotation or theme change (#324).**
While the app rebuilds its screen the system hides the panel and asks for it
again 11-170 ms later (measured on the emulator). So the first hide after such a
change isn't an end yet: the session's text waits, and the mic stays on, for up
to 0.5 s (`VoiceInputService.hideMayPass`). Shown again over the same connection,
everything goes on as it was. If not, it ends as any hide does. The screen being
off, another field, app or keyboard taking over, a second hide, or a hide with
no such change ends it at once.

**The screen going off (#325).** Android finishes the keyboard's input as the
screen goes off but often doesn't hide the panel, and right after a turn it may
do neither for seconds (Android 15 and 16). So the service doesn't rely on the hide. Input that
finishes while the screen is off (`PowerManager.isInteractive`) also hands the
keyboard back; otherwise Android starts the field again when the screen is back on,
and the panel would listen by itself. And each session watches `ACTION_SCREEN_OFF`
(`system/ScreenOff.kt`, registered only while it runs, on its own thread) and ends as a hide does.
The Dictate screen's session watches it the same way (#326), as Android can stop
its activity seconds late too: it finishes as on leaving the screen, keeping the
text. It closes the mic off the main thread, which may be rebuilding the screen
after a turn. Android sends that broadcast once the display is dark, so with the fade the
mic closes about 0.5 s after the power key on a Pixel 6a, later on a slow emulator. An app's own request (`RecognitionService`) goes on, as the caller decides
when it ends, and so does a file's transcription.

**The system Back on the keyboard (#271, Max 2026-12-20).** During a
session (any phase but idle, `VoiceIme.backFinishes`) Back is ✓: the Final
lands, then the keyboard switches back. Idle, Back is the system's (the
panel hides and hands the keyboard back); Home, an app closing the keyboard
and process death still abort. Back reaches the panel two ways, both
checked on the emulator with logging in our own service: on Android 12 the
gesture and the button arrive as `KEYCODE_BACK` in `onKeyDown`/`onKeyUp`
(the gesture with `FLAG_FROM_SYSTEM | FLAG_VIRTUAL_HARD_KEY`). On Android 16
the app's keyboard back animation (`ImeBackAnimationController`, in the
app's process) closes the panel and the gesture never reaches `onKeyDown`,
in apps with and without predictive back; in an app with it, the Back key's
up comes cancelled. So on 13+ the service also registers its own
`OnBackInvokedCallback` (`PRIORITY_OVERLAY`) on the panel window while a
session runs, and removes it when the session ends. The callback goes to the
app's window: when a rotation made that anew under a running session (#306), the
service registers it again as the field comes back, or Back would hide the panel
and drop the dictation (seen on Android 16).

**Push to talk on the keyboard (#132).** The keyboard panel's mic key does
both, with no setting: a **tap** is the End of speech choice above (Tap to
stop by default), and **pressing and holding** it is push to talk: listening
runs while the finger is down and stops on release, as a mic tap does (the
Final lands, the panel stays; ✓ Done switches back). The hold threshold is
`holdThresholdMs`: Max's 0.5 s, or the phone's touch-and-hold delay
(`ViewConfiguration.getLongPressTimeout()`, Settings → Accessibility →
Touch & hold delay: 400 ms by default, longer for people who need it) when
that is longer, so a slow tap isn't a hold. An idle mic starts listening at
touch-down (`VoiceIme.downCommand`), so a hold's first words are heard; that
touch's lift is then not a tap. Held (`VoiceIme.holding`,
`VoiceImeState.held`), no Final that only adds words ends listening and the
idle pause is off, whatever the End of speech; an end word (End word mode
only, off by default) still ends the take early as Done. The engine session
itself is the one the tap would run: Smart Turn and Pause still commit each
utterance while held, Tap to stop and End word keep them as one take. A
very long hold has Tap to stop's backstop, the backlog cap (#154).
`MicButton` reads the finger in the Initial pass ahead of `clickable` and
consumes its lift, so `clickable` (ripple, role, focus, hardware keys, the
accessibility click) never clicks for a touch. Held, the mic grows 12 %,
shows the mic icon and carries `stateDescription` "Held: let go to stop".

**The screen stays on while listening (#248).** The Dictate screen, the
keyboard panel and the speak-now sheet each call `KeepScreenOn(on)`
(`ui/components`), which sets `View.keepScreenOn` on its view while a session
runs: from the start through Finishing, in every End of speech mode, until
the session ends (Final, stop, cancel, error, push-to-talk release) or the
view leaves the composition. Dictate and the keyboard use `phase.isActive`,
the sheet `SheetState.listening` (anything but a problem). The flag needs no
permission and holds the screen only while that window shows; no wake lock,
and no listening with the screen off. Without it, the screen timeout stopped
or aborted the session (the activity stops, the panel hides).

**Press and hold to lock (#43).** On the speak-now sheet, in an auto mode,
pressing and holding the mic locks the session: its auto end is off. On the
keyboard panel the lock is now only the mic's long-press **accessibility
action** ("Lock listening", offered while `VoiceImeState.canLock`), for
TalkBack and Switch Access users who can't hold: TalkBack's
double-tap-and-hold either passes the hold through as a touch (push to talk)
or runs that action, and the action is in TalkBack's actions menu either way.
Keyboard (`VoiceIme.locking`, `VoiceImeState.locked`): Finals still commit
but none ends listening, and the idle pause is off; the action while idle
starts listening locked (`VoiceIme.started(locked = true)`;
`VoiceIme.configured` drops the lock in Tap to stop, where the action isn't
offered). Sheet (`SpeechSheet.locking` + `OneShotSession.lock`): Finals only
join the text, the no-speech timeout is off, and the request doesn't end on
its own. A tap on the mic unlocks and stops: on the keyboard like the mic tap
(the Final lands, the panel stays), on the sheet like ✓ Done (the joined text
is returned; a tap on the sheet's mic is Done unlocked too). The
RecognitionService has no UI, so no lock; the Dictate screen never stops on
its own, so none there either. Locked, the mic shows a lock icon, the talk
line says "Locked: tap to stop" (a polite live region, so TalkBack
announces it), the sheet keeps the finished utterances in view (#242),
and the mic carries `stateDescription` "Locked" and the long-press action
label "Lock listening" (the sheet's Compose `combinedClickable`; the
keyboard's `onLongClick` semantics action).

The Smart Turn model is bundled (a D5 exception, #44): the asset
`turn/smart-turn-v3.2-cpu.onnx`, pinned in `speech/turn/SmartTurnAsset`
(revision, sha256, size; `SmartTurnAssetTest` checks the committed file,
and the detector's goldens run on it). `SmartTurnModel` reads its bytes
once and keeps the detector while the app runs, so Smart Turn works on a
fresh install with no network. Before #44 it was a download under
`files/models/smart-turn-v3/`; `MarmaladeSttApplication` deletes that copy
at startup with every other id that left the catalog
(`ModelInstaller.removeUnknownModels`, see "Engines that left the app").

**Code map.**
- `speech/SttEngine.kt` is the contract every listening surface uses
  (`SttEvent`, `SessionOptions`). `SherpaSttEngine` implements it for every
  engine: one sherpa-onnx model (except Granite, which runs on ONNX
  Runtime's Java API, `GraniteTranscriber.kt`) plus the bundled Silero VAD,
  run by the session type its family needs (see "Engine families" below).
  `SttEngines.create` builds it from an installed catalog entry. A listen
  opens the mic first (`SttEvent.Listening`, `EarlyMic`, #78), then loads;
  the session's `SttEvent.Ready` means the model is loaded and the session
  runs. The session's stop (`SessionOptions.stop`, a `SessionStop`, #140;
  the engine has no stop of its own) closes the mic at once, even during the
  load, and the session still transcribes everything captured until then
  (`ListeningSession.stop` would drop the hops it hasn't read, so the
  engine doesn't call it).
- `SpeechEngineManager` hands out the active engine and applies the user's
  `SpeechSettings`. The active engine is the one picked on the Engines tab
  (`SpeechPrefs.activeEngine`), with its language hint; a new pick or
  language builds a new engine and frees the old one. A surface asks with a
  `ListenRequest` (#140), which carries the session's own stop
  (`SessionStop`, passed on in `SessionOptions.stop`): the engine binds it to
  that session's mic once it has opened it, a stop from before (a Done while
  the keyboard's next session waits for the aborted one, or while another
  app's request routes its language) closes the mic then, and it never
  reaches another session's. The engine's claim waits for a session that was
  cancelled but is still finishing its model load, instead of answering
  BUSY (the sheet closed and reopened mid-load); a live one still gets BUSY.
  Any failure in `listen` that isn't the engine's own becomes one
  `Error(RECOGNITION)`. Surfaces ask `isModelLoaded()` on the main thread,
  which builds, probes and frees nothing. The manager
  frees the model after a session when Keep engine ready is off and no
  surface holds it (also when the session was cancelled: that bookkeeping
  runs `NonCancellable`, #140; and when it was cancelled before it took an
  engine or while another app's session gave way, #298): `hold(preload)` returns a reference-counted
  `EngineHold` (`speech/EngineHolds.kt`, #78) that a surface keeps open
  while it is on screen. Opening one waits for no lock, as a surface does it on
  the main thread while an update may be deleting files or a model being freed
  (#298). On phones of 6 GB or more (`totalMem` ≥ 5 GiB),
  "frees" means after a five-minute warm hold with no session or hold in
  between (#91, Max 2026-10-22, `WarmHold`): only the model stays (no mic,
  service or wake lock), so reopening the keyboard or popup within it skips
  the load. Settings → Advanced (collapsed by default) → Keep the engine
  loaded after use (`WarmHoldTime`, #262, GitHub #40) overrides that rule
  on any phone: Automatic (the default, the rule above), Off, 30 s, 1 min
  or 5 min. A new choice re-times a model already waiting, counted from its
  last use (`EngineHolds.lingerChanged`). `onTrimMemory` at a pressure level (RUNNING_LOW, RUNNING_CRITICAL,
  MODERATE and up; not UI_HIDDEN or BACKGROUND, which come every time a
  surface goes away) frees it at once, and so does picking another engine,
  language or tuning. `listen(surface)`
  builds the surface's `SessionOptions`; when that surface's end is Smart
  Turn it hands over `loadTurnDetector`, which the engine runs once the mic
  is open (`SmartTurnModel`'s first load reads 8.7 MB; null if it failed to
  load). Each listen logs its stages from the user's tap (`ListenTiming`,
  `SttTiming`: `mic`, `ready`, first `level`, `speech`, `partial`, `final`).
  #91 added debug-level stage marks (each Final's decode and its wait, per
  session VAD and partial cost, `final sent`, per-surface `delivered`, Smart
  Turn features vs model). Debug builds can also feed every listen's mic from
  a clip (`debug/ClipMic.kt` through `MicOverride`) and A/B the prototype
  switches in `SpeedKnobs` (all off by default); see
  `docs/benchmarks/2026-10-speed-audit.md`.
- `install/SttEngineCatalog.kt` lists the engines. Each has a family (which
  runtime builds it) and files, each with a role, name, URL pinned to a
  revision, sha256 and size. When an engine's files change (#78: `.onnx` to
  pre-optimised `.ort`; #119: Ultra's 4-bit encoder), under a new tag,
  `replacingFiles` keeps the old list as its `previousFiles`, optionally with
  an `updateLabel` for the update offer (#119). A descriptor also
  carries the `OrtTuning` its files run with (#119: Ultra's 4-bit encoder
  without spinning).
- `ModelInstaller` downloads per file, with resume, into
  `files/models/<id>.partial/`, then renames that to `files/models/<id>/`.
  `.install.json` records each file's hash, so a catalog change shows as
  Corrupt, except that a record naming exactly the engine's `previousFiles`
  (#78) is Installed: `installedModel` hands back those files as the
  descriptor's (so `path(role)` and `modelFilePaths` load them) with
  `previousFormat = true`, a deep check hashes them and `uninstall` removes
  them. They run with ONNX Runtime's default tuning, as they were measured.
  Since #119 such an install is offered the current files: `update(id)` is
  NotInstalled (the Engines tab's card and details show "Update", or the
  entry's `updateLabel`: Ultra's "Update: more accurate, smaller"; a
  compact row names it and its details hold the button), and, once the user
  confirms the download's size, `install` downloads the current set into
  staging, its progress on the update flow while `state(id)` stays
  Installed and the old files keep running. Once every file is verified it
  waits until no engine of it is loading or in a session, a dropped one
  included, nor handed to a session that hasn't claimed it yet (the user's
  waiting for another app's to give way) (`EngineRelease.swapIfIdle`), then releases it, deletes the old
  dir and renames staging in under `SpeechEngineManager`'s lock, so no engine
  is built on the old paths meanwhile. The record is written to staging only
  after every file passed its hash, and every new file and the record are
  synced to the disk before their rename (`syncToDisk`, #302: a power loss can
  lose bytes still in Android's cache but keep the renames), so a process
  death in the swap leaves a
  complete staged set: the next probe or `installedModel` finishes the swap
  (`finishInterruptedSwap`, every check under the installer's lock) rather
  than leave the phone with a paused download and no engine. `SpeechEngineManager` rebuilds an
  engine whose files on disk changed. Removing the update's download offers
  it again; `uninstall` ends the offer. `uninstall` deletes through the
  same `swapIfIdle`, so Remove waits while the engine is loading or in a
  session instead of deleting files a load is reading (#142). The A/B
  benchmark loads its engines itself, so it holds their files
  (`SpeechEngineManager.holdFiles`) from the lookup to the release (#302). Previous files a deep check found
  damaged download again as a broken install, not as an update. An install first deletes staging files that aren't the
  current set's (a partial of the previous files). Partial downloads survive
  process death, and a full disk (#142: the space check already credits the
  bytes on disk, so deleting them can't make a retry pass; Failed keeps
  them and offers "Remove download"). Before the first request, the space
  check wants room for the rest of the download, what every other running
  download has still to write, and 50 MB; check and count share one lock,
  so two downloads can't both claim the same space. A NO_SPACE Failed
  carries the shortfall, which the card shows ("Free up 1.2 GB", #155). It installs catalog
  engines only; `removeUnknownModels` deletes the files of an id that left the
  catalog. Every request goes to the catalog URL, so a GitHub release
  asset's short-lived signed redirect is fetched fresh for each resume. A
  dropped connection is retried within `install` after 2, 5, 10 and 20 s,
  resuming the `.part`; bytes gained since the last drop start the count
  again (so a flaky network that keeps dropping a big download after real
  progress never runs out), and a body that ends early counts as a drop,
  not a damaged file.
  **Unreachable vs stalled (#233, Max 2026-12-19: "unreachable and slow are
  different cases, and 30 s is long").** Each hop (the release URL, then
  each redirect) is timed on its own, in three stages; the head set the
  rules:
  - **A. Before the TCP connection:** no connection within
    `CONNECT_WARN_MS` (10 s) publishes `Downloading(trouble = Unreachable)`
    at once, while the connect goes on to the host's other addresses (10 s
    each, `UrlHttpFetcher.CONNECT_TIMEOUT_MS`; before, a silent drop on the
    CDN's four addresses said nothing for ~5.7 min: 4 × 15 s × 5 attempts,
    #216). The connection clears it at once, and clears only this unnamed
    warning: a warning that names a host (stage B's, or one a failed
    attempt left, such as a connect timeout to the CDN) stays through the
    next attempt's connections and redirects, and goes only when the host
    it names answers (its redirect, or the file's headers) or bytes come.
    So github.com's 302 on each retry never clears a warning naming the
    CDN, and the card, the notification and TalkBack don't flap between
    "Downloading" and "can't reach" every cycle.
  - **B. Connected, before the response headers:** no answer (the TLS
    handshake, then the headers) within `ANSWER_WARN_MS` (25 s) from the
    hop's first connection is "can't reach", naming the host, with the
    Import hint (NO_ANSWER). That's far more often a filter that drops the
    TLS handshake by its server name than a slow link: on the emulator's
    EDGE and UMTS one host's TLS and 302 took 11–16 s. It also covers
    OkHttp trying each CDN address for a read timeout each (4 × 20 s)
    before the attempt fails: later connection signals of the same hop (the
    next address) don't restart the wait. On a host with one address the
    read timeout fails the attempt first, already NO_ANSWER and naming the
    host, so stage B matters mostly for hosts with several addresses. The
    named host's answer (its redirect, or the file's headers) or bytes
    clear it.
  - **C. After the headers:** 20 s without a byte (`READ_TIMEOUT_MS`, the
    read timeout, counted from the last byte) fails the attempt as
    `Kind.STALLED`, "stalled". Nothing times out while bytes arrive,
    however slowly; 20 s is long enough for TCP's first four retransmission
    waits (1+2+4+8 s) on a weak phone network, short enough to tell the
    user well before the old 30 s.
  - **D. A TLS failure** (`Kind.SECURE`: a wrong clock, a network that
    intercepts TLS) isn't "can't reach": it gets the four bounded retries
    and then fails with its own message (#215's "Couldn't open a
    secure connection to …"). A filter that resets the handshake rather
    than dropping it surfaces on Android as an SSL exception too, so it's
    classed SECURE and gets the short retries, as before #233.
  `UrlHttpFetcher` follows redirects itself (`instanceFollowRedirects` off),
  one connection per hop, and tells the installer about each:
  `openRange`'s `onRedirect(from)` names the host that answered and starts
  the next hop's stage A (in one lock hold, so the old hop's stage B can't
  fire in between), and `onConnected(host)` ends it and starts stage B. The connection signal
  comes from `ConnectSignal`, a per-connection `SSLSocketFactory` around the
  connection's own: HTTP stacks connect a plain socket and layer TLS on it
  with `createSocket(socket, host, port, autoClose)`, which signals and
  hands back the delegate's socket untouched (trust, hostname checks, TLS
  settings unchanged; `ConnectSignalTlsTest` checks that an untrusted
  certificate and a hostname mismatch still fail). A new factory per
  connection means no https connection is pooled for a later request, so
  every hop sends `Connection: close`. A hop with no signal (a plain-http
  test server) keeps stage A's wait until its answer. The timers and the
  fetcher's callbacks share one lock and stop with the open, since the
  callbacks come on the fetcher's thread and still come after a cancel gave
  up on it (#142). Every hop sends the same headers, the Range included, so
  a resume survives the 302. Like `instanceFollowRedirects`, it follows
  only to https (http only from http, for local test servers), and at most
  5 redirects (`MAX_REDIRECTS`); a redirect past that, or to another
  scheme, fails at once as an `HttpStatusException` with that redirect's
  code and host. Logs name hosts only, never a hop's URL (a signed CDN
  link).
  A failed attempt that never reached the server
  (`NetworkProblem.keepsTrying`: NOT_FOUND, REFUSED, NO_ANSWER, with a
  host) is `Unreachable(problem)`, which names the host (#215; the details
  dialog and the setup guide also point at Import files); a read timeout
  is `Stalled`. Both retry after 2, 5, 10, 20, then every 30 s, for as long
  as the download runs, Cancel or Android's 6-hour `dataSync` limit aside,
  and clear with the next bytes; after an hour without a byte
  (`NO_BYTES_GIVE_UP_MS`, the head's call, on `SystemClock.elapsedRealtime`
  so deep sleep counts) the download fails as before, with Retry, so a
  service whose notification Android 13+ hides can't retry unseen forever
  on Android 13 and 14. Other retryable errors (SECURE, 408/429/5xx, a
  wrong size, a reset mid-body) keep the four bounded retries. The status
  line, and the notification, say "Can't reach the download server. Still
  trying" or "Download stalled. Still trying" with the progress
  (`downloadingStatusRes`); the notification posts a change of trouble at
  once, past its one-a-second throttle, and TalkBack hears it once per kind
  of trouble (`DownloadOutcome.STUCK`, #68's announcements). A reconnect
  that hangs after a stall reads "can't reach" again (stage A replaces a
  stall, never a host an attempt has named), and each file starts with
  none.
  Only what a retry can fix is retried: a connection error, a wrong size,
  HTTP 408/429/5xx; 401/403 and other 4xx fail at once (`HttpStatusException`).
  Before the `.part` is touched, the size the server states (a 200's
  Content-Length, a 206's Content-Range total) must equal the catalog's,
  so a captive portal's login page can't truncate or pollute a partial; a
  416 (the server's file is shorter than the partial) deletes the `.part`
  and fails as CHECKSUM (#74, `ModelDownloadHttpTest` against a local
  server with single-use redirects). A NETWORK Failed carries a
  `NetworkProblem` (#215): `UrlHttpFetcher` wraps every connection error,
  opening or reading, in a `HostIOException` naming the host it happened on
  (each redirect hop's own, so a blocked CDN is named rather than
  github.com), an error status
  and a wrong-size answer carry theirs, and `networkProblem` sorts the last
  attempt into NOT_FOUND (no DNS answer, or a blocklist's `0.0.0.0`/`::`),
  REFUSED, NO_ANSWER (a connect timeout: a silent drop), SECURE (TLS),
  HTTP_ERROR, WRONG_FILE, STALLED (a read timeout, #233) or INTERRUPTED
  (anything else after the body started).
  The message names the host for each; for the first four, the screens
  that offer Import files (the details dialog and the setup guide) add a line pointing at it (`EngineStatus(importHere)`). The classifier is pure and per
  attempt, so the "still trying" state (#233) asks it after each failed try.
  Requests carry `User-Agent:
  MarmaladeSTT`, never Android's default, which names the phone model and
  build (#142). A cancel ends a download at once at any point (#142): a
  read blocked on a stalled connection by closing the stream, a connect or
  a wait for the headers by giving up on the call (it runs outside the
  install, so a stalled DNS lookup can't hold it either) and hanging up
  (`UrlHttpFetcher` disconnects); a connection that opens after all is
  closed. The first `state(id)`/`update(id)` per engine probes the disk
  (and may finish an interrupted swap), so the Engines tab and the setup
  guide create them on IO first (`warmUp`) and read them after (#142): the
  tab lists no engine until then, and the guide restores its step after it.
- **Model import and export (#211)**, `ModelInstaller.importFiles` /
  `exportFiles`, with `ModelFileTransfers` as the Storage Access Framework
  side (no storage permission; every flavor since #232, D9). The rule, from Max
  (2026-12-18): an import must be one of our own model packs, verified by
  checksum, never an arbitrary model. **Verify before touch:** each picked
  file is copied into app-private scratch (`models/<id>.partial/.import.tmp`),
  where only the hasher reads it, and the copy stops at the largest of the
  engine's files still missing; a stated size that no file of the engine
  has is refused unread, and one only already-present files have is a
  duplicate. The copy moves into staging only when its size and SHA-256 are
  those of one of the engine's current files, under that file's catalog
  name (replacing a download's `.part` of it); the name the provider
  reports is a label in messages only. No archive is ever opened: plain
  files, or the files directly in a picked folder. Once every file is in,
  the download's own record and swap install them (`swapIn`: over previous
  files it waits for an idle engine, #119); otherwise they wait in staging
  and the engine reads as a paused download, which a download or another
  import finishes. Refusals carry a reason (not this engine's, damaged,
  duplicate, unreadable), shown with each file's name in the outcome
  dialog (the first 10, then a count). An import first cancels the
  engine's running download (it holds the engine's lock) and resumes it
  when it took no file; it needs the #155 room for the rest of the engine,
  and, before each pick, room for that pick's scratch copy on top of what
  other downloads still have to write (the reservation counts a `.part` as
  written, but the copy of its file is written in full before the `.part`
  goes). A copy stops at the pick's stated size (one byte more and it is
  refused), or, unsized, at the largest missing file. Picks whose stated
  size is a missing file's are read first, wherever a big folder lists
  them; at most 256 picks are opened, and one refused by its size isn't
  read and doesn't count. A provider that stalls can't hold the engine or
  a Cancel: listing, opening, creating and writing run outside the
  transfer and are given up on at a cancel, a read is ended by closing the
  stream, and a cancelled export's undo isn't waited for. A folder or file the
  provider was still making at the cancel is deleted once it answers, if the picker's
  grant still holds then (#302).
  The engine reads
  busy until the transfer's job has really finished. The picker's grant
  is persisted while transfers use it (`GrantHolds`: counted, so two on
  one folder share it): it belongs to the activity that asked and goes
  when that activity finishes (Back on the main screen, up to Android 11).
  Only the modes it added are released, and each grant it persisted is
  listed in app storage meanwhile, so one a process death left is
  released at the next start, and never a grant another feature holds.
  No foreground service: it is local copying, seconds for the biggest
  engine; after a process death the matched files are a paused download
  and the next probe deletes the scratch copy. Logs name the engine and
  the outcome's kind, never a URI or a file name.
- **The damaged mark (#217).** A deep check ("Check files") or an export
  that finds a file's hash wrong writes `.damaged` (the file's name) into
  the engine's final dir. The cheap probe can't see a hash, so the mark is
  what keeps the engine Corrupt across restarts and through a repair that
  is paused, fails or is discarded: while it is there, every file counts
  as missing for "Download again" and an import, `installedModel` and
  `installedDir` return null (dictation doesn't load it; the card offers
  "Download again"), an export refuses, and no update is offered over it.
  It goes with the final dir, at a full install's swap (every file
  hash-verified) or an uninstall, and when a deep check passes.
  An export writes the installed set, the previous files included, under
  the download names (`ModelFile.downloadName`, `<engine id>-<name>`, as the
  links fetch them) into a new folder "Marmalade STT - <engine>" inside the
  picked one, re-hashing each file as it copies it (a damaged one stops it
  and marks the engine damaged), then `SHA256SUMS`. The folder is ours
  when it wasn't among the picked folder's children before and lists
  empty (a cloud listing may be partial or still loading); a folder that
  isn't ours is used only when it lists empty, and one whose listing
  fails isn't written to. A failed export deletes the files it wrote,
  then its own folder only if that lists empty again: a folder with
  anything else in it is never deleted. `DocumentStore` is the
  seam (`AndroidDocumentStore` in the app, a fake in
  `ModelFileTransfersTest`). It fails at once while a download holds the engine. Copy
  download links copies the catalog URLs (D5: our engines repo only). The
  buttons sit under Source in the engine details; the setup guide has
  Import files alone (`ImportFilesButton`) under its engines, for the picked
  one, until it is installed. Any mirror or CDN source,
  if one ever comes, is verified against the same catalog checksums.
- `ModelDownloads` runs installs in an app-wide scope, and the Engines
  tab's Remove there too (`remove`: cancel the download, uninstall, reset the
  selection), so Back right after Remove doesn't cancel it halfway (#142). On every start it
  starts `ModelDownloadService`, a `dataSync` foreground service that stays
  up while `ModelDownloads.running` isn't empty and shows the progress
  (#74). Without it Android 15+ cuts the app's network a few seconds after
  the screen turns off or the user leaves the app ("Software caused
  connection abort"; reproduced on the API 35 emulator): Max's Ultra
  download on 5G failed that way, and so did each Retry. A download never
  asks for the notification permission (only the first file run does,
  #232), so on Android 13+ the notification stays hidden unless the user
  allowed it then, but the service still runs. Android 15's 6-hour `dataSync`
  limit calls `onTimeout`, which pauses the downloads; so does a refused
  `startForeground` (`goForegroundOrPause`), since the network would go
  anyway. Once the service has left the foreground its watcher shows nothing
  (`serving`, as in `FileServiceControl`), and a start that finds no download
  running leaves at once (#302).

**Settings and setup (#10).**
- `data/TextProcSettings.kt` is the cleanup-settings contract every listening
  surface builds its `TextPipeline` from (rebuilt when `config` emits).
  `DataStoreTextProcSettings` stores the switches as preference keys (unset =
  the `:textproc` default) and the dictionary and snippets as ordered JSON
  arrays (`TextProcJson`, kotlinx-serialization's JsonElement API). Its
  `config` also carries the cleanup language (#41,
  `SpeechPrefs.cleanupLanguage`): the active engine's language hint, else
  its only language (English for the `.en` engines), else Settings →
  Recognition language or the phone's. `:textproc` runs its English-only
  rules (fillers, spoken commands and punctuation) only for English. With
  several languages the config also names the user's others that the engine may
  write (`otherLanguages`, `SpeechPrefs.cleanupOtherLanguagesFor`, #319), and
  fillers that are words there (German "er", "um") are kept, as are number
  words outside a clear number (Polish "ten", English "on" beside Turkish) and
  punctuation words (Swedish "period", #320);
  Settings greys those switches out, marked "English only", while
  `config.isEnglish` is false (#42). Numbers as digits has English and
  Turkish rules (#181, `TurkishItn`), so its switch stays on for Turkish
  (`config.hasNumberRules`). Japanese has rules of its own
  (#60, `textproc/README.md`), for Finals with a kana or kanji in them only,
  so English heard on a Japanese phone stays English: 「。」 ends a Final
  without a mark, and no space goes between two Japanese characters. An
  engine that writes Latin in lower case only (`lowerCaseLatin`, Parakeet ja)
  gets short runs in capitals. The config also carries the active engine's
  recogniser family (`EngineFamily.recognizer`, #57), so only that engine's
  phantom phrases are checked against its text. What an engine writes for the
  noise before speech (`SttEngineDescriptor.isPreSpeechPhantom`: Parakeet ja's
  「うん」, #60; Whisper's distinctive phantoms and 「おわり」 and Qwen3's
  「システム」, #57) is held by `FinishedUtterances` when it is a session's
  first text and dropped when more speech follows. Dictionary and snippet triggers find word edges by script
  (#62, `PhraseMatcher`/`Words.Edge`): Chinese and Japanese ones match
  inside a sentence, a katakana one not inside a katakana run, a Korean one
  before particles (`Words.KOREAN_PARTICLES`) but not inside a longer word,
  and a script change is an edge ("gh" in 「ghのページ」; full-width ０-９ and
  Ａ-ｚ count as Latin). Settings cleanup (#42): the
  phantom filter is not a setting (always `NEAR_SILENT`; a pre-#42
  `cleanup_phantom_filter` value is ignored), and spoken punctuation
  ("Punctuation words") applies only while spoken commands ("Voice
  commands") is on: `toConfig` reports it off then, keeping the stored
  choice. "Remove trailing period" (#249, `cleanup_remove_trailing_period`,
  off by default) is one plain switch for every language, each script's full
  stop included (`textproc/README.md` rule 10).
- `ui/screen/CleanupLists.kt` keeps one entry per left side or trigger,
  because `:textproc` uses the first of two and a later duplicate never fires.
  Delete takes effect at once and offers Undo (#314):
  `CleanupListsViewModel.deleted` holds the last deleted entry until its
  snackbar goes, the list changes again or the screen is left.
- `ui/onboarding/` is the setup guide. `OnboardingFlow` (pure) holds the step
  logic: Welcome, Microphone, Model, Keyboard (turn on our voice IME), Mic
  key, Speech service (only where Android declares
  `android.software.voice_recognizers`; Android Go phones have no picker),
  Done. The model step's Download starts at once, no confirm (the button
  says the size), and the step moves on by itself
  `SETUP_AUTO_ADVANCE_MS` after the picked engine whose download or import
  the user started there is installed (not on a failure, a cancel, or once
  the user has moved on; keyed on the start, since a short download or an
  import can pass Downloading unseen). The Mic key step (#61) gives numbered steps per enabled
  keyboard (`Keyboards`, pure: package → `KeyboardKind`, the keyboard in use
  first, voice-only input methods left out), and a kind whose steps change
  the keyboard's own setting (`KeyboardKind.needsItsSettings`: FUTO,
  Fossify, SwiftKey) opens its settings screen, the one it declares
  (`InputMethodInfo.getSettingsActivity()`, as Android's keyboard list
  does; FUTO 0.1.30's opens from outside, checked on a Pixel 6a, #244). It warns about other enabled voice
  keyboards (a voice subtype and no keyboard subtype, never the keyboard in
  use; most mic keys open the first enabled voice IME, and
  `InputMethodManager.getShortcutInputMethodsAndSubtypes` puts system ones
  first, so an enabled Google voice typing wins), holds FUTO's card, and ends
  with a "Try it here" text field. That field is also the workaround for
  keyboards that declare no `<queries>` for input methods (OpenBoard,
  Thumb-Key, Fossify): Android hides our IME from them until they have typed
  into our app, and forgets that at every restart (verified on the emulator,
  #61). Our own manifest queries `android.view.InputMethod`, or the enabled
  list would leave other apps' keyboards out (also verified). The Speech
  service step reads `Settings.Secure` `voice_recognition_service`
  (hidden from the SDK, readable) and opens the Voice input picker's screen
  (`SpeechService`: Android 14+ `Settings$LanguageSettingsActivity`, checked on
  the emulator; 13 `Settings$LanguageAndInputSettingsActivity`; 9–12
  `ACTION_VOICE_INPUT_SETTINGS`; Settings' home as the fallback). The public
  `ACTION_VOICE_INPUT_SETTINGS` opens the Assist screen, which lost the
  picker in Android 13, and `android.settings.LANGUAGE_SETTINGS` matches two
  screens on 14+ (a chooser), so neither is used there. Android resets the
  setting when our app is force-stopped; the step says so. Samsung One UI has
  no Voice input picker on any release (#97; `RESEARCH-keyboards-2026-10.md`
  §3.1a), so on `Build.MANUFACTURER` "samsung" (`SettingsLinks.voiceInputPath`
  → `SAMSUNG_*`, per One UI release's labels) the step drops the search
  directions, which land on Samsung Keyboard. It offers the voice keyboard
  (its button opens the keyboard list, `speechStepLink`) and the one-time
  `adb shell settings put secure voice_recognition_service …` command with a
  Copy button, built from the running package (`SpeechService.adbCommand`).
  Debug builds fake the maker for screenshots:
  `adb shell setprop debug.marmalade.manufacturer samsung` (`DeviceMaker`).
- `ui/components/JarMascot` draws the animated jar on every frame while it
  moves, so it must not move forever on a screen that sits idle (#63: the
  setup guide and Dictate held the app at 50–75 % CPU on the emulator and
  starved its mic). An IDLE jar breathes twice, then draws only at each
  blink's start and end (6 frames per 10 s, about 1 % CPU). The Microphone
  step shows LISTENING for 4 s after the grant, then IDLE. The other states
  (LISTENING, THINKING) keep moving, so use them only while something is
  really happening. Moving jars draw at about 30 fps, whatever the display
  rate (`JarFrames`), so a listening jar takes less CPU from the decoder.
  With "Remove animations" on (`MotionDurationScale` 0), every state is drawn
  once, still.
  `FutoVoiceInput` is FUTO Keyboard's VoiceInputSwitch protocol. FUTO
  Keyboard 0.1.30, the release in September 2026 and still the latest on
  2026-10-03, doesn't have that activity yet, so the card shows the manual
  route (#11). The speech model step (#244, GitHub #31 and #42, Max's
  rulings 20, 21 and 23, cards H and R) first shows "Languages you speak"
  (`LanguagesLine`: the ticked languages an engine is for, as text; Change
  opens the editor, the one place they change, Max's walkthrough
  2026-12-20).
  The list is #103's, revived
  from its parked branch (00d8c808) without its recommender change, which is
  #247: `PhoneLanguages` reads the app's language, the whole system list (the
  phone's own, without the app's language: #312) and the keyboards' languages; `SpeechSettings` stores only the user's changes
  (`addedLanguages`, `excludedLanguages`); `UserLanguages.merge` builds the
  list; `UserLanguageStore` serves it to
  setup, the Engines tab's line, Settings' row and `LanguagesScreen` (the
  editor, Max's layout C2), and is the API #247 reads (`current()`, `main()`).
  Card R (Max, 2026-12-20): the list stands for every language the person
  speaks, so all of the phone's languages an engine is for start ticked (a
  Greek + English phone has both), and a tick or untick in the editor is
  the user's explicit choice: stored as an addition or exclusion, never
  overridden by a later setup, a languages change or a reopened guide (the
  last ticked language an engine is for can't be unticked,
  `LanguagesViewModel.canToggle`, checked again under the store's lock). Setup never writes Recognition
  language; only Settings does, which adds it to the list, and taking it
  off the list sets Auto. Auto means the list: `SpeechPrefs.autoLanguages`
  is a derived cache (the phone's own tags of the list's languages an engine
  is for, main first, `UserLanguages.autoTags`) that `UserLanguageStore`
  rewrites at every app start (before the warm-up), refresh and change,
  because the speech service reads settings without the phone's languages; a
  failed write is logged and redone next time. It can lag a phone-language
  change made while only the keyboard is used, until an app screen opens or
  the process restarts. The stored recommendation follows it
  (`SpeedCalibrator.watchAutoLanguages`). On Auto
  the engines are held to the list ("Held to the user's languages" below,
  #247). The recommendation for two or more is the
  first of the main language's ranking that counts for each (two quality
  bars) and detects the language by itself, else the first that chooses among
  them (Canary 1B v2, for Dutch with Danish, Latvian or Slovenian;
  `SetupEngineChoices.forLanguages`, `firstServingAll`), else the main
  language's pick, and the card says
  whether that serves them all (`servesAll`)
  (`setupRecommendationText`): Greek + English gets the Nano. This is a
  layer over the recommender's order, not #247's rule.
  Card H and Q1 (Max, 2026-12-20): a phone set to Cantonese or to Chinese
  with the Hong Kong or Macau region (zh-HK, zh-Hant-HK, zh-MO, zh-Hant-MO)
  means Cantonese at every memory size (`UserLanguages.primary`), and
  Chinese is shown unticked on the languages screen (`UserLanguages.suggested`). A tag
  that says Simplified itself (zh-Hans-HK, zh-Hans-MO) is Chinese; another
  Chinese locale beside it (zh-CN with zh-MO) doesn't override Cantonese, it
  is on the list too, ticked. Detect automatically is the opt-out and never changes. The
  recommendation asks for a chosen
  language by the phone's own tag for it (`UserLanguages.recommendationTag`:
  Chinese listed as zh-TW keeps Traditional characters). Then `SetupEngines` offers
  `SetupChoices` for those languages (`SpeechPrefs.setupChoices`,
  `SetupEngineChoices`): the recommended engine ("Recommendation" below,
  picked by default, so tapping straight through is unchanged), a lighter
  one, and the rest under "Other engines". The order is the recommender's
  own, asked again with each pick taken out (`SetupEngineChoices.ranked`),
  up to the first that doesn't fit the phone's memory (`LOW_MEMORY`); its
  rules aren't changed. The lighter one is the first after the
  recommended one whose download is at most half of its (`LIGHTER_SIZE_SHARE`),
  that needs less memory at its peak on this phone, and that has at least
  two quality bars where it was measured in the language, offered only when
  the recommended download is 300 MB or more. Each card is a radio; the
  picked one has the step's one accent button (Download, which starts at
  once). A card the
  user picked stays picked across a reload while it is still offered, and
  across the activity being recreated (saved state); a guide opened again
  picks an engine on its way, else one installed, else the recommended one.
  Change holds while any engine the guide offered downloads (it tells
  TalkBack "Waiting for the download"). An engine that finishes
  installing while the guide is open is selected when its download or
  import was the last one started in the guide and still on its way (a
  cancelled download or an import that ended without installing gives way
  to the one before), or when the engine that would run isn't installed; so a late download the user moved on from, or
  one started on the Engines tab, never replaces an engine that works. A
  load that can't save keeps the engines shown and says so; a first one
  says "Couldn't check your phone." with Try again. With no language
  on the list an engine is for, the line names them all and the
  recommended card says no engine is for it yet. It is
  the one step that can't be skipped (#74, Max: the Mic key step's "Try it
  here" box can't dictate without an engine): Next stays greyed out until
  that engine or any other is installed, and there is no "Skip setup". A
  saved step past it resumes on it while no engine is installed. The guide
  sets `SOFT_INPUT_ADJUST_RESIZE` while it is shown (`ResizeForKeyboard`):
  Android picked "pan" for MainActivity, and a tall keyboard (FUTO's on the
  Pixel 6a, #73) slid the top bar under the status bar. Leaving the guide
  sets "pan" again, always, and Settings opens the guide single-top, so a
  double tap can't stack two guides. The voice
  IME is found by component name `<package>/app.marmalade.stt.ime.VoiceInputService`.
  Its only subtype keeps `overridesImplicitlyEnabledSubtype` (`VoiceSubtypeTest`):
  without it Android enables an en_US voice subtype only on phones with
  English among their languages, and the mic keys would skip us elsewhere.
  `MainActivity` chooses the start destination once from `OnboardingSettings`.
- Settings order (#44, #42): Appearance, Speech, End of speech, Text
  cleanup, Support, About, Developer (last, out of everyone's way; no
  hidden opt-in). Within End of speech, Smart Turn patience shows only
  while a surface uses Smart Turn (`SpeechPrefs.usesSmartTurn`), the end
  words only while one uses an end word (`usesEndWord`), and the pause
  length always (the Dictate screen uses it). "Keep engine ready"
  (`keepModelLoaded`) is off by default since #42: the first session loads
  the engine, and it is freed once no listening surface is on screen,
  unless the user turned it on. While a surface is up it holds the engine
  (`SpeechEngineManager.hold`, #78), so its next session doesn't reload:
  the voice keyboard while its panel is shown (no blocker), the speak-now
  sheet from its first listen until it closes (Retry), and the Dictate
  screen while it is started, which also preloads (load plus the warm-up
  decode below) because its user is about to dictate. Closing the last hold
  frees the model, after the session if one runs; with Keep engine ready
  on, nothing frees it. The RecognitionService holds nothing (apps may stay
  bound to it for long), so each of its sessions loads and frees. A session
  that ends with no hold open frees the model as before. Holds are opened
  and closed on the main thread; the freeing runs on the manager's
  background scope and logs `Last hold closed: freeing <engine>`, a
  preload `A surface's hold preloads <engine>`. Either way the mic opens
  before the load and keeps what is said meanwhile (#78), so a load costs a
  later first word on screen, not the word. With
  it on, `SpeechEngineManager.warmUp` calls `SttEngine.warmUp` (#31): the
  load, then one 0.5 s silence decode outside the load lock. A session
  waiting for the load skips the decode; one that starts during it waits
  for that decode only, so the two never share the recognizer. Whisper
  skips it (its 30 s window makes it as costly as a real decode, no gain
  measured). A release during the load or the decode frees the model when
  it ends. An engine the manager forgets (another engine, language or
  tuning picked, files about to change) is dropped for good
  (`SttEngine.drop`): a load under way frees its model, a later warm-up
  loads nothing, and a session handed the engine just before still runs,
  then frees it. On the
  Pixel 8a it brought the first partial of Parakeet's first dictation down
  to the steady value (0.1–0.2 s). Support (`ui/screen/SupportSection.kt`,
  marmalade-tts-android's, both flavors) links out through `util/openUrl`:
  Support development (GitHub Sponsors), More Marmalade (Max's GitHub) and
  Report a bug (`BugReportUrl`). About keeps identity, privacy and licenses.
- Settings → Appearance (#35, marmalade-tts-android's): a colour preset
  (`ThemePreset`: Marmalade by default, Midnight, Forest, Berry, and
  Wallpaper, Material You, from Android 12) and a mode (`ThemeMode`: System,
  Light, Dark), stored by `data/AppearanceSettings` under the TTS app's
  keys. `MainActivity`, the voice keyboard and the speech sheet collect it
  and restyle live; `MainActivity` waits for it with the start destination,
  and keys the system bars' icons off the resolved light/dark. Marmalade,
  Midnight, Forest, Berry and Wallpaper are the shared design library's
  presets, drawn exactly as Marmalade TTS draws them (#87, below); High
  contrast (#68) is this app's own. The brand colours no Material role
  carries in both modes (Toast pills, a row's in-use outline, warm-ink links,
  the mic) are `MaterialTheme.accent` (`AccentColors`), per preset.
  `ThemePresetTest` checks that the shared presets equal the library's,
  that High contrast changes only its listed roles and meets AA, and that
  the accent colours read. Emulator screenshots of every preset in light
  and dark from before the library (Appearance, the Engines tab, the
  details dialog, the setup guide's card, the voice keyboard) are in
  `docs/screenshots/35/` (`index.html`).
- **Design library (#87).** The theme is the shared Marmalade design
  library, `marmalade-ui-android`, a git submodule at
  `third_party/marmalade-ui-android` built from source as the Gradle module
  `:marmalade-ui` (package `app.marmalade.ui`). It is Marmalade TTS's
  theme layer lifted as TTS has it (1.3.0 plus TTS #89's dark-mode AA
  fixes): the colour schemes and presets, the depth ramp
  (`MaterialTheme.depth`: page → card → raised, sheet, scrim; the ink ramp
  `dim` / `faint` / `ghost`; hairlines `line` / `line2`; soft CSS-style
  shadows, `Modifier.softShadow`), `MarmaladeMotion` (easing (0.2, 0.8,
  0.2, 1) at 150 / 200 / 320 ms, `riseIn`, `rememberReducedMotion`),
  shapes, typography, Manrope and Momo Trust Display, and the components
  `MarmaladeCard`, `MarmaladeSheet`, `MarmaladeMenu`, `chevronAngle`,
  `WorkingDots`, `LiveDot` and the stepped slider track. Rules: the
  library has no app code; this app's theme (`ui/theme/`) is a thin layer
  that calls the library's `MarmaladeTheme(colorScheme, darkTheme,
  wordmarkColor, depth)` hook with its own High contrast scheme (whose
  depth keeps the full-strength quiet text), its `AccentColors`, the focus
  ripple and its wordmark family (Momo from the library, Fredoka as the
  fallback). Where the app draws a style from a shared token, its contrast
  must equal TTS's: `TextContrastReportTest` checks that and writes the
  per-style table (`app/build/reports/text-contrast.json`), each row
  marked `shared`, `library` (a library change since TTS's own theme,
  260fc1d, that TTS gets when it moves its pin: the AA error reds) or `stt`.
  The app's own differences are small and listed there: links and text
  buttons in light mode are the preset's dark ink (#68), and so are light
  Midnight, Forest and Berry's section titles (their primary is below AA
  on cards); pills keep this app's preset colours; the dark Marmalade mic,
  progress bars and busy rings stay toast (#68 P2-B; Max, #87 round 3:
  `accent.progress`); meters keep their own 3:1 unlit outline. Max's round
  3 kept three things from before the library: the dark Dictate
  transcript sits on the page colour inside a hairline, the engine cards
  are main's outlined cards in light mode, and in dark mode the engine in
  use has only its outline, no wash (an engine card's outline is the pill
  colour, toast in Marmalade; an Other engines row's is `accent.ink`).
  Since round 3 the library's presets recolour the secondary and tertiary
  roles too (the working dots, a default progress track and the slider
  track carry no orange outside Marmalade; a dark preset's
  secondaryContainer is its dark tone, so a default track never matches
  its bar), the tab pill comes from the library's
  `marmaladeNavigationBarItemColors` (toast on the Marmalade palette,
  primary in a dark preset, 3:1 on the bar), and its error red is AA in both modes (Red 700 light, Red 400
  dark), so High contrast no longer overrides it. Move the pin in its own
  commit, naming the library commit and what changes on screen; the
  library's own `CHANGELOG.md` says what each commit brings.
- Polish (#84, TTS's #83 with Max's picks): the bottom bar has a hairline
  and the soft bar shadow, and on the Marmalade palette a toast tab pill;
  the selected tab's label is bold (#89, the library's
  `MarmaladeNavigationBarLabel`, still capped at 1.5× font scale); tabs crossfade, detail pages rise in, back only fades. Cards are the
  library's `MarmaladeCard` in both modes, except the light engine cards
  and the dark transcript (above). Settings, licences and the
  cleanup lists sit on the page with ink hairlines and faint row icons.
  Setup steps rise in, download bars glide, Check files and the setup
  guide's checks show `WorkingDots`; the mics keep their spinning ring
  (Max skipped the halo). The voice keyboard has a hairline along its top;
  the speak-now popup is the sheet step over the library's scrim with a
  hairline edge. The Pause length slider uses the library's stepped track.

**System entry points (#5, D6).**
- `ime/VoiceInputService` is the voice keyboard: an `InputMethodService`
  that hosts Compose itself (its own lifecycle, saved-state and ViewModel
  owners). `VoiceIme` (pure) is the panel's state machine. `ImeTextWriter`
  puts partials in the composing region and applies each Final as a
  `TextEdit` against the 1000 characters before the cursor. A partial is
  composed already cleaned up, as the Final would write it, against the
  context read when composing starts (#223, GitHub #16): switching to
  another keyboard deactivates the connection and the editor commits the
  composing region as it stands, before the keyboard can act, so it must
  hold the cleaned text (replacements, snippets, digits, no fillers). A
  composing region can't delete the text before it: when the edit would
  delete only spaces or marks there (a spoken "comma" after a space), the
  cleaned text shows after them until the Final tidies them; when it would
  delete words ("scratch that"), the partial shows as heard. "Scratch that"
  removes only dictated text (#164), never text that was typed or was there
  before: `:textproc` is told how many characters at the end of the text before
  the cursor were dictated (`process(dictated = …)`), and no caller that forgets
  can lose text (the default is none). It reaches across listening sessions, since
  "dictate, stop, tap, scratch that" is the ordinary way to use Tap to stop.
  `DictationState.dictated` counts them on Dictate (from 0 at Clear and Undo, and
  at an audio file's start and end: its text and the mic's stay apart); a one-shot
  request's text is all its own. The keyboard doesn't own the field, so
  `ImeTextWriter` keeps the text its last Final left before the cursor and counts
  only while the field still reads so. It works that text out rather than
  reading it back (a Compose field may answer from before the edit), and keeps all
  of it since the first Final, so words typed further back than it reads are noticed
  when the scratches come to them. The panel's delete key keeps the rest of the
  dictated text in reach; so, in a field of under 1000 characters before the first
  Final, does the user deleting some of its end or putting the cursor back into it.
  Typing, or an app rewriting the text, ends its reach until the next Final. The
  kept text stays in memory and goes with the field: when input starts on another
  one, input finishes (but for a rotation) or the panel hides, when the field is
  emptied (a sent message), and in a private field when the session ends. A restart
  counts as the same field only if the app describes it the same (package, id, input
  type, hint, label), since Compose and web pages share one id among their fields.
  A partial that
  cleans up to nothing (fillers, "hello scratch that") leaves the last one
  showing, so the field never reads blank mid-utterance; an empty raw
  partial (a dropped phantom) still takes it out. Line breaks at a
  partial's end wait for the next word or the Final: Chrome leaves an
  empty line in a `contenteditable` for each composing region that ended
  in one when it is replaced. An ordinary Final is one `commitText` over the composing region,
  so the field never reads blank in between: a reactive field that resets
  on a blank (Gemini's, GitHub #22, #226) lost the Final when the partial
  was emptied first. A Final whose edit deletes earlier text reads the
  field first: when it still ends with the partial (composing, or
  committed under it by a field that finished composing), one batch edit
  finishes composing and deletes the partial with the command's
  `deleteBefore`, then commits; otherwise (the editor filtered the
  partial) it empties the composing region and works against the context
  cached when the partial started. When the app restarts input on the same
  field and the field is then empty before and after the cursor (a
  messenger's Send takes the box's text and clears it with `setText("")`,
  which restarts input; the keyboard stays), `ImeTextWriter.inputRestarted`
  reports a take and `TakenWords` leaves the taken words out of the session's
  later raw partials and Finals, before `:textproc` (#161, GitHub #26:
  before, the next partial and the Final after Done put the whole message
  back). `SttEvent.Partial.utterance` tells the kept utterances (Tap stop,
  End word) from the one in progress: the kept words taken come off as an
  exact prefix (kept text only grows at its end), and the taken words of the
  utterance in progress are matched against its later text by a word edit
  distance that keeps a word when unsure (`TakenWords.cut`: "want to" →
  "wanna" loses nothing). When that utterance ends it is kept (the match is
  settled) or dropped as a phantom (#158: nothing of it comes back). Such a
  Final ends an auto-mode turn even when nothing is left to add. A restart
  that leaves the partial in the field (committed by the old connection's
  close, as an `EditText` does, or still composing in a Compose field) puts
  it back under a composing region and reads the context afresh (#130 F7,
  #223, #238): the next partial would otherwise add a second copy. Only where
  the field shows the partial is ours, never at a copy of the same words the
  user wrote (#238: the partial may have been moved, rewritten or removed,
  and a cancel would then delete the user's text). There is no search for
  it: the keyboard keeps where the partial is, from where it went (the
  length of a read before it that reached the field's start), corrected by
  the editor's reports (`onUpdateSelection`'s composing region, when its
  length is the partial's). When that offset ends at the cursor and the text before
  the cursor ends with the partial, it is `setComposingRegion` (a read that
  reached the field's start pins the cursor, and the restart's offset must
  agree; the text doesn't change) or, in a field with 1000 characters or
  more before the cursor, one batch edit that deletes the partial and
  composes it again, where the editor's offset agrees. When the text before
  the cursor ends with the partial's words but the offsets don't confirm it,
  nothing changes: at worst the next partial lands beside it. Elsewhere (the
  cursor moved, a restart with a selection) only when a read before the
  cursor or the selection reached the field's start, and the selection reads
  in full: then where the partial is still at its offset. A restart with a
  selection that the partial didn't go back over, while a partial shows,
  collapses the selection to its end, so the next partial can't replace the
  selected text, but only a selection the field confirms (its text reads
  that long, or a read before it ends at its start): the restart's offsets
  can be the old text's. A selection made before dictating (or with no
  partial showing) is replaced by the next Final, as typing would, and only
  by a Final (#282): while text is selected and nothing composes, partials
  show in the panel but not in the field. Composing one would delete the
  selected text at once, and a cancel, a dropped phantom or a Final that
  cleans up to nothing then has no words to put in its place; the selection
  stays as it was, its styling included. The cost: a keyboard switch
  mid-utterance finds no partial to commit and leaves the selection. A restart
  with everything selected reads empty on both sides of the selection, so
  the selected text decides whether the app took the text (#161; an editor
  that can't hand it over counts as a take). An editor can also end the
  composing region with no restart: Chrome does when a page script rewrites
  the text under it (a rich web editor re-rendering; a tap doesn't, in
  Chrome 124 or Compose), and the next partial or the Final then landed
  beside the committed partial (#238). The service passes
  `onUpdateSelection`'s composing region to `ImeTextWriter.selectionChanged`;
  a report of none while a partial shows, after the editor has reported the
  partial composing, makes the next partial, Final or cancel take it back
  first by the same rules. A report of none before that was sent for an
  earlier edit (reports come in order) and is ignored; an app that takes the
  partial out of composing within our own edit (a page's input handler)
  gets the next partial beside it. A command Final ("scratch that") after
  the partial was found away from the cursor, or when the offsets didn't
  confirm it, deletes from where the composing region is,
  never by the text before the cursor. Text the app changed starts the next
  partial afresh; an unreadable field is left as it was. A web page's Send
  can clear its box by script and keep focus (`textarea.value = ""`, a
  `contenteditable` emptied): Chrome 124 drops the composing region and
  reports none, but doesn't restart input, so before #258 the next partial
  put the sent words back. Before each session event `KeyboardText` asks
  `ImeTextWriter.fieldCleared`: after such a report of none (counted only
  after the editor acknowledged the composition, as above), a field that
  reads empty before and after the cursor, with nothing selected, is a take
  for `TakenWords`, as an empty field after a restart is. A field that holds
  any text, or can't be read, is no take. A partial left in a
  field that lost focus can't be reached afterwards. `KeyboardText` holds this wiring and the hand-back, apart from the
  service so it is tested. The keyboard listens only while shown, and
  `IdleTimeout` pauses it gracefully after 30 s without speech
  (`speech/ListenTimeouts`, next to the 6 s one-shot timeout) in the auto
  modes only, unlocked (#43, see "End of speech"); there the first Final
  that adds words also ends listening (as Done in Pause and End word; in
  Smart Turn the panel stays, #260). Done and Cancel call `switchToPreviousInputMethod()` through
  `KeyboardText.handBack`, after `ImeTextWriter.awaitEdits` (one read on the connection, answered in order behind our edits: the
  switch reaches the app by another route, and an edit still queued when it closes the connection is
  dropped, which lost the Final after Done in 2 of 3 runs on a Pixel 6a, #161), and so does hiding
  the panel any other way (Back, Home), unless the keyboard itself opened
  an activity. `MicPermissionActivity` asks for the mic, which an input
  method can't do itself.
- `system/MicPrompt` decides, for everything that asks for the mic (Dictate,
  the benchmark and setup through `ui/components/rememberMicPermission`, and
  `MicPermissionActivity`), when Android won't show its prompt any more and
  only the app's settings page helps (#301). Android gives no rationale both
  then and after a first prompt closed unanswered, so a refusal counts as
  blocked only when the one before it was a refusal too; that one fact is kept
  in the `mic_prompt` SharedPreferences until the mic is allowed.
- `recognizer/OneShotSession` is the shared "one request, one result"
  logic. The first utterance that adds words after `:textproc` stops the
  engine (commands alone don't, #163). Nobody speaking for 6 s (`ListenTimeouts.NO_SPEECH_TIMEOUT_MS`)
  stops it too, and so does an end word (#43); the sheet's lock turns all
  three off. Tap stop never applies to one-shot requests (#41): both
  surfaces call `SpeechEngineManager.listen(ListenSurface.APPS)`, whose
  choices leave it out. With it no utterance would end until the caller
  stopped, and the no-speech timeout (cancelled once speech starts) could
  never fire again, so the mic stayed open. We chose
  this over a maximum listen time because callers of both APIs expect the
  answer at the first pause (as Google's recognizer gives it), and a cap
  would still hold the mic long after the user finished.
  `RecognizeSpeechActivity` (ACTION_RECOGNIZE_SPEECH, state machine
  `SpeechSheet`) and `MarmaladeRecognitionService` (SpeechRecognizer; codes
  in `RecognizerCodes`) build on it. The 6 s timeout, like the keyboard's
  idle pause, counts from `Ready` (the model loaded), not from the mic
  opening, so a slow load is never taken for silence (#78).
  `readyForSpeech` goes out once per request at `Listening`
  (`ReadyForSpeech`): the mic is open and what the user says is kept, even
  while the model still loads. All three surfaces leave "Loading model…"
  at `Listening`. A missing model is
  `ERROR_LANGUAGE_UNAVAILABLE` on Android 12+. A model that is installed
  but fails to load (`SttErrorKind.MODEL_LOAD`, #141: a damaged file, an
  ONNX Runtime error, a missing native library; the VADs and the session
  are built inside the same try; since #310 and #313 sherpa patches 0016 and
  0017 make a native load or decode that fails throw instead of ending the
  process) is `ERROR_CLIENT`, and the sheet says
  "The speech model couldn't be loaded" with Try again. A caller's `EXTRA_LANGUAGE`
  applies to its request only (#43, `SpeechPrefs.forRequestLanguage`): it
  counts as the chosen recognition language, so it is the engine's hint
  where the engine takes one (`SpeechEngineManager.listen(language =)`; an
  engine loads its hint, so a different one rebuilds it for that request)
  and the cleanup language. Since #90 it
  also picks the engine (`routeLanguage`, "Speech APIs" below). The stored
  settings don't change. The request is cleaned with the rules of the
  engine that runs it (#139, `RecognitionRequest.cleanup`,
  `LivePipeline.get(engine, language)`): its cleanup language, its
  `lowerCaseLatin` and its family's recogniser (chat-token strip, phantom
  phrases). `TextProcConfig.forEngine` is the one place those three are set,
  for the settings' config (the active engine), a routed request and
  `TakeCleanup`; up to #139 a routed request kept the active engine's
  recogniser, so a Qwen3 chat token leaked when Parakeet Ultra was active.
  The speak-now sheet shapes its request like the service
  (`RecognitionRequest`, `routeLanguage`; segmented sessions and
  `EXTRA_AUDIO_SOURCE` stay service-only); a language no installed engine
  transcribes is shown on the sheet without listening and returns
  `RESULT_CLIENT_ERROR` (#90). Anything that pauses the sheet aborts it,
  with no result (#139): an app could otherwise start the sheet and put
  its own see-through-themed but opaque activity over it, which pauses the
  sheet without stopping it, and get back what the user said behind it.
  Not while our own mic-permission dialog is up, nor in split screen on
  Android 9, where the other pane having focus pauses the sheet while it
  stays in view (there only `onStop` ends it, and a cover in split screen
  isn't caught). From Android 10 every visible activity stays resumed in
  split screen and freeform windows, so a pause means covered. A window
  drawn over other apps ("Display over other apps") doesn't pause the
  sheet; `HIDE_OVERLAY_WINDOWS` was left out of #139 (no new permissions).
  The sheet keeps the user's snippets and dictionary (it is the mic): an
  app could play a trigger through the speaker into an open sheet, but the
  sheet is in view and can no longer be hidden while it listens.
  `LanguageDetailsReceiver` answers
  `ACTION_GET_LANGUAGE_DETAILS` sent to our package with the installed
  languages and the user's language. The gear Android shows next to the
  keyboard and the recognition service opens the Settings tab (the
  `SettingsActivity` alias of `MainActivity`).
  **Tasks (#220).** Every in-app "open the app" (the file-transcription and
  download notifications, the keyboard's and the sheet's "Open Marmalade
  STT") starts `MainActivity.openIntent`: the launcher's own intent
  (`MAIN`/`LAUNCHER`, the component) with `NEW_TASK`. A `NEW_TASK` start
  that finds the app's task brings it to the front only when the intent
  equals the task's root intent; otherwise Android stacks a new
  `MainActivity` on it. With `Intent(context, MainActivity)` (until #220),
  a task one of them started got a new, empty Dictate at the next launcher
  tap, and a launcher-started task got one at the next notification tap
  (API 35 and API 31 emulators). `OpenAppIntentTest` fails if anything
  else builds an intent for `MainActivity`. The speak-now sheet has
  `taskAffinity=""`: started with `NEW_TASK` (as a keyboard must: an input
  method has no task) it otherwise joined the app's open task, Dictate showed
  behind it and stayed in front once it closed. Without `NEW_TASK` (an
  app's `startActivityForResult`) it joins the caller's task as before. The
  sheet can't linger in the background either way: a pause ends it (#139).
- `speech/LivePipeline` keeps the `TextPipeline` for the current
  `TextProcSettings`. The keyboard calls `get()` for each Final; Dictate
  builds its own (`DictateViewModel`). The speak-now sheet and the service
  call `get(engine, language, personal)` with the request's
  `RecognitionRequest.cleanup`. Without `personal` (a caller's own audio,
  #139) the user's snippets and dictionary are left out. Settings that can't
  be read are the defaults (#302), caught here and not in `config`, which the
  list screens write back from.
- Debug builds add `debug/SpeechTestActivity`: a caller for all three entry
  points with a text field.


**Speech APIs (#90).** Every public Android speech-input API a third-party
recognizer can serve, and what we do with it. Requests are parsed once
(`recognizer/RecognitionRequest`); the service maps a session onto the
callbacks in `ServiceSession` and runs requests one at a time in
`ServiceRequests` (both framework-free, unit-tested); the debug
build logs every call and its extras (tag `RecognitionService`, never in
release). `tools/recognizer-probe/` is a separate-package test client that
drives all of it the way other apps do; `check.sh` there runs the
scenarios on a device and checks the outcomes.

*Root cause of Duolingo's "could not recognize the input" (GitHub #1):*
Android checks `RECORD_AUDIO` along the attribution chain, the proxy (us)
included, and our app is in the background whenever another app asks, so
every request from another app failed at once with
`ERROR_INSUFFICIENT_PERMISSIONS` (458–1103 ms on the API 35 emulator,
three runs, by component and as the default service). All earlier tests
drove the service from our own debug `SpeechTestActivity`, in our own
foreground process, which hid it. Android 12+ wants the service to create
an attribution context for the caller in `onStartListening` and open the
mic with it (`AudioRecord.Builder().setContext`); the framework then skips
its own check and blames the caller's foreground mic access. Android 9–11
have no attribution sources; there the framework binds the service from
the caller directly (not verified on those versions).

*The caller must be visible to us (#96).* Before `onStartListening`,
`RecognitionService` preflights the caller's `RECORD_AUDIO`
(`PermissionChecker.checkPermissionForPreflight`) from our process, and
Android 11+ package visibility applies to that call: if our app can't see
the caller, the preflight is hard-denied, the framework logs `#startListening
received from a caller without permission RECORD_AUDIO` and answers
`ERROR_INSUFFICIENT_PERMISSIONS`, and our code never runs. system_server
logs `AppsFilter: interaction: <us> -> <caller> BLOCKED` at that moment.
Since Android 11 the system binds the service (`RemoteSpeechRecognitionService`),
so the caller never binds us itself and never gets the implicit visibility a
direct bind gives. On a Pixel 6a (Android 14) the probe was refused 48 of 49
times, whatever the delay between bind and start (0–6 s) and whether our
process was warm or cold; the pass came just after a reinstall (the
visibility cache settling). Once the probe had bound our service directly it
passed 5 of 5. Fix: `<queries>` for `MAIN`/`LAUNCHER` apps (30/30 by
component and 30/30 as the default service; the unfixed release 0/10), for
keyboards (`android.view.InputMethod`, already queried since #61 for the
setup guide) and for accessibility services. A query intent also matches a
package's exported services (`AppsFilterUtils.matchesPackage`, AOSP 14). On
the 6a, probes with no launcher icon: one declaring an accessibility service
was refused 5/5 by the 1.2.0 release and answered 5/5 by the fix; one
declaring an input-method service (not enabled) was answered 5/5 by both;
one declaring neither was refused 10/10. Within a minute or two of a package
install an invisible caller sometimes passes (3 of 10) while the visibility
cache settles. Callers that are none of these stay refused;
`QUERY_ALL_PACKAGES` would cover them but is a Play-restricted permission.
A request with `EXTRA_AUDIO_SOURCE` skips the preflight.

| API | Status | What we do / why not |
|---|---|---|
| `startListening` from another app | **added (#90, #96)** | the mic is opened for the caller, and apps with a launcher icon, keyboards and accessibility services are visible to us so Android's preflight passes (above) |
| `readyForSpeech`, `beginningOfSpeech`, `rmsChanged`, `endOfSpeech` | supported | ready at `Listening` (#78); rms on Google's -2..10 scale. A plain request: beginning once, end once (at the session's end or the caller's stop; its first utterance may be noise, and listening goes on). A segmented session: beginning and end per utterance (#124), the end as soon as the engine decides it (`SttEvent.SpeechEnded`: the VAD's pause, Smart Turn's verdict, a stop's flush), before its decode and its `onSegmentResults`; never twice, and none begins after the caller's stop. Waze asks for a session segmented by its stream and stops its recording at the first `onEndOfSpeech`: up to 1.2.2 that came only when its own 10 s `stopListening` ended the session (GitHub #7) |
| `RESULTS_RECOGNITION` | supported | one hypothesis (two with formatting) |
| `CONFIDENCE_SCORES` | **added** | -1 per hypothesis, Android's "unavailable": sherpa-onnx's offline results carry no probabilities, and an app reading the array unguarded mustn't crash on a missing one. Also `EXTRA_CONFIDENCE_SCORES` on the sheet |
| `EXTRA_LANGUAGE_MODEL` | **added: web search ends with Auto-stop** | `LANGUAGE_MODEL_WEB_SEARCH` (Android's hint for a short query) is a short command: Pause unless the user chose an end of speech for other apps ("End of speech", #120). `LANGUAGE_MODEL_FREE_FORM`, or none, keeps the setting. The model itself is the same for both |
| `EXTRA_MAX_RESULTS` | **added** | a cap; we never have more than two hypotheses |
| `EXTRA_PARTIAL_RESULTS` | supported | `cleanPartial`ed partials, blank ones too (the last turned out to be noise) |
| `EXTRA_PREFER_OFFLINE` | n/a | always offline |
| `EXTRA_LANGUAGE` | **added: picks the engine** | the active engine if it transcribes the language, else the best installed one for it (`routeLanguage`: the recommender's near-best and preference order; the stored choice stays), else `ERROR_LANGUAGE_UNAVAILABLE` (an engine could be downloaded) or `ERROR_LANGUAGE_NOT_SUPPORTED` (none could); `ERROR_CLIENT` before Android 12. The sheet shows the same as a message. A language-learning app asks for the language being learned; running the active engine regardless would give it the wrong language's words (not seen in Duolingo's own calls: it couldn't be installed for #90) |
| `EXTRA_LANGUAGE_PREFERENCE`, `EXTRA_SUPPORTED_LANGUAGES`, `EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE` | **added** | the `ACTION_GET_LANGUAGE_DETAILS` answer below |
| `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` | **added** | clamped to 0.3–5 s when the request is parsed. A plain request: Pause with that silence instead of the user's end of speech; a segmented one: the session ends after that pause (`OneShotEnd.Pause`, counted from the last Final) |
| `EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS` | **added** | at most 60 s. Both lengths are read as Long or Int only (typed on Android 13+, so a caller can't have a class of its choosing deserialised in our process); anything else, or a value that can't be read, counts as absent. No end of the session's own (first end, end word, timeout) before it; new speech cancels a held end |
| The user's own use while another app listens | **pre-empts (Max, 2026-10-21)** | starting the voice keyboard's mic, Dictate or the speak-now sheet while another app's RecognitionService request holds the engine (mic or stream) ends that request at once (`SessionArbiter`): it is cancelled, its mic or stream closes, and the app gets `ERROR_RECOGNIZER_BUSY`; what it had heard is dropped, segments already sent stay sent. BUSY rather than `ERROR_CLIENT`: Android documents BUSY as "RecognitionService busy" and apps already handle it for a second client (retry later), while CLIENT means the app misused the API. Google's recognizer has no such hand-over to copy: on the emulator, when our Dictate took the mic during its session it heard silence and ended at its own timeout (`ERROR_NO_MATCH`). A release deferred behind the pre-empted session (a surface's hold closed meanwhile) is undone (`SttEngine.keep`), so the model isn't unloaded and reloaded under the user. The user's session then starts without a busy error, and on the same engine without reloading its model. Never the reverse: another app's request gets BUSY while the user's own session starts or runs, before it picks an engine (routed to another engine or hint it would otherwise build a second engine beside the user's: two mics, two models). That check also reserves the request's place (`SessionArbiter.enter`, #140), so a user's session that starts while the request is still picking its engine pre-empts it before it builds or claims one. A request's `stopListening` reaches only its own session (#140): before, one arriving while the request was still routing its language, or after it was pre-empted, ended the user's dictation |
| How long a request may run | **bounded** | no caller holds the mic or the engine (the keyboard and Dictate would get busy) for ever: a request from the mic is stopped after 10 min (`RecognitionRequest.MAX_MIC_LENGTH_MS`; what was heard is still transcribed), whatever its extras asked, the speak-now sheet's too, even locked (#257: `SheetListen.session`); a stream by its audio (next row) |
| `EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS` | not honoured | Smart Turn and Pause decide when speech is complete; Android documents the extra as possibly ignored |
| `EXTRA_SEGMENTED_SESSION` (33+) | **added** | `onBeginningOfSpeech`, `onEndOfSpeech` (#124) and `onSegmentResults` per utterance, then `onEndOfSegmentedSession` (also with nothing heard); all three kinds. A spoken edit ("delete that") can't take back a segment already sent |
| `EXTRA_AUDIO_SOURCE` + `_CHANNEL_COUNT`/`_ENCODING`/`_SAMPLING_RATE` (33+) | **added** | `speech/StreamCapture`: 8/16/24/32-bit and float PCM, 1–8 channels, 8–192 kHz, resampled to 16 kHz in memory, never written. The format extras are read as any `Number` (Int, Long, or a Serializable one: Waze's sampling rate arrives as a `Parcel$LazyValue`, which `getIntExtra` ignored, #116); zero or less counts as absent (Android's default), beyond Int is refused. A plain request over a pipe or socket ends like the mic's (#116): the user's end of speech (Pause, as a short command, until the user chooses one for other apps, #120), an end word, or the no-speech timeout (speech starting more than 6 s after ready gets `ERROR_SPEECH_TIMEOUT`, as from the mic), with the stream's end as the fallback (a caller that stops writing early still gets what was heard). An utterance the engine's flush begins after that end isn't added (a fast pipe is read ahead of the session). A regular file (`Os.fstat`, `S_ISREG`) runs to its end as before: a recording has no latency to win and its caller wants all of it. Waze holds its pipe open a fixed 10 s and leaves the end to the recognizer; up to 1.2.1 its result waited for that. A session segmented by the stream (`EXTRA_SEGMENTED_SESSION` = `EXTRA_AUDIO_SOURCE`) also runs to the stream's end; segmented by a pause or a minimum length, a pipe ends as from the mic. Read up to 60 s ahead of the session (the engine's `EarlyMic` queue), then only as fast as the engine consumes it (not live: no drops, no too-slow evidence), so a real-time writer is never blocked and a fast pipe is read well ahead (a stop flushes what was read). A pipe or socket is paced (#118): the hops waiting in that queue are its lag, and behind it the session skips partials to catch up, as behind the mic ("Stage-1 pipeline", step 8). Speculative decodes aren't skipped, for the mic either: one is the Final's own decode, done early. On a Pixel 6a with the caller in the foreground, Parakeet Ultra with Smart Turn keeps up with Waze-style audio (its result 1.3–2.2 s after the speech's end, before and after #118). With the screen off and the caller in the background, Android runs our service on the slow cores and the engine falls 3 s or more behind; there the time goes to the speculative decodes (a short pause mid-sentence starts one), not to partials, and skipping partials gains little. A stream never reports `TooSlow`. At the queue's bound (60 s behind) the reader waits and the writer blocks, as before: nothing is dropped, and partials are already all skipped by then. The stream also ends when we have waited 10 s for audio without 1 s of it arriving (a stalled writer, a pipe never closed, one trickling bytes to keep it open; only time waiting on the caller counts, not decoding), after 1 h of audio (`/dev/zero`), or 1 h after its first read whatever it does (decoding included: a 1 h file on an engine slower than real time is cut short, with what was decoded by then). So a live streamer that only writes while someone speaks is ended by 10 s of not writing: it should send its silence too. A read returning no bytes (a non-blocking descriptor) waits 20 ms before the next. What came before is transcribed. The descriptor unparcelled from the intent is ours: taken before anything copies the extras (a copy keeps the incoming parcel's duplicate open until GC; `RecognitionRequest.from` reads with the intent's accessors), and closed when the request ends, however it ends (`ServiceRequests`). Needs no mic permission, so its text gets the generic cleanup only (#139, Max's design question 1): punctuation, numbers, capitals, fillers and phantoms, but not the user's snippets or replacement dictionary, which any app could otherwise read out by sending their triggers as audio. Those are for the user speaking into the mic. `ENCODING_DEFAULT` is read as 16-bit PCM (#139; it was refused). Other formats: `ERROR_AUDIO` |
| `EXTRA_ENABLE_FORMATTING` (33+) | **added** | we always format (`:textproc`); with the extra the lists are [formatted, raw]. Partials repeat the cleaned text as raw (the engine's own partial isn't kept) |
| `EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION` (33+) | **added** | trailing `.,;:!?。、，！？…` cut from partials |
| `EXTRA_MASK_OFFENSIVE_WORDS` (33+, default true) | not supported | we never change what was said; no word lists |
| `EXTRA_BIASING_STRINGS` (33+) | deferred | needs sherpa-onnx hotwords (modified beam search, transducers only); none of our engines run that way |
| `onCheckRecognitionSupport` (33+) | **corrected** | installed = every installed engine's languages that may run (the active engine's first, the spoken language leading, the phone's full tag after its language); supported = what a download would add |
| `onTriggerModelDownload` + `ModelDownloadListener` (33/34+) | **added (answers only)** | `onSuccess` when an installed engine covers the language, else the language error. We don't download on another app's say-so: hundreds of MB, and downloads are the user's choice (D10). Pending languages aren't reported |
| `EXTRA_ENABLE_LANGUAGE_DETECTION` / `onLanguageDetection`, `EXTRA_ENABLE_LANGUAGE_SWITCH` (34+) | deferred | sherpa-onnx's detected language (Whisper's `lang`) isn't surfaced by our sessions, and Parakeet has none |
| `EXTRA_REQUEST_WORD_TIMING`, `EXTRA_REQUEST_WORD_CONFIDENCE`, `RECOGNITION_PARTS`, `RESULTS_ALTERNATIVES` | not supported | no per-word data reaches the session |
| `onBufferReceived` | not supported | optional; we don't send audio to apps |
| `ERROR_RECOGNIZER_BUSY` on a quick restart | **fixed** | a start right after `cancel` waits for the cancelled session to let go of the engine (a model load can't be interrupted); reproduced with cancel + start 1.5 s in. Our own busy check is gone: Android already turns a second session away, so a session of ours still running at a start is one it is done with (a dead client's cancel still on its way: seen once, under load), and it is cancelled and waited for. A request cancelled while it waits still ends after the session it waited for, so a third start waits for the real holder too |
| `ERROR_CLIENT` (start twice), `ERROR_RECOGNIZER_BUSY` (second client), `ERROR_SERVER_DISCONNECTED` (`destroy` then a new recognizer at once), `ERROR_TOO_MANY_REQUESTS` | framework | Android's own session bookkeeping sends these (one session per service); Google's recognizer gets the same on the emulator |
| `ERROR_CANNOT_CHECK_SUPPORT`, `ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS` | n/a | we implement both checks |
| The client dying mid-session | handled | Android 12+ calls our `onCancel`; a callback that fails sends an error first (which frees the framework's session) and aborts the mic |
| Extras we can't read (#300) | handled | an extra of the caller's own class (Parcelable) throws when it is unpacked: on Android 12 and older at the first read of any extra, from 13 only at its own. Every exported entry point reads another app's intent through `readSent`: the service answers `ERROR_CLIENT` (an unreadable `EXTRA_AUDIO_SOURCE`: `ERROR_AUDIO`), the sheet `RESULT_CLIENT_ERROR`, the language-details broadcast `RESULT_CANCELED`; a share or `MainActivity` takes the extra as absent. Unreadable extras in `EXTRA_RESULTS_PENDINGINTENT_BUNDLE` are left out and the words still sent |
| `ACTION_RECOGNIZE_SPEECH` | supported, **aligned** | the sheet; same request parsing and routing; `EXTRA_PROMPT` shown; `EXTRA_RESULTS_PENDINGINTENT` honoured, and allowed to open the caller's activity when it has none on screen, as a widget (Android 14+ blocks that unless the sender opts in, `sendResults`, #289); segmented sessions and audio sources stay service-only |
| `ACTION_GET_LANGUAGE_DETAILS` | **added** | `LanguageDetailsReceiver`, for broadcasts addressed to our package (unreadable settings answer `RESULT_CANCELED`, never a crash). The preference is the language chosen in Settings, else the phone's (`phoneLanguageTag`, here and in `onCheckRecognitionSupport`: not the app's own language from Android's per-app setting, and without `-u-` extensions, #300). `getVoiceDetailsIntent()` never finds it: it reads `DETAILS_META_DATA` from the `ACTION_WEB_SEARCH` activity |
| A routed request and Keep engine ready | handled | a request that `EXTRA_LANGUAGE` routed to another engine (or another language hint) loads it in the active engine's place; where one is kept loaded (Keep engine ready, or a surface's hold) the active engine is loaded again a minute after the last such request (`EngineHolds.routedSessionEnded`): the keyboard finds its engine ready, and a language app asking again soon finds its own still warm. The stored choice never changes. Accepted costs: a routed request arriving while the restore is loading the active engine loads its own beside it for a moment (two models at once, briefly); and an app alternating languages can make us load about two models a minute, only engines the user installed |
| `SpeechRecognizer.isRecognitionAvailable` | supported | true with us as the service (the probe checks it) |
| `recognition_service` `settingsActivity` | **fixed** | the gear opens the Settings tab (`SettingsActivity` alias), not Dictate; the voice keyboard's too |
| `ACTION_VOICE_SEARCH_HANDS_FREE`, `ACTION_WEB_SEARCH` | n/a | search apps' actions; we are not one, and registering would hijack web search |
| `createOnDeviceSpeechRecognizer` | n/a | binds the OEM's trusted on-device service (`config_defaultOnDeviceSpeechRecognitionService`), never a third-party one. Apps that use it don't reach us whatever the user picks |

**Engine families (D4 as built, #13).** The catalog's `EngineFamily` picks
the sherpa-onnx config and the session type:

| Family | Engines | sherpa-onnx | Session |
|---|---|---|---|
| `WHISPER` | Whisper Large v3 Turbo | `OfflineRecognizer`, whisper | `StreamingSession` |
| `NEMO_TRANSDUCER` | Parakeet Ultra (default, #45; word-final Greek `<unk>` read as ς, #105; 4-bit encoder without spinning, #119), Parakeet TDT_CTC 110M (TDT head), kulak (#259: ufak AI's Turkish TDT, no input gain), GigaAM v4 and GigaAM Multilingual (#208: RNN-T heads; sherpa reads `is_giga_am` from the encoder's metadata; trailing quiet trimmed to 0.2 s, `trimsTrailingQuiet`; Multilingual's hint picks its `LANGUAGE_ENCODER` graph) | `OfflineRecognizer`, `nemo_transducer`, 0.3 s tail padding | `StreamingSession` |
| `TRANSDUCER` | Auden zh-en (#206, debug builds only, `DebugEngines`: our export, int8 encoder) | `OfflineRecognizer`, `transducer` (icefall Zipformer), no tail padding | `StreamingSession` |
| `NEMO_CTC` | Parakeet TDT_CTC 0.6B ja (CTC head, #60) | `OfflineRecognizer`, nemo (CTC), 0.3 s tail padding | `StreamingSession` |
| `CANARY` | Canary 180M Flash, Canary 1B v2 (#112; word-final Greek `<unk>` read as ς) | `OfflineRecognizer`, canary (src = tgt language; patches 0008/0009) | `StreamingSession` |
| `QWEN3_ASR` | Qwen3-ASR 0.6B | `OfflineRecognizer`, qwen3Asr (tokenizer files installed flat) | `StreamingSession` |
| `STREAMING_TRANSDUCER` | Nemotron 3.5 Streaming 1120 ms (hi/ar/vi), X-ASR-zh-en 960 ms (icefall Zipformer2, sherpa reads the model type from the ONNX metadata; #206; a user engine for Chinese since #234; it writes a space after each full-width comma, which the cleanup drops in any language) | `OnlineRecognizer`, transducer, endpointing off, chunk + 0.2 s tail padding | `OnlineSession` |
| `STREAMING_PARAFORMER` | Paraformer-zh-streaming (#206, debug builds only, `DebugEngines`) | `OnlineRecognizer`, paraformer, endpointing off, chunk (600 ms) + 0.2 s tail padding | `OnlineSession` |
| `GRANITE_CTC` | Granite Speech 5.0 470M TurboCTC (#32) | none: ONNX Runtime's Java API (`GraniteOfflineTranscriber`) | `StreamingSession` |
| `COHERE_TRANSCRIBE` | Cohere Transcribe 2.0 Nano (user engine since #202) and 2.0 (#199; behind `OFFER_COHERE_2`, debug builds meanwhile, `DebugEngines`) | `OfflineRecognizer`, cohereTranscribe (patch 0013: v2's prompt and front-end; "" is auto-detect; the 2B encoder's weights in `EXTERNAL_DATA` files); every decode in Cohere's clean mode (stream option `transcript_mode`, #209), verbatim only with Remove filler words off in English (`SpeechPrefs.cohereVerbatimFor`, part of the engine choice, so it reloads) | `StreamingSession` |
| `OMNILINGUAL_CTC` | Omnilingual ASR 300M CTC v2 (#180 as a debug engine; a user engine since #184; its cleanup folds other Indic scripts into the language's, `foldsIndicScripts`; only when the cleanup language is an Indic one, so not on Auto with, say, an English phone) | `OfflineRecognizer`, omnilingual (no language option, no tail padding) | `StreamingSession` |

- **Offline families** share the stage-1 pipeline above. `livePartials`
  turns the 200 ms re-decode off for the slow models (Qwen3-ASR, Whisper
  turbo): they show text when an utterance ends. **Parakeet re-decodes like
  Whisper.** Its encoder is non-autoregressive and the TDT decoder skips
  blank frames, so a whole-utterance decode should cost no more than a
  distil-small.en one (on the #13 emulator run it was faster: RTF 0.48 vs
  0.64; the Pixel run decides), and live partials keep dictation feeling the same as with the
  default. The Final still comes from the VAD segment. Finals-only would
  save CPU but leave the user staring at nothing for whole sentences.
- **Paced partials (#201).** A partial decode can't be interrupted, so a
  Final whose segment closes while one runs waits for it. The fixed 6 s
  partial window bounds that for engines whose decode is cheap or flat in
  length; Cohere Transcribe's encoder grows linearly with the audio and the
  2B costs 4x the Nano. An engine with `partialBudgetMs` gets a
  `PartialPace` (one per engine instance, `SttEngines.create`, shared by its
  sessions) that records every decode's time per sample (partials, commits,
  speculative and real Finals, from 1.5 s of audio up). Each partial then
  decodes at most the audio the phone gets through in the budget (4 s to
  6 s), and partials pause while the last two measured decodes both say 4 s
  takes longer than the budget; any later decode fast enough resumes them, so
  a hot phone recovers and a slow engine's next session starts paused rather
  than showing two partials and freezing. With a budget, no partial starts
  while every hop since the last shown one began is 30 dB below the loudest
  hop of the last 3 s (the silence after the speech: such a partial can't
  change the text and is the one the Final would wait behind). Released
  engines have no budget and keep the fixed window. `tools/asr-bench`'s `offline_session` and
  `latency.py --partial-budget` mirror it.
- **Parakeet and leading silence (for #7).** (Parakeet v3 left the app in
  #45; Ultra, its post-trained successor, never returned empty text after
  silence on the host.) Parakeet TDT returns empty
  text when 0.3 s or more of silence (zeros or mic noise) comes right before
  speech that starts abruptly, mid-word (#15). Natural onsets after real
  silence decode fine (LibriSpeech, FLEURS, dictation). A longer pre-roll
  puts more silence in front of every Final: at 0.8 s it emptied 14 of 200
  AMI clips with a lead-in, at the app's 0.6 s 2. `tools/asr-bench`'s
  `asrbench.regress` decodes the affected clips with every offline NeMo
  engine and fails when one returns more empties than at the app's settings.
  Only v3 has the problem: Parakeet 110M, v2 and Unified returned text on
  every clip (#25). The phone pass for #7 should include starting to speak
  mid-word right after tapping the mic.
- **Parakeet and the end of the audio (#25).** Silero's segment ends where
  the speech ends, so a Final has no silence after its last word. Parakeet
  v3's int8 export then sometimes switches to English for the rest of a
  German sentence ("Denken Sie daran, dass…" → "Think that Festival…"):
  FLEURS-de WER was 16.2 through the app's pipeline, 7.0 for the whole clip
  and 5.9 with the fp32 export. Zeros after the audio fix it: 7.9 at 0.2 s,
  7.4 at 0.3 s. More is worse: from 0.5 s, AMI's empty results went 3 → 9
  (trailing silence can empty a Final too), and at 1 s French got worse. At
  0.3 s Spanish went 5.9 → 4.5, French 10.7 → 9.6, English unchanged or
  slightly better, and the leading-silence empties dropped (2 → 1, 3 → 2).
  `SherpaOfflineTranscriber` pads every NeMo decode, live partials included.
- **Granite (#32)** is the one engine sherpa-onnx can't run. `GraniteFrontend`
  is a Kotlin port of the harness's numpy front-end (512-point FFT, HTK mel,
  log floor, deltas, 2× stacking; held to Python golden vectors within 1e-5),
  the ONNX graph runs on ONNX Runtime's Java API (the same
  `libonnxruntime.so` sherpa-onnx links; `libonnxruntime4j_jni.so` ships
  since #32), and greedy CTC plus the byte-level BPE vocabulary from IBM's
  `tokenizer.json` make the text. It plugs into `OfflineTranscriber`, so
  sessions, partials and Finals are unchanged. Its text is lowercase with no
  punctuation, so every decode (partials and Finals) goes through the
  **Granite formatter (#33)**: our own 7.4M-parameter Transformer, bundled
  as `assets/granite/formatter.int8.onnx` (7.5 MB). `GraniteBpe` encodes the
  words with Granite's own `tokenizer.json`, the model labels each word
  (case, the mark after it, whether it's an expanded contraction to join
  back: "is" → "'s"), and `FormatLabels` applies the labels. It never adds,
  drops or respells a word. `FormatLabels` is the twin of
  `tools/asr-bench/granite/format_data.py`'s `apply`, which also makes the
  training pairs; change both together. Training and the candidates it
  beat: `docs/benchmarks/2026-09-granite-formatting.md`. `GraniteParityTest`
  compares it with the harness on real clips
  (needs the model; `tools/asr-bench/granite/dump_golden.py`). The int8
  graph's kernels differ by CPU, so near-tied words can differ between an
  AVX2 and an AVX-512 host, and presumably an ARM phone: the Python reference
  must run on the same machine as the test.
- **`OnlineSession`** (true streaming) shares the mic, high-pass, Level and
  error handling with `StreamingSession` (`micSession`). At each VAD onset
  it opens a new `OnlineStream`, feeds it the 1 s pre-roll and then every
  hop, and emits the model's running text as the Partial (not stripped: the
  model punctuates as it goes). The cache-aware encoder needs that much left
  context: with 0.4 s it dropped the first word of 15–20 % of utterances
  (#14/#15). Near mic open, or right after the previous utterance, less
  than 1 s was recorded before the onset, and silence makes up the rest.
  Without it, speech from the mic's first sample lost its first word two
  times in three. At the VAD segment end it feeds the chunk plus 0.2 s of
  zeros (`streamingTailPaddingSamples`: sherpa-onnx decodes only whole
  windows and `inputFinished` pads nothing, so up to a chunk of speech at the
  end was lost; 1120 ms dropped endings twice as often as 560 ms without it,
  2026-09-28), calls `inputFinished()` and decodes once more, which flushes
  the model's right context, then emits the Final and frees the stream. **Endpointing is
  Silero's, not the model's endpoint rules**, so the silence slider,
  SpeechStarted (which the idle and no-speech timeouts use), nearSilent and
  the end of dictation modes behave the same for every engine, and the 0.6B encoder runs
  only while someone speaks.
- **Language:** engines with `languageOptions` get a per-engine language
  setting (`SpeechPrefs.languageFor`), and on Auto are held to the languages
  the user speaks ("Held to the user's languages" below, #247). GigaAM
  Multilingual's hint chooses an encoder graph set to that language
  (`FileRole.LANGUAGE_ENCODER`, `languageEncoder`; 3 MB each, all reading one
  weights file), its other 12 languages on the auto-slot graph; both Canarys have no auto and default to
  English (Canary 1B v2 takes all 25 of its languages, #112); the English-only and self-detecting models (the Parakeets) take
  no hint. Nemotron and Qwen3-ASR read it as a per-stream option, Whisper and
  Canary from the model config. The hint is the chosen Recognition language,
  or a caller's `EXTRA_LANGUAGE` for its request, wherever the engine lists
  it; on Auto (the default) the user's one language, and on Detect automatically every engine
  that can detects. Turbo's list (`WHISPER_TURBO_HINTS`)
  is the major languages plus those a bench showed gain from a hint;
  Indonesian since #173, which detection took for Icelandic in background
  speech. Tamil, Armenian and Thai, hints only for their token budgets in
  #108, take none since #127, when budgets began to follow the spoken
  language. On Auto, a user's one language outside the list is told as a set
  of one (#247).
- Every recognizer gets the same thread count on a device, so the
  benchmark compares models, not thread counts: the performance cores
  (every CPU cluster but the slowest), 2 to 4 (`RecognizerThreads`, #20;
  the Pixel 8a gets 4). On the host, 4 threads decoded 1.26× (distil) to
  1.5× (Parakeet) faster than 2. On the Pixel 8a, 4 was the measured best
  for Parakeet, and 5 or more (all its performance cores, or more) was
  1.7–1.8× slower. distil was flat from 2 to 8, Nemotron streaming the same
  at 3 and 4, so one count fits every family
  (`docs/benchmarks/2026-09-pixel8a-threads.md`, #34). Clusters come from
  each core's sysfs `cpu_capacity`, so unknown phones need no table (#31).
  When the capacities are missing or all equal (kernels without
  `capacity-dmips-mhz` report 1024 for every core), the cpufreq policies'
  top frequencies decide instead. `fastCores` lists every cluster but the
  slowest.
- **ONNX Runtime tuning (#31, `speech/OrtTuning.kt`).** The TTS app's
  options, as a developer choice (Settings → Developer → Runtime tuning) and
  a benchmark dimension; users get their files' own tuning
  (`SttEngineDescriptor.ortTuning`), `OrtTuning.DEFAULT` for all but one: the
  CPU EP, spinning on, no pinning. Parakeet Ultra's 4-bit encoder runs with
  spinning off (#119): KleidiAI's 4-bit kernels lose time to spinning threads
  in a live session (`docs/benchmarks/2026-10-4bit.md`); so tuned, in Dictate
  on a Pixel 6a its Finals come as soon as the int8 files' or a little sooner
  (paired 0.98×, n = 8) and its partials decode 12 % faster. Its int8 files
  (an install from before the update) keep the default. A Settings choice
  replaces the files' own (`SpeechEngineManager.tuningFor`). The Pixel 8a decided
  (`docs/benchmarks/2026-10-pixel8a-ort.md`):
  - XNNPACK takes no node of any of our int8 graphs, so it's out of
    Settings (the benchmark keeps it).
  - Spinning off is 3–4× slower unless pinned, and pinned it only ties the
    default (the int8 graphs then; in #114's live sessions on a Pixel 6a
    int8 Ultra tied with it off, and the 4-bit encoder was faster).
  - Pinning alone: Ultra +8 %, Nemotron −28 %.
  - **Memory arena (#47):** on (ORT's default), and off only on a phone an
    engine fits only without it (`SpeedBudget.runsLean`, applied by
    `OrtTuning.forPhone` when `SpeechEngineManager` builds the engine). The
    arena keeps the largest buffers a session ever needed and grows in steps,
    so a long utterance raises an offline engine's memory for good: on the
    Pixel at a 27 s utterance, Ultra's own memory is 1128–1522 MB with it
    (depending on the order of the lengths) and 895–993 MB without. But
    without it every decode of a new length allocates afresh, and
    dictation's utterances are almost always new lengths: first decodes are
    1.3× slower for Ultra and up to 1.6–2.1× for 110M, Canary and Qwen3.
    Whisper turbo's (#58, Pixel 6a) is 1.24× and saves about 30 % of its
    own memory, so a 6 GB phone runs it lean (1.66 GB) instead of not
    fitting it (2.27 GB; `docs/benchmarks/2026-11-turbo-lean-6a.md`).
    Transcripts are identical. Each engine's `LeanMode` in
    `SpeedBudget.REFERENCE` holds its memory and cost factor without the
    arena; the recommender (`SpeedBudget.forPhone`) and the cost tiers
    (`SpeechPrefs.engineCosts`, with the RAM stored at each recommendation)
    count an engine as the phone runs it. This, not a shorter cap or split
    decodes, is how a 4 GB phone gets Ultra
    (`docs/benchmarks/2026-10-pixel8a-mem.md`).
  - **Long dictations (#152):** the arena's high-water mark is set by the
    longest single decode (at most the 28 s cap plus the pre-roll), never
    by the session's length. Every buffer in a session holds one utterance
    and each Final decodes only its own, so a 10-minute dictation costs per
    minute what its first minute did (`LongDictationTest`;
    `docs/benchmarks/2026-11-long-dictation.md`, `tools/long-dictation/`).
    While a model is loaded its native heap creeps 15–20 MB over 10 minutes,
    arena on or off (not identified, perhaps a cache keyed on the input's
    shape); it goes with the model.

  Mechanics: sherpa-onnx v1.13.8 reads the provider string
  `<ep>:<file>` and forwards the file's `SessionConfig.<key>=<value>` lines
  to ORT, and `EnableCpuMemArena=0` disables the arena, so spinning and the
  arena need no patch. sherpa fails the load if the file is missing, so
  it is checked before each load and, if stale, written to a temporary file
  and renamed into place (concurrent loads never read half a file). A
  failed write falls back to the plain provider, logged as an error and
  counted (`OrtTuning.configFallbacks`). Granite's ORT Java session sets the
  arena with `setCPUArenaAllocator`.
  ORT compiles `session.intra_op_thread_affinities` out on Android, so
  pinning is our own `libmarmalade-cpu.so` (`cpp/cpu_affinity.c`,
  `CpuAffinity`): threads inherit their creator's affinity, so the
  recognizer is built on a pinned thread and each decode runs pinned.
  Android intersects it with the process's cpuset: the debug benchmark
  service gets cores 0–7 only (no Cortex-X3), the app in front all nine.
- The Kotlin API for `OnlineRecognizer` and `OnlineStream` is vendored,
  unmodified, next to the offline one; R8 keeps the whole package.

**Developer engines (#13).** Every engine outside the user lineup is a
developer engine (`SttEngineDescriptor.developer`): not offered on the
Engines tab, and never the active engine, unless Settings → Developer engines
is on (`SttEngineCatalog.runnable`). Turning the setting off falls back to
the recommendation (or the default) without forgetting the pick. Until #89
the engine recommended for the phone was an exception, and so was a
developer engine selected while it was the recommendation (a "kept"
selection, #50); both existed for Qwen3-ASR, and #89 removed them once it
was a user engine and the recommender picked only user engines. Since #45 they were Granite Speech
5.0 470M and Qwen3-ASR 0.6B; Qwen3-ASR became a user engine for Chinese
and Korean in #50 and for all 30 of its languages in #88, so Granite is
the only one left, and it is retired since #240 ("Retired engines" below). Each has an ethics
review in `docs/model-reviews/` and a NOTICE / licenses-screen entry.
Candidates still being measured are one step further back: **debug-only
engines** (`DebugEngines`, #110), which only debug builds know, whose files
are pushed over adb, and which no list shows. **Cohere Transcribe 2 (#199)**
was one: the 2.0 (2B) and 2.0 Nano (450M) exports of `tools/cohere2` run on
sherpa-onnx's Cohere Transcribe recognizer with patch 0013, in the new
`COHERE_TRANSCRIBE` family (language hint or auto-detect; live partials paced
to the phone since #201, "Paced partials" above).
Their files are our own conversions on engines-repo tags v20, v21 and (the Nano,
#240) v24, not published yet (v19, the Nano's all-8-bit set, never will be); the 2B int8 encoder's weights are split in two files under
GitHub's 2 GiB asset limit (`FileRole.EXTERNAL_DATA`,
`tools/cohere2/PACKAGING.md`). Pixel 6a results:
`docs/benchmarks/2026-12-cohere-transcribe-2-6a/`. Since #202 the Nano is a
user engine (ethics review `docs/model-reviews/cohere-transcribe-2.md`, NOTICE
and licences screen); the 2B waits behind `SttEngineCatalog.OFFER_COHERE_2`
and stays a debug candidate while that is off, as does its 4-bit build.
Every engine's files are release assets of the public
`maxwhipw/marmalade-stt-engines` repo (D5), one release per engine, pinned by
tag and sha256 and named `<engine id>-<file>`; a published tag's assets are
never replaced, so new or changed files get a new tag. Parakeet Ultra (#25) is
converted on the host by `tools/parakeet-ultra` and published as its release
`v1` (#39); its encoder is 4-bit since `v15` (#119, `tools/quant4`, blocks of
32, calibrated; decoder, joiner and tokens stay on `v1`), and installs of the
`v1` encoder stay valid until the user takes the update. The other engines (`v2` to `v8`, #75) are third-party int8 exports
re-hosted byte for byte from the pinned Hugging Face commits NOTICE.md names;
nothing downloads from Hugging Face (Max, 2026-10-08). Parakeet 110M, Nemotron
3.5 and Qwen3-ASR download ONNX Runtime 1.28.0 `.ort` conversions of those
files instead (`v9` to `v11`, #78, Max, 2026-10-10; Fixed style, target arm;
`docs/benchmarks/2026-10-ort-load/`). Their earlier `.onnx` sets stay valid
installs (`previousFiles`). Omnilingual ASR (`v17`, #184) exists upstream only as a tarball in
sherpa-onnx's `asr-models` GitHub release; its two files are extracted and re-hosted byte for
byte (the installer downloads files, not archives), with Meta's `LICENSE` notice beside them. Re-check the `.ort` files when the app's ONNX
Runtime version changes (Fixed-style files hold that version's fused CPU
ops); a re-conversion gets a new tag and new sums. That repo's README,
NOTICE and `LICENSES/` carry the attribution each asset's license needs.
An engine's release must be published before an app release that names it:
a draft release's assets answer 404. `tools/release/engine-urls.txt` lists
every file a release build can download (`SttEngineCatalogTest` pins it to the
catalog; the voice-cleanup pack waits in `pack-urls.txt` until a release can
request it, #192), and `tools/release/check-engine-urls.sh` sends each a HEAD and
fails unless all answer 200 with the listed size (#113); the release
routine runs it before the source is exported.

**A/B benchmark (#13).** `benchmark/` records one take (up to 30 s,
high-passed like a live session, and through `SoftAgc` when the mic has no
platform AGC, #18) into a `FloatArray` that lives only in the
ViewModel: never written, never logged. Each hop goes through the live
producer's own `HopPreprocessor` (#150), so the two can't drift; the rest
of `micSession` (queue, lag, the #154 backlog cap) has no job in a take
copied out as it is read, 30 s at most. With the soft AGC, DF3 or voice isolation it keeps a second
copy from before them (`RecordedTake.preGain`, lined up with the delayed audio), held and zeroed the same
way, because the splitter judges near-silence on it as a live session does
(#144). `BenchmarkRunner` runs it through
each installed, visible engine strictly one at a time (load, transcribe,
release) after freeing the active engine. `SttEngines.loadForTake` splits the
take with Silero exactly as a live session would, so every engine sees the
same utterances, each with its family's pre-roll in front
(`vadUtterances`): offline families are cut at the cap, with the rest
judged before the gain, and capped where a segment reaches back past it,
as `StreamingSession` does. Offline engines decode each utterance; streaming engines
get each utterance in 100 ms chunks as fast as they take them (not paced to
real time). It reports load and decode time, RTF, sampled peak RSS and, with a
reference text, WER, and copies a Markdown table. Each row of that table
says whether the soft AGC ran ("Soft AGC" on/off), so rows from phones with
and without a platform AGC aren't compared blind.

Each engine's transcript is cleaned the way dictation cleans its Finals
(#45): `TakeCleanup` commits the take's utterances one by one
(`TakeTranscriber.transcribeUtterances`) through `Dictation.commitFinal`,
the Dictate screen's own step, with the user's `TextProcSettings.config`.
The cleanup language is the one that engine would have as the active engine
(`SpeechPrefs.cleanupLanguageFor`), so an English-only engine gets the
English rules even while a multilingual engine on another language is
selected. Every Final counts as not near-silent (the take keeps no
per-utterance level from before the gain), so phantom phrases stay; sound
tags and loops still go, and the engine's pre-speech phantom is dropped
before speech as in a session (`SttEngineDescriptor.isPreSpeechPhantom`). The runner cleans after releasing the engine, so
cleanup time is in none of the measurements. The screen shows the cleaned
text with the raw text under it ("Raw: …"); WER is scored on the cleaned
text, and the Markdown table has a Transcript (cleaned) and a Raw column.

The source was the maintainer's working copy of the Marmalade monorepo, which
was 221 commits ahead of github.com/maxwhipw/marmalade at the time and
included newer STT fixes.

**Speed budget (#24, #27).** On each phone, engines slower than
distil-small.en was (Max's rule, set when it was the default) are flagged,
and faster phones afford more (`install/SpeedBudget.kt`):
- `SpeedBudget.REFERENCE` gives every engine its decode cost relative to
  **Parakeet Ultra** at 4 threads (#45; distil-small.en until it left, and
  every cost was divided by Ultra's 0.28 then) and its peak memory. **Provisional** until the
  Pixel 8a run (#23): host ratios (benchmark host, #14's 2-thread RTF, moved to 4
  threads with #20's measured speed-ups) and host peak RSS. Replace both from
  a Pixel run with `tools/speed-bench/summarize.py --kotlin`. #34's Pixel
  thread sweep agrees where it overlaps (Parakeet v3 0.22–0.25, Nemotron 3.5
  about 1.25). #31's Pixel spot check confirmed Nemotron 3.5 560/1120 ms,
  Whisper turbo and distil (`REFERENCE_BUDGET`) within 7 % of these, in
  Ultra units; Parakeet 110M is now the Pixel's 0.378 (the estimate was
  0.321). #47's Pixel runs measured every engine on first decodes, against
  Ultra with the arena (the unit of every cost): Canary is now 1.92 and
  Granite 0.76 (host estimates 2.46 and 0.429; Canary 0.86 since #117's
  faster decoder, scaled by its Pixel 6a ratio); Qwen3 (5.15), turbo, the
  Nemotrons and 110M were within 15 % and stay. #119 moved Ultra to its 4-bit
  encoder (0.94, 1.42 GB, lean 1.01 GB at 1.19×: #114's Pixel 6a first decodes,
  memory scaled to the int8 row as #60 did). The int8 files stay the unit of
  every cost. **Count the files the user has** (head, #117): while a phone
  still runs an engine's previous files, their row in `PREVIOUS_REFERENCE`
  (int8 Ultra's; Canary 180M's v4 files, 1.92 and 950 MB) prices that engine
  everywhere: the recommender, the cards, the speed meters and whether it
  loads lean. An engine not installed is priced on its current files, and the
  Update offer (#119) is what tells the user it gets faster or smaller.
  `SpeedCalibrator.watchPreviousFiles` keeps the set of such engines in the
  settings (from `ModelInstaller.update`) and recommends again when it
  changes. The startup step (`cleanUpRemovedEngines`) syncs it first, before
  any recommendation, and only then starts the watcher: a first launch after
  an upgrade has outdated rules, and a recommendation on the current files'
  costs could make an engine run that the corrected one would then pin. An engine that leaves it (the update's swap, or a removal) loses
  its too-slow flag (#30): it was raised on the old files. Memory is the app's since the #31 review, not the host's (whose
  Python process read up to twice as high): the Pixel's peak for its own
  model plus a 180 MB process baseline. Offline engines are measured at
  the 28 s utterance cap (two 27 s LibriSpeech utterances, #47), every
  offline engine on the Pixel; Nemotron and Whisper don't grow with the
  utterance (`docs/benchmarks/2026-10-pixel8a-mem.md`).
- `SpeedCalibrator` measures the phone with `SpeedProbe`, which needs no
  engine: the bundled Silero VAD over `assets/calibration/speech.wav` (3.6 s,
  synthetic), 8 passes a run, the fastest of 5 runs after a warm-up (other
  work can only slow a run down). It stores
  the probe time and the recognizer thread count, and everything is
  computed from them, so a new reference applies without measuring again:
  - The speed factor is the Pixel 8a's probe time ÷ this phone's
    (`SpeedBudget.speedFactor`; `PROBE_REFERENCE_MS` = 157, the app's own
    probe on the Pixel 8a, #31). The debug benchmark service reads about
    240 ms on the same phone: outside the top-app cpuset it gets no boost
    and no X3 core. #34's 264 ms was such a service probe.
  - The thread count moves each engine's cost instead
    (`SpeedBudget.threadPenalty`, `costsAt`, `SpeechPrefs.engineCosts`), per
    family, from #34's Pixel sweep: Parakeet costs 1.45× at 2 threads and
    1.14× at 3 (Cohere Transcribe 2 by assumption since #202: its encoder
    takes most of a decode); streaming transducers 1.37× at 2 (host, #20);
    Whisper, and Canary and Qwen3-ASR by assumption, nothing. The factor itself gets no
    thread correction, as when distil-small.en (flat from 2 to 8 threads)
    was the unit.

  The probe runs the first time the setup guide or the Engines
  tab needs it; Settings → Developer → "Re-measure phone speed" (shown
  only while Developer engines is on, #42) runs it again.
- The budget is that factor, clamped to 0.25–4 (1.0 until measured), times
  `REFERENCE_BUDGET` = 3.57, distil-small.en's cost in Ultra units: the
  rule's ceiling on the reference phone. It is a host ratio too (#34's Pixel
  sweep implies about 3.5–4.4); revisit it with `REFERENCE`. The app can't
  run distil any more, so `summarize.py --kotlin` suggests a value only
  from a pre-#45 result file of the same phone. A dump of every kept engine's tier
  and over-budget flag at 12 factors and 2–4 threads was identical before and
  after the re-base. An engine is over budget when its cost exceeds the budget by
  more than 1.25× (the "about the same" band).
- Per-phone evidence (#30): an engine that falls behind real time for 10 s
  in a session (`SpeechEngineManager.tooSlow`) is stored
  (`SpeechPrefs.tooSlowEngineIds`, via `SpeedCalibrator.watch`, started by
  the Application so voice-keyboard sessions count) and is over budget and
  slow on this phone whatever its reference cost; the recommendation passes
  it over. Re-measuring the phone's speed forgets it.
- The card's speed meter is the cost as a share of the budget, five
  bars like the accuracy meters (#80, Max 2026-10-10): ≤ 0.2 (5),
  ≤ 0.35 (4), ≤ 0.7 (3), ≤ 1.25 (2), beyond that 1 (the same line as over
  budget; the "May be slow on this phone" pill is off since #227,
  `MAY_BE_SLOW_SHOWN`). On a Pixel 8a 110M has five bars and Parakeet Ultra four.
- User engines over budget get no card: they move under "Other engines"
  (see "Engines tab"), except the default, the one in use and the
  recommended engine. What runs (`SttEngineCatalog.effective`) never changes
  because of the budget. This
  replaced the catalog's static `slow` flag; `livePartials` stays a separate,
  explicit choice.

**Engines tab (#27; design picked 2026-09-28).** `engineGroups`
(`EngineCardState`) splits the catalog in two:
- Full cards (lab variant A1, `docs/design/engine-cards-lab.html`) for the
  engines offered on this phone (`SttEngineCatalog.offered`) within its
  speed budget, plus the default, the one in use and the recommended one,
  which comes first. A card has the name, badges, description, language
  notes, size and languages, the meters (`EngineMeters`, below) and
  a bottom row of actions: Remove and Use (or "✓ In use") once installed.
  "✓ In use" is the in-use card's one sign (#227, Max 2026-12-20: "one
  in-use signal, not three"): no outline or wash.
- Compact rows (lab A3) behind an **Other engines** button, collapsed by
  default and remembered (`SpeechPrefs.otherEnginesExpanded`): offered
  engines over the budget, installed engines without a card (so their files
  can be removed), and with Developer engines on every other engine,
  developer engines last. Tapping an installed row selects it.
- **Sole recommendation (#202, Max's lineup B).** When the recommended engine
  is one of `EngineRecommender.SOLE_RECOMMENDATIONS` (Cohere Transcribe 2.0
  Nano; X-ASR since #234), the full cards are just it and the engine in use; every other
  engine, the default included, goes under Other engines, still installable
  and usable.
- **RAM gate (#202).** An engine with `SttEngineDescriptor.minTotalMemBytes`
  (the 2B, 7 GiB, when its switch is on) is listed (and a recommender candidate)
  only on phones whose `SpeechPrefs.deviceTotalMemBytes` passes
  (`allowedOn`; unknown RAM fails), unless it is already installed or in use.
- "Show more" on a card, or a row's chevron, opens `EngineInfoDialog`, a
  centered modal spec sheet (lab B1): the meters, then status, Check files,
  Remove, the developer language override, speed and accuracy facts,
  languages, size, license and source.
The card before the lab: `docs/design/engine-card-current.md`.

**The meters (#227, Max's D5a, 2026-12-20; `ui/screen/EngineMeters.kt`).**
Every engine surface (the Engines tab's card and row, the details dialog,
the setup guide's cards, short ones included) draws `EngineMeters`: bars
only, no level words. "Speed" once, then "Accuracy" beside the first of the
user's languages and a line per language under it, the bars in one column
at the end so they compare down the list (where that doesn't fit, narrow
rows or large fonts, `meterLayout` puts "Accuracy" on its own line, then
each bar under its name). Five bars in one calm colour (onSurfaceVariant),
lit filled and unlit outlined. The languages: `ratingLanguages` (the user's
languages on Auto, #244, else the Recognition language); setup uses the
ticked ones. Accuracy in a language is its own rating there
(`engineAccuracy`), never another language's: our measurement, else a
published figure for that engine and language (`install/PublishedScores.kt`,
#227 Q2: model card, paper or official benchmark, cited, FLEURS only until
Max says other sets count, mapped on the same thresholds; from
data-curator#236, none in yet), else five empty bars and "?" where
the engine is offered (`UNTESTED_SHOWN`), no line where it
isn't offered, and the card says "Doesn't transcribe X" instead
(`missingLanguages`). The bars keep `EngineQuality.stars`' near-best floor
(3 for the best engine and those near it) but a truly bad error rate caps
them (`meterCap`, #227 Q4, Max 2026-12-20): over 15 % at 2 bars, over 20 %
at 1, the best engine's too; only the meters, the recommender and the
languages list keep the stars. TalkBack hears one description per line ("Speed on
this phone: 3 of 5", "Accuracy in Greek: not tested yet") inside the card's
one stop. The layout choice is `EngineMeters` alone, so D5b (chips, the
lab's other option) would replace its body only.

**Quality markers (#27, per language since #50).** `install/EngineRatings.kt`
keeps one table of measured error rates per language and engine
(`EngineQuality.SCORES`, each value the mean over that language's sets). Every
row comes from one run of every shipped engine on its shipped files, through
today's pipeline and one scorer (#261, `docs/benchmarks/2026-12-full-rerun.md`);
the docs cited below say how each set came to be. The cards and the recommender both read it.
Markers are 1–5 stars, the accuracy meters' bars (#227; until then a
traffic-light meter with the words Best … Basic, and another language's
marker "Tested in English" where the user's wasn't measured):
- English: the mean normalised WER over LibriSpeech clean, LibriSpeech other,
  FLEURS-en and AMI (sets: `docs/benchmarks/2026-09-host-wer.md`). ≤ 7.0 → 5,
  ≤ 8.0 → 4, ≤ 9.5 → 3, ≤ 11 → 2, else 1. Today: Parakeet Ultra, 110M,
  Granite, Qwen3, turbo, the Nano and both Canarys 5.
- Spanish, German, French (same doc) and Hindi, Arabic, Turkish,
  Vietnamese, Norwegian (`docs/benchmarks/2026-10-nemotron-decision.md`;
  Turkish: FLEURS-tr's 400 clips, `docs/benchmarks/2026-12-turkish-small.md`):
  FLEURS WER with the language set. ≤ 5 → 5, ≤ 8 → 4, ≤ 11 → 3, ≤ 15 → 2,
  else 1.
- Canary 1B v2 in its 25 languages, and Parakeet Ultra in the 21 beyond
  en/es/de/fr (#112, `docs/benchmarks/2026-10-canary-1b-v2-app.md`): the
  shipped files on FLEURS, the same scale. Ultra's cards there now rate it
  in the user's language (Latvian 1, Slovenian 1, Greek 1, Italian 5, …)
  instead of showing its English marker. Whisper turbo has no rows in
  those 21 yet, Russian aside (#109 hinted it in every one; the app offers five hints).
  Ultra's rows are its 4-bit encoder's since #119.
- Japanese (FLEURS), Chinese (FLEURS + AISHELL-1), Korean (FLEURS +
  Zeroth-Korean): CER, a point stricter: ≤ 4 → 5, ≤ 7 → 4, ≤ 10 → 3,
  ≤ 15 → 2, else 1. Turbo: ja 4, zh 3, ko 4; Qwen3: ja 2, zh 4, ko 4;
  Parakeet-ja: ja 4. Also Cantonese and Thai (#261, Qwen3 and turbo).
- Near-best floor (#80, Max 2026-10-10, `EngineQuality.stars`): an engine
  whose error is about as good as the best measured in that language
  (`nearBest`, the recommender's margin) gets at least 3 stars, so the
  best engines of a hard language don't read Fair. It raises Nemotron 3.5's
  Hindi (14.3, the best) to 3. Vietnamese left it with the Nano's 6.6 (#202):
  Nemotron's 15.0 reads 2 there.
- The languages rated are the user's (#76, #227: `ratingLanguages` in
  `EngineCardState.kt`): on Auto with two or more "Languages you speak"
  (#244, `SpeechPrefs.autoLanguages`) each of them, else Settings →
  Recognition language, or on Auto the UI locale
  (`SpeechPrefs.spokenLanguage`). A meter shows the marker measured in that
  language only, never another language's.
  Nemotron 3.5's FLEURS es/de/fr/ja scores stay in the table but never show:
  it is offered for Hindi, Arabic and Vietnamese only.

**Recommendation (#27, by accuracy since #50).** The setup guide recommends
one engine for the phone (`install/EngineRecommender.kt`, run by
`SpeedCalibrator.recommend()`):
- Candidates: `EngineRecommender.preference` filtered to user engines
  offered for the spoken language (`EngineLanguages`): Parakeet Ultra (25
  European languages), Parakeet TDT_CTC 110M (English), Parakeet TDT_CTC
  0.6B ja (Japanese, #60), Canary 1B v2 (only the 9 languages of
  `CANARY_1B_V2_RECOMMENDED`, #112, #119), Canary 180M Flash
  (Spanish, German, French; never English, where 110M is lighter, faster
  and better; #45 fix round), Nemotron 3.5 1120 ms (Hindi, Arabic,
  Vietnamese, #37), X-ASR (Chinese in Simplified characters, #234; after
  Canary 180M by cost; below), Cohere Transcribe 2.0 Nano (its 14 languages, #202;
  below), GigaAM v4 (Russian, #208; first in the order since #261, as Ultra's
  5.8 is just inside the margin of its 3.8 but clearly worse in a paired test, at
  twice the cost) and
  GigaAM Multilingual (kk ky uz be tg az hy ka ru, after the Nano: 1.55×
  Ultra's cost, about 1.0 GB of its own memory, so it fits wherever Ultra
  does), Omnilingual ASR (its 15 languages, #184, mr and sw since #264: in gu kn ta te mr sw it
  competes with turbo and wins on errors, cost and memory), Qwen3-ASR (Chinese, Korean and Thai only, though offered for 30; below). Whisper Large v3 Turbo (Whisper's ~100) is in `preference`
  but never a candidate since #264 (`NOT_RECOMMENDED`; below).
  Zipformer Turkish (#183, never recommended) left before any release
  (#240). kulak (Turkish, #259) is the cheapest of all (0.22× Ultra's
  cost, 580 MB) and comes right after Ultra. It is the only Turkish
  candidate on every phone (Max, 2026-12-20): turbo, 2.9 points better on
  FLEURS but over the budget below 2.19× a Pixel 8a's speed, stays offered
  for Turkish and isn't a candidate there (#259's `TURBO_NOT_RECOMMENDED`, since #264
  every language's `NOT_RECOMMENDED`). A phone
  that already runs turbo for Turkish keeps it (`SpeechPrefs.engineToPin`). The order is
  cheapest first, except GigaAM v4, then Canary 1B v2 and Ultra, the main
  engine, ahead of kulak and 110M. A
  language none covers falls back to the English candidates.
- Of the candidates that fit the phone (peak memory within 40 % of
  `ActivityManager.MemoryInfo.totalMem`, cost within the speed budget), the
  first whose measured error is within a margin of the best fitting one's
  wins (#50, `EngineQuality.nearBest`): best + 2 points or best × 1.2,
  whichever is looser. Two points is about a 100-clip FLEURS set's noise.
  So a costlier engine wins only where it is clearly more accurate.
  Before #264 that left turbo (~10× Ultra's cost, no live text) Norwegian
  (Turkish until #259) and the unmeasured languages only it covers, and Japanese where
  Parakeet-ja fell behind. In a language with no measurement, the first
  that fits, as before.
- Each engine counts as the phone runs it (#47, `SpeedBudget.forPhone`):
  without ORT's arena, leaner and slower, where it fits only that way.
  With the app's own peaks at a 28 s utterance: Parakeet Ultra's 4-bit
  encoder needs a 4 GB phone with the arena (1.42 GB) and a 3 GB one without
  (1.01 GB, 1.19× the cost; the int8 files needed 6 GB and 4 GB, #119); 3 GB fits Parakeet 110M, Canary and Nemotron, and Parakeet-ja
  without the arena (1.03 GB; 1.24 GB with it, Pixel 8a, #60);
  2 GB 110M and Canary without the arena. Whisper turbo needs an 8 GB phone
  with the arena (2.27 GB) and a 6 GB one without it (1.66 GB, 1.24× the
  cost, #58): a 6 GB phone that runs it loads it lean (until #264 it was
  recommended there as "may be slow" instead of "low on memory"). 4 GB
  phones fit it neither way. Korean and
  Traditional Chinese phones too small for the Nano with its arena (under
  3.37 GiB) got turbo or Qwen3 until #264; now they get the Nano lean
  (`NANO_LEAN_RECOMMENDED`: its 1130 MB lean peak fits from 2.76 GiB, where
  #240 otherwise counts the Nano's lean mode only for a user who picks it),
  and below that the Nano as the one needing the least memory ("may not fit
  this phone's memory"). The rule that lets a leader stand when it is the
  only one left in memory (`recommend`'s fallback) is what keeps it there.
- If nothing fits the speed budget: the cheapest of those that fit in
  memory and are within the margin of the best of them ("may be slow"), or
  the one needing the least memory. An engine that fell behind on this
  phone is ranked by its estimated cost too (#47): an unproven engine
  replaces it only at the same or a lower estimate, since one that costs
  more would most likely fall behind as well.
- **Whisper turbo: never recommended (#264, Max 2026-12-20: it isn't
  designed for phone processors).** `EngineRecommender.NOT_RECOMMENDED`
  holds it with the 2B, so no rule above, re-recommendations included,
  names it. It stays installable and runnable. A language it alone writes
  (38 of them: Hebrew, Catalan, Norwegian, Urdu, …) gets no recommendation of its
  own: like a language nothing covers, the English engines
  (`languageCovered` false). `EngineRecommender.slowOnly` names turbo for
  those, and for the six where Qwen3-ASR is offered but not recommended
  (Cantonese, Indonesian, Filipino, Persian, Malay, Macedonian;
  `QWEN3_RECOMMENDED`). The setup guide
  (`SetupChoices.slowOnly`) gives it its own card, "The only engine for
  Hebrew" (Max 2026-12-20 9:01 PM: no "slow on most phones", the speed bar
  says it; no pill in the six), leading and picked first when it is the main language's
  (`slowOnlyLeads`, `firstPick`: the user still taps Download, and the pick
  is stored as the selection), else after the recommended and lighter
  cards; the Engines tab shows the same pill on its card
  (`EngineFact.SlowOnly`, `slowOnlyFact`), lists it among the main cards,
  and puts it first where the stored recommendation writes none of the
  user's languages (`shownRecommendation` hides that badge then). A phone
  running turbo keeps it: `SpeechPrefs.engineToPin` pins the running
  engine before a new recommendation is stored. Zulu and the other
  languages nothing writes keep the English fallback with its badge.
  Where turbo doesn't fit the phone even lean (under 4.05 GiB), it is never
  offered as the only engine (Max 9:02 and 9:07 PM): `slowOnly` is null,
  `EngineRecommender.noneFits` is true, setup says "No engine for Hebrew
  fits this phone" (`SetupChoices.noneFitFor`) and recommends for the other
  languages or English ("No engine for Hebrew fits this phone, so this one
  is for English"), and the Engines tab shows "May not fit this phone's
  memory" (`EngineFact.MayNotFit`) on turbo, as on any engine whose peak
  (lean where only that fits) is over 40 % of the RAM.
- What changed with #50: nothing, on today's lineup, for any phone class
  (#37 had already left Nemotron only where it is near the best). It
  decided edge cases (a Spanish phone where Ultra fell behind got turbo,
  not Canary, until #264 took turbo out) and kept turbo from taking
  a language where a cheaper engine is close. Ranking the near-best by cost alone instead of
  the preference order would have moved English to Parakeet 110M (6.9 against
  Ultra's 5.0, inside the 2 points, before #261), which Max's "Ultra is the main engine"
  rules out; hence the order. #261's rows put 110M 0.025 points outside the
  margin (6.55 against 4.525); `NEAR_BEST_EXEMPT` keeps it as Ultra's lighter
  fallback in English, where Ultra fell behind.
- **Canary 1B v2: offered for 25 languages, recommended for 10 (#112,
  #119, #261).** Slovenian, Latvian, Greek, Danish, Romanian, Lithuanian, Swedish,
  Finnish, Dutch and Estonian, where it is clearly more accurate than Ultra (#112's
  rule, Max 2026-10-24: a paired test on FLEURS, the 95 % interval clear of
  0). #112 found 13 against the int8 Ultra; #119 applied the rule between
  #114's two 4-bit builds, as its issue set out, and there Czech, Croatian
  and Slovak are no longer significant (Estonian is at the edge, its
  interval from +0.00), so those four get Ultra
  (`docs/benchmarks/2026-10-4bit.md`, "Adoption"). #261's full rerun found
  Estonian clear (+2.10, +0.06 … +4.18; `docs/benchmarks/2026-12-full-rerun.md`),
  and it is on the list again (Max 2026-12-20). #251 paired the files
  that ship, Ultra's v15 against Canary 1B v2's v14 (that encoder with
  #117's files), and found the same nine
  (`docs/benchmarks/2026-10-canary-decoder-speed.md`, "The app's scores from
  these files"). It leads the
  preference there, so it wins wherever it fits; the margin alone would
  miss Dutch (6.8 against 8.1). Its v14 files (#117's faster decoder,
  #114's 4-bit encoder) cost 1.9× the int8 Ultra's with a 1.9 GB peak with the arena
  (1.3 GB lean, 2.3×; Pixel 6a; 4.0×, 2.7 GB and 5.8× for #112's files), so
  it fits an 8 or 6 GB phone down to 0.43 of a Pixel 8a's speed (a Pixel 6a
  included; it took an 8a's speed and 8 GB before) and a 4 GB one, lean,
  down to 0.51 of it: a 4 GB phone as fast as a Pixel 6a gets it, without
  the arena (1.3 GB within 40 % of its RAM). That is deliberate (head,
  2026-10-24): the same memory and speed rules as every engine, no floor
  of its own. Elsewhere Ultra, as LIGHTER_FOR_PHONE; never Canary 1B v2 as "may
  be slow" or for low memory (`EngineRecommender.recommend`'s fallback).
  Against the int8 Ultra #112's int8 Canary files also led clearly in Polish,
  Hungarian and Bulgarian (`docs/benchmarks/2026-10-canary-1b-v2-app.md`),
  kept off the list until Max decided; the 4-bit Canary doesn't against the
  4-bit Ultra. Its vocabulary has no final sigma: its
  transcriber reads a word-final `<unk>` after a Greek letter as ς
  (`unkAsFinalSigma`, before any `<unk>` stripping; FLEURS-el 29.9 → 18.6
  in #109). Parakeet Ultra shares the gap and the rule (#105: 38.2 → 29.8).
- **Greek on a phone too small for Canary 1B v2 (#105):** Ultra, as
  LIGHTER_FOR_PHONE. Whisper turbo is more accurate (FLEURS-el 16.3 on
  auto-detect against Ultra's 29.8, 23.8 since its 4-bit encoder, #119;
  Canary 1B v2's 18.5 is a tie with it,
  `docs/benchmarks/2026-10-unk-greek.md`), but at 9.8× Ultra's cost and a
  2.3 GB peak it is over the speed budget on every phone too slow for Canary
  1B v2 (1.92× since #117), and too big for every phone too small for Canary's lean
  1.3 GB, so it stays the user's choice.
- **Qwen3-ASR: offered for 30 languages, recommended for three (#50,
  #88, #261).** A user engine since Max approved its grey provenance on
  2026-10-02 (`docs/model-reviews/qwen3-asr-0.6b.md`), first for Chinese and
  Korean behind a switch (#50), and since #88 (Max, 2026-10-17: "If someone
  wants to use it for English no reason not to stop them") for all 30 of its
  languages (`EngineLanguages.QWEN3`, Qwen's own `SUPPORTED_LANGUAGES`), with
  a language hint for each. Its cards rate it by the same rules as every
  engine (measured: en 5, es 4, de 3, fr 2, ja 2, zh 4, ko 4, hi 1, ar 1,
  tr 1, vi 2, and since #261 yue 3, th 3, id fil fa ms mk 1; its other 12
  languages show "?" since #227, "Tested in English" before).
  `EngineRecommender.QWEN3_RECOMMENDED` keeps it a candidate for Chinese,
  Korean and Thai only. Without that it would be the first that fits in every
  unmeasured language of its list, and take Vietnamese where Nemotron 3.5 fell
  behind (14.1 against its 15.0). #261 measured seven more against turbo (#264
  item 1, Max 2026-12-20: recommend it where it is about as accurate or better):
  better in Thai (CER 10.9 against 15.5, #305), so Thai gets it since rules 14, on
  every phone (under about 4.6 GiB as "may not fit"); better in Cantonese, but 38 %
  of its texts come out in Simplified characters, so Cantonese stays turbo's for
  now; worse in Indonesian, Filipino, Persian, Malay and Macedonian, where it no
  longer counts as serving the language (`EngineQuality.countsFor`): a phone with
  Chinese or Korean and one of those keeps its Chinese or Korean pick. In Chinese
  and Korean it takes the phones the leaders below can't, where it fits in
  memory: Chinese because it is the most accurate (CER 6.05 against turbo's
  9.5), Korean because it is within the margin (6.35 against 4.7) at about
  0.6× turbo's cost. On a Pixel 8a it runs lean (9.71 against turbo's 9.79,
  both "may be slow"). A test pins every other language's recommendation,
  on every phone class, to the one without Qwen3 in the catalog.
- **Cohere Transcribe 2.0 Nano: the one recommended engine for its 14
  languages (#202, Max's lineup B, 2026-12-10).** en fr de it es pt el nl pl
  zh ja ko vi ar (`SttEngineCatalog.COHERE_LANGUAGES`), English and Chinese
  included. It isn't ranked by the margin: where the phone fits it (memory
  and speed budget, as every engine), it wins outright; where it doesn't, the
  rules above pick among the other engines, as if it weren't in the catalog
  (it never takes part in the margin, so its scores can't move another
  language's pick). Its cost was 1.11× the int8 Ultra's with a 1.73 GB peak
  (#199's Pixel 6a runs), so only 6 GB phones got it. Since #240 it ships
  #230's mixed 4/8-bit encoder (`docs/benchmarks/2026-12-nano-quant.md`, as
  accurate as the 8-bit files): 1.02× with a 1.38 GB peak, 1.13 GB without
  the arena (`SpeedBudget.REFERENCE`), so 4 GB phones (3.37 GiB reported and
  up) get it. Its lean mode doesn't count for the recommendation
  (`LeanMode.recommended`, #240): 3 GB phones keep their old picks, and a
  phone whose user picks the Nano runs it lean where only that fits
  (`SpeedBudget.runsLean`, as for every engine). Against the old
  picks (`docs/benchmarks/2026-12-cohere-transcribe-2-tables.md`, table 4) it
  is clearly better in fr nl el ar ja ko vi, level within noise in en es de
  it pt pl, and worse in Chinese (FLEURS CER 10.2 against Qwen3's 9.0 in that run, 9.2 in the ratings' older one;
  AISHELL-1 7.7 against 2.7, table 8): Max chose it for Chinese too, and the
  cards rate its Chinese Good, Qwen3's Great. The 2B is never recommended
  (`NOT_RECOMMENDED`).
- **X-ASR: the one recommended engine for Chinese in Simplified characters
  (#234, Max 2026-12-19).** It leads the same way (`XASR_RECOMMENDED`,
  the leaders in `EngineRecommender.LEADERS`) and comes before the Nano in
  `preference`, so in Chinese the first leader that fits wins: X-ASR (0.94×
  Ultra's cost, 0.43 GB) on every phone with 1.1 GB or more, the Nano where
  X-ASR fell behind. Its vocabulary has no Traditional characters, so a
  phone or Recognition language set to them (`EngineLanguages.isTraditionalChinese`:
  script Hant, or zh-TW, zh-HK, zh-MO without one) never gets X-ASR and keeps
  the Nano (lean on small phones since #264), or Qwen3 on a phone where the Nano can't keep up. That is why
  `SpeechPrefs.recommendation` passes the full tag, not just its language.
  Mandarin under its own code reads as Chinese everywhere (#296: `cmn-Hans-CN`,
  `cmn-Hant-TW`, as Google's speech language lists have it).
  Another app's request in Traditional characters goes the same way
  (`routeLanguage`): to another installed Chinese engine, past an active
  X-ASR, and to X-ASR only when nothing else installed has Chinese. Settings
  → Recognition language's "Chinese" is plain zh: Traditional on a phone set
  to Traditional characters, Simplified on any other.
  #206 measured it as accurate as Qwen3-ASR on FLEURS without numbers (6.9
  against 6.6, not significant), behind on AISHELL-1 (3.8 against 3.1), with
  the Final 1.5 s after speech at any length on a Pixel 6a (Qwen3: 4–28 s);
  it writes almost no full stops and numbers as characters.
- The result is stored with the rules version (`SpeechPrefs.recommendedEngineId`,
  `recommendationRules`): always a user engine (the recommender skips
  developer engines), and it is
  what runs while nothing is selected (`SttEngineCatalog.effective`), so
  leaving the setup guide mid-download doesn't fall back to an uninstalled
  default.
- **Rules version (#50).** `EngineRecommender.RULES_VERSION` ("14" since
  #261, Qwen3-ASR for Thai; its KDoc lists each bump) is stored with every recommendation. At startup a
  stored recommendation made under another version (or none, before #50) is
  redone (`SpeechPrefs.recommendationOutdated`, in `cleanUpRemovedEngines`),
  with `keepRunningEngine` pinning an installed engine that is running. So
  a Japanese phone recommended turbo before #60 gets Parakeet-ja as its
  recommendation but keeps running the turbo it downloaded, and an English
  phone running Ultra before #202 gets the Cohere Nano as its recommendation
  (its card first, "Download") but keeps running Ultra. Change the
  version whenever a rule or table change moves a recommendation.
  `RecommenderSnapshotTest` enforces it (#143): it holds the engine picked
  for every offered language, RAM from 1 to 16 GiB and speed factors from
  0.25 to 4 (on current and previous files) in
  `app/src/test/resources/recommender-snapshot.txt` under the version it was
  made with, fails while the picks differ under the same version, and after
  a bump writes the new snapshot to copy over. Another test holds
  `preference` to exactly the user engines.
- **Kept selection (#50 review, removed in #89).** A developer engine
  recommended by an older version (Qwen3-ASR on a Thai phone, before #37)
  was marked kept when selected (`speech_engine_kept`), so it ran on after
  the recommendation moved. Qwen3-ASR is a user engine since #50/#88 and
  runs anyway, so #89 dropped the mark: `forgetUnknownEngines` deletes the
  stored key, and `SpeechPrefs.engineToPin` pins only when nothing is
  selected.
- Removing the engine in use, picked or not, goes on with an installed one
  (#293, `selectionAfterRemoving`): the recommended engine if it is on the
  phone, else the best installed one for the user's languages
  (`bestEngineFor`, `routeLanguage`'s order, one that serves them all first),
  else any installed one. Only with none installed do Dictate and the keyboard
  say there is no model.
- User engines (#45, 2026-10-02): Parakeet Ultra (the default), Parakeet
  TDT_CTC 110M (the light one), Canary 180M Flash, Nemotron 3.5 Streaming
  (1120 ms; hi/ar/vi since #37) and Whisper Large v3 Turbo.

**Engines that left the app (#45).** Max cut the lineup on 2026-10-02
after testing on the phone: distil-small.en, Whisper tiny.en, base.en and
small.en, Parakeet TDT 0.6B v3 (Ultra replaces it), v2, Unified EN 0.6B and
its 560 ms streaming export, Nemotron Speech Streaming EN 560 ms and the
Nemotron 3.5 320 ms export; #37 removed the Nemotron 3.5 560 ms export. Their reviews are in
`docs/model-reviews/retired/` (v3's stays in place as Ultra's base). At
startup `MarmaladeSttApplication` runs `cleanUpRemovedEngines`, which:
- deletes every `files/models/<id>` and `<id>.partial` whose id isn't in
  the catalog (`ModelInstaller.removeUnknownModels`; catalog engines are
  never swept);
- forgets stored ids that aren't in the catalog: the selection, the
  recommendation, too-slow entries and per-engine languages
  (`SpeechSettings.forgetUnknownEngines`), and drops the dead
  `nemotron_chunk_ms` setting (Settings → Developer's chunk size, #37);
- when the selection or the recommendation was one of them, or the
  recommendation was made under older rules (#50, "Rules version" above),
  recommends again (`SpeedCalibrator.recommendAgain`), so what runs is chosen for this
  phone rather than the default, which may not be downloaded or fit. Its
  `keepRunningEngine` pins an installed engine that is running instead of
  switching to an undownloaded recommendation. Until then
  `SttEngineCatalog.effective` already skips unknown ids.
`RemovedEnginesUpgradeTest` runs that function against the real catalog,
DataStore, `models/` directory and `SpeedCalibrator` (only the RAM is faked,
through `PhoneHardware`): an upgrader on distil or v3 loses the files and
ends on the recommendation; one on Nemotron 3.5's 560 ms export ends on
Whisper turbo for Japanese, or on the 1120 ms export for Hindi.
A future cut needs nothing more than removing the catalog entry.

**Retired engines (#240).** An engine can leave for new downloads only:
`SttEngineDescriptor.retired`, set on Granite Speech (Max's ruling 16 on
#230's audit: "don't leave existing users high and dry", which overrides
the cut above for it). It stays in the catalog, so `cleanUpRemovedEngines`
keeps its files and any stored choice of it, and it runs as before (a
developer engine still needs Developer engines on, `SttEngineCatalog.runnable`).
It isn't offered to phones that don't have it: `engineGroups` lists it only
while it is installed (any state but NotInstalled, so a paused, failed or
damaged download can still be finished) or in use,
`SttEngineCatalog.visibleTo` (the engines on offer, which language routing
counts as downloadable) leaves it out, so does `EngineLanguages.userChoices`,
and the recommender skips it. Its code (`GraniteTranscriber`, the
`GRANITE_CTC` family) stays. Removing it says it can't be downloaded again
(`removeConfirmBody`). `EngineCardStateTest` and
`RemovedEnginesUpgradeTest` pin it: absent where not installed, listed and
usable where it is, a half-finished download still offering Resume, Retry or
Download again, and an upgrade from 1.2.3 with Granite installed and
selected keeps it selected and running. A released user engine retired the
same way would also want a one-time notice suggesting its replacement
(`docs/benchmarks/2026-12-lineup-audit.md`, "Migration"); none has needed it yet.

**Nemotron 3.5 chunk size.** sherpa-onnx fixes a streaming model's chunk
size when it exports it, so each size is its own ~680 MB download of the
same checkpoint. From 2026-09-28 the app offered two exports behind one
user engine (560 ms, text sooner; 1120 ms, less work per second of audio),
picked for the phone's speed, with a Developer override. #37 (Max's
decision "A", 2026-10-02) kept only the 1120 ms export: it is as accurate
as 560 ms or better on every set and about 40 % cheaper, and Nemotron now
serves only Hindi, Arabic and Vietnamese (`EngineLanguages.NEMOTRON_35`),
where Whisper turbo doesn't beat it. The 560 ms export, the per-phone pick
and the override are gone; an upgrader's 560 ms files and stored id are
cleaned up by `cleanUpRemovedEngines` (above). The 320 ms export left in
#45 (no more accurate than 560 ms, and slower).

**Recognition language (#27).** Settings → Recognition language is the
language the user speaks: Phone language (the default, `SpeechPrefs.AUTO`;
"Auto" before #205) follows the system language; Detect automatically
(`SpeechPrefs.DETECT`, #205) is for people who switch languages; or one of
`EngineLanguages.userChoices()`, every language a user engine transcribes
(about 100 since #45 made Whisper turbo a user engine). Stored as
`SpeechPrefs.recognitionLanguage`: the default as no stored value, Detect
automatically as "detect". Before #205 picking Auto stored "", which now reads
as Detect automatically, so whoever chose it keeps auto-detect.
- `SpeechPrefs.spokenLanguage()` (the choice, else the system language)
  picks the recommended engine. Changing it recommends again
  (`SpeedCalibrator.recommendAgain`, no re-measuring) but never switches
  engines; instead a card whose engine doesn't transcribe the language says
  so, and the card of the engine in use names the recommended engine when
  that one does (`languageNote`). No note when no listed engine has the
  language.
- It is the language hint (`SpeechPrefs.languageFor`): a chosen language
  goes to every engine that takes it (Nemotron 3.5 hi/ar/vi, as keys of its
  prompt dictionary; turbo the #13 dozen plus hi/ar/tr/vi/nb since #37,
  Qwen3 its 30 languages since #88, by the English names its prompt
  takes, `QWEN3_LANGUAGE_NAMES`; Canary
  en/es/de/fr), and an engine that doesn't gets its default, auto-detect
  where it has it. On Auto the engines are told the user's one language, or
  held to several ("Held to the user's languages", #247). On Detect
  automatically every engine that can detects, among all its languages.
  The Canarys have no auto-detect: there too 1B v2 chooses among the user's
  languages (#316), and 180M gets the first of them that it takes; when the
  user's main language
  isn't one of its languages, its card asks for a recognition language (`LanguageNote.choices`, #45), unless the developer
  override (`SpeechPrefs.languageOverride`) gives it one of its own.
- The row says when the engine in use can't be told the language
  (`languageSettingNote`, #205: a multilingual engine without
  `languageOptions`, Parakeet Ultra or Omnilingual): "works out the language
  itself", plus the recommended engine when it takes the spoken language
  ("Cohere Transcribe 2 Nano listens for Polish"; not on Detect
  automatically). For Ultra the setting still picks the cleanup language and
  the recommendation.
- The #13 per-engine language pick stays as a developer override: the info
  dialog's "Language for this engine" row shows, and applies, only with
  Developer engines on, where it beats the recognition language. Its
  picker lists Auto-detect first, then the languages by name in the UI
  language (`sortedLanguageChoices`, #89).

**Held to the user's languages (#247; Max's ruling 23).** On Auto an engine
listens for the languages the user speaks ("Languages you speak",
`SpeechPrefs.autoLanguages`), never for all it knows: on a short or quiet
phrase free detection often picks a wrong one. With one language, every
engine that can be told it is (`SpeechPrefs.languageFor`). With several, the
engines whose decoder names the language choose among those only
(`detectAmongFor`, `SttEngineDescriptor.detectsAmongSet`), in the same decode:
the stream option `languages` of sherpa patches 0018 and 0019
(`languageSetOption`). The
choice is made anew for every decode, so someone can change language between
phrases and a wrong pick ends with its phrase. A set counts only languages
the engine is offered for; when one is left it is told. A set of one also
tells turbo a language outside `WHISPER_TURBO_HINTS` (Thai, Czech): only
the user's own list does that, not an app's `EXTRA_LANGUAGE`, which may be
wrong about what is spoken (#127). A chosen language, a caller's
`EXTRA_LANGUAGE` and the developer override know no set, nor does "Detect
automatically", except for Canary 1B v2. Results:
`docs/benchmarks/2026-12-language-lock.md`.

| Engine | One language | Several | Why |
|---|---|---|---|
| Cohere Transcribe 2 Nano | told | among them | its decoder predicts the prompt's language token (right on 280 of 280 sentences in its 14 languages) |
| Whisper Large v3 Turbo | told: by its hint (`WHISPER_TURBO_HINTS`), else as a set of one | among them | Whisper scores its language tokens before the text. Cantonese is named as Chinese: held to its own token turbo did worse |
| Qwen3-ASR | told | among them | it writes "language Polish" before the text; a language it is told is written that way too, since in the prompt it cost accuracy (Cantonese CER 20.9 against 13.7) |
| Nemotron 3.5 | told | detects freely | a transducer: the language is an input of the encoder, and nothing in the output names it |
| GigaAM Multilingual | told (an encoder graph per language) | detects freely | the same; on auto, short Uzbek came out in Cyrillic 29 times in 697, told Uzbek never (#208) |
| Canary 1B v2 | told | among them (#316) | its decoder predicts the prompt's language token, as the Nano's does. Among all 25 it is wrong too often (43 % of short phrases), so on "Detect automatically" it chooses among the user's languages too: as near as it gets to detecting |
| Canary 180M | told | told the first of them it takes | it needs a language, and its decoder can't name one |
| Parakeet Ultra | detects freely | detects freely | no language input or output; short phrases drift, the measurement is in the results |
| Omnilingual ASR | writes what it hears | the same | no language input or output; `foldsIndicScripts` puts Indic text in the user's script |
| Parakeet 110M, Parakeet ja, GigaAM v4, X-ASR, kulak, Granite | – | – | made for one language (X-ASR writes English words inside Chinese) |

The Nano leans to English when it hears little: on noise alone, English's
token scores 2 to 4 above the others. `COHERE_NANO_LANGUAGE_BONUS` adds each
language's distance back. The numbers come from noise only
(`tools/cohere2/language_prior.py`), not from any speech, and were checked on
eight languages nobody had looked at. Canary 1B v2 has the same kind
(`CANARY_1B_V2_LANGUAGE_BONUS`, `canary_set_study.py prior`). They belong to
one encoder and decoder: `LanguageSetTest` fails when the catalog's hashes
change without them.

Canary told a language other than the one spoken doesn't fail, it translates.
So with several languages it must never be told only the first
(`SetupEngineChoicesTest` checks every pair). It chooses less surely than the
Nano, mostly in phrases under 2 s. That is why it doesn't take a pair from an
engine that detects by itself (`SetupEngineChoices.firstServingAll`):
Parakeet Ultra keeps those it serves. Results:
`docs/benchmarks/2026-12-canary-language-set.md`.

**Speed benchmark (#23).** Debug builds carry `debug/SpeedBenchmarkService`,
started only from the adb shell (DUMP permission) and driven by
`tools/speed-bench/`. It installs model files pushed over adb through
`ModelInstaller` (every sha256 checked, no download) and runs each installed
engine alone, in a shuffled order with a cool-down: load time, RTF per clip
length, the calibration clip, and real-time sessions (`benchmark/SpeedBench.kt`:
`PacedClipMic` plays a WAV through a real listening session, no platform AGC,
so SoftAgc runs as on the Pixel) for first partial and end of speech to
Final. It holds a wake lock, pauses while the screen is on, stops below 20 %
battery or at thermal status severe, and re-measures a turn that ran hot.
Engines load with an explicit thread count and ONNX Runtime tuning
(`SttEngines.create` / `loadForTake` take `numThreads` and `tuning`), so it
can compare thread counts and `OrtTuning`s (#31: `--es tunings`, with each
turn's thread affinity and, since #47, whether ORT's arena was on).
`tools/speed-bench/cpuset-watch.sh` (#47) samples which cpuset the app's
threads get while someone dictates. Sessions also time the cold start after
`SttEngine.warmUp` (`coldWarmed`). Each run probes 5 times once the phone is
idle.

## Accessibility (#68)

The audit, per screen and check, is `docs/accessibility-2026-10.md`. The
conventions it left:
- **Accent text goes through `MaterialTheme.accent`, never
  `colorScheme.primary`.** `accent.text` (section headers, text buttons,
  links, the slider's value) is the scheme's primary in Marmalade (orange
  500 in light mode, the brand Max kept at 2.6:1 on cream; orange 400 in
  dark, AA), and an AA ink in High contrast and the other presets' light
  mode; `accent.ink` (Copy / Clear, the engine screens' marks and buttons)
  is the dark ink in light mode and primary in dark. Quiet buttons are `MarmaladeTextButton` (default
  `accent.text`) / `MarmaladeOutlinedButton` (`ui/components/Buttons.kt`).
  `ButtonContrastSourceTest` fails on a bare `TextButton(` or text in
  `primary`; `ThemePresetTest` checks every text role (error red too) on
  every surface in every preset.
- **High contrast preset** (`ThemePreset.HIGH_CONTRAST`): Marmalade with
  orange 700 as light `primary` (white on it 5.2:1: buttons, switches,
  sliders, the mic) and ink for `accent.text`; dark mode is Marmalade's.
  The setup guide's welcome page has a switch for it
  (`AppearanceSettings.setHighContrast`: one DataStore edit remembers the
  earlier preset on disk and restores it when turned off; a pick in
  Settings → Appearance forgets it). TalkBack says the switch's own On/Off.
- **Async changes:** a polite live region on a node that stays put (the
  Dictate status); `rememberAnnouncer()` when the text appears in a new
  node, which live regions miss (a download ready, paused or failed:
  `downloadOutcomes`, said once by EnginesScreen and the setup guide, so
  `EngineStatus` has no live region; the setup guide's microphone result,
  the sheet's problem). The setup
  guide sets a pane title per page ("Step 2 of 6: …").
- **One node per control**: a button whose look changes keeps one node
  (the setup guide's advance button), or TalkBack focus falls off. A
  button TalkBack names differently from its label ("Remove, Parakeet
  110M") uses `spokenAs` + `ButtonLabel` (`EngineParts.kt`), because a
  merged button reads its description and then its text.
- **Headings** on screen titles (`TopBarTitle`), dialog titles, card titles
  and engine names (M3 1.3 sets none).
- **Large text:** screens scroll; the engine card's spec column and the
  details dialog's tiles stack at font scale ≥ 1.5; tab labels grow to
  1.5× and then ellipsize.
  Top bar titles go through `TopBarTitle`, which fills the title slot
  (an Arabic title measured at its own width lost a letter at 200 %);
  `DetailTopBar` balances its back button with an empty actions slot.
  The live previews (voice keyboard, speech sheet) hold five lines at any
  font scale, three in a window under 600 dp tall (`previewHeight`, #135).
  The keyboard's box is that tall from the start, so the panel never changes
  height mid-dictation; the sheet's grows to it. Their line height is
  worked out as Compose draws it: an sp `lineHeight` is a ratio of the font
  size, so under non-linear font scaling it grows with the font, not like a
  24 sp size of its own (that cut the old three lines to 2.5 at 200 %).
- **Click labels** (`onClickLabel`) are spoken inside TalkBack's own
  "Double-tap to …" hint, so translations follow that template
  (`docs/i18n/TRANSLATING.md`, "Click labels").
- **Focus:** the theme's `LocalRippleConfiguration` raises Material's focus
  layer to 32 %, so keyboard and Switch Access focus shows on every
  component.
- **Motion:** JarMascot and the mic level ring (`rememberMicMeter`) read
  `MotionDurationScale` and hold still when it is 0; so does the library's
  `WorkingDots` (`rememberReducedMotion`, #84). Finite animations follow
  the system scale on their own.
- **Animated status lines** (#84): the Dictate status line and the talk
  line (the voice keyboard's and the speak-now sheet's) rise in when they change. The live region and the
  words TalkBack reads (`clearAndSetSemantics { text }`) sit on an outer
  node that stays put; the animated lines inside are hidden from it, so the
  line on its way out is never read.
- The three mics are one composable, `MicDisc` (`ui/components/MicDisc.kt`,
  #228), coloured by `micColors(enabled, look)` (`MicColors.kt`): idle, a
  neutral raised disc (`surfaceContainerHighest`, ink icon) with the
  hairline edge, High contrast's `outline` instead (`accent.micEdge`);
  listening, a 3 dp ring in the preset's `accent.mic` (orange in light
  mode, toast in Marmalade's dark mode) and the level halo; held (the
  keyboard's push to talk), filled with `accent.mic` / `accent.onMic`. Each
  caller passes its gestures and semantics as `discModifier`.
- The voice keyboard panel (#228, Max's pick K4 in
  `docs/design/keyboard-redesign-lab.html`): the partial, then Back to
  keyboard (keyboard glyph) · mic · Delete word · Done as bare glyphs in
  `onSurfaceVariant`, then the talk line under the mic (`TalkLine` in
  `ui/components/TalkLine.kt`, its words from `talk()` in `VoiceImeUi.kt`:
  the status, plus a touch hint that follows the end of speech, shown only
  when the line fits on one; TalkBack hears only the status).
- The panel's delete key (#168, #228) calls `ImeTextWriter.deleteWord`:
  the selection, or else the word before the cursor and the spaces before
  it (`WordDelete`: back to the previous space, so punctuation and emoji
  go with their word; a line break is a press of its own; Han, kana,
  Bopomofo, Thai, Lao, Khmer and Myanmar go one ICU dictionary word at a
  time; combining marks go with their letter, and a zero-width space
  counts as a space; a kana voicing mark stays with its kana). It
  finishes a composing region another keyboard left, then deletes in one
  batch edit. A selection goes by `commitText("")`, or by the bounds
  `onUpdateSelection` last reported (`setSelection` + `deleteSurroundingText`,
  AOSP's way) when `getSelectedText` answers null. Those bounds count only
  until our next edit (a delete, a partial, a Final): the editor moves its
  selection then, so they stay unknown until its next report, and reports
  from before `onStartInputView` are ignored. Held, it repeats every
  333 ms after the hold threshold (`holdThresholdMs`: 500 ms or the
  system's touch & hold delay, as push to talk), driven by the press
  interactions; it stops for good when the key turns disabled mid-hold
  and at ON_STOP. It is disabled while a partial shows (and `deleteWord`
  does nothing while one composes, so the next partial or the Final can't
  land where the user's text was). A Delete key press instead, which the
  editor handles itself: `TYPE_NULL` editors (before any selection
  bounds), a read that answers null (never answered this input session) or
  empty, hidden password fields (one character, not the word;
  `VISIBLE_PASSWORD` isn't one, since ordinary fields use it to turn
  autocorrect off), and line breaks (rich web editors join blocks on the
  key; an `EditText`'s "\r\n" takes two presses). A null read after the
  field has answered is a timeout: no edit, so a hold can't eat a word
  letter by letter. Reads are otherwise trusted: the feared Compose fast
  double tap (a second read still showing the text from before the first
  delete) was checked on the emulator with taps 20 to 80 ms apart, in a
  hoisted-`TextFieldValue` field, and didn't happen (#228 round 1).
- The speak-now sheet (#242, Max's pick R1 in
  `docs/design/popup-text-lab.html`) is the keyboard's twin: the words on
  top (`previewTextStyle()`, growing from one line to the five-line cap,
  then scrolling; three lines in landscape), then ✕ Cancel · mic · ✓ Done
  as bare glyphs (declared in that order for the Tab order, the side keys
  drawn over the mic's halo), then the same `TalkLine` (`SheetState.talk()`
  in `RecognizeSpeechSheet.kt`: always "Stops when you're done" while it
  listens, as other apps never get Tap to stop, #41). No wordmark, heading
  or status above the words: "Speak now", or the caller's `EXTRA_PROMPT`
  (a blank one counts as none), is the empty text's hint, and the pane
  title. Once words come, or locked, a caller's prompt stays in view as a
  small line of its own above them, wrapped in full. The mic shows the stop
  square while a request runs, the lock when locked. The finished
  utterances stay in view above the one being heard (`SheetState.settled`,
  from `OneShotSession.run`'s `onText`, which also sees a command shrink
  the text), joined as the pipeline joins utterances (`spaceBetween`: no
  space between Chinese or Japanese ones), which a locked request needs.
  Once the session stops the engine itself (its first end, a timeout, the
  length cap: 10 min, as a service request from the mic, locked or not,
  #257) the sheet shows Finishing (`SheetListen.stopping`), not
  Listening with a lockable mic. `SheetListen` is the sheet's half of the
  activity's wiring (it builds the listen's `OneShotSession` too),
  unit-tested as `ServiceSession` is the service's.
  Back closes the sheet at once, mic included, with the same result as ✕
  (an explicit `OnBackPressedCallback`: the default finish skipped the
  close in onPause and onStop and left the session to onDestroy, and
  returned `RESULT_CANCELED` even on a problem sheet). A
  problem replaces the words, keys and talk line with its message and
  buttons, as before.
- **Contrast claim:** "designed to meet WCAG 2.1 AA; an AA-contrast High
  contrast theme (light and dark) and the dark theme are available; the
  setup guide offers High contrast on its first screen". The default light
  mode keeps the brand's orange (Max's call), so High contrast (both modes)
  must stay AA: `ThemePresetTest` gates its text, filled controls and
  edges. Dark mode is the shared library's, held to AA by its
  `ThemeContrastTest` (TTS #89) for quiet text, icons, edges, primary text,
  button labels and, since #87 round 3, error text in both modes; this
  app's `ThemePresetTest` checks the same in dark mode with its own accent
  colours, the selected tab's pill (3:1 on the dark bar) and that no
  orange is left in Midnight, Forest and Berry.
  Meter segments: lit colours and unlit outlines 3:1 (`MeterContrastTest`).
- Compose semantics tests under Robolectric live in `app/src/testDebug`
  (debug only: `createComposeRule` needs `ui-test-manifest`).

## UI languages (#51, #69)

All UI text is Android string resources: `res/values/strings*.xml` in
English and the same files under `values-de`, `-es`, `-fr`, `-hi`, `-it`,
`-ja`, `-pt-rBR` and `-zh-rCN` (#51), and `-ar`, `-cs`, `-in` (Indonesian,
tag `id`), `-ko`, `-nl`, `-pl`, `-ru`, `-sv`, `-tr`, `-uk`, `-vi` and
`-zh-rTW` (#69). Engine summaries are resources too
(`SttEngineDescriptor.description` is a `@StringRes`); engine names, the
license catalog and the benchmark's Markdown report stay English. The
locale list lives in three places that `TranslationsTest` keeps equal:
`androidResources.localeFilters`, `res/xml/locales_config.xml` (Android 13's
per-app language) and the test's own `LOCALES`, which also holds each
language's CLDR plural categories. The test fails on a missing or extra key,
a placeholder mismatch, wrong plural categories, an unescaped `'` or `"`, a
dropped brand or engine name, or a translated English-only spoken word
(the text cleanup's commands, fillers, number examples and end word only
work on English speech). Each locale's `ui_locale` string is its own tag, so `rememberUiLocale()`
knows which language the UI resolved to: language names, their case and
their order (a `Collator`) follow it, not `Locale.getDefault()`, which on a
phone language the app doesn't ship (Thai, Greek) is the phone's while
the UI is English. The recognition language (Auto) still follows the
phone's or the per-app language. Numbers follow the UI too (#308), in
`numberLocale()`: the phone's locale while the UI is in its language, so the
region decides (Arabic digits in Egypt, "1,5 MB"), else the UI's. The app's own
formatting (`formatBytes`, `formatSpeed`) takes it; `%1$d` in a string is
filled in by Android from the configuration's first locale, so `MainActivity`
overrides that one where it differs (`numberLocaleOverride`). The privacy policy stays English
(`PRIVACY.md` is the single source); `about_privacy_english_note`, empty in
English, puts a translated summary above it. Rules for translators and the
per-language glossaries: `docs/i18n/`. Side-by-side review page:
`docs/design/i18n-lab.html`, built by `tools/i18n/build_lab.py`.

Arabic is right to left (#69). `MarmaladeSttTheme` sets the layout direction
from the language the strings are in (`rememberUiLayoutDirection`, by
`ui_locale`), not the phone's (#294): Hebrew, Persian and Urdu phones get the
English UI, which Android would lay out right to left. Dialogs, sheets and
menus follow it. Compose then mirrors layouts by itself
(`supportsRtl`, start/end padding, AutoMirrored icons), but lays every Text
out in the UI's direction unless its style says otherwise, which turned an
English "Hello." into ".Hello". So text that isn't the app's own words
(transcripts, every text field, snippet rows, another app's prompt, the
licence entries) takes `TextDirection.Content` via `contentDirection()` in
`ui/Bidi.kt`, user text inside a translated sentence is wrapped in a bidi
isolate (`isolate()`), and the English privacy policy is laid out left to
right under its translated note. The keyboard panel applies the app's
per-app locales itself (`ime/InAppLanguage.kt`): Android gives an input
method's window the system configuration, so it otherwise stayed in the
phone's language and direction. Audit with before/after shots:
`docs/design/rtl-audit.html`.

## In-app notices (#190)

A way for breaking changes and important news to reach users, F-Droid users
included, without a server of our own and without sending anything about the
user. **Built behind `BuildConfig.NOTICES_UI`: on in debug builds, off in
release builds until Max has seen the captures** (`-PnoticesUi` turns it on in
a test build, as the network smoke's part C needs). Card and switch copy are
placeholders (`res/values/strings_notices.xml`, `translatable="false"`).

- **The file:** `notices/v1.json` on the public repo's main branch, fetched from
  `https://raw.githubusercontent.com/maxwhipw/marmalade-stt-android/main/notices/v1.json`
  (`NoticeFetcher.URL_V1`). The format is shared with marmalade-tts-android (its
  #244); the agreed table:

  | Field | Rule |
  |---|---|
  | `format` | Must be 1, or the whole file is ignored. Unknown fields are ignored everywhere (a null counts as missing). A file over 64 KB is ignored, and so is one whose arrays and objects nest deeper than 16 (the format needs 5) (checked by a bracket scan before any JSON parsing: the parser recurses, and a 64 KB `[[[[…` overflows its stack). Only the first 20 notices count. |
  | `id` | Required, unique, never reused, at most 64 characters of letters, digits and `._-` (starting with a letter or digit). Dismissals key on it; a new file prunes them to its own ids. A repeated id keeps the first. |
  | `level` | `info` (default) or `important` (shown first). One notice on screen at most. |
  | `from` / `until` | Optional UTC dates `YYYY-MM-DD`, inclusive. |
  | `minVersionCode` / `maxVersionCode` | Optional, inclusive, compared **without the last digit** (the ABI): the phone's `BuildConfig.VERSION_CODE` is the base code (…0) while each published APK adds its ABI digit (#145), so any code of a release, base or per-ABI, names that release. |
  | `flavors` | Optional; omitted = all. |
  | `requiresInstalled` | Optional catalog engine ids: shown only while one of them is installed (`files/models/<id>/`). |
  | `title`, `body` | `{"en": …, "pt-BR": …}`, `en` required, plain text, at most 40 languages; title ≤ 120 and body ≤ 500 chars in every language (the card also ends long text with an ellipsis). Fallback: the exact tag, then language-region (`zh-Hans-CN` → `zh-CN`, `pt-BR-u-mu-celsius` → `pt-BR`), then the language (from the tag, so Android's legacy `iw`/`in` match `he`/`id`), then `en`. |
  | `link` | Optional `{label, url}` (label ≤ 40 chars, `en` required), opened in the browser on a tap only. https on `github.com/maxwhipw/…`, or a page on `maxwhipw.github.io/marmalade-stt-android/…` (a path ending in `/` or `.html`). Refused, so a notice can never act as an update channel (F-Droid's inclusion policy): any query string (`?raw=true` turns a GitHub page into its raw file; a fragment is fine), a path segment ending in `.apk`, `.apks`, `.xapk` or `.apkm`, a `download` segment anywhere after `releases` (`/releases/download/…`, `/releases/latest/download/…`), any `archive`, `raw`, `zipball` or `tarball` segment, and `.`/`..` segments. A malformed link (a wrong type, a blank or over-long label) and a refused one drop the link; the notice stays. |

  A notice that breaks a rule is dropped alone (`NoticeFile.parse`).
- **The request:** a bare GET of that fixed URL: no query, no cookies, no cache,
  no redirects (so `raw.githubusercontent.com` is the only host the check ever
  contacts), User-Agent `MarmaladeSTT` (no version, as the model downloads) and
  `Accept-Encoding: identity` (the 64 KB cap is on the file's own bytes).
  10 s connect and read timeouts and 20 s for the whole body. Every filter runs
  on the device, so the request carries nothing about the phone or the user.
- **When:** `NoticeChecker.checkIfDue`, only while notices are on and only from
  `NoticesViewModel` at two moments: when the Dictate tab starts and when the
  user turns notices on (the opt-in card's Yes or the Settings switch; merely
  opening Settings checks nothing). Due only when the last attempt is at least
  24 h away in either direction, so a clock set back or forward by less than a
  day doesn't fetch again (a jump of a day or more is due once, so "about once a
  day"). A check is never started from the voice keyboard, the speech popup or
  the RecognitionService, and there is no background job
  (`NoticesReachSourceTest` holds both); one started on the Dictate tab can
  still be finishing when the user taps the mic. The attempt time is claimed
  before the request in one DataStore edit that also checks notices are on and
  a check is due (`NoticeSettings.claimAttempt`): a switch-off just before wins,
  a check whose attempt can't be stored doesn't fetch, and a failure, kill or
  crash waits for the next window too. The check runs in the checker's own
  scope, so leaving the screen mid-fetch doesn't throw away an attempt already
  counted; it ends within the fetch's time limits. **Off only hides:** the
  stored file, the last attempt and the dismissals stay, so turning notices on
  again shows the stored file at once (if it still passes the rules) and checks
  only when due; an off → on never costs an extra request.
- **Silent on failure:** no error, no toast, no log line, no retry. What an answer
  does to the stored file (`notices_file` in the settings DataStore): a good file
  replaces it; a 404/410 or an unusable 200 (not format 1, too big, not JSON: a
  captive portal) removes it; no answer (offline, DNS, TLS, timeout, any other
  status) keeps the last good one until the next window. The result is written
  in the same DataStore edit that checks notices are still on, so a switch-off
  during the request always wins; its attempt still counts. A stored file that
  no longer parses (an older version's, or damaged) is dropped when the notices
  screen opens, judged inside one edit so a good file stored meanwhile stays.
  Dismissals are pruned, when a good file is stored, to every string `id` in its
  `notices` array, usable or not, so a notice broken for one fetch keeps its
  dismissal.
- **Opt-in, off by default** (`NoticeSettings.DEFAULT_ENABLED = false`, one
  constant; Max decides). F-Droid's **Tracking** anti-feature covers "checking
  for updates without your knowledge or permission" unless the function is
  "opt-in … and disabled by default", so off by default adds no anti-feature
  beyond the NonFreeNet the app carries for its GitHub-hosted engines. Off also
  keeps D10 and PRIVACY.md's promise ("the internet is used only to download
  speech models") true until the user says yes; PRIVACY.md gets a paragraph
  before the feature ships (Max signs off its text). A one-time card on the
  Dictate tab asks (Yes / No thanks; it reaches users who never see setup
  again), and Settings → About has the switch. Turning it off hides any notice
  at once and sends nothing more. With the default flipped to on, the card
  no longer shows and the switch is the way out.
- **Not built:** Play's in-app update prompt (Play Core is a proprietary Google
  library; Play updates apps itself, and a `flavors: ["play"]` notice with a
  link to the listing covers urgent cases). No real notice exists yet: every
  notice text is public and needs Max's sign-off before it goes into the file,
  and pushing the file is a public push.
- **Release check:** network smoke part A (default off, no packet before a
  download) is unchanged; `--notices yes|no` adds part C on a `-PnoticesUi` build:
  nothing from the launch until the card is answered; Yes reaches only
  `raw.githubusercontent.com` and a relaunch the same day sends nothing; No thanks
  sends nothing at all. `-PnoticesUi=false` leaves the flag off.

## Audio files (#137)

Max's design (2026-12-18; GitHub #14, #28): an upload icon beside Copy on
the Dictate screen opens `ACTION_OPEN_DOCUMENT` for `audio/*`, and an
`ACTION_SEND` of `audio/*` from another app opens `MainActivity` on Dictate
(`AppRoot`'s `sharedAudio`: at the activity's first creation, and at
`onNewIntent` when it is already open). Either way the file's text lands in
the Dictate box. No setting.

- **Share delivery (#219):** the share lands on `ShareAudioActivity`
  (translucent, no UI, `taskAffinity=""`, excluded from Recents), which hands
  the URI to `MainActivity` (`MainActivity.transcribeIntent`, with
  `FLAG_GRANT_READ_URI_PERMISSION`) and finishes. With the share on
  `MainActivity` itself, a sender that started it with `NEW_TASK` and an
  intent equal to the root intent of one of the app's tasks (the same file
  shared again) only brought that task to the front: Android calls no
  `onNewIntent` then, so nothing started (seen on an API 35 emulator).
  `NEW_TASK | CLEAR_TOP | SINGLE_TOP` into the app's own task is delivered
  whatever that task's root intent is. The hand-off is the launcher's own
  intent (`MAIN`/`LAUNCHER`), with the URI in an extra and in the ClipData,
  which carries the grant and, like extras, isn't part of an intent's
  identity: a task it starts has the launcher's root intent, so the icon
  brings that task back. With any other root intent, every launcher tap
  stacked a new, empty Dictate on top (seen on the emulator with a
  `TRANSCRIBE_FILE` action). So every share goes to the app's own task,
  never the sender's, and Back from it returns to the sender. The grant
  passed on is `MainActivity`'s own, so it outlives `ShareAudioActivity`; a
  sender that granted nothing still reaches Dictate, which says it can't read
  the file. Only `content:` URIs are taken, in both activities (`MainActivity`
  is exported for the launcher): a `file:` URI would open the app's private
  files. A `content:` URI is read with whatever grants the app holds, not just
  the sender's; the text only ever shows on the user's own Dictate screen.

- **Decoding** (`speech/FileAudio.kt`): `MediaExtractor` + `MediaCodec` on
  the `AssetFileDescriptor` the picker or the sharing app granted, so
  nothing is copied (no cache file, no temp WAV) and no library joins the
  APK. The first audio track; none is `NO_AUDIO`, and a file Android can't
  open, parse or decode is `UNREADABLE`. Each output buffer goes through
  `PcmHopper`: downmix (`pcmToMono`, shared with `StreamCapture`),
  `Resampler` to 16 kHz, 100 ms hops. `FileAudio` is a non-live,
  non-paced `MicCapture` with no platform AGC, as a caller's stream is
  (#90): the session reads it only as fast as it decodes it (the engine's
  `EarlyMic` and the session's queue each hold `NON_LIVE_QUEUED_HOPS`, 4
  hops, for any file: before #137 `EarlyMic` read a caller's regular file up
  to 60 s ahead), so memory doesn't grow with the file, the progress is
  what has been transcribed give or take a second, it never reads as lag,
  and `SoftAgc` lifts a quiet recording as it lifts the mic. A non-seekable stream (a pipe) can't be read:
  `MediaExtractor` needs to seek. Two failures that look like something else
  are caught (`FileReadChecks`): the extractor reports a read error as the
  end of the file, so a read that ends more than 2 s and 5 % before the
  file's stated length, in a file that no longer reads to its end (shorter
  than when it was opened, or a read fails at one of several points across
  the part the extractor never reached, through to its last byte), ends the run
  `CUT_SHORT`, with the text so far kept. A stated length alone isn't
  trusted (#218): a VBR MP3 without a Xing or VBRI header gets an estimate
  from its first frame's bitrate, and a WAV header can claim more data than
  there is; a file that still reads to its end is whole. And a decoder that
  gives nothing back for 10 s after the end of its input (30 s before it,
  not counting the session's own time) fails the run as `UNREADABLE`
  rather than holding the service, the wake lock and the engine until the
  user cancels. Those seconds are uptime, the time the phone was awake: a
  phone without the wake lock (a refused foreground start) can sleep
  mid-run, and sleep isn't a stall. Asking the file's provider for its name
  and opening the file may block while the provider downloads it, so both
  run on a thread of their own (#285, `FileTranscription.askProvider`):
  Cancel tells the provider to stop (`CancellationSignal`) and ends the run
  at once, even if the provider ignores that; a file it opens later is closed.
  A read that hangs while decoding (a cloud provider gone offline) doesn't
  hold Cancel up either: the session gets the hops through a channel from a
  reader outside the run (#309, `FileTranscription.readApart`), and the file
  and the decoder are released when the read returns.
  Logs name no file: only our message and
  the cause's class (a cause's message can carry the path or URI).
- **Transcription** is a `SpeechEngineManager.listen` session on the
  Dictate surface (Pause, the slider's silence) with the file as its
  `audioInput`: the active engine, cut into utterances and decoded exactly
  as a live session (`FileSessionTest` pins the cut to `vadUtterances`, the
  benchmarks' splitter), without live partials (`SessionOptions.partials`
  off: nobody watches them, and they take up to half of a slow engine's
  time). Noise reduction and voice isolation stay off, as for any
  non-live capture.
- **One at a time** (`SessionArbiter.enter(exclusive)`): a file is turned
  away (`DICTATION_RUNNING`) while any of the user's own sessions starts
  or runs, pre-empts another app's RecognitionService session as the
  user's own do, and turns every session away busy until it ends. The
  Dictate screen refuses a file while it dictates and the mic while a file
  runs, before asking.
- **Ownership** (`transcribe/FileTranscription.kt`, a singleton): the run
  outlives the screen. Its state is the raw Finals in order; the Dictate
  ViewModel that started it applies them with its own `Dictation`
  pipeline (`Dictation.fileFinal`: the user's cleanup, as dictation's).
  The text goes where the user looks: every Dictate screen shows a running
  file's card and reports coming on show, going to the background and going
  away (`shown`, `hidden`, `disown`), and the run's owner is a screen on
  show whenever there is one. There can be two Dictate screens: another app
  can start `MainActivity` (exported) in its own task. When the user then
  opens the app's own (launcher or notification), Android starts the new
  activity before it stops the old one, so the handover happens at the old
  one's `hidden`; `ownerChanges`
  tells the screens, and the new owner applies the Finals from the first.
  With no screen on show the owner stays (a hidden screen fills its box for
  its return), or none once it closed. A run that ends with no owner on
  show, other than by the user's Cancel, posts "Audio file transcribed", or
  "Audio file transcription stopped early" when it ended with an error, a
  cut-short read or Android's time limit (`FileRun.stoppedEarly`; no file
  name; a tap opens the app, whose notice says why): `FileTranscription`
  decides and posts that at the run's end, under the lock a screen coming
  on show takes, so neither a screen's timing nor the service's end can
  lose it or leave it behind. It forgets a finished run only when an owner
  on show has all of it (`delivered`), then takes the notification back;
  until then the next screen to come on show gets it. A new run takes an
  earlier one's back too. A
  relaunch from Recents doesn't repeat a share
  (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`).
  **Kept text (#222, Max's option B):** a run that ends with no owner on
  show (or whose last screen on show goes, at `hidden` or `disown`, before
  it applied the end: Home just as the file finished) is notified as above
  and also written, under the same lock and once per run, to `noBackupFilesDir/
  kept-file-text.json` (`KeptFileText`: the raw Finals, the file name and
  how it ended; never audio). Swiping the app from Recents ends the process
  and the hidden screen holding the text; the first Dictate screen on show
  in the next process (`shown`, once per process) gets the kept run back as
  a finished, ownerless run and applies it as any other, and `delivered`
  deletes the file with the notification. Nothing is written while a run
  goes on or when a screen on show has it at its end, and a new run's
  `start` deletes the copy the screen asking has just applied (inside its
  1 s, so it counts as "another file" in PRIVACY.md). Dictate's `transcribeFile` waits for the
  user's cleanup and for its screen to be resumed (a share can arrive at a
  cold start before ON_RESUME, or while another tab is in front; one whose
  screen was left waits until the user is back), then calls `shown`, so
  the screen asking has applied the copy first. `start` itself refuses
  (`FILE_RUNNING`) while a finished run, or a kept copy not read yet, has
  no screen on show, so a caller that skipped `shown` can't lose it for
  good. `start` sets the owner but never puts it on show: only `shown`
  (`onResumed`) does. An unreadable copy is deleted at `read`. A user's Cancel from the
  notification keeps its text too, without a notification. "Seen" is
  `delivered`: the text in the box of a Dictate screen on show; from there
  it lives in memory only, as dictation's. "On show" is the Dictate
  destination resumed (`onResumed`/`onPaused` at its NavBackStackEntry's
  ON_RESUME/ON_PAUSE, so another tab pauses it; not across a rotation), and
  the ViewModel reports `delivered` only after the text has been on show
  for `SEEN_AFTER_MS` (1 s): the Settings gear's way in (the alias, which
  composes Dictate on its way to the Settings tab) shows it for an instant
  and must not consume it. Clear or the done card's ✕ inside that second
  reports `delivered` at once (`seenNow`): the user has seen the text, and
  a cleared text must not come back after the process's end. The done
  notification opens
  `MainActivity.dictateIntent` (the launcher's intent plus an extra and
  `CLEAR_TOP | SINGLE_TOP`, so a running activity on another tab gets it at
  `onNewIntent` and switches to Dictate; `AppRoot.showDictate`, also used
  for a share, does so from any destination unless the setup guide is open,
  on screen or under its languages page, #301). The ViewModel applies no file
  Finals until the user's first `TextProcConfig` has loaded (it starts with
  the stock one), and `transcribeFile` waits for it too: a kept run is
  applied in the screen's first moment, and its raw Finals go once seen.
  **Done card and Save as file (#222, Max's S2):** when the owner applies a
  run's end and the run left text in the box, the progress card's place
  shows `FileDoneCard`: "Audio file transcribed" (or "stopped early") and
  the file's name, **Save as file** and ✕. It goes on ✕, Clear (Undo
  brings it back), a new file or dictation. Save as file opens Android's
  "Save to" picker (`ACTION_CREATE_DOCUMENT`, `text/plain`) with the audio
  file's name and `.txt` in place of its ending (`textFileName`), and
  writes the text in the box (what the user sees, whatever else is in it) as
  UTF-8 into the one document the user picks (`saveBoxText`: mode `wt`,
  else `w` for an empty document only, since `w` may leave an old text's
  end). The picker may hand back a file the user already had and chose to
  replace, so a failure deletes the document only when it was empty before
  (`OpenableColumns.SIZE` 0, the picker's new one). Even a failed write may
  not have touched the original: a cloud provider that uploads at
  `close()` keeps its remote copy when that fails.
  **The box while the picker is open (#254, Max 2026-12-20):** Android may
  end the process behind the picker. So `savePickerOpening` keeps the
  box's text and its done card in `noBackupFilesDir/kept-box-text.json`
  (`KeptBoxText`, beside #222's copy; written whole, synced, renamed)
  before the picker opens, and counts the text seen (`seenNow`: #222's
  copy goes, so the two can't both come back). Every file step of
  `KeptBoxText` runs off the main thread on one serial queue, in the
  order asked: a Clear's delete asked while the write runs lands after
  it. A second tap while the picker is open opens no second picker. Any
  result deletes the copy (`savePickerClosed`; a document's save runs in
  the ViewModel's scope, `savePicked`, so the screen going mid-save drops
  neither the save nor the delete), and so does a picker that never
  opened. A picker result deletes the copy whether or not this screen
  took it over; a Clear or the seen moment deletes only a copy the
  screen has (`hasCopy`: kept for its picker, or read back into its box).
  After a process death the
  first Dictate ViewModel of the new process reads it back (`takeOnce`,
  once per process; a copy this process wrote is never taken back) into
  an empty box with its card (a box with text already keeps it, and the
  copy is left unread until the picker's result deletes it, or, if none
  comes, for a later process), and the picker's result, which
  `rememberLauncherForActivityResult` delivers to the recreated screen in
  its first composition, saves that box (`boxForSave` waits for the read;
  a Cancel's delete waits for it too, so it can't delete the copy unread;
  a screen that goes while that delete waits deletes at `onCleared`). If
  no result comes (the app swiped away with the picker open), the
  restored box's copy goes once it has been on show for `SEEN_AFTER_MS`
  (never while a result's save is still writing: that save's end deletes
  it), or at a Clear; otherwise it stays, even if Dictate is never shown
  again. A screen that goes while it has the copy (its picker open under
  "Don't keep activities", Back within that moment, or before its
  read-back came back) while the process
  lives hands it over (`handOver`) to the next screen's `takeOnce`. Two
  Dictate screens in one process share the one copy (a rare case: one's
  result deletes it for both). Never logged: `KeptBoxText` logs only a
  failure's class (`KeptBoxTextTest` guards the Save path's sources). An
  empty box on return (the copy couldn't be kept or read back) says the
  text is gone (`file_save_lost`). The card shows only
  if the run changed the box. Dictated text gets no done card (Max: file
  runs only). Clear during a run
  clears what is there; later Finals append to the empty box.
- **Background** (`transcribe/FileTranscriptionService.kt`): a foreground
  service, type `mediaProcessing` on Android 15+ (the type made for long
  work on media files) and `dataSync` below (its documented uses include
  local file processing; `mediaProcessing` doesn't exist there), plus a
  partial wake lock for the run (a foreground service doesn't stop the CPU
  sleeping with the screen off; a 24-hour ceiling as a safety net). Both types get six hours a day on Android
  15+; `onTimeout` ends the run with its text kept (`FILE_TIME_LIMIT`).
  `FileServiceControl` makes the start and stop decisions: every start goes
  foreground (Android requires it) but holds the wake lock only if a run is
  going, so a start that arrives after its run already ended leaves at
  once. It watches the run only while it serves one: once it has left (a
  refused foreground start, the time limit, the run's end) a late progress
  update can't post the ongoing notification again (#218). The notification shows the progress and a Cancel action, and on
  the lock screen a version without the file's name. The notification
  permission is asked for once (#232, Max 2026-12-19), on Android 13+, when
  a file run starts (the picker or a share): `NotificationAsk.shouldAsk`
  says whether to, `FileTranscription.askNotifications` tells the Dictate
  screens, and the first to `notificationsAsked()` shows Android's dialog
  over the running file (the run doesn't wait for it) and spends the one
  chance (`NotificationAsk.asked`), whatever the answer. A permission
  already granted at that run spends it too, so a later revoke isn't asked
  about; a process that dies before the dialog shows keeps it. Never for
  downloads or other background work (`NotificationAskTest` pins the call
  sites). With no,
  Android hides the notification and the service runs regardless; the
  Dictate card shows the progress and Cancel. A share (Max 2026-12-19, #232:
  no confirm step, but progress and Cancel on screen) starts at once and
  lands on Dictate, where that card is the first thing under the
  transcript's actions (`FileRunUiTest` pins its bar and Cancel). Cancel (card or
  notification) cancels the session, which stops a decode in progress
  (#49) and gives the engine back.

## Stage 2 (tracked as issues, not scheduled)

- Choose the stage-2 engines from the developer-engine benchmarks on the
  Pixel 8a (#13 added the candidates and the A/B benchmark screen).
  Accuracy is measured off-device (#14): `tools/asr-bench` runs every
  catalog engine on public test sets with the app's files, configs, VAD and
  session logic; results in `docs/benchmarks/2026-09-host-wer.md`
  (Japanese, Chinese and Korean by CER, with SenseVoice-Small, in
  `2026-09-cjk-sensevoice.md`, #29). The phone pass then only has to judge
  latency and feel.
- Evaluate newer small models for engines and cleanup: LFM 2.5 (the 2.6B is
  "weirdly good" per Max) and MiniCPM. Every model gets a `model-ethics-review`
  first.
- Opt-in on-device LLM cleanup, Wispr-style.
- Model hosting on our own release assets (a public action; needs Max).
