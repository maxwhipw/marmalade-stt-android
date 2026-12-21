"""Download the engines' pinned files into $WORK/models/<engine id>/ and check sha256.

Files are stored flat under their basename, as the app installs them. A file
already present with the right hash is kept, so you can pre-seed the directory
(e.g. rsync from another machine's model cache) and only fetch what's missing.

    python -m asrbench.fetch_models --work $WORK [engine ids...]
"""

import argparse
import hashlib
import shutil
import sys
import tarfile
import urllib.request
from pathlib import Path

from .engines import BY_ID, ENGINES, Engine

# No personal identifier in requests (#175: the research-bot convention).
USER_AGENT = "marmalade-research-bot"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download(url: str, dest: Path, sha: str) -> None:
    """`url` to `dest` through a .part file, kept only if its sha256 is `sha`."""
    part = dest.with_name(dest.name + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req) as r, part.open("wb") as w:
        shutil.copyfileobj(r, w, 1 << 20)
    got = sha256(part)
    if got != sha:
        part.unlink()
        sys.exit(f"sha256 mismatch for {dest}: {got}")
    part.rename(dest)


def ok(dest: Path, f) -> bool:
    return dest.is_file() and dest.stat().st_size == f.size and sha256(dest) == f.sha256


def extract(engine: Engine, out: Path) -> None:
    """engine.archive: download it, check it, and extract engine.files by name (flat), then delete it."""
    url, sha, size = engine.archive
    tarball = out / url.rsplit("/", 1)[-1]
    print(f"fetch {engine.id}: {tarball.name} ({size / 1e6:.0f} MB)", flush=True)
    download(url, tarball, sha)
    wanted = {f.name for f in engine.files}
    with tarfile.open(tarball) as t:
        for m in t.getmembers():
            name = m.name.rsplit("/", 1)[-1]
            if m.isfile() and name in wanted:
                with t.extractfile(m) as r, (out / name).open("wb") as w:
                    shutil.copyfileobj(r, w, 1 << 20)
    tarball.unlink()


def fetch(engine: Engine, models: Path) -> None:
    out = models / engine.id
    out.mkdir(parents=True, exist_ok=True)
    if engine.archive and not all(ok(out / f.name, f) for f in engine.files):
        extract(engine, out)
        bad = [f.name for f in engine.files if not ok(out / f.name, f)]
        if bad:
            sys.exit(f"{engine.id}: {bad} missing from its archive or differ")
    for f in engine.files:
        dest = out / f.name
        if ok(dest, f):
            continue
        if engine.converted:
            sys.exit(f"{engine.id}/{f.name} is missing or differs: build it with its converter "
                     f"(tools/parakeet-ultra/convert.py, tools/transcribepsy/export.py, tools/gigaam/export.py, "
                     f"tools/asr-bench/int8_206.py) and copy the output to {out}")
        print(f"fetch {engine.id}/{f.name} ({f.size / 1e6:.0f} MB)", flush=True)
        download(engine.url(f), dest, f.sha256)
    print(f"ok {engine.id}", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("engines", nargs="*", help="engine ids (default: all)")
    args = ap.parse_args()
    for e in [BY_ID[i] for i in args.engines] or ENGINES:
        fetch(e, args.work / "models")


if __name__ == "__main__":
    main()
