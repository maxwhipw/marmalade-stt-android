#!/usr/bin/env python3
"""Release network smoke test (#145, release checklist R6): the app sends nothing until a user starts a
download, and a download contacts only the engine catalog's hosts.

On an x86_64 emulator, booted fresh by this script:

  A. Offline use. Parakeet 110M is staged into the app's files before the first launch (the files from the
     catalog's own release URLs, fetched once into the work directory). Then: a cold launch, the setup guide
     step by step, the Engines tab, a dictation on the Dictate screen, Settings, About, the privacy policy and
     the licences screen, a voice-keyboard session in another app's text field (the recognizer probe's
     editor), and a RecognitionService request from that app with the repo's calibration clip
     (EXTRA_AUDIO_SOURCE; its transcript is checked). Pass: the app's UID sent 0 packets (an iptables
     owner-match counter in the emulator, so system traffic doesn't count) and opened no connection. DNS lookups leave from Android's resolver, not the
     app's UID, so the capture's DNS queries from the app's install to the end of A are checked too: none but Android's
     own network validation, network time and key provisioning. Every lookup counts, also of a name the image looked
     up at boot; but Android answers a repeat from its cache until the TTL runs out, and a cached answer never reaches
     the capture (nor does it send anything). The script looks up a marker name of its own right
     before the install and again at the end of A: they set the window on the capture's own clock, and if either
     is missing the capture saw no DNS and A fails. Use an AOSP image (android-35 "default"): Google Play services
     would look up its own names all the time.
  C. With --notices [yes|no], after A: the notices check (#190) in a build that has its UI (-PnoticesUi; release
     builds don't yet). A launch to the Dictate tab's opt-in card, the answer (Yes, or No thanks), then a relaunch.
     Pass for yes: no packet and no connection from the launch until the tap, the answer's connections all to
     raw.githubusercontent.com (by SNI, else the DNS answer) and at least one, and none after the relaunch (one
     attempt a day). Pass for no: no packet and no connection at all. Part A of the same run proves the card
     itself sends nothing while the default is off.
  B. One user-started download: Parakeet Japanese from the Engines tab, to the end or --download-timeout.
     Pass: the app's UID sent packets (so the counter of part A is alive) and every connection of the app's UID went
     to a catalog host. Each connection is taken from the emulator's conntrack table (marked by UID) and named by
     the TLS SNI in the emulator's packet capture.

The emulator mic hears silence (-no-audio): the dictation and the voice-keyboard session run the mic, the
VAD and the engine load, not a transcript. The RecognitionService request decodes real speech.

  tools/release/network-smoke.py --avd <x86_64 AVD> --apk <release APK> [--work DIR] [--port 5556]
      [--shell 'CMD'] [--download-timeout 900] [--notices [yes|no]] [--skip-download]

  --apk    an x86_64 release build: ./gradlew :app:assembleFdroidRelease -PsmokeRelease -PabiFilters=x86_64
           (app/build/outputs/apk/fdroid/release/app-fdroid-x86_64-release.apk, package app.marmalade.stt.rc,
           debug-signed; ONNX Runtime's arm64 library crashes under the emulator's ARM translation)
  --avd    an AVD with the x86_64 AOSP system image ("system-images;android-35;default;x86_64": adb root, no
           Google Play services) and a data partition of 4 GB or more; it is wiped at boot
  --notices  also run part C, answering yes (the default) or no; the APK must be built with -PnoticesUi as well
  --skip-download  leave out part B (a rerun of A and C; never for a release check)
  --shell  an adb shell command run after the install, before the first launch (repeatable; for test doubles)

Exit status 0 when every part run passes. The report is <work>/report.txt; logcat and the conntrack samples stay
in <work> for a look, and the packet capture with --keep-capture (it holds the whole download). Needs the Android SDK (ANDROID_HOME, emulator, platform-tools, build-tools
36.0.0 for the probe), a JDK and network access from the emulator.
"""
import argparse
import ipaddress
import os
import re
import socket
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/Sdk"))
ADB = str(SDK / "platform-tools/adb")
PROBE = "app.marmalade.stt.probe"
STAGED_ENGINE = "parakeet-tdt-110m-en"
DOWNLOAD_ENGINE = "Parakeet Japanese"
# The catalog's hosts: every engine URL is a GitHub release asset (tools/release/engine-urls.txt), which
# GitHub serves by redirecting to its release-asset CDN.
CATALOG_HOSTS = {"github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"}
# The notices file's host (NoticeFetcher.URL_V1): the only one the notices check may contact.
NOTICES_HOST = "raw.githubusercontent.com"
# What the AOSP image may look up by itself at any time, so also while the app runs: network validation
# (NetworkStack's defaults: the http probe connectivitycheck.gstatic.com, the https probe www.google.com, the
# fallbacks www.google.com and play.googleapis.com), network time and remote key provisioning. The image
# also looks up g.co at boot, for no documented reason, so g.co is not allowed: lookups before the install
# are listed, not judged.
SYSTEM_NAMES = {"connectivitycheck.gstatic.com", "www.google.com", "play.googleapis.com", "time.android.com",
                "remoteprovisioning.googleapis.com"}
# The marker names' zone: example.com is reserved for documentation, so the lookups only get an NXDOMAIN.
MARKER_ZONE = "network-smoke.example.com"
CONNMARK = 0x80000000
USER_AGENT = "marmalade-network-smoke"


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


class Device:
    def __init__(self, serial):
        self.serial = serial

    def adb(self, *args, check=True, **kw):
        r = subprocess.run([ADB, "-s", self.serial, *args], capture_output=True, text=True, **kw)
        if check and r.returncode != 0:
            raise SystemExit(f"adb {' '.join(args)} failed: {r.stdout}{r.stderr}")
        return r.stdout

    def sh(self, cmd, check=True):
        return self.adb("shell", cmd, check=check)

    # -- UI, by text or content description (uiautomator) ------------------------------------------------
    def nodes(self):
        self.sh("rm -f /sdcard/smoke-ui.xml", check=False)
        self.sh("uiautomator dump /sdcard/smoke-ui.xml >/dev/null", check=False)
        try:
            tree = ElementTree.fromstring(self.sh("cat /sdcard/smoke-ui.xml", check=False))
        except ElementTree.ParseError:  # a dump during an animation can fail; the caller tries again
            return []
        return [(n.get("text", ""), n.get("content-desc", ""), list(map(int, re.findall(r"\d+", n.get("bounds", "")))))
                for n in tree.iter("node") if n.get("bounds")]

    def find(self, pattern, tries=15):
        rx = re.compile(pattern)
        for _ in range(tries):
            for text, desc, b in self.nodes():
                visible = b[2] > b[0] and b[3] > b[1]
                if visible and (rx.fullmatch(text) or rx.fullmatch(desc)):
                    return b
            time.sleep(1)
        return None

    def tap(self, pattern, tries=15):
        b = self.find(pattern, tries)
        if not b:
            raise SystemExit(f"UI: nothing matches {pattern!r} (the screen changed? see {pattern!r} in the script)")
        self.sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}")
        time.sleep(1.5)

    def swipe_up(self, times=1):
        for _ in range(times):
            self.sh("input swipe 540 1800 540 700 400")
            time.sleep(1)

    def scroll_to(self, pattern, max_swipes=12):
        for _ in range(max_swipes):
            if self.find(pattern, tries=1):
                return
            self.swipe_up()
        raise SystemExit(f"UI: {pattern!r} not found after scrolling")


# -- the engine files to stage, from the catalog's own URLs ---------------------------------------------------
def engine_files(work):
    """Fetch STAGED_ENGINE's current files (tools/release/engine-urls.txt) into <work>/engines/ once."""
    rows = [l.split() for l in (ROOT / "tools/release/engine-urls.txt").read_text().splitlines()
            if l and not l.startswith("#")]
    files = [(url, int(size)) for url, size in rows if f"/{STAGED_ENGINE}-" in url]
    if not files:
        raise SystemExit(f"no {STAGED_ENGINE} files in engine-urls.txt")
    d = work / "engines" / STAGED_ENGINE
    d.mkdir(parents=True, exist_ok=True)
    out = []
    for url, size in files:
        name = url.rsplit("/", 1)[1][len(STAGED_ENGINE) + 1:]
        f = d / name
        if not f.is_file() or f.stat().st_size != size:
            log(f"fetching {url}")
            subprocess.run(["curl", "-sSfL", "-A", USER_AGENT, "-o", str(f), url], check=True)
        if f.stat().st_size != size:
            raise SystemExit(f"{f}: {f.stat().st_size} bytes, the catalog says {size}")
        out.append(f)
    return d, out


def sha256(path):
    import hashlib
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def stage_engine(dev, pkg, uid, engine_dir, files):
    """Install the engine the way ModelInstaller leaves it: files/models/<id>/ plus .install.json."""
    record = engine_dir.parent / f"{STAGED_ENGINE}.install.json"
    entries = ",\n".join(f'    "{f.name}": "{sha256(f)}"' for f in files)
    record.write_text('{\n  "files": {\n' + entries + "\n  }\n}\n")
    tmp = f"/data/local/tmp/{STAGED_ENGINE}"
    dev.sh(f"rm -rf {tmp}")
    dev.adb("push", str(engine_dir), "/data/local/tmp/")
    dev.adb("push", str(record), f"{tmp}/.install.json")
    models = f"/data/data/{pkg}/files/models"
    dev.sh(f"mkdir -p {models} && rm -rf {models}/{STAGED_ENGINE} && cp -r {tmp} {models}/ && "
           f"chown -R {uid}:{uid} /data/data/{pkg}/files && restorecon -R /data/data/{pkg}/files && rm -rf {tmp}")


# -- what the app's UID sent ------------------------------------------------------------------------------------
def watch_uid(dev, uid):
    """Count the UID's packets and mark its connections (bit 31 of the conntrack mark; Android uses the low 20)."""
    for ipt in ("iptables", "ip6tables"):
        dev.sh(f"{ipt} -w -I OUTPUT 1 -m owner --uid-owner {uid} -m comment --comment smoke-count")
        dev.sh(f"{ipt} -w -t mangle -A OUTPUT -m owner --uid-owner {uid} "
               f"-j CONNMARK --set-xmark {CONNMARK:#x}/{CONNMARK:#x}")


def uid_packets(dev):
    total = 0
    for ipt in ("iptables", "ip6tables"):
        for line in dev.sh(f"{ipt} -w -L OUTPUT -v -x -n").splitlines():
            if "smoke-count" in line:
                total += int(line.split()[0])
    return total


class ConntrackSampler:
    """Polls /proc/net/nf_conntrack and keeps the marked flows (closed connections stay there for seconds to
    minutes, so a 1 s poll sees every one)."""

    def __init__(self, dev, path):
        self.dev, self.path, self.flows, self.stop = dev, path, {}, threading.Event()
        self.thread = threading.Thread(target=self.run, daemon=True)

    def run(self):
        with open(self.path, "a") as out:
            while not self.stop.is_set():
                for line in self.dev.sh("cat /proc/net/nf_conntrack", check=False).splitlines():
                    m = re.search(r"mark=(\d+)", line)
                    if not m or not int(m.group(1)) & CONNMARK:
                        continue
                    f = line.split()
                    first = {}  # the first src/dst/ports of a line: the original direction
                    for x in f:
                        if "=" in x:
                            k, v = x.split("=", 1)
                            first.setdefault(k, v)
                    # The kernel writes IPv6 addresses in full; the capture's are compressed.
                    src, dst = (str(ipaddress.ip_address(first[k])) if k in first else None for k in ("src", "dst"))
                    key = (f[2], src, first.get("sport"), dst, first.get("dport"))
                    if key not in self.flows:
                        self.flows[key] = time.time()
                        out.write(f"{time.time():.1f} {line}\n")
                        out.flush()
                time.sleep(1)

    def start(self):
        self.thread.start()
        return self

    def snapshot(self):
        return dict(self.flows)


def look_up(dev, name):
    """A DNS lookup through Android's resolver, which the packet capture records (the name doesn't resolve)."""
    dev.sh(f"ping -c 1 -W 2 {name} >/dev/null 2>&1", check=False)


# -- the packet capture: TLS SNI and DNS answers ---------------------------------------------------------------
def capture(path):
    """(sni by (src, sport, dst, dport), names by IP from DNS answers, [(time, name)] of DNS queries)."""
    sni, names, queries = {}, {}, []
    data = Path(path).read_bytes()
    if len(data) < 24:
        return sni, names, queries
    end = "<" if struct.unpack("<I", data[:4])[0] in (0xA1B2C3D4, 0xA1B23C4D) else ">"
    link = struct.unpack(end + "I", data[20:24])[0]
    pos = 24
    while pos + 16 <= len(data):
        sec, usec, incl = struct.unpack(end + "III", data[pos:pos + 12])
        frame = data[pos + 16:pos + 16 + incl]
        pos += 16 + incl
        if link != 1 or len(frame) < 14:
            continue
        ethertype, p = struct.unpack(">H", frame[12:14])[0], frame[14:]
        if ethertype == 0x0800 and len(p) >= 20:
            proto, src, dst, l4 = p[9], str(ipaddress.IPv4Address(p[12:16])), str(ipaddress.IPv4Address(p[16:20])), p[(p[0] & 15) * 4:]
        elif ethertype == 0x86DD and len(p) >= 40:
            proto, src, dst, l4 = p[6], str(ipaddress.IPv6Address(p[8:24])), str(ipaddress.IPv6Address(p[24:40])), p[40:]
        else:
            continue
        if proto == 6 and len(l4) >= 20:
            sport, dport = struct.unpack(">HH", l4[:4])
            name = client_hello_sni(l4[(l4[12] >> 4) * 4:])
            if name:
                sni[(src, str(sport), dst, str(dport))] = name
        elif proto == 17 and len(l4) >= 8 and struct.unpack(">H", l4[:2])[0] == 53:
            for ip, name in dns_answers(l4[8:]):
                names.setdefault(ip, set()).add(name)
        elif proto == 17 and len(l4) >= 8 and struct.unpack(">H", l4[2:4])[0] == 53:
            question = dns_question(l4[8:])
            if question:
                queries.append((sec + usec / 1e6, question))
    return sni, names, queries


def client_hello_sni(b):
    try:
        if len(b) < 43 or b[0] != 0x16 or b[5] != 1:
            return None
        p = 43
        p += 1 + b[p]                                       # session id
        p += 2 + struct.unpack(">H", b[p:p + 2])[0]         # cipher suites
        p += 1 + b[p]                                       # compression
        end = p + 2 + struct.unpack(">H", b[p:p + 2])[0]
        p += 2
        while p + 4 <= end:
            t, n = struct.unpack(">HH", b[p:p + 4])
            p += 4
            if t == 0:
                return b[p + 5:p + n].decode("ascii", "replace")
            p += n
    except (IndexError, struct.error):
        return "?"
    return None


def dns_question(b):
    """The first question's name of a DNS query."""
    labels, p = [], 12
    try:
        if struct.unpack(">H", b[2:4])[0] & 0x8000:
            return None
        while b[p]:
            labels.append(b[p + 1:p + 1 + b[p]].decode("ascii", "replace"))
            p += 1 + b[p]
    except (IndexError, struct.error):
        return None
    return ".".join(labels).lower()


def dns_answers(b):
    """(ip, the question's name) for every A/AAAA answer of a DNS response."""
    def name_at(p, depth=0):
        labels = []
        while depth < 20:
            n = b[p]
            if n & 0xC0 == 0xC0:
                return labels + name_at(((n & 0x3F) << 8) | b[p + 1], depth + 1)[0], p + 2
            if n == 0:
                return labels, p + 1
            labels.append(b[p + 1:p + 1 + n].decode("ascii", "replace"))
            p += 1 + n
        return labels, p

    try:
        flags, qd, an = struct.unpack(">HHH", b[2:8])
        if not flags & 0x8000 or qd < 1:
            return []
        labels, p = name_at(12)
        question = ".".join(labels).lower()
        p += 4
        for _ in range(qd - 1):
            p = name_at(p)[1] + 4
        out = []
        for _ in range(an):
            p = name_at(p)[1]
            rtype, _, _, rdlen = struct.unpack(">HHIH", b[p:p + 10])
            rdata = b[p + 10:p + 10 + rdlen]
            p += 10 + rdlen
            if rtype == 1 and rdlen == 4:
                out.append((str(ipaddress.IPv4Address(rdata)), question))
            elif rtype == 28 and rdlen == 16:
                out.append((str(ipaddress.IPv6Address(rdata)), question))
        return out
    except (IndexError, struct.error):
        return []


# -- the run ------------------------------------------------------------------------------------------------------
def refuse_taken_port(port):
    """An emulator already on the port (its console on port, its adbd on port + 1) is another session's: a new
    one couldn't take it, and every adb command here would reach that one."""
    for p in (port, port + 1):
        with socket.socket() as s:
            if s.connect_ex(("127.0.0.1", p)) == 0:
                raise SystemExit(f"port {p} is in use, so emulator-{port} is not ours: pass another --port")


def stop_emulator(dev, proc):
    """Only while our own process runs: once it has exited, the serial can be another session's."""
    if proc.poll() is None:
        dev.adb("emu", "kill", check=False)
        try:
            proc.wait(60)
        except subprocess.TimeoutExpired:
            proc.kill()


def boot(avd, port, work):
    refuse_taken_port(port)
    serial = f"emulator-{port}"
    emulator = SDK / "emulator/emulator"
    cmd = [str(emulator), "-avd", avd, "-port", str(port), "-no-window", "-no-audio", "-no-snapshot", "-wipe-data",
           "-no-boot-anim", "-gpu", "swiftshader_indirect", "-memory", "4096", "-tcpdump", str(work / "emu.pcap")]
    log(f"booting {avd} as {serial}")
    proc = subprocess.Popen(cmd, stdout=open(work / "emulator.log", "w"), stderr=subprocess.STDOUT,
                            stdin=subprocess.DEVNULL, start_new_session=True)
    dev = Device(serial)
    try:
        deadline = time.time() + 600
        while time.time() < deadline:
            booted = dev.sh("getprop sys.boot_completed", check=False).strip() == "1"
            if proc.poll() is not None:  # before trusting the answer: it can't be ours then
                raise SystemExit(f"the emulator exited (see {work / 'emulator.log'})")
            if booted:
                break
            time.sleep(3)
        else:
            raise SystemExit("the emulator did not boot in 10 minutes")
        dev.adb("root")
        time.sleep(3)
        dev.adb("wait-for-device")
    except BaseException:
        stop_emulator(dev, proc)
        raise
    return dev, proc


def wait_for_network(dev):
    """A validated default network, or the run would judge an app that couldn't have sent anything."""
    for _ in range(60):
        if "IS_VALIDATED" in dev.sh("dumpsys connectivity", check=False).split("Active default network", 1)[-1][:2000]:
            return
        time.sleep(2)
    raise SystemExit("the emulator has no validated network: no verdict (check the host's network and DNS)")


def package_of(apk):
    aapt2 = SDK / "build-tools/36.0.0/aapt2"
    out = subprocess.run([str(aapt2), "dump", "packagename", str(apk)], capture_output=True, text=True, check=True)
    return out.stdout.strip()


def phase_a(dev, pkg, wav):
    main = f"{pkg}/app.marmalade.stt.MainActivity"
    log("cold launch")
    dev.sh(f"am start -W -n {main}")
    log("setup guide")
    # Seven steps; which ones say Next or Skip depends on the image's keyboards and services.
    for _ in range(10):
        if dev.find("Try it", tries=1):
            break
        dev.tap("Get started|Next|Skip")
    dev.tap("Try it")
    log("Engines tab: use the staged engine")
    dev.tap("Engines")
    # Setup selects the installed engine (#244); "Use" shows only if another one is selected.
    if not dev.find("In use", tries=5):
        dev.tap("Use Parakeet 110M")
    log("Dictate: 8 s of (silent) dictation")
    dev.tap("Dictate")
    dev.tap("Start dictation")
    time.sleep(8)
    dev.tap("Stop dictation|Start dictation")
    log("Settings, About, privacy policy, licences")
    dev.tap("Settings")
    dev.swipe_up(4)
    dev.tap("About Marmalade STT")
    dev.tap("Privacy policy")
    dev.swipe_up(3)
    dev.adb("shell", "input", "keyevent", "BACK")
    time.sleep(1)
    dev.tap("Open-source licenses")
    dev.swipe_up(4)
    for _ in range(2):  # back to Settings, where the tabs are
        dev.adb("shell", "input", "keyevent", "BACK")
        time.sleep(1)
    dev.sh(f"am force-stop {PROBE}")
    log("voice keyboard in the probe's editor")
    ime = f"{pkg}/app.marmalade.stt.ime.VoiceInputService"
    dev.sh(f"ime enable {ime}")
    dev.sh(f"ime set {ime}")
    dev.sh("logcat -c")
    dev.sh(f"am start -n {PROBE}/.ProbeActivity --es scenario editor")
    for _ in range(30):
        if "MicCapture" in dev.sh("logcat -d -s MicCapture:I", check=False):
            break
        time.sleep(1)
    else:
        raise SystemExit("the voice keyboard never opened the mic (no MicCapture line in logcat)")
    time.sleep(8)
    dev.sh("input keyevent HOME")
    log("RecognitionService request with the calibration clip")
    dev.adb("push", str(wav), "/data/local/tmp/smoke.wav")
    dev.sh("chmod 644 /data/local/tmp/smoke.wav")
    dev.sh(f"am force-stop {PROBE}")
    dev.sh(f"run-as {PROBE} mkdir -p files")
    dev.sh(f"run-as {PROBE} cp /data/local/tmp/smoke.wav files/probe.wav")
    dev.sh("logcat -c")
    dev.sh(f"am start -n {PROBE}/.ProbeActivity --es scenario audioSource --es pkg {pkg}")
    for _ in range(90):
        probe_log = dev.sh("logcat -d -s RecognizerProbe:I", check=False)
        m = re.search(r"onResults \{results_recognition=\[([^\]]*)\]", probe_log)
        if m or "onError" in probe_log:
            break
        time.sleep(1)
    dev.sh("input keyevent HOME")
    if not m:
        raise SystemExit(f"the RecognitionService request gave no result:\n{probe_log[-2000:]}")
    return m.group(1)


def phase_c(dev, pkg, sampler, answer):
    """Launch to the notices opt-in card, answer it, relaunch: [(stage, new connections, new packets)]."""
    stages = []
    flows, packets = sampler.snapshot(), uid_packets(dev)

    def stage(name):
        nonlocal flows, packets
        now_flows, now_packets = sampler.snapshot(), uid_packets(dev)
        stages.append((name, {k: v for k, v in now_flows.items() if k not in flows}, now_packets - packets))
        flows, packets = now_flows, now_packets

    log("notices: launch to the opt-in card")
    dev.sh(f"am force-stop {pkg}")
    dev.sh(f"am start -W -n {pkg}/app.marmalade.stt.MainActivity")
    dev.tap("Dictate")
    if not dev.find("Yes") or not dev.find("No thanks"):
        raise SystemExit("UI: the notices opt-in card isn't on the Dictate tab (a -PnoticesUi build?)")
    time.sleep(10)
    stage("launch to the card")
    log(f"notices: {answer} on the opt-in card")
    dev.tap("Yes" if answer == "yes" else "No thanks")
    time.sleep(20)
    stage(f"answer {answer}")
    log("notices: relaunch")
    dev.sh(f"am force-stop {pkg}")
    dev.sh(f"am start -W -n {pkg}/app.marmalade.stt.MainActivity")
    time.sleep(20)
    dev.sh("input keyevent HOME")
    stage("relaunch the same day")
    return stages


def phase_b(dev, pkg, timeout):
    log(f"user-started download: {DOWNLOAD_ENGINE}")
    dev.sh(f"am start -n {pkg}/app.marmalade.stt.MainActivity")
    dev.tap("Engines")
    # Not recommended for an English phone: a row under "Other engines (N)", closed on a fresh install. Its
    # details dialog has the Download button, which starts at once.
    dev.scroll_to(r"Other engines \(\d+\)")
    dev.tap(r"Other engines \(\d+\)")
    dev.scroll_to(DOWNLOAD_ENGINE)
    dev.tap(DOWNLOAD_ENGINE)
    dev.tap("Download · .*")  # not the "Download size" label
    start = time.time()
    while time.time() - start < timeout:
        if dev.find("Remove", tries=1):  # the dialog's button once it is installed; Cancel until then
            log(f"downloaded in {time.time() - start:.0f} s")
            return True
        time.sleep(10)
    log(f"download not finished after {timeout} s; judging the connections so far")
    return False


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--avd", required=True)
    ap.add_argument("--apk", required=True, type=Path)
    ap.add_argument("--work", type=Path, default=Path("network-smoke-work"))
    ap.add_argument("--port", type=int, default=5556)
    ap.add_argument("--shell", action="append", default=[])
    ap.add_argument("--download-timeout", type=int, default=900)
    ap.add_argument("--notices", nargs="?", const="yes", choices=["yes", "no"],
                    help="also run part C, answering yes or no (an APK built with -PnoticesUi)")
    ap.add_argument("--skip-download", action="store_true", help="leave out part B (a rerun of A and C)")
    ap.add_argument("--keep-capture", action="store_true", help="keep <work>/emu.pcap (it holds the download)")
    a = ap.parse_args()
    work = a.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    for stale in ("emu.pcap", "conntrack.txt", "logcat.txt", "report.txt"):
        (work / stale).unlink(missing_ok=True)
    pkg = package_of(a.apk)
    engine_dir, files = engine_files(work)
    probe_apk = work / "recognizer-probe.apk"
    subprocess.run([str(ROOT / "tools/recognizer-probe/build.sh"), str(probe_apk)], check=True, capture_output=True)

    run_id = f"{int(time.time())}-{os.getpid()}"
    markers = {k: f"{k}-{run_id}.{MARKER_ZONE}" for k in ("install", "end-a")}
    dev, proc = boot(a.avd, a.port, work)
    report = [f"apk {a.apk.name} ({pkg}, sha256 {sha256(a.apk)})"]
    sampler = logcat = None
    try:
        # Wi-Fi off: the emulator's packet capture sees only its cellular interface.
        dev.sh("svc wifi disable")
        time.sleep(5)
        wait_for_network(dev)
        look_up(dev, markers["install"])
        dev.adb("install", "-g", str(a.apk))
        dev.adb("install", "-g", str(probe_apk))
        # pm matches substrings (app.marmalade.stt would match the probe too).
        uid = re.search(rf"^package:{re.escape(pkg)} uid:(\d+)", dev.sh(f"pm list packages -U {pkg}"), re.M).group(1)
        report.append(f"app uid {uid}")
        watch_uid(dev, uid)
        sampler = ConntrackSampler(dev, work / "conntrack.txt").start()
        logcat = subprocess.Popen([ADB, "-s", dev.serial, "logcat", "-v", "time"], stdout=open(work / "logcat.txt", "w"),
                                  stderr=subprocess.STDOUT)
        stage_engine(dev, pkg, uid, engine_dir, files)
        for cmd in a.shell:
            dev.sh(cmd)

        transcript = phase_a(dev, pkg, ROOT / "app/src/main/assets/calibration/speech.wav")
        time.sleep(10)
        packets_a, flows_a = uid_packets(dev), sampler.snapshot()
        pass_a = packets_a == 0 and not flows_a and transcript.strip() != ""
        look_up(dev, markers["end-a"])
        report += [f"A offline use: app packets {packets_a}, connections {len(flows_a)}, "
                   f"RecognitionService transcript {transcript!r}: {'PASS' if pass_a else 'FAIL'}"]
        log(report[-1])

        wait_for_network(dev)
        stages_c = phase_c(dev, pkg, sampler, a.notices) if a.notices else None
        packets_before_b, flows_before_b = uid_packets(dev), sampler.snapshot()
        finished = None
        if not a.skip_download:
            finished = phase_b(dev, pkg, a.download_timeout)
            time.sleep(3)
        packets_b = uid_packets(dev) - packets_before_b
        flows_b = {k: v for k, v in sampler.snapshot().items() if k not in flows_before_b}
    finally:
        if sampler:
            sampler.stop.set()
        if logcat:
            logcat.terminate()
        stop_emulator(dev, proc)

    # The capture is complete once the emulator has exited.
    sni, names, queries = capture(work / "emu.pcap")
    if not a.keep_capture:
        (work / "emu.pcap").unlink()
    def judge(flows, hosts, refusal):
        """A report line per connection; returns the destinations not among hosts."""
        bad = []
        for proto, src, sport, dst, dport in sorted(flows, key=flows.get):
            name = sni.get((src, sport, dst, dport))
            seen, how = ({name}, "SNI") if name else (names.get(dst, set()), "DNS answer")
            verdict = "ok" if seen and seen <= hosts else refusal
            if verdict != "ok":
                bad.append(dst)
            report.append(f"  {proto} {dst}:{dport} {', '.join(sorted(seen)) + f' ({how})' if seen else '(no SNI or DNS name)'}: {verdict}")
        return bad

    pass_c = True
    for name, flows, packets in stages_c or []:
        report.append(f"C notices, {name}: app packets {packets}, connections {len(flows)}")
        if name == "answer yes":
            pass_c &= bool(flows) and not judge(flows, {NOTICES_HOST}, f"NOT {NOTICES_HOST}")
        else:
            pass_c &= packets == 0 and not judge(flows, set(), "NOTHING MAY BE SENT HERE")
    if stages_c:
        report.append(f"C ({a.notices}): {'PASS' if pass_c else 'FAIL'}")
    if a.skip_download:
        report.append(f"B skipped (--skip-download); app packets after C {packets_b}, connections {len(flows_b)}")
        bad = judge(flows_b, set(), "NOTHING MAY BE SENT HERE")
    else:
        report.append(f"B download ({'finished' if finished else 'not finished'}): app packets {packets_b}, "
                      f"connections {len(flows_b)}")
        bad = judge(flows_b, CATALOG_HOSTS, "NOT A CATALOG HOST")
    for (proto, src, sport, dst, dport) in sorted(flows_a, key=flows_a.get):
        name = sni.get((src, sport, dst, dport)) or ", ".join(sorted(names.get(dst, ()))) or "?"
        report.append(f"  A connection: {proto} {dst}:{dport} {name}")
    # DNS lookups go out from Android's resolver, not from the app's UID, so the counters above can't see a
    # lookup the app makes without connecting. List the names looked up during part A instead.
    # The run's marker lookups bound the window on the capture's own clock.
    at = {k: min((t for t, n in queries if n == m), default=None) for k, m in markers.items()}
    if None in at.values():
        pass_dns = False
        report.append("A DNS: the capture holds no lookup of the run's marker names, so it saw no DNS: FAIL")
    else:
        first_seen = {}
        for t, n in sorted(queries):
            if t <= at["end-a"] and not n.endswith(MARKER_ZONE):
                first_seen.setdefault(n, t - at["install"])
        report.append("A DNS lookups from the boot to the end of part A (first time, from the app's install): " +
                      (", ".join(f"{n} {d:+.0f} s" for n, d in sorted(first_seen.items(), key=lambda i: i[1])) or "none"))
        # Every lookup in the window counts, also of a name the image already looked up at boot.
        judged = sorted({n for t, n in queries if at["install"] <= t <= at["end-a"] and not n.endswith(MARKER_ZONE)})
        unexplained = [n for n in judged if n not in SYSTEM_NAMES]
        pass_dns = not unexplained
        report.append(f"A DNS from the install on: Android's own {', '.join(n for n in judged if n in SYSTEM_NAMES) or 'none'}; "
                      f"others {', '.join(unexplained) or 'none'}: {'PASS' if pass_dns else 'FAIL'}")
    pass_b = not bad if a.skip_download else packets_b > 0 and bool(flows_b) and not bad
    report.append(f"B: {'skipped' if a.skip_download else 'PASS' if pass_b else 'FAIL'}")
    ok = pass_a and pass_dns and pass_b and pass_c
    report.append("NETWORK SMOKE " + ("PASS" if ok else "FAIL") + (" (part B skipped: not a release check)" if a.skip_download else ""))
    (work / "report.txt").write_text("\n".join(report) + "\n")
    print("\n".join(report))
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
