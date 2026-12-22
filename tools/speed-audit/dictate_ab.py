#!/usr/bin/env python3
"""#201 Dictate timing on a phone with ClipMic: end of speech -> Final, live partials, CPU, RSS.

    ANDROID_SERIAL=<serial> PKG=app.marmalade.stt.<suffix> CLIPS=<dir of <name>.wav> [RECOGNITION_LANGUAGE=kk] \
      dictate_ab.py <out> <engine> <reps> "<armspec>|<armspec>..." [--clips a,b] [--warm clip]

Each arm is a knob spec for SpeedBenchmarkService `use --es knobs` ("none" clears them), e.g.
"none|livePartials=false|partialBudgetMs=0". The clips are pushed beforehand as
/data/local/tmp/c91-<name>.wav (pass.py's convention). Trials: per clip, per rep, the arms in turn.
Each writes <out>/dictate-<engine>-a<arm>-<i>.log (SttTiming etc.), .proc (the app's CPU ticks and
VmRSS about every second), .temp (battery temperature before and after) and .text (the text field). The first trial (arm
"w") is the engine's first session after its load. It waits for the Final of the clip's last part
(a Final after the clip's end), so a pause inside a long clip doesn't end the trial early. Tap
positions are the Pixel 6a's (1080x2400). Run it under the phone lock; summarize with dictate_summary.py.
"""
import argparse, html, os, re, sys, threading, time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import importlib  # noqa: E402
kit = importlib.import_module("pass")

P = kit.P
SVC = kit.SVC
MIC = (540, 1893)
kit.TAGS += ["lowmemorykiller:I", "SpeedBench:I"]


def pid():
    return kit.sh(f"pidof {P}", check=False, timeout=15).split()[0:1]


class Sampler(threading.Thread):
    """Every ~1 s: the app process's utime+stime (ticks) and VmRSS (kB)."""

    def __init__(self, path):
        super().__init__(daemon=True)
        self.path, self.stop_flag = path, False

    def run(self):
        with open(self.path, "w") as f:
            while not self.stop_flag:
                try:
                    p = pid()
                    if p:
                        out = kit.sh(f"run-as {P} sh -c 'cat /proc/{p[0]}/stat; grep -E \"VmRSS|VmHWM\" /proc/{p[0]}/status'",
                                     check=False, timeout=10)
                        st = out.split("\n")[0].split()
                        rss = re.search(r"VmRSS:\s+(\d+)", out)
                        hwm = re.search(r"VmHWM:\s+(\d+)", out)
                        f.write(f"{time.time():.2f} {p[0]} {int(st[13]) + int(st[14])} {rss.group(1) if rss else ''} {hwm.group(1) if hwm else ''}\n")
                        f.flush()
                except Exception as e:  # keep sampling
                    f.write(f"# {e}\n")
                time.sleep(0.7)


def count(cap, pat):
    return len(re.findall(pat, cap.text()))


def trial(out, engine, arm, i, clip):
    name = f"dictate-{engine}-a{arm}-{i:02d}"
    path = f"{out}/{name}.log"
    kit.screen_on()
    kit.arm(clip)
    L = kit.clip_len(clip)
    cap = kit.Capture(path)
    samp = Sampler(path + ".proc")
    samp.start()
    t0 = time.time()
    temp0 = kit.sh("dumpsys battery | grep temperature", check=False, timeout=15).strip()
    kit.sh(f"input tap {MIC[0]} {MIC[1]}")
    ok = cap.wait_for(r"clip speech end", 90 + L)
    # The Final of the speech's last part: a "dictate delivered" after the clip's end.
    if ok:
        end_txt = cap.text()
        before = len(re.findall(r"dictate delivered", end_txt[end_txt.index("clip speech end"):]))
        deadline = time.time() + 60 + L
        while time.time() < deadline:
            t = cap.text()
            if len(re.findall(r"dictate delivered", t[t.index("clip speech end"):])) > before:
                break
            time.sleep(0.3)
    time.sleep(1.0)
    kit.sh(f"input tap {MIC[0]} {MIC[1]}")  # stop
    cap.wait_for(r"listen dictate", 30)
    time.sleep(0.5)
    samp.stop_flag = True
    samp.join(5)
    cap.stop()
    temp1 = kit.sh("dumpsys battery | grep temperature", check=False, timeout=15).strip()
    open(path + ".temp", "w").write(f"{temp0}\n{temp1}\n")
    kit.disarm()
    # Clear the text field (Clear button) so the next trial starts empty.
    kit.sh("uiautomator dump /sdcard/dictate_ab.xml >/dev/null 2>&1", check=False, timeout=30)
    xml = kit.sh("cat /sdcard/dictate_ab.xml", check=False, timeout=15)
    # The dictated text, for checking the words (#208): Dictate shows it as a ScrollView's text.
    field = re.search(r'text="([^"]*)"[^>]*class="android.widget.ScrollView"', xml)
    open(path + ".text", "w").write(html.unescape(field.group(1)) if field else "")
    m = re.search(r'(?:text|content-desc)="Clear"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        kit.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    m = re.search(r"listen \S+ .*", open(path, errors="replace").read())
    print(f"{name} [{clip}] {time.time() - t0:.1f}s: {m.group(0)[:160] if m else 'NO LISTEN LINE'}", flush=True)


def use(knobs, engine=None):
    extra = f"--es engine {engine} --ez keep true --ez setupDone true" if engine else "--ez release false"
    if engine and "RECOGNITION_LANGUAGE" in os.environ:  # Settings → Recognition language for the pass (#208)
        extra += f" --es recognitionLanguage '{os.environ['RECOGNITION_LANGUAGE']}'"
    kit.adb("shell", f"am start-foreground-service -n {SVC} --es cmd use {extra} --es knobs {knobs}")
    time.sleep(1.5)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("engine")
    ap.add_argument("reps", type=int)
    ap.add_argument("arms")
    ap.add_argument("--clips", default="ls05-1,ls05-2,ls28-1,ls28-2")
    ap.add_argument("--warm", default="ls05-1")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    arms = a.arms.split("|")
    lock = os.environ.get("LOCK_LABEL_FILE")  # the shared phone lock, labelled while this runs
    if lock:
        open(lock, "w").write(f"marmalade-stt-android dictate_ab {a.engine} {time.ctime()}\n")
    stayon = kit.sh("settings get global stay_on_while_plugged_in").strip()
    kit.finally_on_signals()
    try:
        kit.screen_on()
        kit.sh("svc power stayon usb")
        kit.sh(f"am force-stop {P}")
        use(arms[0], a.engine)
        kit.sh(f"am start -n {P}/app.marmalade.stt.MainActivity")
        time.sleep(3)
        # The one-time "Get notices" card (no network in this test).
        kit.sh("uiautomator dump /sdcard/dictate_ab.xml >/dev/null 2>&1", check=False, timeout=30)
        xml = kit.sh("cat /sdcard/dictate_ab.xml", check=False, timeout=15)
        m = re.search(r'text="No thanks"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            kit.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(1)
        # First session of this engine (loads the model; the pace starts empty): kept as arm "w".
        trial(a.out, a.engine, "w", 0, a.warm)
        time.sleep(2)
        n = 0
        for clip in a.clips.split(","):
            for _ in range(a.reps):
                for k, spec in enumerate(arms):
                    use(spec)
                    trial(a.out, a.engine, k, n, clip)
                    n += 1
                    time.sleep(2)
        use("none")
    finally:  # the phone as it was found, however the pass ends
        kit.disarm()
        kit.sh(f"am force-stop {P}", check=False)
        kit.sh(f"settings put global stay_on_while_plugged_in {0 if stayon == 'null' else stayon}", check=False)
        kit.sh("input keyevent KEYCODE_HOME", check=False)
        kit.sh("rm -f /sdcard/dictate_ab.xml", check=False)
        if lock:
            open(lock, "w").write("")
    print(kit.sh(f"dumpsys activity exit-info {P}", check=False, timeout=30)[:3000])


if __name__ == "__main__":
    main()
