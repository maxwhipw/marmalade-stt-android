#!/usr/bin/env python3
"""Reproduce a model download whose CDN host is blocked, on an emulator (#216).

Runs on the machine the emulator runs on. Each scenario blocks the download a
different way, taps Download (and the confirm dialog, where there is one) on
the engine card, then reads the screen about once a second until the error
message shows or --timeout passes. It writes, under --out/<scenario>/:
timeline.tsv (seconds since the tap, then the screen's texts that weren't
there before the tap), logcat.txt (the installer's lines), dns.log (what the
resolver was asked) and screenshots at the first read and at the error.

Scenarios (an AOSP `default` image, Wi-Fi off, `adb root`):
  dns-nxdomain  the resolver answers NXDOMAIN for the CDN host (Pi-hole/AdGuard "NXDOMAIN" mode)
  dns-zero      the resolver answers 0.0.0.0 / :: for it (Pi-hole's default "null" mode, AdGuard's)
  drop          packets to GitHub's CDN range are silently dropped (a firewall that drops)
  drop-hold     the same drop, watched for --hold-seconds past the first message (#233 round 2): across
                the retries the "can't reach" line must never leave, nor the CDN's name once it shows
                (HOLD OK / HOLD FAIL, with the retries counted from logcat)
  app-firewall  every packet from the app is rejected (a firewall app, GrapheneOS's Network toggle)
  control       nothing blocked; it taps Cancel once bytes arrive
  slow          nothing blocked, the emulator's link throttled (--slow-speed, EDGE by default, #233):
                it watches the progress for --slow-seconds, expecting no "can't reach" or "stalled"
                message (one is recorded as STUCK SHOWN, then SLOW FAIL), then taps Cancel
  stall         nothing blocked until bytes arrive; then the CDN's packets are dropped both ways
                (#233): it times "Download stalled", lifts the drop, times the recovery (the message
                gone, the progress moving), then taps Cancel

Since #233 a stuck download says so while it keeps retrying ("Can't reach the download
server. Still trying" / "Download stalled. Still trying"); that is the first message for the
blocked scenarios, and the run stops there (Cancel before the block is lifted).

DNS for every scenario goes through a dnsmasq on the host's loopback (the
guest's port-53 traffic is DNATed to 10.0.2.2, the emulator's alias for the
host loopback), so the scenarios differ only in the block itself.

The engine card is found by its title (--engine) on the screen the app is on
(the setup guide's model step or the Engines tab); open it before the run, or
pass --fresh to clear the app's data and walk the setup guide there before
each scenario (an AOSP image's guide: Get started, Skip the microphone).

Needs: an x86_64 debug build installed (`assembleFdroidDebug -PabiFilters=x86_64`),
an AVD on `system-images;android-35;default;x86_64`, `adb` on PATH, and
`dnsmasq` on the host (run unprivileged; it forwards to systemd-resolved at
127.0.0.53). Example:

    python3 -I run.py dns-nxdomain dns-zero app-firewall --fresh --serial emulator-5580 --out out
    python3 -I run.py drop --fresh --timeout 480 --serial emulator-5580 --out out

Every blocked scenario stops at the first downloaded byte (and says so), so a
stale DNS cache or a hole in the block never fetches a whole engine. What #216
measured (Parakeet 110M, 137 MB): every block showed "0 of 137 MB" (0 % on the
Engines tab) until the message; DNS (either answer) and the app firewall took
about 40 s, the silent drop about 5.7 min. #233's numbers are in docs/ARCHITECTURE.md
under the installer.
"""

import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET  # our own emulator's uiautomator dump, not untrusted input
from pathlib import Path

CDN_HOST = "release-assets.githubusercontent.com"
CDN_RANGE = "185.199.108.0/22"  # GitHub's Fastly range; github.com itself is elsewhere
# The download's error sentence in English: the plain one, or since #215 one that names the host.
FAILURE_MESSAGE = re.compile(r"The download was interrupted|Couldn't find the download server|Couldn't connect to "
                             r"|didn't answer\.|Couldn't open a secure connection|answered with an error"
                             r"|sent something other than the model file")
# Since #233: the running download's "still trying" lines.
STUCK_MESSAGE = re.compile(r"Can't reach the download server|Download stalled")
STALLED = re.compile(r"Download stalled")
SCENARIOS = ["dns-nxdomain", "dns-zero", "drop", "drop-hold", "app-firewall", "control", "slow", "stall"]
STALL_RULES = [("filter", "OUTPUT", f"-d {CDN_RANGE} -p tcp -j DROP"), ("filter", "INPUT", f"-s {CDN_RANGE} -p tcp -j DROP")]
PROGRESS = re.compile(r"\b([\d.]+) of ")


class Adb:
    def __init__(self, serial):
        self.serial = serial

    def run(self, *args, check=True, timeout=60):
        out = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, text=True,
                             timeout=timeout, stdin=subprocess.DEVNULL)
        if check and out.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)}: {out.stderr.strip() or out.stdout.strip()}")
        return out.stdout

    def sh(self, cmd, check=True, timeout=60):
        return self.run("shell", cmd, check=check, timeout=timeout)


def guest_rules(scenario, uid, dns_port):
    """The guest iptables rules for a scenario: (table, chain, rule) triples."""
    rules = [("nat", "OUTPUT", f"-p {proto} --dport 53 -j DNAT --to-destination 10.0.2.2:{dns_port}")
             for proto in ("udp", "tcp")]
    if scenario in ("drop", "drop-hold"):
        rules.append(("filter", "OUTPUT", f"-d {CDN_RANGE} -p tcp --dport 443 -j DROP"))
    if scenario == "app-firewall":
        rules.append(("filter", "OUTPUT", f"-m owner --uid-owner {uid} -j REJECT"))
    return rules


def apply_rules(adb, rules, add):
    for table, chain, rule in rules:
        if add:
            adb.sh(f"iptables -t {table} -I {chain} {rule}")
        else:
            # Delete every copy; a missing rule is not an error.
            while adb.sh(f"iptables -t {table} -C {chain} {rule} && echo y", check=False).strip() == "y":
                adb.sh(f"iptables -t {table} -D {chain} {rule}")


def start_dnsmasq(scenario, port, log):
    args = ["dnsmasq", "-k", "-C", "/dev/null", "--no-resolv", "--no-hosts", "--server=127.0.0.53",
            f"--port={port}", "--listen-address=127.0.0.1", "--bind-interfaces", "--no-dhcp-interface=lo",
            "--cache-size=0", "--log-queries", f"--log-facility={log}", f"--pid-file={log}.pid"]
    if scenario == "dns-nxdomain":
        args.append(f"--address=/{CDN_HOST}/")
    elif scenario == "dns-zero":
        args.append(f"--address=/{CDN_HOST}/#")
    proc = subprocess.Popen(args, stdin=subprocess.DEVNULL)
    time.sleep(1)
    if proc.poll() is not None:
        raise RuntimeError(f"dnsmasq exited with {proc.returncode}")
    return proc


def dump(adb):
    """The screen's uiautomator tree, or None when the dump failed (it does during animations)."""
    adb.sh("rm -f /sdcard/u216.xml", check=False)
    adb.sh("uiautomator dump /sdcard/u216.xml >/dev/null", check=False)
    xml = adb.sh("cat /sdcard/u216.xml", check=False)
    try:
        return ET.fromstring(xml[xml.index("<?xml"):])
    except (ET.ParseError, ValueError):
        return None


def screenshot(adb, path):
    path.write_bytes(subprocess.run(["adb", "-s", adb.serial, "exec-out", "screencap", "-p"],
                                    capture_output=True, timeout=30, stdin=subprocess.DEVNULL).stdout)


def nodes(root):
    return [] if root is None else list(root.iter("node"))


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def find_text(root, pattern):
    return [n for n in nodes(root) if re.search(pattern, n.get("text", ""))]


def screen_texts(root):
    return [n.get("text") for n in nodes(root) if n.get("text")]


def tap(adb, node):
    x1, y1, x2, y2 = bounds(node)
    adb.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")


def start_download(adb, engine):
    """Tap the Download (or Retry, Resume) button below the engine's title, then a confirm dialog's Download.

    Returns (the tap's time, the screen's texts before the tap).
    """
    root = dump(adb)
    titles = find_text(root, f"^{re.escape(engine)}$")
    if not titles:
        raise RuntimeError(f"'{engine}' isn't on screen; open a screen that lists it first")
    ty = bounds(titles[0])[1]
    buttons = sorted((n for n in find_text(root, r"^(Download( · .*)?|Retry|Resume)$") if bounds(n)[1] > ty),
                     key=lambda n: bounds(n)[1])
    if not buttons:
        raise RuntimeError(f"no Download, Retry or Resume button below '{engine}'")
    # The error and its Retry button may already show from the last run; they still count when they come back.
    before = [t for t in screen_texts(root) if not FAILURE_MESSAGE.search(t) and t != "Retry"]
    tap(adb, buttons[0])
    t0 = time.monotonic()
    time.sleep(1)
    root = dump(adb)
    if find_text(root, r"^Download .*[?]$"):  # the Engines tab asks first; the setup guide doesn't
        tap(adb, find_text(root, r"^Download$")[-1])
        t0 = time.monotonic()
    return t0, before


def fresh_start(adb, package, engine):
    """Clear the app's data (and any partial download), launch it and walk the setup guide to its model step."""
    adb.sh(f"pm clear {package}")
    adb.sh(f"monkey -p {package} -c android.intent.category.LAUNCHER 1 >/dev/null")
    for _ in range(40):
        time.sleep(1)
        root = dump(adb)
        if find_text(root, f"^{re.escape(engine)}$") and find_text(root, r"^Download · "):
            return
        step = find_text(root, r"^(Get started|Skip)$")
        if step:
            tap(adb, step[0])
    raise RuntimeError(f"the setup guide's model step with '{engine}' didn't show")


def cancel_download(adb):
    """Tap the download's Cancel; a long message (the named host and the Import hint) can push it below the fold."""
    for _ in range(4):
        cancel = find_text(dump(adb), r"^Cancel$")
        if cancel:
            tap(adb, cancel[0])
            return True
        adb.sh("input swipe 540 1800 540 900 300")
        time.sleep(1)
    return False


def run(args, scenario):
    adb = Adb(args.serial)
    # Wi-Fi off: the data toggle below then gives a new network with an empty resolver cache,
    # and the app's traffic all goes over the one network these rules were tested on.
    adb.sh("svc wifi disable")
    for _ in range(20):
        if "inet " not in adb.sh("ip -4 addr show wlan0", check=False):
            break
        time.sleep(1)
    else:
        raise RuntimeError("Wi-Fi is still up")
    out = Path(args.out).resolve() / scenario  # dnsmasq needs an absolute log path
    out.mkdir(parents=True, exist_ok=True)
    uid = re.search(r"uid:(\d+)", adb.sh(f"pm list packages -U {args.package}")).group(1)
    rules = guest_rules(scenario, uid, args.dns_port)
    dns = start_dnsmasq(scenario, args.dns_port, str(out / "dns.log"))
    settled = False  # set before anything can fail, or the cleanup below can't run and dnsmasq stays up
    blocked = scenario not in ("control", "slow", "stall")
    try:
        if args.fresh:
            fresh_start(adb, args.package, args.engine)
        apply_rules(adb, rules, add=True)
        if scenario == "slow":
            adb.run("emu", "network", "speed", args.slow_speed)
        # A new mobile network = an empty resolver cache (no flush command on API 35).
        adb.sh("svc data disable; sleep 2; svc data enable")
        time.sleep(8)
        adb.sh("logcat -c", check=False)
        t0, before = start_download(adb, args.engine)
        timeline, shot, last = [], False, None
        stall_at = recovered_from = None  # stall: when the drop went in, and when it was lifted
        progress_at_lift = None
        held_from = named_at = None  # drop-hold: the first message, and when the CDN was first named
        flaps = []
        while time.monotonic() - t0 < args.timeout:
            root = dump(adb)
            t = time.monotonic() - t0
            line = " | ".join(x for x in screen_texts(root) if x not in before)
            if root is not None and line != last:
                timeline.append(f"{t:.1f}\t{line}")
                print(f"{scenario} {t:6.1f}s {line}", flush=True)
                last = line
            if not shot and root is not None:
                screenshot(adb, out / "1-first.png")
                shot = True
            if scenario == "drop-hold" and root is not None:
                if STUCK_MESSAGE.search(line):
                    if held_from is None:
                        held_from = t
                        screenshot(adb, out / "2-stuck.png")
                        timeline.append(f"{t:.1f}\tFIRST MESSAGE")
                        print(f"{scenario}: first message at {t:.1f} s", flush=True)
                    if named_at is None and CDN_HOST in line:
                        named_at = t
                        screenshot(adb, out / "3-named.png")
                        timeline.append(f"{t:.1f}\tNAMED the CDN")
                        print(f"{scenario}: CDN named at {t:.1f} s", flush=True)
                if held_from is not None and (not STUCK_MESSAGE.search(line) or (named_at is not None and CDN_HOST not in line)):
                    flaps.append(t)
                    timeline.append(f"{t:.1f}\tFLAP: {line}")
                if re.search(r"\b[1-9][\d.]* of ", line):
                    timeline.append(f"{t:.1f}\tUNEXPECTED BYTES: the block didn't hold")
                    print(f"{scenario}: UNEXPECTED BYTES, cancelled", flush=True)
                    break
                if held_from is not None and t - held_from >= args.hold_seconds:
                    screenshot(adb, out / "4-held.png")
                    verdict = f"HOLD FAIL: flapped at {', '.join(f'{x:.1f}' for x in flaps)} s" if flaps else "HOLD OK: never flapped"
                    timeline.append(f"{t:.1f}\t{verdict} over {args.hold_seconds:.0f} s")
                    print(f"{scenario}: {verdict}", flush=True)
                    break
                time.sleep(0.5)
                continue
            # Since #233 the host sentence also shows under a running, retrying download: the
            # "still trying" line comes first, and only without it is the sentence a failure.
            if blocked and STUCK_MESSAGE.search(line):
                # The first message (#233): the download says so and keeps trying. Cancel, then lift the block.
                screenshot(adb, out / "2-stuck.png")
                timeline.append(f"{t:.1f}\tFIRST MESSAGE")
                print(f"{scenario}: first message at {t:.1f} s", flush=True)
                break
            if FAILURE_MESSAGE.search(line) and not STUCK_MESSAGE.search(line):
                screenshot(adb, out / "2-error.png")
                settled = True
                break
            progress = PROGRESS.search(line)
            if scenario == "slow":
                # Recorded, not fatal: how long a slow link's opening (DNS, two TLS handshakes, the
                # redirect) takes decides whether "can't reach" shows before the first byte.
                if STUCK_MESSAGE.search(line) and "STUCK SHOWN" not in "".join(timeline):
                    timeline.append(f"{t:.1f}\tSTUCK SHOWN on a slow link")
                if t >= args.slow_seconds:
                    screenshot(adb, out / "2-slow.png")
                    shown = "STUCK SHOWN" in "".join(timeline)
                    verdict = "SLOW FAIL: progress, but a stuck message showed" if shown else "SLOW OK: progress, no stuck message"
                    timeline.append(f"{t:.1f}\t{verdict} in {args.slow_seconds:.0f} s")
                    print(f"{scenario}: {verdict.split(':')[0]} after {t:.0f} s", flush=True)
                    break
                time.sleep(0.5)
                continue
            if scenario == "stall":
                if stall_at is None and progress and float(progress.group(1)) > 0:
                    apply_rules(adb, STALL_RULES, add=True)
                    stall_at = time.monotonic()
                    timeline.append(f"{t:.1f}\tDROP IN (bytes were flowing)")
                    print(f"{scenario} {t:6.1f}s drop in", flush=True)
                elif stall_at is not None and recovered_from is None and STALLED.search(line):
                    s = time.monotonic() - stall_at
                    screenshot(adb, out / "2-stalled.png")
                    timeline.append(f"{t:.1f}\tSTALLED shown {s:.1f} s after the drop; lifting it")
                    print(f"{scenario}: stalled shown {s:.1f} s after the drop", flush=True)
                    apply_rules(adb, STALL_RULES, add=False)
                    recovered_from = time.monotonic()
                    progress_at_lift = progress.group(1) if progress else None
                elif recovered_from is not None and not STUCK_MESSAGE.search(line) and progress \
                        and progress.group(1) != progress_at_lift:
                    r = time.monotonic() - recovered_from
                    screenshot(adb, out / "3-recovered.png")
                    timeline.append(f"{t:.1f}\tRECOVERED {r:.1f} s after the lift")
                    print(f"{scenario}: recovered {r:.1f} s after the lift", flush=True)
                    break
                time.sleep(0.5)
                continue
            if re.search(r"\b[1-9][\d.]* of ", line):
                # Bytes arrived: the end of a control run; in a blocked one, a stale DNS cache or a hole.
                # Either way stop at once rather than fetch the whole engine.
                screenshot(adb, out / "2-progress.png")
                if scenario != "control":
                    timeline.append(f"{t:.1f}\tUNEXPECTED BYTES: the block didn't hold")
                    print(f"{scenario}: UNEXPECTED BYTES, cancelled", flush=True)
                break
            time.sleep(0.5)
        else:
            timeline.append(f"{args.timeout:.0f}\tTIMEOUT")
        (out / "timeline.tsv").write_text("\n".join(timeline) + "\n")
        log = adb.run("logcat", "-d", "-v", "time", "-s", "ModelInstaller", "UrlHttpFetcher", "ModelDownloads",
                      check=False)
        (out / "logcat.txt").write_text(log)
        if scenario == "drop-hold":
            retries = len(re.findall(r" stuck \(", log))
            (out / "timeline.tsv").write_text("\n".join(timeline) + f"\nRETRIES {retries} (stuck attempts in logcat)\n")
            print(f"{scenario}: {retries} stuck attempts retried", flush=True)
    finally:
        # Never lift the block under a running download: it would carry on for real.
        if not settled and not cancel_download(adb):
            print(f"{scenario}: no Cancel button found; check the download stopped", flush=True)
        apply_rules(adb, rules, add=False)
        apply_rules(adb, STALL_RULES, add=False)
        if scenario == "slow":
            adb.run("emu", "network", "speed", "full", check=False)
        dns.terminate()
        dns.wait(timeout=10)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("scenarios", nargs="+", choices=SCENARIOS)
    p.add_argument("--serial", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--package", default="app.marmalade.stt.debug")
    p.add_argument("--engine", default="Parakeet 110M")
    p.add_argument("--dns-port", type=int, default=15353)
    p.add_argument("--timeout", type=float, default=420,
                   help="seconds; since #233 a blocked run stops at its first message (about 10 s for 'drop')")
    p.add_argument("--slow-speed", default="edge", help="the emulator's network speed for 'slow' (gsm, edge, umts, hsdpa, …)")
    p.add_argument("--hold-seconds", type=float, default=200,
                   help="how long 'drop-hold' watches after the first message (2+ retries of a silent drop)")
    p.add_argument("--slow-seconds", type=float, default=90, help="how long 'slow' watches the progress")
    p.add_argument("--fresh", action="store_true",
                   help="clear the app's data and walk the setup guide to its model step before each scenario")
    args = p.parse_args()
    Adb(args.serial).run("root")
    time.sleep(3)
    for s in args.scenarios:
        run(args, s)


if __name__ == "__main__":
    sys.exit(main())
