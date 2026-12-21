"""Meeting-notes pilot (#197): transcribe a long multi-speaker recording and compare diarisers.

Stages, each a subcommand that reads the recording (any format miniaudio decodes: MP3, WAV, FLAC) or an
earlier stage's output in OUT:

  python pilot.py asr  REC OUT --model-dir D      # Parakeet TDT v3 words with timestamps -> OUT/words.jsonl
  python pilot.py p0   REC OUT --campplus F       # P0 stand-in diariser -> OUT/p0.rttm
  ./nemotron.sh        REC.wav OUT                 # N: Nemotron 3 Diarization (NeMo-Speech.cpp) -> OUT/n.rttm
  python pyannote_run.py REC OUT --pipeline-dir D  # P: pyannote community-1 -> OUT/p.rttm
  python pilot.py assign OUT --rttm OUT/n.rttm    # words -> speakers -> OUT/n.words.jsonl
  python pilot.py ref    OUT --spec LABELS.json --ref REF.json [--answers STATE.json]
                                                 # hand labels on the words -> reference turns
  python pilot.py score  OUT --ref REF.json --rttm OUT/n.rttm [--rttm ...]   # excerpt metrics

ASR: the app's Silero VAD settings cut the recording into utterances of at most 28 s; each is decoded with
the app's 0.6 s pre-roll and 0.3 s of trailing zeros, as asr-bench does. Words come from the model's own
token timestamps and durations (a token starting with a space starts a word).

P0 is NOT pyannote. It is a pipeline in the same style built only from files already vetted for us: Silero
VAD (speech regions), CAM++ speaker embeddings on 1.5 s windows every 0.75 s, and spectral clustering whose
speaker count comes from the eigengap (after 3D-Speaker's recipe: p-pruned cosine affinity, at most 15
speakers, clusters under 4 windows folded into their nearest neighbour, clusters whose centroids are closer
than cosine 0.8 merged; 3D-Speaker itself switches to UMAP + HDBSCAN for long recordings, which P0 doesn't).
It has no overlap detection: one speaker per instant.

Scoring is DER-style with no collar on 10 ms frames, over the reference's excerpts only (see score()).
"""
from __future__ import annotations

import argparse
import json
import os
import resource
import sys
import time
from pathlib import Path

import numpy as np

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")  # ORT >= 1.29 phones home; the bench venv pins 1.28
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))

SR = 16_000
FRAME = 0.01  # scoring resolution, s
PRE_ROLL = 0.6  # StreamingSession's offline pre-roll, s


# ---------------------------------------------------------------- audio and files

def load_audio(path: Path) -> np.ndarray:
    import miniaudio

    d = miniaudio.decode_file(str(path), output_format=miniaudio.SampleFormat.SIGNED16, nchannels=1,
                              sample_rate=SR)
    return np.frombuffer(d.samples, dtype=np.int16).astype(np.float32) / 32768.0


def read_rttm(path: Path) -> list[tuple[float, float, str]]:
    """(start, end, speaker) per RTTM SPEAKER line."""
    turns = []
    for line in path.read_text().splitlines():
        f = line.split()
        if f and f[0] == "SPEAKER":
            start, dur = float(f[3]), float(f[4])
            turns.append((start, start + dur, f[7]))
    return sorted(turns)


def write_rttm(path: Path, turns: list[tuple[float, float, str]], rec: str = "rec") -> None:
    path.write_text("".join(f"SPEAKER {rec} 1 {s:.3f} {e - s:.3f} <NA> <NA> {spk} <NA> <NA>\n"
                            for s, e, spk in turns))


def write_meta(path: Path, t0: float, **extra) -> None:
    """Wall time and peak RSS of this process (the stage's own cost), plus anything the stage adds."""
    meta = {"wall_s": round(time.monotonic() - t0, 2),
            "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024, 1), **extra}
    path.write_text(json.dumps(meta, indent=1) + "\n")


def vad_segments(samples: np.ndarray, min_silence: float):
    """Silero (the app's bundled model and settings, min silence changed) over the whole recording:
    [(start_sample, end_sample)]."""
    from asrbench import backends as B
    from asrbench.session import feed_vads

    vad = B.silero_vad(HERE.parent.parent / "app/src/main/assets/vad/silero_vad.onnx", min_silence)
    out = []

    def drain():
        while not vad.empty():
            seg = vad.front
            out.append((seg.start, seg.start + len(seg.samples)))
            vad.pop()

    w = B.VAD_WINDOW_SIZE
    for i in range(0, len(samples) - w + 1, w):
        feed_vads(vad, samples[i:i + w])  # the app's fresh model state at each segment end (#239)
        drain()
    vad.flush()
    drain()
    return out


# ---------------------------------------------------------------- ASR

def tokens_to_words(tokens, starts, durations, offset: float) -> list[dict]:
    """Model tokens with start times and durations (s, relative to the decoded audio) -> words with
    absolute times. A token starting with "▁" (sherpa-onnx turns it into a space) opens a word."""
    words: list[dict] = []
    for tok, st, du in zip(tokens, starts, durations):
        st, en = offset + st, offset + st + max(du, 0.04)
        if tok[:1] in ("▁", " ") or not words:
            text = tok.lstrip("▁ ")
            if not text and words:  # a bare "▁" token: the next one opens the word
                words.append({"w": "", "s": round(st, 3), "e": round(en, 3)})
                continue
            words.append({"w": text, "s": round(st, 3), "e": round(en, 3)})
        else:
            words[-1]["w"] += tok
            words[-1]["e"] = round(en, 3)
    return [w for w in words if w["w"]]


def cmd_asr(a) -> None:
    from asrbench import backends as B
    from asrbench import engines as E

    t0 = time.monotonic()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    x = load_audio(Path(a.rec))
    t_load = time.monotonic() - t0
    segs = vad_segments(x, B.DEFAULT_MIN_SILENCE_SECONDS)
    t_vad = time.monotonic() - t0 - t_load
    engine = E.BY_ID["parakeet-tdt-0-6b-v3"]
    tr = B.OfflineTranscriber(engine, Path(a.model_dir), "en", num_threads=a.threads)
    pre = int(PRE_ROLL * SR)
    n = dropped = 0
    prev_end = 0.0
    with (out / "words.jsonl").open("w") as f:
        for s, e in segs:
            begin = max(0, s - pre)
            st = tr.recognizer.create_stream()
            st.accept_waveform(SR, np.concatenate([x[begin:e], tr.tail]))
            tr.recognizer.decode_stream(st)
            r = st.result
            for w in tokens_to_words(r.tokens, r.timestamps, r.durations, begin / SR):
                if w["s"] < prev_end:  # the pre-roll re-decoded the previous utterance's last word
                    dropped += 1
                    continue
                f.write(json.dumps(w) + "\n")
                n += 1
            prev_end = e / SR
    write_meta(out / "asr.meta.json", t0, audio_s=round(len(x) / SR, 2), segments=len(segs), words=n,
               preroll_duplicates_dropped=dropped,
               load_s=round(t_load, 2), vad_s=round(t_vad, 2), threads=a.threads, provider=tr.provider)


# ---------------------------------------------------------------- P0: VAD + CAM++ + spectral clustering

WIN, HOP = 1.5, 0.75  # embedding windows, s


def windows(regions: list[tuple[float, float]]) -> list[tuple[float, float]]:
    """1.5 s windows every 0.75 s inside each speech region; a region shorter than a window gets one
    window over the whole region (regions under 0.4 s get none: too short for an embedding)."""
    out = []
    for s, e in regions:
        if e - s < 0.4:
            continue
        if e - s <= WIN:
            out.append((s, e))
            continue
        t = s
        while t + WIN < e:
            out.append((t, t + WIN))
            t += HOP
        out.append((e - WIN, e))
    return out


def spectral_labels(emb: np.ndarray, max_spk: int = 15, pval: float = 0.032, min_pnum: int = 6,
                    min_cluster: int = 4, merge_cos: float = 0.8, seed: int = 197) -> np.ndarray:
    """3D-Speaker-style spectral clustering of unit-length embeddings, speaker count by eigengap.

    Affinity: cosine similarity, each row keeping its top `pval` share (at least `min_pnum`) of
    neighbours, symmetrised; unnormalised Laplacian; the count is the largest gap among its smallest
    `max_spk + 1` eigenvalues; k-means on that many eigenvectors. Then clusters of fewer than
    `min_cluster` windows are folded into the nearest other cluster and clusters whose centroids are
    closer than cosine `merge_cos` merged.
    """
    import scipy.sparse as sp
    from scipy.cluster.vq import kmeans2
    from scipy.linalg import eigh

    n = len(emb)
    if n < 40:  # 3D-Speaker's cluster_line: too few windows to cluster
        return np.zeros(n, int)
    k_keep = max(min_pnum, int(pval * n))
    rows, cols, vals = [], [], []
    for i0 in range(0, n, 2048):  # top-k cosine neighbours per row, in blocks (n² would be GBs)
        sim = emb[i0:i0 + 2048] @ emb.T
        sim[np.arange(len(sim)), np.arange(i0, i0 + len(sim))] = -np.inf  # no self-loops
        idx = np.argpartition(-sim, k_keep, axis=1)[:, :k_keep]
        for r, cs in enumerate(idx):
            rows.extend([i0 + r] * len(cs))
            cols.extend(cs.tolist())
            vals.extend(sim[r, cs].tolist())
    a = sp.csr_matrix((np.clip(vals, 0, None), (rows, cols)), shape=(n, n))
    a = 0.5 * (a + a.T)
    lap = (sp.diags(np.asarray(a.sum(1)).ravel()) - a).toarray()  # dense: ~0.6 GB at 9,000 windows
    k_eig = min(max_spk + 1, n - 1)
    lam, vec = eigh(lap, subset_by_index=[0, k_eig - 1], driver="evr")
    gaps = np.diff(lam[:max_spk + 1])
    n_spk = int(np.argmax(gaps)) + 1
    if n_spk == 1:
        labels = np.zeros(n, int)
    else:
        rng = np.random.default_rng(seed)
        _, labels = kmeans2(vec[:, :n_spk], n_spk, minit="++", seed=rng)
    return _fold_small(emb, labels, min_cluster, merge_cos)


def _fold_small(emb: np.ndarray, labels: np.ndarray, min_cluster: int, merge_cos: float) -> np.ndarray:
    labels = labels.copy()
    while True:  # fold clusters with fewer than min_cluster windows into the nearest big one
        ids, counts = np.unique(labels, return_counts=True)
        small, big = ids[counts < min_cluster], ids[counts >= min_cluster]
        if not len(small) or not len(big):
            break
        cent = {c: _unit(emb[labels == c].mean(0)) for c in big}
        for c in small:
            m = labels == c
            for i in np.where(m)[0]:
                labels[i] = max(big, key=lambda b: float(emb[i] @ cent[b]))
    while True:  # merge the closest pair of clusters while their centroids are above merge_cos
        ids = np.unique(labels)
        if len(ids) < 2:
            break
        cent = np.stack([_unit(emb[labels == c].mean(0)) for c in ids])
        sim = cent @ cent.T
        np.fill_diagonal(sim, -1)
        i, j = np.unravel_index(np.argmax(sim), sim.shape)
        if sim[i, j] < merge_cos:
            break
        labels[labels == ids[j]] = ids[i]
    _, labels = np.unique(labels, return_inverse=True)
    return labels


def _unit(v: np.ndarray) -> np.ndarray:
    return v / (np.linalg.norm(v) + 1e-12)


def windows_to_turns(regions, wins, labels) -> list[tuple[float, float, str]]:
    """Each instant of a speech region takes the label of the window whose centre is nearest (a split
    at window midpoints); runs of one label become turns."""
    centres = np.array([(s + e) / 2 for s, e in wins])
    turns: list[tuple[float, float, str]] = []
    for s, e in regions:
        t = np.arange(s, e, FRAME)
        if not len(t) or not len(centres):
            continue
        idx = np.searchsorted(centres, t)
        idx = np.clip(idx, 1, len(centres) - 1)
        nearest = np.where(np.abs(centres[idx - 1] - t) <= np.abs(centres[idx] - t), idx - 1, idx)
        lab = labels[nearest]
        start = 0
        for i in range(1, len(t) + 1):
            if i == len(t) or lab[i] != lab[start]:
                end = e if i == len(t) else t[i]
                spk = f"spk{lab[start]}"
                if turns and turns[-1][2] == spk and abs(turns[-1][1] - t[start]) < 1e-6:
                    turns[-1] = (turns[-1][0], end, spk)
                else:
                    turns.append((round(float(t[start]), 3), round(float(end), 3), spk))
                start = i
    return turns


def cmd_p0(a) -> None:
    from asrbench.speaker_check import Embedder

    t0 = time.monotonic()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    x = load_audio(Path(a.rec))
    regions = [(s / SR, e / SR) for s, e in vad_segments(x, a.min_silence)]
    t_vad = time.monotonic() - t0
    wins = windows(regions)
    emb_model = Embedder(Path(a.campplus), "sherpa", threads=a.threads)
    emb = np.stack([emb_model(x[int(s * SR):int(e * SR)]) for s, e in wins])
    t_emb = time.monotonic() - t0 - t_vad
    labels = spectral_labels(emb)
    write_rttm(out / "p0.rttm", windows_to_turns(regions, wins, labels))
    write_meta(out / "p0.meta.json", t0, windows=len(wins), speakers=int(labels.max() + 1),
               vad_s=round(t_vad, 2), embed_s=round(t_emb, 2),
               cluster_s=round(time.monotonic() - t0 - t_vad - t_emb, 2), threads=a.threads)


# ---------------------------------------------------------------- words -> speakers

def assign_words(words: list[dict], turns: list[tuple[float, float, str]], reach: float = 0.5) -> list[dict]:
    """Each word goes to the turn that overlaps it most; a word no turn overlaps goes to the nearest
    turn within `reach` s, else "?"."""
    if not turns:
        return [{**w, "spk": "?"} for w in words]
    s = np.array([t[0] for t in turns])
    e = np.array([t[1] for t in turns])
    out = []
    for w in words:
        ov = np.minimum(e, w["e"]) - np.maximum(s, w["s"])
        i = int(np.argmax(ov))
        if ov[i] <= 0:  # no overlap: ov is minus the gap, so the largest is the nearest turn
            best = turns[i][2] if -ov[i] <= reach else "?"
        else:
            best = turns[i][2]
        out.append({**w, "spk": best})
    return out


def cmd_assign(a) -> None:
    out = Path(a.out)
    words = [json.loads(l) for l in (out / "words.jsonl").open()]
    rttm = Path(a.rttm)
    tagged = assign_words(words, read_rttm(rttm))
    with (out / f"{rttm.stem}.words.jsonl").open("w") as f:
        for w in tagged:
            f.write(json.dumps(w) + "\n")


# ---------------------------------------------------------------- scoring

def frames(spans, t0: float, n: int) -> np.ndarray:
    """Boolean mask over n 10 ms frames from t0 for a list of (start, end)."""
    m = np.zeros(n, bool)
    for s, e in spans:
        a, b = int(round((s - t0) / FRAME)), int(round((e - t0) / FRAME))
        m[max(a, 0):max(min(b, n), 0)] = True
    return m


def score_excerpt(ref: dict, hyp: list[tuple[float, float, str]]) -> dict:
    """One excerpt of the reference against one diariser.

    ref: {"start", "end", "turns": [[s, e, label]], "music": [[s, e]], "exclude": [[s, e]],
    "kinds": {label: host|guest|clip}}; `exclude` spans are left out of every measure.
    DER-style, no collar, overlap scored: missed = reference speech a hypothesis speaker doesn't cover
    (per speaker), false alarm = hypothesis speech with no reference speech (music counts as no speech),
    confusion = covered frames given to the wrong speaker under the best one-to-one mapping (Hungarian).
    fa_music_s is the part of the false alarm that falls on music. A clip voice is "merged-into-host" when
    the hypothesis speaker holding most of its time also holds most of a host's, "kept-apart" when it
    doesn't, "no-speaker" when the hypothesis gives it no speaker at all (as for non-speech).
    """
    from scipy.optimize import linear_sum_assignment

    t0, n = ref["start"], int(round((ref["end"] - ref["start"]) / FRAME))
    rlabels = sorted({t[2] for t in ref["turns"]})
    hlabels = sorted({t[2] for t in hyp if t[1] > ref["start"] and t[0] < ref["end"]})
    R = np.stack([frames([(s, e) for s, e, l in ref["turns"] if l == x], t0, n) for x in rlabels]) \
        if rlabels else np.zeros((0, n), bool)
    H = np.stack([frames([(s, e) for s, e, l in hyp if l == x], t0, n) for x in hlabels]) \
        if hlabels else np.zeros((0, n), bool)
    keep = ~frames(ref.get("exclude", []), t0, n)  # spans the reference can't settle are not scored
    R &= keep
    H &= keep
    rows = R.any(1)  # a speaker heard only inside excluded spans doesn't count
    R, rlabels = R[rows], [l for l, k in zip(rlabels, rows) if k]
    cols = H.any(1)
    H, hlabels = H[cols], [l for l, k in zip(hlabels, cols) if k]
    nr, nh = R.sum(0), H.sum(0)
    ov = (R[:, None, :] & H[None, :, :]).sum(2) if len(rlabels) and len(hlabels) else np.zeros((len(rlabels), len(hlabels)))
    ri, hi = linear_sum_assignment(-ov) if ov.size else ([], [])
    correct = np.zeros(n, int)
    for r, h in zip(ri, hi):
        correct += (R[r] & H[h]).astype(int)
    total = int(nr.sum())
    missed = int(np.maximum(nr - nh, 0).sum())
    fa = int(np.maximum(nh - nr, 0).sum())
    conf = int((np.minimum(nr, nh) - correct).sum())
    music = frames(ref.get("music", []), t0, n) & (nr == 0) & keep
    # Clip voices: which hypothesis speaker holds most of each reference speaker's time.
    owner = {rl: (hlabels[int(np.argmax(ov[i]))] if len(hlabels) and ov[i].max() > 0 else None)
             for i, rl in enumerate(rlabels)}
    kinds = ref.get("kinds", {})
    host_owners = {owner[l] for l in rlabels if kinds.get(l) == "host"} - {None}
    host_active = np.zeros(n, bool)
    for i, hl in enumerate(hlabels):
        if hl in host_owners:
            host_active |= H[i]
    clips = {l: ("merged-into-host" if owner[l] in host_owners else "kept-apart" if owner[l] else "no-speaker")
             for l in rlabels if kinds.get(l) == "clip"}
    return {
        "speech_s": total * FRAME, "missed_s": missed * FRAME, "fa_s": fa * FRAME, "conf_s": conf * FRAME,
        "der": round((missed + fa + conf) / total, 4) if total else None,
        "music_s": round(float(music.sum()) * FRAME, 2),
        "fa_music_s": round(float(nh[music].sum()) * FRAME, 2),
        "music_as_speaker_s": round(float((music & (nh > 0)).sum()) * FRAME, 2),
        "music_as_host_s": round(float((music & host_active).sum()) * FRAME, 2),
        "ref_speakers": len(rlabels), "hyp_speakers": len(hlabels), "owner": owner, "clips": clips,
    }


def build_reference(words: list[dict], spec: dict, bridge: float = 0.5) -> dict:
    """Reference turns from hand labels on the ASR words.

    spec: {"kinds": {label: kind}, "excerpts": [{"name", "start", "end", "labels": [[s, e, label]],
    "music": [[s, e]], "exclude": [[s, e]]}]}. Each word in an excerpt takes the label of the last
    `labels` span holding its midpoint (so later spans override earlier ones); label "music" marks sung
    words, which stay out of the turns (the music spans cover them). A word no span labels is an error.
    A speaker's consecutive words become one turn while the gap between them is under `bridge` s.
    """
    out = {"kinds": spec["kinds"], "excerpts": []}
    for ex in spec["excerpts"]:
        turns: list[list] = []
        for w in words:
            mid = (w["s"] + w["e"]) / 2
            if not ex["start"] <= mid < ex["end"]:
                continue
            labels = [l for s, e, l in ex["labels"] if s <= mid < e]
            if not labels:
                raise ValueError(f"{ex['name']}: no label for {w['w']!r} at {w['s']}")
            lab = labels[-1]
            if lab == "music":
                continue
            s, e = max(w["s"], ex["start"]), min(w["e"], ex["end"])
            if turns and turns[-1][2] == lab and s - turns[-1][1] < bridge:
                turns[-1][1] = max(turns[-1][1], e)
            else:
                turns.append([s, e, lab])
        out["excerpts"].append({k: ex.get(k, []) for k in ("name", "start", "end", "music", "exclude")}
                               | {"turns": [[round(s, 3), round(e, 3), l] for s, e, l in turns],
                                  "kinds": spec["kinds"]})
    return out


def _cut(spans: list, s: float, e: float) -> list:
    """`spans` with [s, e) removed."""
    out = []
    for a, b in spans:
        if a < s:
            out.append([a, min(b, s)])
        if b > e:
            out.append([max(a, e), b])
    return out


def apply_answers(spec: dict, answers: dict) -> dict:
    """Fold confirmed snippets into a label spec.

    spec["snippets"]: [{"id", "excerpt", "s", "e"}], spans the spec was unsure of; answers: {id: label}
    (a lab's saved state). "music" makes the snippet a music span. "silence" only takes it out of the
    music spans. "speech" (someone speaks there, nobody says who, so it can't be scored) takes it out of
    the music spans and excludes it. Any other label is a speaker for the snippet's words (a clip voice
    unless spec["kinds"] says otherwise) and also takes it out of the music spans. Except for "speech",
    the snippet leaves the excluded spans; "unsure" and unanswered snippets stay as they were.
    """
    spec = json.loads(json.dumps(spec))
    exs = {ex["name"]: ex for ex in spec["excerpts"]}
    for sn in spec.get("snippets", []):
        lab = answers.get(sn["id"])
        if not lab or lab == "unsure":
            continue
        ex, s, e = exs[sn["excerpt"]], sn["s"], sn["e"]
        ex["music"] = _cut(ex.get("music", []), s, e)
        ex["exclude"] = _cut(ex.get("exclude", []), s, e)
        if lab == "music":
            ex["music"].append([s, e])
            ex["labels"].append([s, e, "music"])
        elif lab == "speech":
            ex["exclude"].append([s, e])
        elif lab != "silence":
            ex["labels"].append([s, e, lab])
            spec["kinds"].setdefault(lab, "clip")
    return spec


def load_spec(path: Path) -> dict:
    """A label spec: a JSON file, or the <script type="application/json" id="spec"> block of a lab page."""
    text = path.read_text()
    if path.suffix == ".html":
        start = text.index('id="spec">') + len('id="spec">')
        text = text[start:text.index("</script>", start)]
    return json.loads(text)


def cmd_ref(a) -> None:
    words = [json.loads(l) for l in (Path(a.out) / "words.jsonl").open()]
    spec = load_spec(Path(a.spec))
    if a.answers:
        spec = apply_answers(spec, json.loads(Path(a.answers).read_text()).get("answers", {}))
    ref = build_reference(words, spec)
    Path(a.ref).write_text(json.dumps(ref, indent=1) + "\n")


def cmd_score(a) -> None:
    ref = json.loads(Path(a.ref).read_text())
    res = {}
    for r in a.rttm:
        hyp = read_rttm(Path(r))
        per = {ex["name"]: score_excerpt(ex, hyp) for ex in ref["excerpts"]}
        tot = {k: round(sum(p[k] for p in per.values()), 2)
               for k in ("speech_s", "missed_s", "fa_s", "fa_music_s", "conf_s", "music_s",
                         "music_as_speaker_s", "music_as_host_s")}
        tot["der"] = round((tot["missed_s"] + tot["fa_s"] + tot["conf_s"]) / tot["speech_s"], 4)
        tot["episode_speakers"] = len({t[2] for t in hyp})
        res[Path(r).stem] = {"excerpts": per, "total": tot}
    text = json.dumps(res, indent=1)
    if a.json:
        Path(a.json).write_text(text + "\n")
    print(text)


def main(argv=None) -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("asr")
    s.add_argument("rec"), s.add_argument("out"), s.add_argument("--model-dir", required=True)
    s.add_argument("--threads", type=int, default=8)
    s.set_defaults(fn=cmd_asr)
    s = sub.add_parser("p0")
    s.add_argument("rec"), s.add_argument("out"), s.add_argument("--campplus", required=True)
    s.add_argument("--threads", type=int, default=8)
    s.add_argument("--min-silence", type=float, default=0.3, help="Silero min silence for speech regions, s")
    s.set_defaults(fn=cmd_p0)
    s = sub.add_parser("assign")
    s.add_argument("out"), s.add_argument("--rttm", required=True)
    s.set_defaults(fn=cmd_assign)
    s = sub.add_parser("ref")
    s.add_argument("out"), s.add_argument("--spec", required=True), s.add_argument("--ref", required=True)
    s.add_argument("--answers", help="a lab's saved state ({\"answers\": {snippet id: label}})")
    s.set_defaults(fn=cmd_ref)
    s = sub.add_parser("score")
    s.add_argument("out"), s.add_argument("--ref", required=True)
    s.add_argument("--rttm", action="append", required=True), s.add_argument("--json")
    s.set_defaults(fn=cmd_score)
    a = p.parse_args(argv)
    a.fn(a)


if __name__ == "__main__":
    main()
