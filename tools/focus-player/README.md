# Focus player (#174)

A tiny third-party media player (`app.marmalade.stt.focusplayer`) for
checking whether Marmalade STT pauses other apps' media (#134). It runs as a
`mediaPlayback` foreground service, like a music app in the background,
plays a looping two-tone chord on the media stream while holding
`AUDIOFOCUS_GAIN`, pauses on any focus loss and plays again on a gain. Every
step is logged under the logcat tag `FocusPlayer`, with milliseconds since
the service started. It targets SDK 36, so on Android 16 its own focus
request goes through the same `TAKE_AUDIO_FOCUS` check as ours.

No Gradle: `build.sh` makes the APK in seconds with javac, d8, aapt2 and the
debug keystore.

```sh
tools/focus-player/build.sh /tmp/focus-player.apk
adb install -r /tmp/focus-player.apk
adb shell am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService
adb logcat -s FocusPlayer:I
# ... start a listening session, then read the focus stack:
adb shell dumpsys audio | sed -n '/Audio Focus stack entries/,/^$/p'
adb shell am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService --es cmd stop
```

Two variants for the paused-media checks (#224):

```sh
# plays without asking for focus, like a game
adb shell am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService --ez focus false
# pauses as a user would but keeps its focus (as Media3 players do); a later
# gain still plays again: the naive handling that would start paused media
adb shell am start-foreground-service -n app.marmalade.stt.focusplayer/.PlayerService --es cmd pause
```

A session that takes focus shows `focus change -2 (LOSS_TRANSIENT)` and
`paused`, then `focus change 1 (GAIN)` and `playing` when it ends. On an
emulator nothing is heard (no speaker); `isMusicActive` still turns true.
