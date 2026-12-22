#!/usr/bin/env bash
# The throwaway emulator the store shots are taken on. Runs on the machine with KVM and the
# Android SDK; run.sh pipes it over ssh:  ssh <host> 'bash -s start' < emulator.sh
#
#   start   write the AVD (Pixel 6 size, Android 15, 4 GB), boot it headless and wiped, print the serial
#   stop    shut it down and delete the AVD and the null sink
#
# Its microphone and speaker are a PulseAudio null sink made here, so it never hears or plays
# anything in the room. (The app's speech comes from the debug build's ClipMic, not from audio.)
# Needs the SDK's emulator, platform-tools and system-images;android-35;default;x86_64.
set -euo pipefail
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
avd=${EMU_AVD:-stt-store-shots}
port=${EMU_PORT:-5594}
cpus=${EMU_CPUS:-}          # taskset list; empty = every core
serial=emulator-$port
adb=$sdk/platform-tools/adb
avd_home=${ANDROID_AVD_HOME:-$HOME/.android/avd}
image=system-images/android-35/default/x86_64
sink=stt_store_shots
log=${TMPDIR:-/tmp}/$avd.log
export XDG_RUNTIME_DIR=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}

pids() { pgrep -f -- "-avd $avd -port $port" || true; }
sink_module() { pactl list short modules | awk -v s="sink_name=$sink" '$0 ~ s {print $1}'; }

start() {
    [[ -z $(pids) ]] || { echo "$serial is already running: stop it first" >&2; exit 1; }
    [[ -f $sdk/$image/system.img ]] || { echo "missing $sdk/$image" >&2; exit 1; }
    mkdir -p "$avd_home/$avd.avd"
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$avd_home/$avd.avd" > "$avd_home/$avd.ini"
    # 4 GB of RAM decides which engine setup recommends (shot 05).
    cat > "$avd_home/$avd.avd/config.ini" <<EOF
avd.ini.encoding=UTF-8
AvdId=$avd
PlayStore.enabled=false
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.ramSize=4096
disk.dataPartition.size=8G
image.sysdir.1=$image/
tag.id=default
hw.device.manufacturer=Google
hw.device.name=pixel_6
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.keyboard=no
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
hw.audioInput=yes
hw.camera.back=none
hw.camera.front=none
fastboot.forceColdBoot=yes
EOF
    [[ -n $(sink_module) ]] || pactl load-module module-null-sink "sink_name=$sink" \
        "sink_properties=node.dont-reconnect=true" >/dev/null
    local pin=(); [[ -n $cpus ]] && pin=(taskset -c "$cpus")
    ANDROID_SDK_ROOT=$sdk ANDROID_AVD_HOME=$avd_home PULSE_SOURCE=$sink.monitor PULSE_SINK=$sink \
        setsid nohup choom -n 500 -- "${pin[@]}" nice -n 19 "$sdk/emulator/emulator" \
        -avd "$avd" -port "$port" -no-window -no-boot-anim -no-snapshot -wipe-data \
        -crash-report-mode never -gpu swiftshader_indirect > "$log" 2>&1 < /dev/null &
    timeout 200 "$adb" -s "$serial" wait-for-device
    local up=
    for _ in $(seq 100); do
        up=$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') || true
        [[ $up == 1 ]] && break
        sleep 2
    done
    [[ $up == 1 ]] || { echo "boot timed out; log: $log" >&2; exit 1; }
    "$adb" -s "$serial" shell 'settings put global window_animation_scale 0;
        settings put global transition_animation_scale 0; settings put global animator_duration_scale 0;
        svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' >/dev/null 2>&1 || true
    echo "$serial"
}

stop() {
    [[ -z $(pids) ]] || "$adb" -s "$serial" emu kill >/dev/null 2>&1 || true
    for _ in $(seq 30); do [[ -z $(pids) ]] && break; sleep 1; done
    local left; left=$(pids); [[ -z $left ]] || kill $left
    rm -rf "$avd_home/$avd.avd" "$avd_home/$avd.ini" "$log"
    local m; m=$(sink_module); [[ -z $m ]] || pactl unload-module "$m"
    echo "stopped and deleted $avd"
}

case ${1:-} in
    start) start ;;
    stop) stop ;;
    *) echo "usage: emulator.sh start|stop" >&2; exit 2 ;;
esac
