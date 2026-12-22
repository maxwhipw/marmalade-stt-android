#!/usr/bin/env python3
"""Capture the seven store screens on a fresh emulator, through adb + uiautomator.

  python3 capture.py --serial emulator-5594 --ssh <host> --adb '$HOME/Android/Sdk/platform-tools/adb' \
      --files <dir on the adb host: app.apk, *.wav, the keyboards' APKs> --out out/raw [--only 03 …]

run.sh calls this. It walks the setup guide as a new user would (07 at step 1, 05 at step 3, 02 at
step 5; step 3 really downloads the recommended engine), then Settings (04, 06), then dictates
over the Messaging app with the voice keyboard (01) and the speak-now popup (03). The speech is
audio/*.wav, fed to the debug build's ClipMic: the engine really transcribes it, nothing is heard.

Captures land in <out>/<capture>.png (1080x2400), named as shots.json's "capture" fields.
Every run walks the guide, which sets the app up; --no-setup retakes 01 and 03 on a kept emulator.
"""
from __future__ import annotations

import argparse
import json
import os
import shlex
import signal
import subprocess
import sys
import time

from device import Device

HERE = os.path.dirname(os.path.abspath(__file__))
MAIN = "app.marmalade.stt.MainActivity"
BENCH = "app.marmalade.stt.debug.SpeedBenchmarkService"
VOICE_IME = "app.marmalade.stt.ime.VoiceInputService"
HELIBOARD, FLORISBOARD = "helium314.keyboard", "dev.patrickgold.florisboard"
PIXEL_8A_PROBE_MS = 157
SECTION_Y = 388      # where 04 has its section title: right under the title bar
MESSAGING = "com.android.messaging"
SETUP = ("private", "engines", "keyboards")
AFTER = ("end-of-speech", "languages", "keyboard", "popup")


class Capture:
    def __init__(self, d: Device, demo: dict, files: str, out: str, busy: str | None):
        self.d, self.demo, self.files, self.out, self.busy = d, demo, files, out, busy
        self.pkg = demo["package"]

    def gate(self) -> None:
        """Stops the run when the emulator's machine is needed for something else (run.sh's STORE_SHOTS_BUSY)."""
        if not self.busy:
            return
        cmd = ["ssh", self.d.ssh, self.busy] if self.d.ssh else ["sh", "-c", self.busy]
        rc = subprocess.run(cmd, stdin=subprocess.DEVNULL, timeout=30).returncode
        if rc != 1:     # 1 = free; 0 = busy; anything else is a failed check, so assume busy
            raise SystemExit(f"stopping: the emulator's machine is busy (check returned {rc})")

    # ------------------------------------------------------------ the device
    def demo_bar(self) -> None:
        """The clean status bar. A theme, density or font change drops it, so it is sent again after each."""
        for extra in ("enter", "clock -e hhmm 0900", "battery -e level 100 -e plugged false",
                      "network -e wifi show -e level 4 -e fully true", "network -e mobile hide",
                      "notifications -e visible false"):
            self.d.shell(f"am broadcast -a com.android.systemui.demo -e command {extra}", check=False)

    def prepare(self) -> None:
        d = self.d
        d.shell("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural", check=False)
        d.shell("settings put global sysui_demo_allowed 1")
        d.shell("settings put secure spell_checker_enabled 0")     # no red squiggle under dictated words
        self.demo_bar()

    def night(self, on: bool) -> None:
        # AOSP Messaging has no dark theme of its own: force_dark gives it one.
        self.d.shell(f"cmd uimode night {'yes' if on else 'no'}; setprop debug.hwui.force_dark {'true' if on else 'false'}")
        time.sleep(2)
        self.demo_bar()

    def text_size(self, density: str, font: str) -> None:
        self.d.shell(f"wm density {density}; settings put system font_scale {font}")
        time.sleep(3)
        self.demo_bar()

    def install(self) -> None:
        d = self.d
        listing = self._host(f"ls {self.files}")
        for apk in (f for f in listing.split() if f.endswith(".apk")):
            d.run("install", "-r", f"{self.files}/{apk}", timeout=300)
            print(f"installed {apk}")
        d.shell(f"pm clear {self.pkg}")
        d.shell(f"cmd locale set-app-locales {self.pkg} --locales {self.demo['locale']}")
        d.shell(f"pm grant {self.pkg} android.permission.RECORD_AUDIO")
        d.shell(f"pm grant {self.pkg} android.permission.POST_NOTIFICATIONS", check=False)
        for package in (FLORISBOARD, HELIBOARD):
            d.shell(f"ime enable {self.ime(package)}")
        d.shell(f"ime enable {self.pkg}/{VOICE_IME}")       # setup's step 4 would send the user to Android's settings for it
        self.use_heliboard()
        self.speed_of_a_pixel_8a()

    def speed_of_a_pixel_8a(self) -> None:
        """Stores the app's speed measurement before setup takes one, which would rate the emulator's machine:
        shot 05 shows the engines as a Pixel 8a would (SpeedBudget.PROBE_REFERENCE_MS)."""
        key = b"device_probe_ms"
        entry = bytes([0x0A, len(key)]) + key + bytes([0x12, 3, 0x20, PIXEL_8A_PROBE_MS & 0x7F | 0x80, PIXEL_8A_PROBE_MS >> 7])
        octal = "".join(f"\\0{b:03o}" for b in bytes([0x0A, len(entry)]) + entry)       # a DataStore map with one long
        path = "files/datastore"
        self.d.shell(f"run-as {self.pkg} mkdir -p {path}")
        self.d.shell(f"printf '%b' '{octal}' | run-as {self.pkg} sh -c 'cat > {path}/marmalade_stt_settings.preferences_pb'")

    def ime(self, package: str) -> str:
        """The package's keyboard id; a fresh install takes a moment to be listed."""
        for _ in range(20):
            for ime in self.d.shell("ime list -a -s").split():
                if ime.startswith(package + "/"):
                    return ime
            time.sleep(1)
        raise TimeoutError(f"{package} has no keyboard")

    def use_heliboard(self) -> None:
        self.d.shell(f"ime set {self.ime(HELIBOARD)}")

    def _host(self, command: str) -> str:
        """Runs a command on the adb host (the files are there)."""
        cmd = ["ssh", self.d.ssh, command] if self.d.ssh else ["sh", "-c", command]
        return subprocess.run(cmd, capture_output=True, text=True, check=True, timeout=60).stdout

    def clip(self, name: str) -> None:
        """Makes audio/<name>.wav the next listen's microphone (the debug build's ClipMic)."""
        d = self.d
        d.run("push", f"{self.files}/{name}.wav", "/data/local/tmp/clip.wav")
        script = "mkdir -p files/debug-mic && cp /data/local/tmp/clip.wav files/debug-mic/clip.wav"
        d.shell(f"chmod 644 /data/local/tmp/clip.wav; run-as {self.pkg} sh -c {shlex.quote(script)}")

    def shot(self, name: str) -> None:
        self.d.screencap(os.path.join(self.out, name + ".png"))
        print(f"captured {name}", flush=True)

    # ------------------------------------------------------------ the setup guide
    def setup(self, wanted: set[str]) -> None:
        d = self.d
        d.shell(f"am start -n {self.pkg}/{MAIN}")
        d.wait_for("Get started", timeout=90)
        time.sleep(2)
        if "private" in wanted:
            self.shot("private")
        d.tap_label("Get started", settle=2)
        d.wait_for("Allow the microphone")
        d.tap_label("Next", settle=2)
        d.wait_for("Recommended for you", timeout=90)       # after the phone's speed check
        time.sleep(2)
        if "engines" in wanted:
            self.shot("engines")
        d.tap_label(contains="Download Cohere", settle=2)
        print("downloading the recommended engine…", flush=True)
        self._after_download()
        d.wait_for("The voice keyboard is on")
        d.tap_label("Next", settle=2)
        d.wait_for("Dictate from your keyboard")
        time.sleep(1.5)
        if "keyboards" in wanted:
            self.shot("keyboards")
        for _ in range(4):                                  # the speech service step, then "You're all set"
            done = d.find("Try it")
            if done:
                d.tap_node(done, 3)
                return
            forward = d.find("Next") or d.find("Skip")
            d.tap_node(forward, 2)
        raise TimeoutError(f"setup didn't finish; saw {d.labels()[:25]}")

    def _after_download(self) -> None:
        """Waits for the engine; the guide then goes on to the keyboard step by itself (a tap on Next could skip one)."""
        d, end = self.d, time.time() + 1200
        while not d.find("Turn on the voice keyboard"):
            if time.time() > end:
                raise TimeoutError(f"the engine didn't download in 20 minutes; saw {d.labels()[:25]}")
            self.gate()
            time.sleep(3)

    # ------------------------------------------------------------ Settings
    def settings_tab(self) -> None:
        d = self.d
        d.shell(f"am force-stop {self.pkg}; am start -n {self.pkg}/{MAIN}")
        d.tap_label("Settings", timeout=60, settle=2)

    def cap_end_of_speech(self) -> None:
        d = self.d
        self.settings_tab()
        d.scroll_to("End of speech")
        for _ in range(8):                                  # slow drags, so the list doesn't fling
            off = d.wait_for("End of speech").center[1] - SECTION_Y
            if abs(off) < 10:
                break
            drag = max(-900, min(900, off))
            drag += 22 if drag > 0 else -22                 # Android ignores the first 8 dp
            start = 1700 if drag > 0 else 700
            d.swipe(540, start, 540, start - drag, 1500 + abs(drag) * 2)
            time.sleep(1.5)
        time.sleep(1.5)
        self.shot("end-of-speech")

    def cap_languages(self) -> None:
        d = self.d
        self.settings_tab()
        d.tap_node(d.scroll_to(contains="Recognition language"), 2)
        self.shot("languages")

    # ------------------------------------------------------------ dictation over Messaging
    def messaging(self, number: str) -> None:
        d = self.d
        d.shell(f"am force-stop {MESSAGING}; am start -a android.intent.action.SENDTO -d sms:{number}")
        time.sleep(3)
        ok = d.find("OK")                                   # "built for an older version of Android"
        if ok:
            d.tap_node(ok, 2)
        d.wait_for(contains=number[-4:])

    def keep_listening(self) -> None:
        """An end word instead of Smart Turn, so a session doesn't end before the picture (the screens look
        the same), and live text even when this machine is slower than a phone."""
        self.d.shell(f"am start-foreground-service -n {self.pkg}/{BENCH} --es cmd use --es engine {self.engine()} "
                     "--es keyboardEnd END_WORD --es appsEnd END_WORD --es knobs partialBudgetMs=8000")
        time.sleep(3)

    def engine(self) -> str:
        return self.d.shell(f"run-as {self.pkg} ls files/models").split()[0]

    def heard(self, name: str, visible, timeout: float = 45) -> bool:
        """Takes the shot once visible(nodes) holds, and keeps it only if it still holds just after."""
        end = time.time() + timeout
        while time.time() < end:
            if visible(self.d.dump()):
                self.shot(name)
                if visible(self.d.dump()):
                    return True
        return False

    def cap_keyboard(self) -> None:
        d, demo = self.d, self.demo["keyboard"]
        said = plain(self.demo["clips"]["keyboard"])
        self.text_size("520", "1.15")                       # bigger words: this is the hero shot
        try:
            d.run("emu", "sms", "send", demo["from"], demo["message"])
            self.keep_listening()
            self.clip("keyboard")
            for _ in range(6):
                self.use_heliboard()
                self.messaging(demo["from"])
                field = d.find(rid="compose_message_text")
                d.tap_node(field, 1)
                d.key("KEYCODE_MOVE_END")
                d.shell("input keycombination KEYCODE_CTRL_LEFT KEYCODE_A; input keyevent KEYCODE_DEL")   # an earlier try's text
                d.shell(f"ime set {self.pkg}/{VOICE_IME}")  # what a keyboard's mic key does; the panel listens at once
                if self.heard("keyboard", lambda ns: plain([(d.find(rid="compose_message_text", nodes=ns) or ns[0]).text]) == said):
                    return
            raise TimeoutError("the voice keyboard never typed the sentence")
        finally:
            self.use_heliboard()
            self.text_size("reset", "1.0")

    def cap_popup(self) -> None:
        d = self.d
        said = plain(self.demo["clips"]["popup"])
        self.keep_listening()
        self.clip("popup")
        for _ in range(3):
            d.shell(f"am force-stop {self.pkg}")            # so the popup opens over Messaging, not over our own screen
            self.messaging(self.demo["popup"]["to"])
            d.shell(f"am start -a android.speech.action.RECOGNIZE_SPEECH -p {self.pkg}")
            if self.heard("popup", lambda ns: any(plain([n.text]) == said for n in ns)
                          and any(n.label.startswith("Hearing you") for n in ns)):
                return
        raise TimeoutError("the speak-now popup never showed the sentence")


def plain(sentences: list[str]) -> str:
    """The words without the last full stop, which the engine may or may not write."""
    return " ".join(sentences).strip().rstrip(".")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--serial", required=True)
    ap.add_argument("--ssh", help="run adb on this host (the emulator's)")
    ap.add_argument("--adb", default="adb", help="adb binary on the adb host")
    ap.add_argument("--files", required=True, help="dir on the adb host with app.apk, the keyboards' APKs and the clips")
    ap.add_argument("--out", default=os.path.join(HERE, "out", "raw"))
    ap.add_argument("--only", nargs="+", help="capture names (shots.json 'capture')")
    ap.add_argument("--no-setup", action="store_true", help="the emulator has been through setup already")
    ap.add_argument("--busy", help="command on the adb host, run between captures: exit 1 = free, else stop")
    a = ap.parse_args(argv)
    if not a.serial.startswith("emulator-"):
        ap.error("emulators only: this clears the app's data and changes system settings")
    with open(os.path.join(HERE, "demo.json"), encoding="utf-8") as f:
        demo = json.load(f)
    with open(os.path.join(HERE, "shots.json"), encoding="utf-8") as f:
        dark = {s["capture"] for s in json.load(f)["shots"] if s["theme"] == "dark"}
    wanted = set(a.only or SETUP + AFTER)
    unknown = wanted - set(SETUP + AFTER)
    if unknown:
        ap.error(f"unknown captures {sorted(unknown)}; known: {SETUP + AFTER}")
    if wanted & dark & set(SETUP):
        ap.error("the setup guide is captured in light only")
    if a.no_setup and not wanted <= {"keyboard", "popup"}:
        ap.error("--no-setup is for keyboard and popup: the others need the app as setup leaves it")
    os.makedirs(a.out, exist_ok=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    c = Capture(Device(a.serial, ssh=a.ssh, adb=a.adb), demo, a.files, a.out, a.busy)
    c.gate()
    c.prepare()
    c.night(False)
    if not a.no_setup:
        c.install()
        c.setup(wanted)
    for name in AFTER:
        if name in wanted:
            c.gate()
            c.night(name in dark)
            getattr(c, "cap_" + name.replace("-", "_"))()
    return 0


if __name__ == "__main__":
    sys.exit(main())
