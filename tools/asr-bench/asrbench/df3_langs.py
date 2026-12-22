"""DeepFilterNet3 at 6 dB across languages (#172): where "Reduce background noise" can be on by default.

    python -m asrbench.df3_langs corpus --work $WORK --out $C --noise-root $NOISE [--langs es,pt,...] [--more CELL=N]
    python -m asrbench.cleanup prep --work $WORK --out $C --cands softagc,df3-al6 --deep-filter <deep-filter 0.5.6>
    python -m asrbench.df3_langs refs --work $WORK --out $C
    python -m asrbench.df3_langs jobs --work $WORK --out $C [--langs ...] > jobs.txt     # then run_166.sh
    python -m asrbench.df3_langs score --work $WORK --out $C > tables.md

#166 (`cleanup.py`) found DF3, its attenuation capped at 6 dB after SoftAgc and before Silero, safe and
useful for English, and mixed on 50 clips per cell in four other languages. This runs the same two
candidates (`softagc`, today; `df3-al6`) through the same pipeline (`cleanup.prep`, `decode`, `turn`) in
the app's other languages, on the engines the app recommends for each (`LANGS`, from
EngineRecommender's picks in recommender-snapshot.txt) plus Whisper turbo as the fallback.

**Cells**, per language (`<lang>-<cell>`), from FLEURS's test split (shuffled, seed 172; clips are
taken in that order, so `--more` extends a cell without changing the clips it had):
- `clean` (200) and `road0` (200): as recorded, and with road/car noise at 0 dB;
- `road5`, `kitchen5` (100 each): the same clips with road or kitchen noise at 5 dB;
- `tv5` (100): a TV in the speaker's own language at 5 dB: other FLEURS speakers of the language (from
  the last `TV_POOL` clips of the shuffled split, fewer in small splits (`tv_pool_size`), never a target clip, never the target's sentence)
  back to back, a MUSAN music bed `MUSIC_DB` under them, through a room impulse response (the TV is
  across the room, the speaker at the phone). #166's TV was English speech;
- `svq-clean`, `svq-speech`, `svq-media`, `svq-traffic` (200 each, where SVQ has the language): Google's
  Simple Voice Questions, real phone recordings in quiet, with background speech, with media playing
  and in traffic. Real recordings get no end-of-dictation runs (no clean reference).
Noise as #166's (`cleanup.noise_pools`, `rir_pool`): FSD50K eval clips, test RIRs; the music is the
licence-filtered MUSAN test set under `--noise-root`/backgrounds_test/music.

Whisper turbo where it is only the fallback runs the first `TURBO_FALLBACK_N` clips of
`TURBO_FALLBACK_CELLS`, queued after every recommended engine's jobs; where the app recommends it,
every cell. Engines whose shipped files aren't available run on the files in `MODEL_DIRS` (see there).

**Scoring** (`score`): WER after `score.normalise_world` (marks kept, so Indic and Arabic aren't split; Omnilingual's
texts after the app's Indic script fold, `app_rows`, #169),
CER over `cer.normalise`'s characters for `CER_LANGS`. Per cell, DF3 − today with a 95 % paired bootstrap
interval (`BOOT` resamples, seed 14) and its two-sided p; the same for the share of utterances whose last
or first reference word was deleted, and for the end-of-dictation gate (Pause 1.2 s, the app's default):
early ends, missed ends, and the median end delay. Holm's correction runs over each (language,
recommended engine)'s tests: every WER cell, every deletion cell and every gate test.

**The decision rule** (stated before the run, #172): a language gets DF3 on by default if, on each
engine the app recommends for it, nothing is a loss. A loss is:
- a WER/CER cell whose interval lies above 0;
- a last- or first-word deletion rate whose interval lies above 0;
- early ends or missed ends significantly up against #166's reference (Silero's segments of the clean
  clip, today's pipeline), unless the rise vanishes against the reference taken on the clean clip after
  DF3 (`refs`: the FLEURS artefact, trailing breaths and clicks that DF3 removes) and the cell's
  last-word deletions don't rise: then no word was cut and it is reported, not counted;
- a median end delay at least `LATE_S` later with an interval above 0.
Verdict: **off** when a loss survives Holm; **needs more** when a loss is significant only before the
correction (rerun with more clips, `--more`, and judge the larger cell before Holm); **on** otherwise.
Turbo's fallback rows are reported but decide nothing.
"""

import argparse
import csv
import json
import random
import sys
import tarfile
from pathlib import Path

import numpy as np

from . import cleanup as C

SEED = 172
BOOT = 10_000
TV_POOL = 150
MUSIC_DB = -12.0  # the music bed under the TV's speech
LATE_S = 0.25  # a median end delay this much later (and significant) is a loss
GATE_MODE = "pause-1.2"
CER_LANGS = ("ja", "zh", "ko", "th")
CANDS = ("softagc", "df3-al6")

ULTRA, C180, C1B, PJA, NEMO, QWEN, TURBO, OMNI, GIGAAM_V4, XASR, KULAK = (
    "parakeet-ultra", "canary-180m-flash-v4", "canary-1b-v2-v12", "parakeet-ja", "nemotron-3-5-streaming-1120ms",
    "qwen3-asr-0-6b", "whisper-turbo", "omnilingual-300m-ctc-v2", "gigaam-v4-rnnt", "xasr-zh-en-int8-streaming-960ms",
    "kulak-tdt")
# Files under $WORK per engine. Ultra: the shipped 4-bit encoder (v15). Canary 180M Flash: v4 (k2-fsa's
# files; v13's release assets are unpublished, as in #166). Canary 1B v2: #109's main-grid files (the k2-fsa
# recipe's int8 encoder 51f04513…, v12's decoder and tokens; v14's are unpublished). Parakeet ja: v3's
# files. Nemotron 3.5 1120 ms: v5. Qwen3-ASR 0.6B: v8. Whisper turbo: v6. Omnilingual ASR: v17's files. GigaAM-v4:
# v22's (tools/gigaam/export.py's, until v22 is published). X-ASR zh-en: v25's (tools/asr-bench/int8_206.py's,
# until v25 is published). kulak: v26's (kulak-tdt-hf's files, until v26 is published).
MODEL_DIRS = {ULTRA: "models-149/parakeet-ultra", C180: "models/canary-180m-flash", C1B: "models/canary-1b-v2",
              PJA: "models/parakeet-ja-ctc", NEMO: "models/nemotron-3-5-streaming-1120ms", QWEN: "models/qwen3-asr-0-6b",
              TURBO: "models/whisper-turbo", OMNI: "models/omnilingual-300m-ctc-v2", GIGAAM_V4: "models/gigaam-v4-rnnt",
              XASR: "models/xasr-zh-en-int8-streaming-960ms", KULAK: "models/kulak-tdt"}
SLOW = (TURBO, QWEN, C1B, OMNI)  # one job per cell (Omnilingual decodes on one thread)
FOLDS = (OMNI,)  # the app moves these engines' runs of another Indic script into the language's (#184)

# The app recommends Cohere Transcribe 2.0 Nano for its 14 languages on 6 GB phones since #202 (4 GB since #240's
# smaller files; its lean mode isn't counted for the pick). LANGS lists the picks on smaller phones, which #172 judged
# DF3's defaults on; `df3_nano` (#203) runs the same cells on the Nano. Qwen3-ASR left Korean and Chinese
# then (the Nano took the phones it fitted); #172's Qwen3 rows stay in its report.
IN_DF3_NANO = ("cohere-transcribe-2-nano",)

# (language, FLEURS config, SVQ locale, the engines the app recommends), most likely users first.
# Canary 180M: es/de/fr on phones too small for Ultra; Canary 1B v2: its ten languages on a Pixel 8a-class
# phone, Ultra on smaller ones (recommender-snapshot.txt; Estonian since #261's rerun). Tamil: Omnilingual ASR since #184; #172's Tamil run
# (the report's row) was on turbo, its pick then. #169 reran Tamil on Omnilingual and added Gujarati, Kannada
# and Telugu, its other new languages (docs/benchmarks/2026-11-df3-omnilingual.md). Turbo for Korean:
# on phones too small for the Nano (#202; for Qwen3 before it, since its lean mode, #58) until #264 (APP_PICKS_SINCE_264). Russian: GigaAM-v4 since #208
# (#172's Russian row was on Ultra, its pick then; DF3 hasn't been run under GigaAM). Chinese: X-ASR since #234, on
# every phone (#172's zh row was on turbo, its pick then; DF3 hasn't been run under X-ASR). Turkish: kulak on every phone
# since #259 (Max, 2026-12-20; #172's tr row was on turbo, its pick then; DF3 hasn't been run under kulak).
LANGS = [
    ("es", "es_419", None, (ULTRA, C180)), ("pt", "pt_br", None, (ULTRA,)), ("fr", "fr_fr", None, (ULTRA, C180)),
    ("de", "de_de", None, (ULTRA, C180)), ("ru", "ru_ru", "ru_ru", (GIGAAM_V4,)), ("ja", "ja_jp", "ja_jp", (PJA,)),
    ("it", "it_it", None, (ULTRA,)), ("tr", "tr_tr", None, (KULAK,)), ("ko", "ko_kr", "ko_kr", (TURBO,)),
    ("zh", "cmn_hans_cn", None, (XASR,)), ("hi", "hi_in", "hi_in", (NEMO,)), ("ar", "ar_eg", "ar_eg", (NEMO,)),
    ("id", "id_id", "id_id", (TURBO,)), ("vi", "vi_vn", None, (NEMO,)), ("pl", "pl_pl", None, (ULTRA,)),
    ("nl", "nl_nl", None, (C1B, ULTRA)), ("uk", "uk_ua", None, (ULTRA,)), ("th", "th_th", None, (TURBO,)),
    ("fa", "fa_ir", None, (TURBO,)), ("sv", "sv_se", None, (C1B, ULTRA)), ("ro", "ro_ro", None, (C1B, ULTRA)),
    ("el", "el_gr", None, (C1B, ULTRA)), ("cs", "cs_cz", None, (ULTRA,)), ("hu", "hu_hu", None, (ULTRA,)),
    ("he", "he_il", None, (TURBO,)), ("fi", "fi_fi", "fi_fi", (C1B, ULTRA)), ("da", "da_dk", None, (C1B, ULTRA)),
    ("nb", "nb_no", None, (TURBO,)), ("bg", "bg_bg", None, (ULTRA,)), ("sk", "sk_sk", None, (ULTRA,)),
    ("hr", "hr_hr", None, (ULTRA,)), ("lt", "lt_lt", None, (C1B, ULTRA)), ("sl", "sl_si", None, (C1B, ULTRA)),
    ("lv", "lv_lv", None, (C1B, ULTRA)), ("et", "et_ee", None, (C1B, ULTRA)), ("mt", "mt_mt", None, (ULTRA,)),
    ("ur", "ur_pk", "ur_pk", (TURBO,)), ("ta", "ta_in", "ta_in", (OMNI,)),
    ("gu", "gu_in", "gu_in", (OMNI,)), ("kn", "kn_in", "kn_in", (OMNI,)), ("te", "te_in", "te_in", (OMNI,)),
]
BY_LANG = {x[0]: x for x in LANGS}

# Where the app's picks left this plan's in #264 (rules 13: turbo is recommended nowhere), the snapshot's engines
# there: the Nano for Korean on every phone (lean on small ones), and for the languages only turbo writes the
# English engines (no recommendation of their own). #172 ran these on turbo, the app's pick then; turbo stays their
# engine here, the only one that writes them (Korean's rows stand as #172's, DF3 hasn't been run under the Nano).
APP_PICKS_SINCE_264 = {
    "ko": {"cohere-transcribe-2-nano"},
    **{lang: {"parakeet-ultra", "parakeet-tdt-110m-en"} for lang in ("id", "fa", "he", "nb", "ur")},
    "th": {"qwen3-asr-0-6b"},  # since #261 (rules 14); #172 ran it on turbo, DF3 hasn't been run under Qwen3
}

FLEURS_CELLS = {"clean": 200, "road0": 200, "road5": 100, "kitchen5": 100, "tv5": 100}
SVQ_CELLS = {"svq-clean": "clean", "svq-speech": "background_speech", "svq-media": "media_noise",
             "svq-traffic": "traffic_noise"}
SVQ_N = 200
TURBO_FALLBACK_CELLS = ("clean", "road0")
TURBO_FALLBACK_N = 100  # the first clips of each: turbo decodes slowly, and these rows decide nothing


def engines_of(lang: str) -> list[str]:
    rec = BY_LANG[lang][3]
    return [*rec, *([] if TURBO in rec else [TURBO])]


def cells_for(engine: str, lang: str) -> list[str]:
    """The cells an engine runs in a language: all, or turbo's fallback set."""
    cells = [*FLEURS_CELLS, *(SVQ_CELLS if BY_LANG[lang][2] else ())]
    if fallback(engine, lang):
        cells = [c for c in cells if c in TURBO_FALLBACK_CELLS]
    return cells


def app_rows(engine: str, rows: list[dict]) -> list[dict]:
    """The texts as the app shows them: for FOLDS engines, after its Indic script fold (indic.fold, the
    app's IndicScripts), so a run written in a neighbouring script counts as the app fixes it."""
    if engine not in FOLDS:
        return rows
    from .indic import fold

    return [dict(r, hyp=fold(r["hyp"], r["lang"])) for r in rows]


def tokens(text: str, lang: str) -> str:
    """What the error rate counts, space-joined: characters for CER_LANGS, else words (marks kept)."""
    from . import cer
    from .score import normalise_world

    if lang in CER_LANGS:
        return " ".join(cer.normalise(text, lang))
    return normalise_world(text, lang)


# ─── corpus ──────────────────────────────────────────────────────────────────

def fleurs_rows(work: Path, out: Path, lang: str, config: str) -> list[dict]:
    """FLEURS's test split in a language, in the run's order (sorted by file, shuffled with seed 172)."""
    raw = work / "raw" / "fleurs" / config
    audio_dir = raw / "test"
    if not audio_dir.exists():  # unpack the archive into the run's dir, not the shared one
        audio_dir = out / "fleurs" / config / "test"
        if not audio_dir.exists():
            tgz = raw / "test.tar.gz"
            if not tgz.exists():  # id_id: only the TSV on the shared disk; its archive fetched into the run's dir
                tgz = out / "fleurs" / config / "test.tar.gz"
            with tarfile.open(tgz) as t:
                t.extractall(out / "fleurs" / config, filter="data")
    seen, rows = set(), []
    with (raw / "test.tsv").open(newline="") as f:
        for r in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            uid = r[1].removesuffix(".wav")
            if uid not in seen and r[2].strip():
                seen.add(uid)
                rows.append({"id": uid, "src": str(audio_dir / r[1]), "text": r[2], "set": f"fleurs-{lang}"})
    rows.sort(key=lambda r: r["id"])
    random.Random(f"{SEED}-{lang}").shuffle(rows)
    return rows


def svq_rows(out: Path, lang: str, locale: str, cond: str, n: int) -> list[dict]:
    """n SVQ utterances of one locale and condition (shuffled, seed 172), written out as WAVs."""
    import pyarrow.parquet as pq

    table = pq.read_table(out / "svq-raw" / f"utts_{locale}_{cond}.parquet",
                          columns=["utt_id", "waveform", "text"]).to_pylist()
    table = sorted((r for r in table if (r["text"] or "").strip()), key=lambda r: r["utt_id"])
    random.Random(f"{SEED}-{locale}-{cond}").shuffle(table)
    d = out / "svq" / locale / cond
    d.mkdir(parents=True, exist_ok=True)
    rows = []
    for r in table[:n]:
        wav = d / f"{r['utt_id']}.wav"
        if not wav.exists():
            wav.write_bytes(r["waveform"]["bytes"])  # 16 kHz 16-bit WAV
        rows.append({"id": r["utt_id"], "src": str(wav), "text": r["text"], "set": f"svq-{locale}-{cond}"})
    return rows


def tv_spec(pool: list[dict], text: str, n: int, prng: random.Random, music: list[str], rirs: list[str],
            length) -> dict:
    """A TV in the language for a stream of n samples: pool clips (not the target's sentence) back to back
    with 0.3–0.8 s gaps from just after mic open, a music bed, a room."""
    order = [u for u in pool if u["text"] != text]
    prng.shuffle(order)
    at, talk, k = int(prng.uniform(0.0, 0.3) * C.SR), [], 0
    while at < n:
        u = order[k % len(order)]
        talk.append({"file": u["src"], "at": at, "text": u["text"]})  # the text: TV words leaked
        at += length(u["src"]) + int(prng.uniform(0.3, 0.8) * C.SR)
        k += 1
    m = prng.choice(music)
    return {"kind": "tv", "snr": 5, "talk": talk, "music": {"file": m, "start": prng.randrange(0, max(1, length(m) - n))},
            "music_db": MUSIC_DB, "tv_rir": prng.choice(rirs)}


def tv_pool_size(n: int) -> int:
    """TV_POOL clips for the TV, fewer where the split is small (ur_pk has 299), so the biggest cell fits."""
    return max(50, min(TV_POOL, n - max(FLEURS_CELLS.values())))


def cell_sizes(more: list[str]) -> dict[str, int]:
    """FLEURS_CELLS and SVQ_N, overridden per `<lang>-<cell>` by --more CELL=N."""
    sizes: dict[str, int] = {}
    for m in more:
        cell, n = m.split("=")
        sizes[cell] = int(n)
    return sizes


def corpus(args) -> None:
    length = C.Lengths()
    pools = C.noise_pools(args.noise_root)
    rirs = C.rir_pool(args.noise_root)
    music = sorted(str(p) for p in (args.noise_root / "backgrounds_test" / "music").glob("*.wav"))
    assert pools["road"] and pools["kitchen"] and rirs and music
    sizes = cell_sizes(args.more)
    out_rows: list[dict] = []

    def add(lang: str, cell: str, r: dict, cond: dict) -> None:
        out_rows.append({"id": f"{lang}-{cell}/{r['set']}-{r['id']}", "cell": f"{lang}-{cell}", "set": r["set"],
                         "lang": lang, "src": r["src"], "text": r["text"], "clip": length(r["src"]), "cond": cond})

    def noise(kind: str, snr: int, n: int, prng: random.Random) -> dict:
        f = prng.choice(pools[kind])
        return {"kind": "noise", "snr": snr, "file": f, "start": prng.randrange(0, max(1, length(f) - n))}

    for lang in args.langs.split(","):
        _, config, locale, _ = BY_LANG[lang]
        rows = fleurs_rows(args.work, args.out, lang, config)
        k = tv_pool_size(len(rows))
        targets, pool = rows[:-k], rows[-k:]
        for cell, n0 in FLEURS_CELLS.items():
            n_cell = sizes.get(f"{lang}-{cell}", n0)
            if n_cell > len(targets):
                raise SystemExit(f"{lang}-{cell}: {n_cell} clips asked, FLEURS has {len(targets)} outside the TV pool")
            for r in targets[:n_cell]:
                prng = random.Random(f"{SEED}-{lang}-{r['id']}-{cell}")
                n = C.stream_len(length(r["src"]))
                cond = ({"kind": "clean"} if cell == "clean"
                        else tv_spec(pool, r["text"], n, prng, music, rirs, length) if cell == "tv5"
                        else noise(cell.rstrip("0123456789"), int(cell.lstrip("abcdefghijklmnopqrstuvwxyz")), n, prng))
                add(lang, cell, r, cond)
        if locale:
            for cell, cond in SVQ_CELLS.items():
                for r in svq_rows(args.out, lang, locale, cond, sizes.get(f"{lang}-{cell}", SVQ_N)):
                    add(lang, cell, r, {"kind": "clean", "real": True})
        print(f"{lang}: {sum(r['lang'] == lang for r in out_rows)} clips", file=sys.stderr, flush=True)
    path = args.out / "corpus" / "manifest.jsonl"
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")  # replaced in one step: a job starting meanwhile reads the old or the new one
    with tmp.open("w") as f:
        for r in out_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    tmp.replace(path)
    print(f"{len(out_rows)} clips -> {path}", file=sys.stderr)


# ─── references and jobs ─────────────────────────────────────────────────────

def clip_key(row_id: str) -> str:
    return row_id.split("/", 1)[1]


_ref_vad = None


def _ref_one(job) -> dict:
    """turn.py's reference pass (Pause 0.2 s) on one stream, scored as turn_defaults.segment_reference."""
    from .backends import silero_vad
    from .turn import REFERENCE_MODE, mode_config, turn_session
    from .turn_defaults import segment_reference

    global _ref_vad
    work, src = job
    if _ref_vad is None:
        _ref_vad = silero_vad(work / "silero_vad.onnx", mode_config(REFERENCE_MODE).min_silence)
    res = turn_session(None, _ref_vad, mode_config(REFERENCE_MODE), stream=np.load(src))
    return segment_reference(res.segments, C.LEAD)


def refs(args) -> None:
    """Both end-of-speech references per FLEURS clip, before the turn jobs (they append to one file):
    #166's (turn/_ref.jsonl: Silero's segments of the clean clip through today's pipeline, which is the
    clean cell's softagc stream) and the same on the clean cell's df3-al6 stream (turn/_ref_df3.jsonl).
    One line per cell the clip is in: cleanup.turn looks references up by row id."""
    from multiprocessing import Pool

    from .run import read_jsonl

    rows = [r for r in C.load_manifest(args.out, args.cells) if r["cell"].endswith("-clean") and not r["cond"].get("real")]
    for name, cand in (("_ref", "softagc"), ("_ref_df3", "df3-al6")):
        path = args.out / "turn" / f"{name}.jsonl"
        path.parent.mkdir(parents=True, exist_ok=True)
        have = {x["id"] for x in read_jsonl(path)}
        todo = []
        for r in rows:
            rids = [f"{r['lang']}-{cell}/{clip_key(r['id'])}" for cell in FLEURS_CELLS]
            src = args.out / "prep" / cand / f"{r['id']}.npy"
            if src.exists() and not all(x in have for x in rids):
                todo.append((rids, src))
        with path.open("a") as f, Pool(args.workers) as pool:
            for (rids, _), ref in zip(todo, pool.imap(_ref_one, [(args.work, src) for _, src in todo], chunksize=4)):
                for rid in rids:
                    if rid not in have:
                        f.write(json.dumps({"id": rid, "ref": ref}) + "\n")
                        have.add(rid)
                f.flush()
        print(f"refs {name}: {len(todo)} clips", file=sys.stderr, flush=True)


def fallback(engine: str, lang: str) -> bool:
    return engine == TURBO and TURBO not in BY_LANG[lang][3]


def jobs(args) -> None:
    """run_166.sh job lines: decode per engine (slow engines one job per cell, so the cells run in
    parallel; never two jobs on one cell) and one turn job per language; turbo's fallback rows last."""
    last = []
    for lang in args.langs.split(","):
        for engine in engines_of(lang):
            cells = cells_for(engine, lang)
            for g in [[c] for c in cells] if engine in SLOW else [cells]:
                rx = "^" + lang + "-(" + "|".join(g) + ")$"
                line = (f"decode --engine {engine} --model-dir {args.work / MODEL_DIRS[engine]} "
                        f"--cands {','.join(CANDS)} --cells '{rx}'")
                if fallback(engine, lang):
                    last.append(f"{line} --limit {TURBO_FALLBACK_N}")
                else:
                    print(line)
        print(f"turn --cands {','.join(CANDS)} --cells '^{lang}-({'|'.join(FLEURS_CELLS)})$'")
    for line in last:
        print(line)


# ─── score ───────────────────────────────────────────────────────────────────

def boot(a: np.ndarray, b: np.ndarray, n: np.ndarray, reps: int = BOOT) -> dict:
    """b − a as a rate in points (errors over n), with a 95 % paired bootstrap interval and two-sided p."""
    rng = np.random.default_rng(14)
    idx = rng.integers(0, len(a), (reps, len(a)))
    d = (b[idx].sum(1) - a[idx].sum(1)) / np.maximum(n[idx].sum(1), 1) * 100
    lo, hi = np.percentile(d, [2.5, 97.5])
    p = min(1.0, 2 * min(float(np.mean(d <= 0)), float(np.mean(d >= 0))))
    tot = max(float(n.sum()), 1.0)
    return {"n": len(a), "base": 100 * float(a.sum()) / tot, "var": 100 * float(b.sum()) / tot,
            "diff": 100 * float(b.sum() - a.sum()) / tot, "lo": float(lo), "hi": float(hi), "p": p}


def boot_median(a: np.ndarray, b: np.ndarray, reps: int = BOOT) -> dict:
    """median(b) − median(a) over paired clips (seconds), with a 95 % bootstrap interval and two-sided p."""
    rng = np.random.default_rng(14)
    idx = rng.integers(0, len(a), (reps, len(a)))
    d = np.median(b[idx], 1) - np.median(a[idx], 1)
    lo, hi = np.percentile(d, [2.5, 97.5])
    p = min(1.0, 2 * min(float(np.mean(d <= 0)), float(np.mean(d >= 0))))
    return {"n": len(a), "base": float(np.median(a)), "var": float(np.median(b)),
            "diff": float(np.median(b) - np.median(a)), "lo": float(lo), "hi": float(hi), "p": p}


def holm(ps: list[float], alpha: float = 0.05) -> list[bool]:
    """Holm's step-down: which of the p-values are significant at family-wise `alpha`."""
    order = sorted(range(len(ps)), key=lambda i: ps[i])
    sig = [False] * len(ps)
    for k, i in enumerate(order):
        if ps[i] > alpha / (len(ps) - k):
            break
        sig[i] = True
    return sig


def wer_tests(base: list[dict], var: list[dict], tok=tokens) -> dict[str, dict] | None:
    """Error rate, last- and first-word deletions: DF3 (var) − today (base) on the clips both have."""
    a = {r["id"]: r for r in base}
    ids = [r["id"] for r in var if r["id"] in a]
    if not ids:
        return None
    b = {r["id"]: r for r in var}
    sa = [C.utt_stats(a[i], tok) for i in ids]
    sb = [C.utt_stats(b[i], tok) for i in ids]
    n = np.array([x["n"] for x in sa], float)
    one = np.ones(len(ids))
    out = {"wer": boot(np.array([x["err"] for x in sa], float), np.array([x["err"] for x in sb], float), n)}
    for k in ("last_del", "first_del"):
        out[k] = boot(np.array([x[k] for x in sa], float), np.array([x[k] for x in sb], float), one)
    return out


def gate_tests(base: list[dict], var: list[dict], ref_df3: dict[str, dict]) -> dict[str, dict] | None:
    """Pause 1.2 s: early and missed ends against #166's reference and against DF3's, and the median end
    delay over the clips where both ended."""
    a = {x["id"]: x for x in base if x["ref"]}
    pairs = [(a[x["id"]], x) for x in var if x["id"] in a]
    if not pairs:
        return None
    out: dict[str, dict] = {}
    for tag, ref_of in (("", lambda x: x["ref"]), ("_df3ref", lambda x: ref_df3.get(x["id"]))):
        sc = [(C.turn_score(ref_of(x), x["modes"][GATE_MODE]), C.turn_score(ref_of(y), y["modes"][GATE_MODE]))
              for x, y in pairs if ref_of(x)]
        if not sc:
            continue
        for k in ("early", "missed"):
            out[k + tag] = boot(np.array([s[0][k] for s in sc], float), np.array([s[1][k] for s in sc], float),
                                np.ones(len(sc)))
        if not tag:
            lat = [(s[0]["latency"], s[1]["latency"]) for s in sc if s[0]["latency"] is not None
                   and s[1]["latency"] is not None]
            if len(lat) >= 10:
                out["delay"] = boot_median(np.array([x for x, _ in lat]), np.array([y for _, y in lat]))
    return out


def missing_cells(lang: str, wer: dict, gate_run: dict[str, int], n_cell: dict[str, int]) -> dict[str, list[str]]:
    """Per recommended engine, the cells not yet run on every clip: decode cells by the clips both candidates
    have, gate cells by the turn rows both have (`gate_run`; its tests leave out clips without a reference)."""
    return {e: [c for c in cells_for(e, lang) if wer.get(e, {}).get(c, {}).get("wer", {}).get("n", 0) < n_cell[c]]
            + [f"gate {c}" for c in FLEURS_CELLS if gate_run.get(c, 0) < n_cell[c]]
            for e in BY_LANG[lang][3]}


def rerun_cells(lang: str, wer: dict, gate_run: dict[str, int], n_cell: dict[str, int]) -> set[str]:
    """Cells made bigger than their default size by a rerun (--more): by the manifest, or by the results, so
    a later rerun that left an earlier --more out of its manifest doesn't quietly put that cell back
    under Holm."""
    default_n = {**FLEURS_CELLS, **dict.fromkeys(SVQ_CELLS, SVQ_N)}
    return {c for c, d in default_n.items()
            if n_cell.get(c, 0) > d or gate_run.get(c, 0) > d
            or any(wer.get(e, {}).get(c, {}).get("wer", {}).get("n", 0) > d for e in BY_LANG[lang][3])}


def worse(t: dict) -> bool:
    return t["lo"] > 0


VERDICTS = ["on", "needs more", "off", "incomplete"]  # worst last


def verdict(lang: str, wer: dict, gate: dict, missing: dict[str, list[str]] | None = None,
            rerun: set[str] | frozenset[str] = frozenset(), rec: tuple[str, ...] = ()) -> dict:
    """The decision rule for one language: wer[engine][cell] = wer_tests(...), gate[cell] = gate_tests(...).
    Returns the verdict, each recommended engine's losses (raw, and whether each survives Holm) and the
    gate rises explained by the FLEURS artefact. An engine with cells not fully run (`missing`) is
    "incomplete", whatever its losses so far: Holm's family isn't whole yet. Cells in `rerun` were made
    bigger after a "needs more" (--more): a loss there is judged before the correction, so it counts as off.
    `rec`: judge these engines instead of the plan's (#203's Cohere Nano)."""
    rec = rec or BY_LANG[lang][3]
    missing = missing or {}
    res = {"lang": lang, "engines": {}, "artefacts": []}
    worst = "on"
    for e in rec:
        tests: list[tuple[str, dict]] = []
        for cell, t in wer.get(e, {}).items():
            if t:
                tests += [(f"{cell} {k}", t[k]) for k in ("wer", "last_del", "first_del")]
        for cell, g in gate.items():
            if g:
                tests += [(f"{cell} {k}", g[k]) for k in ("early", "missed", "delay") if k in g]
        sig = holm([t["p"] for _, t in tests]) if tests else []
        losses = []
        for (name, t), h in zip(tests, sig):
            cell, kind = name.rsplit(" ", 1)
            if not worse(t):
                continue
            if kind == "delay" and t["diff"] < LATE_S:
                continue
            if kind in ("early", "missed"):
                alt = gate[cell].get(kind + "_df3ref")
                lastdel = [wer[x][cell]["last_del"] for x in rec if wer.get(x, {}).get(cell)]
                if alt and not worse(alt) and not any(worse(d) for d in lastdel):
                    res["artefacts"].append(name)
                    continue
            losses.append({"test": name, "holm": h, "rerun": cell in rerun, **{k: t[k] for k in ("diff", "lo", "hi", "p", "n")}})
        v = "off" if any(x["holm"] or x["rerun"] for x in losses) else "needs more" if losses else "on"
        if missing.get(e):
            v = "incomplete"
        res["engines"][e] = {"verdict": v, "losses": losses, "tests": len(tests), "missing": missing.get(e, [])}
        worst = max(worst, v, key=VERDICTS.index)
    res["verdict"] = worst
    res["artefacts"] = sorted(set(res["artefacts"]))
    return res


def fmt(t: dict | None, holm_sig: bool = False) -> str:
    if not t:
        return "–"
    mark = " ▲" if t["lo"] > 0 else " ▼" if t["hi"] < 0 else ""
    return f"{t['diff']:+.2f} [{t['lo']:+.2f}, {t['hi']:+.2f}]{mark}{'*' if holm_sig else ''}"


def score(args) -> None:
    from .run import read_jsonl

    out = args.out
    rows = C.load_manifest(out)
    langs = [x[0] for x in LANGS if any(r["lang"] == x[0] for r in rows)]
    ref_df3 = {x["id"]: x["ref"] for x in read_jsonl(out / "turn" / "_ref_df3.jsonl")}
    verdicts, detail = [], []

    def res(engine, cand, cell):
        return app_rows(engine, read_jsonl(out / "results" / engine / cand / f"{cell}.jsonl"))

    for lang in langs:
        wer: dict[str, dict] = {}
        for e in engines_of(lang):
            for cell in cells_for(e, lang):
                t = wer_tests(res(e, CANDS[0], f"{lang}-{cell}"), res(e, CANDS[1], f"{lang}-{cell}"))
                if t:
                    wer.setdefault(e, {})[cell] = t
        gate, gate_run = {}, {}
        for cell in FLEURS_CELLS:
            tb = read_jsonl(out / "turn" / CANDS[0] / f"{lang}-{cell}.jsonl")
            tv = read_jsonl(out / "turn" / CANDS[1] / f"{lang}-{cell}.jsonl")
            # clips run with both candidates; the tests skip those whose clean clip has no reference
            gate_run[cell] = len({x["id"] for x in tb} & {x["id"] for x in tv})
            g = gate_tests(tb, tv, ref_df3)
            if g:
                gate[cell] = g
        n_cell = {c: sum(r["cell"] == f"{lang}-{c}" for r in rows) for c in [*FLEURS_CELLS, *SVQ_CELLS]}
        missing = missing_cells(lang, wer, gate_run, n_cell)
        rerun = rerun_cells(lang, wer, gate_run, n_cell)
        v = verdict(lang, wer, gate, missing, rerun)
        verdicts.append(v)
        detail.append((lang, wer, gate, v))
    json.dump([{**v, "wer": {e: {c: t for c, t in w.items()} for e, w in d[1].items()}, "gate": d[2]}
               for v, d in zip(verdicts, detail)], (out / "score.json").open("w"), indent=1)
    metric = lambda lang: "CER" if lang in CER_LANGS else "WER"  # noqa: E731

    print("# DF3 6 dB across languages (#172)\n")
    print("Δ = DF3 6 dB − today (SoftAgc), points, [95 % paired bootstrap interval]; ▲/▼: the interval excludes "
          "0 (▲ worse); *: still significant after Holm's correction over the language's tests on that engine; "
          "(rerun): a cell made bigger after a needs-more, judged before the correction.\n")
    print("## Verdicts\n")
    print("| language | recommended engine | verdict | losses (raw; * = survives Holm) | gate rises explained by the FLEURS reference |")
    print("|---|---|---|---|---|")
    for v in verdicts:
        for e, ev in v["engines"].items():
            ls = "; ".join(f"{x['test']} {x['diff']:+.2f}{'*' if x['holm'] else ''}{' (rerun)' if x['rerun'] else ''}"
                           for x in ev["losses"]) or "–"
            if ev["missing"]:
                ls += f" (not fully run: {', '.join(ev['missing'])})"
            print(f"| {v['lang']} | {e} | **{ev['verdict']}** | {ls} | {', '.join(v['artefacts']) or '–'} |")
    print()
    for lang, wer, gate, v in detail:
        print(f"## {lang} ({metric(lang)}; verdict: {v['verdict']})\n")
        cells = list(dict.fromkeys(c for w in wer.values() for c in w))
        print("| engine | row | " + " | ".join(cells) + " |")
        print("|---|---|" + "---|" * len(cells))
        for e, w in wer.items():
            print(f"| {e} | today {metric(lang)} % | " + " | ".join(f"{w[c]['wer']['base']:.2f}" if c in w else "–" for c in cells) + " |")
            print(f"| {e} | Δ {metric(lang)} | " + " | ".join(fmt(w[c]["wer"]) if c in w else "–" for c in cells) + " |")
            print(f"| {e} | last word deleted % (today → DF3) | " + " | ".join(
                f"{w[c]['last_del']['base']:.0f} → {w[c]['last_del']['var']:.0f}{' ▲' if worse(w[c]['last_del']) else ''}"
                if c in w else "–" for c in cells) + " |")
            print(f"| {e} | first word deleted % (today → DF3) | " + " | ".join(
                f"{w[c]['first_del']['base']:.0f} → {w[c]['first_del']['var']:.0f}{' ▲' if worse(w[c]['first_del']) else ''}"
                if c in w else "–" for c in cells) + " |")
            print(f"| {e} | clips | " + " | ".join(str(w[c]["wer"]["n"]) if c in w else "–" for c in cells) + " |")
        print()
        if gate:
            gc = list(gate)
            print("End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; "
                  "against DF3's in brackets), median end delay s.\n")
            print("| row | " + " | ".join(gc) + " |")
            print("|---|" + "---|" * len(gc))
            for k in ("early", "missed"):
                print(f"| {k} | " + " | ".join(
                    f"{gate[c][k]['base']:.0f} → {gate[c][k]['var']:.0f}{' ▲' if worse(gate[c][k]) else ''}"
                    + (f" ({gate[c][k + '_df3ref']['base']:.0f} → {gate[c][k + '_df3ref']['var']:.0f}"
                       f"{' ▲' if worse(gate[c][k + '_df3ref']) else ''})" if k + "_df3ref" in gate[c] else "")
                    for c in gc) + " |")
            print("| median delay | " + " | ".join(
                f"{gate[c]['delay']['base']:.2f} → {gate[c]['delay']['var']:.2f}{' ▲' if worse(gate[c]['delay']) else ''}"
                if "delay" in gate[c] else "–" for c in gc) + " |")
            print()


def main() -> None:
    import os

    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["corpus", "refs", "jobs", "score"])
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--noise-root", type=Path)
    ap.add_argument("--langs", default=",".join(x[0] for x in LANGS))
    ap.add_argument("--more", action="append", default=[], help="corpus: <lang>-<cell>=N, a bigger cell (reruns)")
    ap.add_argument("--cells", default="", help="refs: regex on the cell name")
    ap.add_argument("--workers", type=int, default=12, help="refs: processes")
    args = ap.parse_args()
    {"corpus": corpus, "refs": refs, "jobs": jobs, "score": score}[args.cmd](args)


if __name__ == "__main__":
    main()
