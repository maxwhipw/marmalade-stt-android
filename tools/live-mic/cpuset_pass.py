#!/usr/bin/env python3
"""#191: which cpuset each entry point's session runs in, and whether voice isolation keeps up there.

Silent trials through the debug ClipMic (the clip is the mic; the real mic opens and its samples are dropped),
with DF3 and x7 on through DebugKnobs (--knobs to change them). For each trial: the process's cpuset and cgroups, every thread's cpuset
(the x7 warm-up thread by name), the process's scheduling group and state from ActivityManager, and the screen
state, sampled three times during the session; then the session's own line
`Voice isolation: locked=… switchMs=… load=… stopped=…`. One JSON line per trial to --out, the logcat beside it.

    ANDROID_SERIAL=<phone> PKG=app.marmalade.stt.<suffix> cpuset_pass.py --entry ime-app --clips c00.wav,c01.wav \
        --n 10 --out run.jsonl

Entry points:
  dictate   the app's Dictate tab (the app in front)
  ime-own   our voice keyboard over the debug SpeechTestActivity's field (our own app in front, as #91 measured)
  ime-app   our voice keyboard over another app's field (the recognizer probe's `editor`): what FUTO Keyboard's mic
            key does with "Disable built-in voice input" on (it switches to the voice IME), and what most keyboards'
            mic keys do
  futo-key  FUTO Keyboard's own mic key over the probe's field, with FUTO's "Disable built-in voice input" on and our IME
            the only enabled voice IME (set those up by hand first, and restore them after): ime-app by the real route
  svc-app   our RecognitionService called by another app in front (the recognizer probe's `listen`, target ours)

Needs: the clips in the app's files/test-audio/, x7 in files/x7/, DF3 at files/df3_stream.onnx, an engine selected
with Keep ready on, a stored speed factor (SpeedBenchmarkService `probe --ez store true`), our IME enabled, the probe
installed with RECORD_AUDIO. However it ends, the clip is removed and the keyboard it found is set again.
Tap positions are for a 1080x2400 screen (env DICT_MIC, DICT_CLEAR, DONE_XY, FIELD_XY to change); FUTO_MIC_XY (FUTO Keyboard's mic key, for futo-key) has no default.
"""
import argparse, json, os, re, signal, subprocess, sys, time

SERIAL = os.environ["ANDROID_SERIAL"]
PKG = os.environ["PKG"]
PROBE = "app.marmalade.stt.probe"
IME = f"{PKG}/app.marmalade.stt.ime.VoiceInputService"
KEYBOARD = os.environ.get("KEYBOARD", "org.futo.inputmethod.latin/.LatinIME")  # the keyboard each trial starts from
SVC = f"{PKG}/app.marmalade.stt.debug.SpeedBenchmarkService"
XY = {k: os.environ.get(k, v).replace(",", " ") for k, v in
      {"DICT_MIC": "540,1830", "DICT_CLEAR": "187,881", "DONE_XY": "974,2106", "FIELD_XY": "540,605",
       "FUTO_MIC_XY": "0,0"}.items()}
KNOBS = "noiseReduction=df3_stream.onnx,voiceIsolation=x7"
ISO = re.compile(r"Voice isolation: locked=(\S+) switchMs=(\S+) load=(\S+) stopped=(.+?) hops=(\d+)")
SAMPLE = r"""pid=$(pidof {pkg}); echo "pid $pid"; echo "cpuset $(cat /proc/$pid/cpuset)";
echo "cgroup $(tr '\n' ' ' < /proc/$pid/cgroup)";
for t in /proc/$pid/task/*; do echo "task $(cat $t/comm)|$(cat $t/cpuset)|$(grep Cpus_allowed_list $t/status | cut -f2)"; done | sort | uniq -c;
dumpsys activity processes {pkg} | grep -E 'mCurSchedGroup|curProcState' | head -2;
dumpsys power | grep -m1 -E 'mWakefulness='"""


def adb(*args, t=30):
    r = subprocess.run(["timeout", str(t), "adb", "-s", SERIAL, *args], capture_output=True, text=True,
                       stdin=subprocess.DEVNULL)
    return r.stdout


def sh(cmd, t=30):
    return adb("shell", cmd, t=t)


class Log:
    def __init__(self, path):
        adb("logcat", "-c")
        self.f = open(path, "a")  # appended: one file across invocations
        self.r = open(path)
        self.r.seek(0, 2)  # this invocation reads only what it adds
        self.p = subprocess.Popen(
            ["timeout", "3600", "adb", "-s", SERIAL, "logcat", "-v", "epoch", "-s", "SttTiming:*", "StreamingSession:*",
             "MicCapture:I", "VoiceIsolation:*", "NoiseReduction:*", "SharedModel:*", "VoiceInputService:*",
             "RecognizerProbe:I", "SpeedBench:I", "AndroidRuntime:E"],
            stdout=self.f, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL)
        self.lines = []

    def mark(self):
        self.lines += [l.rstrip("\n") for l in self.r.readlines()]
        return len(self.lines)

    def wait(self, since, pattern, timeout):
        rx, end = re.compile(pattern), time.time() + timeout
        while time.time() < end:
            self.mark()
            for line in self.lines[since:]:
                if rx.search(line):
                    return line
            time.sleep(0.1)
        return None

    def close(self):
        self.p.terminate()
        self.f.close()


def sample():
    out = sh(SAMPLE.format(pkg=PKG).replace("\n", " "), t=20)
    s = {"tasks": {}}
    for line in out.splitlines():
        line = line.strip()
        if line.startswith("cpuset "):
            s["cpuset"] = line[7:]
        elif line.startswith("cgroup "):
            s["cgroup"] = line[7:].strip()
        elif "task " in line:
            n, rest = line.split(" task ", 1)
            comm, cs, allowed = rest.rsplit("|", 2)
            key = f"{cs} {allowed}"
            s["tasks"][key] = s["tasks"].get(key, 0) + int(n)
            if comm.startswith("VoiceIsolation"):
                s["warmup"] = key
        elif "mCurSchedGroup" in line:
            s["schedGroup"] = re.search(r"mCurSchedGroup=(\d+)", line).group(1)
        elif "curProcState" in line:
            s["procState"] = re.search(r"curProcState=(\d+)", line).group(1)
        elif "mWakefulness=" in line:
            s["screen"] = line.split("=", 1)[1]
    s["t"] = time.time()
    return s


WATCH = r"""pid=$(pidof {pkg}); i=0; while [ $i -lt 60 ]; do
for f in $(grep -l VoiceIsolation /proc/$pid/task/*/comm 2>/dev/null); do t=${{f%/comm}};
echo "warm $(cat $t/comm)|$(cat $t/cpuset)|$(grep Cpus_allowed_list $t/status | cut -f2)"; exit; done;
sleep 0.1; i=$((i+1)); done"""


def watch_warmup():
    """Polls for the warm-up thread (it lives from the lock to the switch, 1-2 s) for 6 s: its cpuset, once."""
    return subprocess.Popen(["timeout", "15", "adb", "-s", SERIAL, "shell", WATCH.format(pkg=PKG).replace("\n", " ")],
                            stdout=subprocess.PIPE, text=True, stdin=subprocess.DEVNULL)


def clip_seconds(clip):
    out = sh(f"run-as {PKG} stat -c %s files/test-audio/{clip}")
    return (int(out.strip()) - 44) / 32000


def start(entry, clip_s):
    if entry == "dictate":
        sh(f"am start --activity-clear-top -n {PKG}/app.marmalade.stt.MainActivity")  # SpeechTestActivity shares its task
        time.sleep(1.5)
        sh(f"input tap {XY['DICT_MIC']}")
    elif entry == "futo-key":
        sh(f"ime set {KEYBOARD}")
        sh(f"am start -S -n {PROBE}/.ProbeActivity --es scenario editor")
        time.sleep(2.5)
        sh(f"input tap {XY['FUTO_MIC_XY']}")
    elif entry in ("ime-own", "ime-app"):
        sh(f"ime set {KEYBOARD}")
        if entry == "ime-own":
            sh(f"am start -n {PKG}/app.marmalade.stt.debug.SpeechTestActivity")
            time.sleep(2)
            sh(f"input tap {XY['FIELD_XY']}")
        else:
            sh(f"am start -S -n {PROBE}/.ProbeActivity --es scenario editor")
            time.sleep(2)
        time.sleep(1)
        sh(f"ime set {IME}")
    elif entry == "svc-app":
        stop = int((0.3 + clip_s + 8) * 1000)  # a fallback: Smart Turn normally ends it
        sh(f"am start -S -n {PROBE}/.ProbeActivity --es scenario listen --es target ours --es pkg {PKG} "
           f"--ei stopAfterMs {stop}")


def finish(entry):
    if entry == "dictate":
        sh(f"input tap {XY['DICT_MIC']}")
    elif entry.startswith("ime") or entry == "futo-key":
        sh(f"input tap {XY['DONE_XY']}")


def tidy(entry):
    if entry == "dictate":
        sh(f"input tap {XY['DICT_CLEAR']}")
    elif entry.startswith("ime") or entry == "futo-key":
        if IME in sh("settings get secure default_input_method"):
            sh(f"ime set {KEYBOARD}")
    if entry in ("ime-app", "futo-key", "svc-app"):
        sh("input keyevent KEYCODE_HOME")


def trial(log, entry, clip, isolating=True, watch=False):
    sh("input keyevent KEYCODE_WAKEUP")
    sh(f"run-as {PKG} sh -c 'mkdir -p files/debug-mic && cp files/test-audio/{clip} files/debug-mic/clip.wav'")
    clip_s = clip_seconds(clip)
    m = log.mark()
    start(entry, clip_s)
    rec = {"entry": entry, "clip": clip, "clip_s": round(clip_s, 2), "samples": []}
    opened = log.wait(m, r"clip mic open", 40)
    if not opened:
        rec["error"] = "no mic open"
    else:
        t0 = time.time()
        watcher = None
        for at in (2.0, 7.0, 12.0):  # before the lock, in the warm-up (lock to switch), after the switch
            if at > clip_s:
                break
            time.sleep(max(0, t0 + at - time.time()))
            s = sample()
            s["at"] = round(s.pop("t") - t0, 1)
            rec["samples"].append(s)
            if watch and watcher is None:  # the lock comes 4-7 s after the mic opens
                time.sleep(max(0, t0 + 4.0 - time.time()))
                watcher = watch_warmup()
        if watcher:
            out = watcher.communicate()[0].strip()
            rec["warmupThread"] = out.split(" ", 1)[1] if out.startswith("warm ") else None
        log.wait(m, r"clip speech end", clip_s + 30)
        if entry != "svc-app":
            time.sleep(2.5 if entry == "dictate" else 1.5)
            finish(entry)
        line = log.wait(m, r"Voice isolation: locked=", 40) if isolating else None
        if line:
            g = ISO.search(line)
            rec.update(locked=g[1], switchMs=g[2], load=float(g[3]), stopped=g[4], hops=int(g[5]))
        elif isolating:
            rec["error"] = "no isolation line"
        else:
            log.wait(m, r"listen apps|listen keyboard|listen dictate", 40)
        timing = log.wait(m, r"SttTiming: listen ", 5)  # the surface's timing line: when the result came
        if timing:
            rec["listen"] = timing.split("SttTiming: ", 1)[1]
        stop_line = log.wait(m, r"Voice isolation stopped", 0.5)
        if stop_line:
            rec["stopLine"] = stop_line.split(": ", 1)[-1]
        if entry == "svc-app":  # the caller's result (#193: scored against the clip's reference)
            res = log.wait(m, r"RecognizerProbe.*onResults", 10)
            got = res and re.search(r"results_recognition=\[(.*?)\](?:,|\})", res)
            rec["hyp"] = got[1] if got else None
        prio = [l.split("#193 ", 1)[1] for l in log.lines[m:] if "#193 " in l and "priority" in l]
        if prio:
            rec["priority"] = prio  # #193's test patch: the threads' priority before -> after
    time.sleep(1)
    tidy(entry)
    sh(f"run-as {PKG} rm -f files/debug-mic/clip.wav")
    return rec


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--entry", required=True, choices=["dictate", "ime-own", "ime-app", "futo-key", "svc-app"])
    ap.add_argument("--clips", required=True)
    ap.add_argument("--n", type=int, default=10)
    ap.add_argument("--out", required=True)
    ap.add_argument("--gap", type=float, default=4.0)
    ap.add_argument("--knobs", default=KNOBS, help="DebugKnobs for the trials (default: DF3 + x7)")
    ap.add_argument("--alt-knobs", help="#193: knob sets separated by ';', applied in turn per session (A/B alternating); "
                    "overrides --knobs")
    ap.add_argument("--watch-warmup", action="store_true", help="also poll 4-10 s in for the warm-up thread's cpuset")
    a = ap.parse_args()
    clips = a.clips.split(",")
    arms = a.alt_knobs.split(";") if a.alt_knobs else [a.knobs]
    log = Log(a.out + ".logcat")

    def use(knobs):
        m = log.mark()
        sh(f"am start-foreground-service -n {SVC} --es cmd use --es knobs {knobs} --ez release false")
        if not log.wait(m, r"use: engine", 30):
            raise SystemExit("knobs not applied")

    keyboard = sh("settings get secure default_input_method").strip()
    if not keyboard:
        raise SystemExit("can't read the phone's keyboard")
    for s in (signal.SIGTERM, signal.SIGHUP):  # `timeout`, a closed terminal: run the finally below too
        signal.signal(s, lambda n, _: sys.exit(128 + n))
    try:
        use(arms[0])
        with open(a.out, "a") as out:
            for i in range(a.n):
                knobs = arms[(i + i // len(arms)) % len(arms)]  # paired by clip, the order alternating
                if len(arms) > 1:
                    use(knobs)
                rec = trial(log, a.entry, clips[(i // len(arms)) % len(clips)], "voiceIsolation" in knobs, a.watch_warmup)
                rec["i"] = i
                rec["knobs"] = knobs
                out.write(json.dumps(rec) + "\n")
                out.flush()
                s = rec["samples"][1] if len(rec["samples"]) > 1 else (rec["samples"] or [{}])[0]
                print(f"{a.entry} {i} {rec['clip']}: cpuset={s.get('cpuset')} sched={s.get('schedGroup')} "
                      f"proc={s.get('procState')} screen={s.get('screen')} warmup={s.get('warmup')} "
                      f"locked={rec.get('locked')} switch={rec.get('switchMs')} load={rec.get('load')} "
                      f"stopped={rec.get('stopped')} {rec.get('warmupThread', '')} {rec.get('error', '')} "
                      f"{rec.get('priority', '')} {rec.get('stopLine', '')}", flush=True)
                time.sleep(a.gap)
    finally:
        sh(f"run-as {PKG} rm -f files/debug-mic/clip.wav")
        sh(f"ime set {keyboard}")
        log.close()


if __name__ == "__main__":
    main()
