#!/usr/bin/env python3
"""#169 live-mic trials: a debug build's SpeechTestActivity "Listen: ours" (our RecognitionService,
the real mic, platform effects and DF3 per DebugKnobs) while TestAudioPlayerService plays a
pre-mixed clip (make_clips.py) through the phone's own speaker. One JSON line per trial to --out,
the session's logcat beside it. Needs the build's per-hop level log (C169Lvl) for the level columns.

    ANDROID_SERIAL=<phone> PKG=app.marmalade.stt.<suffix> LISTEN_XY=217,248 STOP_XY=904,248 \
      driver.py --clips-dir clips --clips a.wav,b.wav [--conds base,df3,nsoff,df3nsoff] --out run.jsonl \
      [--warm clean_x.wav] [--clipmic]

The clips must be in the app's files/test-audio/ and the DF3 model at files/df3_stream.onnx;
LISTEN_XY / STOP_XY are the activity's "Listen: ours" and "Stop" buttons (uiautomator bounds).
Conditions rotate per clip. If the session hasn't ended 3 s after the clip ends, Stop is tapped.

#188 adds the "x7" condition (voice isolation beside DF3: x7-longcall's enroll.onnx and chunk_int8.onnx in
files/x7/) and --clipmic: the clip plays as the mic itself (debug ClipMic, files/debug-mic/clip.wav) instead
of through the speaker, so no echo canceller or room is involved. Each trial records the session's voice
isolation summary line (lock time, load) when it ran one.

#189 adds the "x7e" condition (x7 + DF3 with the owner check: CAM++ at files/campplus.onnx) and --plan
(make_enrol_clips.py's plan.json): per owner, the setup reading goes in as the mic of the debug
VoiceEnrolmentPrototypeActivity's enrolment (ClipMic), then that owner's dictations run; the stored voice
is deleted at the end. Each trial's isolation record then carries the check's verdict (owner=match|other), from the
session's debug line beside the isolation line (Log.d: debug builds only).
"""
import argparse, json, os, re, signal, subprocess, sys, time

SERIAL = os.environ["ANDROID_SERIAL"]
PKG = os.environ["PKG"]
SVC = f"{PKG}/app.marmalade.stt.debug.SpeedBenchmarkService"
PLAYER = f"{PKG}/app.marmalade.stt.debug.TestAudioPlayerService"
ACT = f"{PKG}/app.marmalade.stt.debug.SpeechTestActivity"
CONDS = {  # name: knobs (since #169 step 3, DF3 always drops the platform NS: "df3" plays as "df3nsoff")
    "base": "platformAec=false",                                      # today: NS on, no DF3
    "df3": "noiseReduction=df3_stream.onnx,platformAec=false",        # DF3 + NS
    "nsoff": "platformNs=false,platformAec=false",                    # neither
    "df3nsoff": "noiseReduction=df3_stream.onnx,platformNs=false,platformAec=false",  # DF3 alone
    "x7": "noiseReduction=df3_stream.onnx,voiceIsolation=x7,platformAec=false",  # #188: x7 + DF3
    # #189: x7 + DF3 with the owner check; with no check model the stored print is never used (= "x7").
    "x7e": "noiseReduction=df3_stream.onnx,voiceIsolation=x7,speakerCheck=campplus.onnx,platformAec=false",
    # #193: x7 + DF3, made to stop at the guard's 2nd load window after the switch (4 s of isolated audio), as a
    # "too slow" stop would; needs service-path-test.patch in the build (without it this plays as "x7").
    "x7stop": "noiseReduction=df3_stream.onnx,voiceIsolation=x7,isolationStopWindow=2,platformAec=false",
}
ENROL_ACT = f"{PKG}/app.marmalade.stt.debug.VoiceEnrolmentPrototypeActivity"
CLIPMIC = False
LISTEN_XY = os.environ.get("LISTEN_XY", "0,0")
STOP_XY = os.environ.get("STOP_XY", "0,0")


def adb(*args, t=30, check=False):
    r = subprocess.run(["timeout", str(t), "adb", "-s", SERIAL, *args], capture_output=True, text=True,
                       stdin=subprocess.DEVNULL)
    if check and r.returncode:
        raise RuntimeError(f"adb {args}: {r.returncode} {r.stderr}")
    return r.stdout


class Log:
    """A live logcat (epoch times) into a file; wait() scans lines after a mark."""

    def __init__(self, path):
        self.path = path
        self.f = open(path, "w")
        adb("logcat", "-c")
        self.p = subprocess.Popen(
            ["timeout", "7200", "adb", "-s", SERIAL, "logcat", "-v", "epoch", "-s", "SpeechTest:I", "TestAudio:I",
             "SttTiming:*", "MicCapture:*", "C169Lvl:I", "SpeedBench:I", "NoiseReduction:*", "SttSession:*",
             "MarmaladeRecognition:*", "StreamingSession:D", "VoiceIsolation:*", "VoiceEnrolment:*",
             "SpeakerCheck:*", "AndroidRuntime:E"],
            stdout=self.f, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL)
        self.r = open(path)
        self.lines = []

    def pump(self):
        for line in self.r.readlines():
            self.lines.append(line.rstrip("\n"))

    def mark(self):
        self.pump()
        return len(self.lines)

    def wait(self, since, pattern, timeout):
        rx = re.compile(pattern)
        end = time.time() + timeout
        while time.time() < end:
            self.pump()
            for line in self.lines[since:]:
                if rx.search(line):
                    return line
            time.sleep(0.1)
        return None

    def close(self):
        self.p.terminate()
        self.f.close()


def stamp(line):
    return float(line.split()[0]) if line else None


def set_knobs(log, cond):
    m = log.mark()
    adb("shell", "am", "start-foreground-service", "-n", SVC, "--es", "cmd", "use", "--es", "knobs", CONDS[cond],
        "--ez", "release", "false")
    if not log.wait(m, r"SpeedBench.*use: engine", 30):
        raise RuntimeError("knobs not applied")


def trial(log, clip, cond, meta):
    set_knobs(log, cond)
    if CLIPMIC:
        adb("shell", f"run-as {PKG} sh -c 'mkdir -p files/debug-mic && cp files/test-audio/{clip} files/debug-mic/clip.wav'")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    if f"{PKG}/app.marmalade.stt.debug.SpeechTestActivity" not in adb("shell", "dumpsys activity activities | grep -m1 ResumedActivity"):
        adb("shell", "am", "start", "-n", ACT)
        time.sleep(2.5)
    m = log.mark()
    adb("shell", "input", "tap", *LISTEN_XY.split(","))
    ready = log.wait(m, r"onReadyForSpeech|onError", 40)
    if not ready or "onError" in ready:
        return {"clip": clip, "cond": cond, "error": f"no ready: {ready}"}
    effects = log.wait(m, r"Mic effects:", 2)
    time.sleep(0.3)
    m2 = log.mark()
    if CLIPMIC:
        # ClipMic starts with the session's mic, before onReadyForSpeech: its open line is already in.
        playing = log.wait(m, r"clip mic open", 2)
    else:
        adb("shell", "am", "start-foreground-service", "-n", PLAYER, "--es", "file", clip)
        playing = log.wait(m2, rf"TestAudio.*playing {re.escape(clip)}", 10)
    length = meta["len_s"]
    end = log.wait(m2, r"SpeechTest.*(onResults|onError)", length + 3)
    stopped = False
    if not end:
        stopped = True
        adb("shell", "input", "tap", *STOP_XY.split(","))
        end = log.wait(m2, r"SpeechTest.*(onResults|onError)", 15)
    eos = log.wait(m2, r"SpeechTest.*onEndOfSpeech", 0.1)
    if not CLIPMIC:
        log.wait(m2, rf"TestAudio.*done {re.escape(clip)}", max(0.0, length + 1.5 - (time.time() - stamp(playing)))
                 if playing else 0)
        adb("shell", "am", "stopservice", "-n", PLAYER)
    log.wait(m2, r"Voice isolation: locked", 3 if cond in ("x7", "x7e", "x7stop") else 0)
    log.pump()
    seg = log.lines[m:]
    timing = [l for l in seg if "SttTiming" in l]
    levels = [l.split(":", 1)[1].split() for l in seg if "C169Lvl" in l]
    text = None
    if end and "onResults" in end:
        text = end.split("onResults", 1)[1].strip()
    lead = meta["lead_s"] + (0.3 if CLIPMIC else 0)  # ClipMic's own 300 ms of zeros first
    speech_end = stamp(playing) + lead + meta["clip_s"] if playing else None
    iso = next((l.split("Voice isolation:", 1)[1].strip() for l in seg if "Voice isolation: locked" in l), None)
    stop_line = next((l.split("StreamingSession", 1)[1] for l in seg if "Voice isolation stopped" in l), None)
    owner = next((l.split("owner check:", 1)[1].strip() for l in seg if "Voice isolation owner check:" in l), None)
    if iso and owner:
        iso += " " + owner  # owner=match 0.68 146ms, for owner_summary.py
    return {
        "clip": clip, "cond": cond, "cell": meta["cell"], "key": meta["key"], "ref": meta["text"],
        "hyp": text, "end": end and end.split(":", 1)[-1].strip()[:40], "stopped": stopped,
        "effects": effects and effects.split("Mic effects:", 1)[1].strip(),
        "t_ready": stamp(ready), "t_open": stamp(effects), "t_play": stamp(playing), "t_speech_end": speech_end,
        "t_eos": stamp(eos), "t_result": stamp(end),
        "eos_after_speech_s": round(stamp(eos) - speech_end, 2) if eos and speech_end else None,
        "result_after_speech_s": round(stamp(end) - speech_end, 2) if end and speech_end else None,
        "levels": levels, "timing": timing[-6:], "isolation": iso, "stop": stop_line, "clipmic": CLIPMIC,
        "owner": meta.get("owner"), "speaker": meta.get("speaker"),
    }


def enrol(log, clip, action="enrol"):
    """#189: the debug enrolment screen's action (enrol: [clip] as the mic; delete); its logged result."""
    set_knobs(log, "x7e")
    if clip:
        adb("shell", f"run-as {PKG} sh -c 'mkdir -p files/debug-mic && cp files/test-audio/{clip} files/debug-mic/clip.wav'")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    m = log.mark()
    adb("shell", "am", "start", "-n", ENROL_ACT, "--es", "action", action)
    line = log.wait(m, rf"VoiceEnrolment.*debug {action}:", 60)
    time.sleep(1.0)  # the screen closes itself after an adb action
    adb("shell", "am", "start", "-n", ACT)  # back to the test activity for the trials
    time.sleep(2.5)
    return line and line.split(f"debug {action}:", 1)[1].strip()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--clips", help="comma-separated; or --plan")
    ap.add_argument("--plan", help="#189 make_enrol_clips.py's plan.json: enrol each owner, then their clips")
    ap.add_argument("--clips-dir", required=True, help="make_clips.py's output (its clips.json)")
    ap.add_argument("--conds", default="base,df3,nsoff,df3nsoff")
    ap.add_argument("--out", required=True)
    ap.add_argument("--warm")
    ap.add_argument("--clipmic", action="store_true")
    a = ap.parse_args()
    global CLIPMIC
    CLIPMIC = a.clipmic
    if a.plan and not a.clipmic:
        ap.error("--plan enrols through ClipMic: add --clipmic")
    meta = {m["file"]: m for m in json.load(open(os.path.join(a.clips_dir, "clips.json")))}
    conds = a.conds.split(",")
    log = Log(a.out + ".logcat")
    out = open(a.out, "a")
    for s in (signal.SIGTERM, signal.SIGHUP):  # `timeout`, a closed terminal: run the finally below too
        signal.signal(s, lambda n, _: sys.exit(128 + n))
    try:
        if a.warm:
            r = trial(log, a.warm, "base", meta[a.warm])
            out.write(json.dumps({**r, "warm": True}) + "\n")
            print("warm:", r.get("hyp"), r.get("error"), flush=True)
        runs = [(None, a.clips.split(","))] if a.clips else [(p, p["clips"]) for p in json.load(open(a.plan))]
        for owner, clips in runs:
            if owner:
                got = enrol(log, owner["enrol"])
                out.write(json.dumps({"enrol": owner["enrol"], "owner": owner["owner"], "result": got}) + "\n")
                print("enrol", owner["owner"], got, flush=True)
            for i, clip in enumerate(clips):
                order = conds[i % len(conds):] + conds[:i % len(conds)]  # rotate the order per clip
                for cond in order:
                    r = trial(log, clip, cond, meta[clip])
                    out.write(json.dumps(r) + "\n")
                    out.flush()
                    print(cond, clip, r.get("result_after_speech_s"), r.get("stopped"), r.get("isolation"),
                          r.get("hyp") or r.get("error"), flush=True)
                    time.sleep(1.0)
    finally:
        if a.plan:
            print("delete", enrol(log, None, "delete"), flush=True)
        if CLIPMIC:
            adb("shell", f"run-as {PKG} rm -f files/debug-mic/clip.wav")
        log.close()


if __name__ == "__main__":
    main()
