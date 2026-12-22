# Store screenshots

One command makes the seven phone screenshots and the feature graphic for the store listing:
it boots a throwaway Android emulator, installs a debug build, walks through the app, captures each
screen, and frames it with its caption and the 3D jar on the orange panorama. The style is the one the
listing already has; `test_store_screenshots.py` checks that against the shipped images.

Nothing here writes to `fastlane/`. Compare `out/framed/` with the shipped images first, get the
maintainer's yes, then copy the files into `fastlane/metadata/android/en-US/images/`.

## Run it

```bash
./gradlew :app:assembleFdroidDebug -PabiFilters=x86_64
tools/release/store-screenshots/run.sh emulator --apk app/build/outputs/apk/fdroid/debug/app-fdroid-x86_64-debug.apk
```

About six minutes. It downloads the engine that setup recommends (420 MB) inside the emulator, as a
new user would, and the two keyboards that shot 02 lists from F-Droid.

- Redo some shots: `run.sh emulator --apk … --only 03 06` (ids or file names; the captures are taken
  again on a fresh emulator, the rest of `out/` stays).
- Change a caption or a jar placement: edit `shots.json`, then `run.sh frame` (no emulator).
- Retry 01 or 03 quickly: `--keep-emulator`, then `capture.py --no-setup --only keyboard popup` with
  the other options `run.sh` passes, then `run.sh frame` and `run.sh emulator-stop`.

To run the emulator on another machine, set `STORE_SHOTS_HOST` to its ssh name; `STORE_SHOTS_CPUS`
and `STORE_SHOTS_BUSY` limit it there (see the top of `run.sh`).

## Needs

- Here: Python 3.11+ with Pillow and numpy, `rsync`, and a headless Chromium (Playwright's is found by
  itself; otherwise set `CHROME`). The `third_party/marmalade-ui-android` submodule, for its Manrope font.
- Where the emulator runs: KVM, PulseAudio or PipeWire (`pactl`), and the Android SDK in
  `~/Android/Sdk` with `emulator`, `platform-tools` and `system-images;android-35;default;x86_64`.

The emulator's microphone and speaker are a null sink that `emulator.sh` makes and removes, so it never
hears or plays anything in the room. The speech in 01 and 03 is `audio/*.wav`, given to the app by the
debug build's `ClipMic`; the engine really transcribes it.

## The shots

| | Screen | How it's captured |
|---|---|---|
| 01 keyboard | the voice keyboard over Messaging | larger text, a message from a made-up number, `audio/keyboard.wav` |
| 02 keyboards | setup, step 5 | HeliBoard (in use), the AOSP keyboard and FlorisBoard are on |
| 03 popup | the speak-now popup over Messaging, dark | `audio/popup.wav` |
| 04 end-of-speech | Settings, End of speech | scrolled to that section |
| 05 engines | setup, step 3 | 4 GB of memory and a Pixel 8a's speed, which decide the recommendation |
| 06 languages | Settings, Recognition language | |
| 07 private | setup, step 1 | |

For 01 and 03 the end of speech is set to an end word, so the session stays open for the picture; the
screens look the same as with the default.

## Files

| File | What it is |
|---|---|
| `run.sh` | The one command. |
| `shots.json` | Per shot: file name, capture, theme, caption, card side, jar face and place. The captions are signed off; don't change one without the maintainer's yes. |
| `demo.json` | The words spoken and the messages shown. Keep them impersonal. |
| `emulator.sh` | Starts and deletes the emulator. |
| `capture.py`, `device.py` | Drive the app through adb, finding controls by their English labels. When a label changes, the run stops with `not on screen after …` and the labels it saw. |
| `frame.py` | The framing and the feature graphic (HTML drawn by Chromium, saved as RGB PNG). |
| `keyboards.json`, `fetch_keyboards.py` | The keyboards' versions and sha256. |
| `audio/` | The speech clips and `make_clips.py`, which makes them. |
| `jar/` | The jar pictures. |

## The jar

`jar/<face>-<L|R>.png` (800x960, transparent) are renders of Marmalade's 3D mascot, whose model is kept
in the project's design repository; `jar/shots.py` is the script that renders them there with Blender
(`blender -b --factory-startup --python src/shots.py -- blink:L`, then halve the size). `L` faces the
viewer's right, `R` the left. The `focused` face comes with its pencil (shot 03).

`jar/headphones.png` is the feature graphic's jar, with headphones, a notepad and a pencil. The 3D source
of those props is lost, so `jar/cut_headphones.py` cut it out of the shipped graphic. It exists at that
one size: a bigger or turned version would need the props modelled again.

## Licences

The jar and the scripts are the project's own. Fredoka and Manrope are OFL-1.1. The clips are synthetic
speech, made without GPL tools (`NOTICE.md`). The keyboards are only installed on the emulator; nothing
of theirs is in the repository.
