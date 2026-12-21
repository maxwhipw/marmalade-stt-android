# Mic probe (#162)

A tiny standalone app (`app.marmalade.stt.micprobe`) that opens the
microphone in a matrix of configurations and logs, per configuration, one
tab-separated line under the logcat tag `MicProbe`. Built for #162 (GitHub
#21: a built-in mic that delivers silence to Marmalade STT only, while other
apps record fine).

**Levels only.** Samples are summed and dropped as they are read. Nothing is
kept, written, decoded or sent. MediaRecorder cells encode into a pipe that
is drained and discarded; only `getMaxAmplitude()` is read.

Each line has: the API (`AR` = `AudioRecord` constructor, as the app opens
the mic; `ARB` = `AudioRecord.Builder`; `ARC` = the Builder with
`setContext`, as the RecognitionService opens it; `MR` = `MediaRecorder`),
the source (`MediaRecorder.AudioSource` number: 0 DEFAULT, 1 MIC,
5 CAMCORDER, 6 VOICE_RECOGNITION, 7 VOICE_COMMUNICATION, 9 UNPROCESSED),
rate, channels, the effects asked for and how they attached (with the
implementor), whether recording started, the routed device (`id`, `type`;
15 = built-in mic), `isClientSilenced()`, the format the device side runs at
(`dev_fmt`: where Android resamples), the effects Android reports on the
recording, read return codes, and the levels: exact-zero fraction, longest
run of zeros, peak, RMS, RMS after the first 0.5 s, DC. Before the cells it
logs the phone, the platform NS/AGC/AEC effects it offers and the input
devices with their ids.

No Gradle: `build.sh` makes the APK in seconds with javac, d8, aapt2 and the
debug keystore.

```sh
tools/mic-probe/build.sh /tmp/mic-probe.apk
adb install -r /tmp/mic-probe.apk
adb shell pm grant app.marmalade.stt.micprobe android.permission.RECORD_AUDIO
adb logcat -v time -s MicProbe:I &        # start before the run: some logs rotate fast
adb shell am start -n app.marmalade.stt.micprobe/.Probe --es set full   # or quick, app
# ... wait for the line DONE (full: ~50 cells, about 2 min)
adb uninstall app.marmalade.stt.micprobe
```

Sets: `full` (every source × 16/48 kHz × mono/stereo without effects, each
effect alone and the app's chains on four base configurations, attribution,
MediaRecorder), `quick` (mono, no DEFAULT, no MediaRecorder), `app` (the
1.2.2 chain NS + AGC, main's NS + AGC + AEC, and no effects, all on
VOICE_RECOGNITION 16 kHz mono). `--ei ms 2000` sets the time per cell.

## Results (2026-12-19)

**Pixel 6a (Tensor G1, Android 14), live mic, quiet room:** all 50 cells
record. No read errors, `silenced=false`, all routed to the bottom built-in
mic (CAMCORDER to the back one). The only exact zeros are the first 80–180 ms
after the start; after that no read is all zeros. VOICE_RECOGNITION reads
−58 to −60 dBFS RMS, MIC about −52, UNPROCESSED and VOICE_COMMUNICATION about
−74. The device side always runs at 48 kHz (Android resamples to 16 kHz).
The phone offers Fortemedia NS and AEC, no AGC. NS, AEC and both together
change the VOICE_RECOGNITION level by under 2 dB.

**Emulator (x86_64, Android 15), mic fed from a host null sink:** without
`adb emu avd hostmicon` every cell is 100 % exact zeros. It is initialised,
recording, routed to the built-in mic and `silenced=false`, so Android's own
flags look healthy while the audio is digital silence. With a test tone every
cell reads the tone. The device side runs at the rate asked for (16 kHz for a
16 kHz request): Android's policy picks a device profile that matches the
request exactly before it falls back to resampling. The emulator offers no
NS, AGC or AEC.
