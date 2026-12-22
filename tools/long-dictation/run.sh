#!/bin/bash
# One long dictation through the debug app (#152); see README.md.
#   SERIAL=<adb serial> [PKG=app.marmalade.stt.debug] run.sh <surface> <engine> <clip.wav> <out dir> [knobs]
# surface: keyboard (Tap to stop into the debug SpeechTestActivity's field, Done after the clip),
#          keyboard-futo (the same into FUTO Keyboard's "Try typing here" field, another app's process),
#          service (the recognizer probe: a RecognitionService session segmented by complete silence).
# knobs: SpeedKnobs for the run, e.g. tuning=cpu-noarena (default: none).
# Writes log.txt (SttTiming lines), mem.txt (meminfo and CPU every ~10 s) and, for runs of 10 min,
# gfx-early.txt / gfx-late.txt (the app's frame stats over minutes 1-2 and 8-9.5; keyboard-futo
# also the editor's, gfx-editor-early.txt / gfx-editor-late.txt). <out dir> must be new or empty.
# However it ends (Ctrl-C and `timeout` included), it puts back the keyboard and the stay-awake setting
# it found, and removes the clip the debug app would go on using as its microphone.
set -uo pipefail
surface=$1; engine=$2; clip=$3; out=$4; knobs=${5:-none}
: "${SERIAL:?set SERIAL to the adb serial of the device}"
PKG=${PKG:-app.marmalade.stt.debug}
case $surface in keyboard|keyboard-futo|service) ;; *) echo "unknown surface $surface" >&2; exit 2 ;; esac
[ -z "$(ls -A "$out" 2>/dev/null)" ] || { echo "$out isn't empty: pass a new <out dir>" >&2; exit 2; }
A="adb -s $SERIAL"; P=$PKG; IME=$P/app.marmalade.stt.ime.VoiceInputService
mkdir -p "$out"
secs=$(( $(stat -c %s "$clip") / 32000 ))
prev_ime=$($A shell settings get secure default_input_method </dev/null | tr -d '\r')
prev_stay=$($A shell settings get global stay_on_while_plugged_in </dev/null | tr -d '\r')
[ -n "$prev_ime" ] && [ -n "$prev_stay" ] || { echo "can't read the phone's settings" >&2; exit 1; }
[ "$prev_stay" = null ] && prev_stay=0
lc=
restore() {
  trap '' INT TERM HUP
  [ -z "$lc" ] || kill "$lc" 2>/dev/null
  local T="timeout 20 $A shell"
  $T run-as $P rm -f files/debug-mic/clip.wav </dev/null
  $T rm -f /data/local/tmp/long-dictation.wav </dev/null
  $T ime set "$prev_ime" </dev/null >/dev/null
  $T settings put global stay_on_while_plugged_in "$prev_stay" </dev/null
  $T input keyevent HOME </dev/null
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP
$A shell input keyevent KEYCODE_WAKEUP </dev/null; $A shell svc power stayon true </dev/null
$A shell am force-stop $P </dev/null
$A shell am start-foreground-service -n $P/app.marmalade.stt.debug.SpeedBenchmarkService --es cmd use --es engine "$engine" \
  --es keyboardEnd TAP_STOP --ez keep false --es knobs "$knobs" </dev/null >/dev/null
sleep 6
$A push "$clip" /data/local/tmp/long-dictation.wav </dev/null >/dev/null
$A shell run-as $P sh -c "'mkdir -p files/debug-mic && cp /data/local/tmp/long-dictation.wav files/debug-mic/clip.wav'" </dev/null
$A shell rm /data/local/tmp/long-dictation.wav </dev/null
$A shell ime enable $IME </dev/null >/dev/null
$A logcat -c </dev/null
$A logcat -v epoch -s SttTiming:D RecognizerProbe:I SpeechEngineManager:I AndroidRuntime:E > "$out/log.txt" </dev/null 2>&1 &
lc=$!
t0=$(date +%s)
sample() {
  local now=$(( $(date +%s) - t0 )) p
  p=$($A shell pidof $P </dev/null | tr -d '\r')
  [ -z "$p" ] && { echo "=== t=$now label=$1 DEAD" >> "$out/mem.txt"; return; }
  {
    echo "=== t=$now label=$1 pid=$p"
    $A shell dumpsys meminfo "$p" </dev/null | grep -E "Native Heap|Dalvik Heap|TOTAL PSS"
    echo "cpu $($A shell cat /proc/$p/stat </dev/null | awk '{print $14+$15}') main $($A shell cat /proc/$p/task/$p/stat </dev/null | awk '{print $14+$15}')"
  } >> "$out/mem.txt"
}
sample idle0; sleep 5; sample idle1
case $surface in
  keyboard)
    $A shell ime set $IME </dev/null >/dev/null
    $A shell am start -n $P/app.marmalade.stt.debug.SpeechTestActivity </dev/null >/dev/null; sleep 3
    $A shell input tap 540 600 </dev/null ;;
  keyboard-futo)
    $A shell ime set org.futo.inputmethod.latin/.LatinIME </dev/null >/dev/null; sleep 1
    $A shell am start -n org.futo.inputmethod.latin/.uix.settings.SettingsActivity </dev/null >/dev/null 2>&1; sleep 3
    $A shell ime set $IME </dev/null >/dev/null
    $A shell input tap 168 2210 </dev/null ;;
  service)
    $A shell am start -n app.marmalade.stt.probe/.ProbeActivity --es scenario listen --es target ours --es pkg $P \
      --ez segmented true --es segmentedBy complete_silence --ei completeSilenceMs 8000 --ei stopAfterMs $(( (secs + 8) * 1000 )) </dev/null >/dev/null ;;
esac
# The app's frame stats; for keyboard-futo also the editor's (FUTO's popup editor runs in its own
# process, org.futo.inputmethod.latin:texteditpopup), as gfx-editor-*.txt.
gfx() {
  [ $secs -ge 570 ] || return 0
  local pkgs=$P; [ $surface = keyboard-futo ] && pkgs="$P org.futo.inputmethod.latin:texteditpopup"
  for k in $pkgs; do
    local name=gfx; [ $k = $P ] || name=gfx-editor
    if [ "$1" = reset ]; then $A shell dumpsys gfxinfo $k reset </dev/null >/dev/null; else $A shell dumpsys gfxinfo $k </dev/null > "$out/$name-$1.txt"; fi
  done
}
end=$(( secs + 12 )); step=0
while [ $(( $(date +%s) - t0 )) -lt $end ]; do
  sleep 10; sample run; e=$(( $(date +%s) - t0 ))
  $A shell input keyevent KEYCODE_WAKEUP </dev/null
  case $step in
    0) [ $e -ge 60 ] && { gfx reset; step=1; } ;;
    1) [ $e -ge 120 ] && { gfx early; step=2; } ;;
    2) [ $e -ge 480 ] && { gfx reset; step=3; } ;;
    3) [ $e -ge 570 ] && { gfx late; step=4; } ;;
  esac
done
# Done (1080x2400 layouts), then the Final or the session's end
[ $surface != service ] && $A shell input tap 975 2106 </dev/null
for i in $(seq 1 30); do sleep 5; grep -qE "keyboard delivered|onEndOfSegmentedSession|onError" "$out/log.txt" && break; done
sample end
for i in 1 2 3 4 5 6; do sleep 10; sample after; done
echo "done $surface $engine $(basename "$clip")"
