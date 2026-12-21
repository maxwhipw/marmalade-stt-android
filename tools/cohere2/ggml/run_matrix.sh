#!/bin/bash
# Timing matrix for cohere2_bench on a shared bench machine.
#
# usage: run_matrix.sh BUILD_DIR VARIANT CLIPS.tsv OUT_DIR "QUANTS" "THREADS" [extra bench args]
#   e.g. run_matrix.sh build-native cohere-transcribe-2.0 clips-2b.tsv runs/native "Q8_0 Q4_K_M" "1 4 8"
#
# Env: GGUF_DIR (the GGUFs), LOCK_DIR (cpu.lock and bigmem.lock, shared with other jobs on the machine).
# Each run takes cpu.lock exclusively, then waits until no game is running, no Gradle build is
# running and the 1-minute load is under 8 before it starts. Threads are pinned to the first N
# logical CPUs (1 -> cpu 0, 4 -> 0-3, 8 -> 0-7), at nice 19. GNU time records the peak RSS.
set -u
BUILD=$1 VARIANT=$2 CLIPS=$3 OUT=$4 QUANTS=$5 THREADS=$6
shift 6
: "${GGUF_DIR:?}" "${LOCK_DIR:?}"
mkdir -p "$OUT"

quiet_machine() {
    "$HOME/.local/bin/game-running" >/dev/null 2>&1
    [ $? -eq 1 ] || return 1                                   # 0 or an error: a game may be running
    pgrep -af "[g]radle-wrapper.jar|[G]radleWrapperMain" >/dev/null && return 1
    awk '{ exit !($1 < 8) }' /proc/loadavg || return 1
    [ "$(free -g | awk '/^Mem:/ { print $7 }')" -ge 20 ] || return 1
}
export -f quiet_machine

for q in $QUANTS; do
    for t in $THREADS; do
        case $t in 1) cpus=0 ;; *) cpus=0-$((t - 1)) ;; esac
        tag="$VARIANT-$q-t$t"
        [ -s "$OUT/$tag.jsonl" ] && grep -q '"summary"' "$OUT/$tag.jsonl" && continue   # done before
        model=$GGUF_DIR/$VARIANT-$q.gguf
        big=()   # weights over 3 GB (the 2B F16 peaks well above its file size): also take the big-memory lock
        [ "$(stat -c %s "$model")" -gt 3000000000 ] && big=(flock -o "$LOCK_DIR/bigmem.lock")
        "${big[@]}" flock -o -x "$LOCK_DIR/cpu.lock" bash -c '
            until quiet_machine; do sleep 30; done
            exec /usr/bin/time -v -o "$1.time" taskset -c "$2" nice -n 19 choom -n 500 -- \
                "$3/bin/cohere2_bench" "$4" "$5" "$6" "${@:7}" > "$1.jsonl" 2> "$1.err"
        ' _ "$OUT/$tag" "$cpus" "$BUILD" "$model" "$CLIPS" "$t" "$@"
        echo "$tag exit $? $(grep -o '"rtf": [0-9.]*' "$OUT/$tag.jsonl") $(grep 'Maximum resident' "$OUT/$tag.time")"
    done
done
