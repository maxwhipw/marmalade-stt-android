#!/usr/bin/env python3
"""Download keyboards.json's APKs from F-Droid into a cache dir, checked against their sha256.

  python3 fetch_keyboards.py <dir>
"""
import hashlib
import json
import os
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
BASES = ("https://f-droid.org/repo/", "https://f-droid.org/archive/")


def sha256(path: str) -> str:
    with open(path, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def fetch(name: str, want: str, out: str) -> None:
    path = os.path.join(out, name)
    if os.path.exists(path) and sha256(path) == want:
        return
    for base in BASES:
        try:
            urllib.request.urlretrieve(base + name, path + ".part")
            break
        except urllib.error.HTTPError as e:
            if e.code != 404 or base == BASES[-1]:
                raise
    got = sha256(path + ".part")
    if got != want:
        os.remove(path + ".part")
        raise SystemExit(f"{name}: sha256 is {got}, keyboards.json says {want}")
    os.replace(path + ".part", path)
    print(f"downloaded {name}")


if __name__ == "__main__":
    os.makedirs(sys.argv[1], exist_ok=True)
    with open(os.path.join(HERE, "keyboards.json"), encoding="utf-8") as f:
        for apk in json.load(f)["apks"]:
            fetch(apk["file"], apk["sha256"], sys.argv[1])
