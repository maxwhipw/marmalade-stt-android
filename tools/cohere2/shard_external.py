"""Split an ONNX graph's external weights into files under a size limit (#199).

GitHub release assets must be under 2 GiB, and the 2B int8 encoder keeps 2.25 GB of weights in one
`encoder.onnx.data`. This rewrites the graph's external-data entries so its tensors go, unchanged and in the
same order, into `<graph>.data`, `<graph>.data1`, ... each at most --max-bytes; ONNX Runtime finds each file
by the name in the entry, next to the graph. Only the graph file and the data files change; the tensors'
bytes don't, so the model computes exactly what it did.

    python tools/cohere2/shard_external.py --src int8/encoder.onnx --out app-int8/encoder.onnx
"""

import argparse
from pathlib import Path

import onnx
from onnx.external_data_helper import ExternalDataInfo

# GitHub's limit is 2 GiB per release asset; stay well under it.
DEFAULT_MAX_BYTES = 1_900_000_000
ALIGN = 4096  # page-aligned offsets, so a runtime may memory-map each tensor


def shard(src: Path, out: Path, max_bytes: int = DEFAULT_MAX_BYTES) -> list[Path]:
    m = onnx.load(str(src), load_external_data=False)
    tensors = [t for t in m.graph.initializer if t.data_location == onnx.TensorProto.EXTERNAL]
    if not tensors:
        raise SystemExit(f"{src} has no external data")
    names = [out.name + ".data" + (str(i) if i else "") for i in range(64)]
    shard_i, pos, writers, handles = 0, 0, [], {}  # handles: the source data files, open for reading
    try:
        for t in tensors:
            info = ExternalDataInfo(t)
            length = info.length
            if pos and pos + length > max_bytes:
                shard_i, pos = shard_i + 1, 0
            if shard_i == len(writers):
                writers.append(open(out.parent / names[shard_i], "wb"))
            w = writers[shard_i]
            pad = (-pos) % ALIGN
            w.write(b"\0" * pad)
            pos += pad
            location = src.parent / info.location
            h = handles.get(location) or handles.setdefault(location, open(location, "rb"))
            h.seek(info.offset or 0)
            data = h.read(length)
            assert len(data) == length, t.name
            w.write(data)
            del t.external_data[:]
            for k, v in (("location", names[shard_i]), ("offset", str(pos)), ("length", str(length))):
                t.external_data.add(key=k, value=v)
            pos += length
    finally:
        for f in writers + list(handles.values()):
            f.close()
    onnx.save_model(m, str(out))
    return [out] + [out.parent / names[i] for i in range(len(writers))]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--max-bytes", type=int, default=DEFAULT_MAX_BYTES)
    a = ap.parse_args()
    if a.out.parent.resolve() == a.src.parent.resolve():
        raise SystemExit("--out must be in another directory than --src")
    a.out.parent.mkdir(parents=True, exist_ok=True)
    for p in shard(a.src, a.out, a.max_bytes):
        print(p.name, p.stat().st_size)


if __name__ == "__main__":
    main()
