#!/usr/bin/env bash
# One command for the store screenshots: boot a throwaway emulator, install the build, capture every
# screen, frame each with its caption and jar, and make the feature graphic. README.md has the details.
#
#   run.sh emulator --apk app/build/outputs/apk/fdroid/debug/app-fdroid-debug.apk
#   run.sh emulator --apk … --only 03 04    # redo some shots (ids or file names)
#   run.sh frame                            # re-frame out/raw only (captions, jar poses, feature graphic)
#   run.sh emulator-stop                    # after --keep-emulator
#
# Options:  --apk PATH        the x86_64 fdroid debug build to shoot
#           --only ID...      shot ids or file names from shots.json
#           --out DIR         default: out/ beside this script (raw/ and framed/ under it)
#           --keep-emulator   leave the emulator running, to redo captures with capture.py --no-setup
#
# Environment:  STORE_SHOTS_HOST   ssh name of the machine the emulator runs on (default: this one)
#               STORE_SHOTS_CPUS   cores for the emulator, as a taskset list (default: all)
#               STORE_SHOTS_BUSY   command on that machine, checked before each step: exit 1 = free,
#                                  anything else stops the run
#               STORE_SHOTS_CACHE  downloaded keyboards (default ~/.cache/marmalade-stt-store-shots)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
target=${1:?usage: run.sh emulator|frame|emulator-stop [options]}; shift
apk="" only=() keep=0 out=$here/out
while (($#)); do
    case $1 in
        --apk) apk=$(realpath "$2"); shift 2 ;;
        --out) out=$2; shift 2 ;;
        --keep-emulator) keep=1; shift ;;
        --only) shift; while (($#)) && [[ $1 != --* ]]; do only+=("$1"); shift; done ;;
        *) echo "unknown option $1" >&2; exit 2 ;;
    esac
done
host=${STORE_SHOTS_HOST:-} busy=${STORE_SHOTS_BUSY:-}
cache=${STORE_SHOTS_CACHE:-$HOME/.cache/marmalade-stt-store-shots}
files=.cache/stt-store-shots-run        # this run's copies, under the emulator machine's home
port=5594
on_host() { if [[ -n $host ]]; then ssh "$host" "$1"; else (cd ~ && bash -c "$1"); fi; }
emu() { on_host "EMU_PORT=$port EMU_CPUS=${STORE_SHOTS_CPUS:-} bash -s $1" < "$here/emulator.sh"; }
emu_delete() { emu stop || true; on_host "rm -rf $files" || true; }

case $target in
emulator-stop) emu_delete; exit 0 ;;
frame) ;;
emulator)
    [[ -f $apk ]] || { echo "--apk PATH is needed" >&2; exit 2; }
    captures=$(python3 "$here/frame.py" --captures ${only[@]+--only "${only[@]}"})
    if [[ -n $busy ]]; then
        rc=0; on_host "$busy" || rc=$?
        ((rc == 1)) || { echo "the emulator's machine is busy ($rc); try later" >&2; exit 1; }
    fi
    python3 "$here/fetch_keyboards.py" "$cache"
    trap 'if ((keep)); then echo "emulator-$port left running; stop it with: run.sh emulator-stop"; else emu_delete; fi' EXIT
    on_host "rm -rf $files; mkdir -p $files"
    keyboards=$(python3 -c 'import json,sys; print(*(a["file"] for a in json.load(open(sys.argv[1]))["apks"]))' "$here/keyboards.json")
    dest=$HOME/$files; [[ -z $host ]] || dest=$host:$files
    # shellcheck disable=SC2086
    rsync -a "$here"/audio/*.wav $(printf "$cache/%s " $keyboards) "$dest/"
    rsync -a "$apk" "$dest/app.apk"
    emu start
    adb='$HOME/Android/Sdk/platform-tools/adb' remote_files=$files       # expanded by the other machine's shell
    [[ -n $host ]] || { adb=${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb; remote_files=$HOME/$files; }
    # shellcheck disable=SC2086
    python3 "$here/capture.py" --serial "emulator-$port" ${host:+--ssh "$host"} --adb "$adb" \
        --files "$remote_files" --out "$out/raw" --only $captures ${busy:+--busy "$busy"}
    ;;
*) echo "unknown target $target" >&2; exit 2 ;;
esac

python3 "$here/frame.py" --raw "$out/raw" --out "$out/framed" ${only[@]+--only "${only[@]}"}
echo "framed: $out/framed"
