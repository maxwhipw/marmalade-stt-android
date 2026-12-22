"""#316: can Canary 1B v2 choose among the languages the user speaks?

Its prompt names the language twice (spoken and written, both the same for dictation) after four tokens that never
change. Fed those four, the decoder scores the language tokens from the audio, and the best one of a set can end the
prompt: no decoder step more than being told, no second decode. This runs that choice in Python on the app's files,
where every rule and pair can be read from one decode; sherpa patch 0019 does it in the app (run.py --among).

  python -m asrbench.canary_set_study prior --work ..            # the scores on noise: bonus.json in --out
  python -m asrbench.canary_set_study decode --work .. fleurs-sl-c0 fleurs-en-c0
  python -m asrbench.canary_set_study fit --work .. dev-sl-c0 dev-en-c0   # a bonus from speech (other clips): fit.json
  python -m asrbench.canary_set_study check --work .. fleurs-sl-c0      # told texts against sherpa-onnx's
  python -m asrbench.canary_set_study table --work ..            # told against choosing, per spoken language
  python -m asrbench.canary_set_study pairs --work .. --results results-316   # against Parakeet Ultra
  python -m asrbench.canary_set_study sets --work ..             # wrong choices among two, three and four languages
  python -m asrbench.canary_set_study native --work .. --results results-316  # patch 0019: told against --among

`decode` runs a set through the app's session (offline_session, SoftAgc) and keeps, for every decode, the 25
languages' scores, and the text when told the spoken language and when told each language it is paired with (PAIRS).
What a set of the two writes is one of those texts, so every rule reads the same decodes. The second is also what the
app writes today when it tells Canary the first language on the user's list and they speak the other.

`table`: the error against what the same decode writes when told the right language, and the decodes that got a wrong
one (cohere_set_study.py's measure). `pairs`: for each of PAIRS and each language of it, what Parakeet Ultra (run.py
--no-agc --soft-agc --results …) and Canary choosing between the two write on the same pieces: words found in the
sentence a piece was cut from and words that aren't (report_247.py), and pieces that came out in another language
(`foreign`).

`native` reads run.py's results instead (--no-agc --soft-agc; canary-1b-v2 told, and with --among): per set of
languages, the clips whose text differs from the told one's (a decode that chose right writes the very same text, so
these are the wrong choices), and words found and wrong, for Parakeet Ultra too where it has run.
"""

import argparse
import itertools
import json
from pathlib import Path

import numpy as np

from . import cohere2, engines as E
from .backends import SAMPLE_RATE, OfflineTranscriber, silero_vad
from .cohere_set_study import _edits, _units
from .language_probe import CANARY_FILES, CANARY_PREFIX
from .report_247 import score
from .report_261 import app_text
from .run import load_audio, read_jsonl
from .session import OFFLINE_PREROLL_SAMPLES, max_decode_samples, offline_session

ENGINE, ULTRA = "canary-1b-v2", "parakeet-ultra"
LANGUAGES = tuple(sorted(E.BY_ID[ENGINE].languages))
SEED, CLIPS = 247, 40  # language_prior.py's noises

LATIN = "abcdefghijklmnopqrstuvwxyz"
# The letters each language writes, beyond a-z in the Latin ones (loanwords and names bring q, w, x, y everywhere).
LETTERS = {x: LATIN + more for x, more in {
    "cs": "áčďéěíňóřšťúůýž", "da": "æøåé", "de": "äöüß", "en": "é", "es": "áéíñóúü", "et": "äõöüšž", "fi": "äöåšž",
    "fr": "àâæçèéêëîïôœùûüÿ", "hr": "čćđšž", "hu": "áéíóöőúüű", "it": "àèéìîòóù", "lt": "ąčęėįšųūž",
    "lv": "āčēģīķļņšūž", "mt": "àċèġħìòùż", "nl": "áèéëïóöü", "pl": "ąćęłńóśźż", "pt": "àáâãçéêíóôõú", "ro": "ăâîșțşţ",
    "sk": "áäčďéíĺľňóôŕšťúýž", "sl": "čšž", "sv": "åäöé"}.items()} | {
    "bg": "абвгдежзийклмнопрстуфхцчшщъьюя", "el": "αβγδεζηθικλμνξοπρσςτυφχψωάέήίόύώϊϋΐΰ",
    "ru": "абвгдеёжзийклмнопрстуфхцчшщъыьэюя", "uk": "абвгґдеєжзиіїйклмнопрстуфхцчшщьюя"}


# The pairs whose texts are kept: every language Canary leads in with English, and with neighbours it could be taken for
# or that its speakers often speak too. The scores are kept for all, so how often the choice is wrong is known for every pair.
PAIRS = [("en", x) for x in ("sl", "lv", "el", "da", "ro", "lt", "sv", "fi", "nl", "et")] + [
    ("sl", "hr"), ("sl", "de"), ("sl", "it"), ("lv", "ru"), ("lt", "ru"), ("lt", "pl"), ("et", "ru"), ("et", "fi"),
    ("fi", "sv"), ("da", "sv"), ("da", "de"), ("ro", "hu"), ("ro", "it"), ("nl", "de"), ("nl", "fr"), ("el", "de")]


# `sets`: the third and fourth languages tried, the ones most people learn or have as a neighbour.
COMMON = ("de", "fr", "es", "it", "ru", "pl", "sv", "fi", "hr", "nl")


def partners(lang: str) -> list[str]:
    return [y if x == lang else x for x, y in PAIRS if lang in (x, y)]


def foreign(text: str, langs: list[str]) -> bool:
    """A letter none of `langs` writes. A short text fools a language identifier, a letter doesn't."""
    allowed = set("".join(LETTERS[x] for x in langs))
    return any(c.isalpha() and c not in allowed for c in text.lower())


class Canary:
    """OfflineRecognizerCanaryImpl (sherpa patches 0008 to 0011) in Python, with the prompt open at the language."""

    def __init__(self, work: Path, threads: int, others=partners):
        d = work / "models" / ENGINE
        enc, dec = CANARY_FILES[ENGINE]
        self.enc, self.dec = cohere2.session(d / enc, threads), cohere2.session(d / dec, threads)
        self.vocab = cohere2.Vocab.load(d / "tokens.txt")
        self.vocab.special.discard(self.vocab.ids["<unk>"])  # sherpa's text has it; report_261.app_text reads it
        self.rows, self.others = [], others
        ids = self.vocab.ids
        self.lang_ids = {x: ids[f"<|{x}|>"] for x in LANGUAGES}
        self.head = [ids[s] for s in [*CANARY_PREFIX[ENGINE], "<|startofcontext|>", "<|startoftranscript|>",
                                      "<|emo:undefined|>"]]
        self.tail = [ids[s] for s in ("<|pnc|>", "<|noitn|>", "<|notimestamp|>", "<|nodiarize|>")]
        self.eos = ids[cohere2.EOS]
        self.names = [i.name for i in self.dec.get_inputs()]
        self.mems = {i.name: i.shape for i in self.dec.get_inputs() if i.name.startswith("decoder_mems")}
        self.enc_out = [o.name for o in self.enc.get_outputs()]

    def encode(self, feats: np.ndarray) -> dict:
        outs = dict(zip(self.enc_out, self.enc.run(None, {"x": feats[None], "x_len": np.array([len(feats)], np.int64)})))
        return {n: outs[n] for n in self.names if n in outs} | {"frames": outs[self.enc_out[0]].shape[1] * 8}

    def feed(self, tokens: list[int], pos: int, state: dict, audio: dict):
        inputs = {k: v for k, v in audio.items() if k != "frames"}
        for t in tokens:
            r = self.dec.run(None, {self.names[0]: np.array([[t, pos]], np.int32), **state, **inputs})
            state, pos = dict(zip(self.mems, r[1:])), pos + 1
        return r[0].reshape(-1), pos, state

    def languages(self, audio: dict):
        """The state after the prompt's head, and the scores of all tokens there."""
        empty = {m: np.zeros((1, 0, s[2]), np.float32) for m, s in self.mems.items()}
        z, pos, state = self.feed(self.head, 0, empty, audio)
        return z.astype(np.float64), pos, state

    def text(self, lang: str, pos: int, state: dict, audio: dict, signal: bool) -> str:
        z, pos, state = self.feed([self.lang_ids[lang]] * 2 + self.tail, pos, state, audio)
        z = z.copy()
        if signal:
            z[self.eos] = -np.inf  # SelectCanaryFirstToken
        ids = [int(z.argmax())]
        for _ in range(int(audio["frames"] / 100 * 30) + 1):
            if ids[-1] == self.eos:
                break
            z, pos, state = self.feed(ids[-1:], pos, state, audio)
            ids.append(int(z.argmax()))
        return self.vocab.decode(ids[:-1])

    def transcribe(self, samples: np.ndarray) -> str:
        feats = cohere2.features(samples, "sherpa")
        audio = self.encode(feats)
        z, pos, state = self.languages(audio)
        p = np.exp(z - z.max())
        scores = {x: round(float(z[i]), 4) for x, i in self.lang_ids.items()}
        signal = cohere2.has_signal(feats)
        self.rows.append({"s": round(len(samples) / SAMPLE_RATE, 2), "lang": scores,
                          "share": round(float(p[list(self.lang_ids.values())].sum() / p.sum()), 4),
                          "by": {x: self.text(x, pos, state, audio, signal) for x in [self.spoken, *self.others(self.spoken)]}})
        return self.rows[-1]["by"][self.spoken]


def noises():
    """tools/cohere2/language_prior.py's: 40 clips of noise, white and low-passed, 1 to 4 s, -60 to -25 dBFS."""
    rng = np.random.default_rng(SEED)
    for i in range(CLIPS):
        x = rng.standard_normal(int(rng.uniform(1, 4) * SAMPLE_RATE))
        if i % 2:
            x = np.convolve(x, np.ones(32) / 32, "same")
        yield (x * 10 ** (rng.uniform(-60, -25) / 20) / np.sqrt(np.mean(x ** 2))).astype(np.float32)


def prior(a, out: Path) -> None:
    rec = Canary(a.work, a.threads)
    rows = [rec.languages(rec.encode(cohere2.features(x, "sherpa")))[0] for x in noises()]
    z = np.array([[r[i] for i in rec.lang_ids.values()] for r in rows])
    lead = z[:, [LANGUAGES.index("en")]] - z
    bonus = {x: round(float(m), 1) for x, m in zip(LANGUAGES, lead.mean(0))}
    print("standard error up to", round(float((lead.std(0, ddof=1) / CLIPS ** 0.5).max()), 2))
    print("best on noise:", {x: int((z.argmax(1) == i).sum()) for i, x in enumerate(LANGUAGES) if (z.argmax(1) == i).any()})
    print(bonus)
    (out / "bonus.json").write_text(json.dumps(bonus))


def fit(a, out: Path) -> None:
    """The bonus from speech instead of noise, on `decode --told` sets of other clips than the test's: one number per
    language, the one that best tells every two languages apart (logistic, each language's decodes weighted alike).
    Tried and dropped: fitted on FLEURS it wins there, and turns up to a quarter of VoxPopuli's English phrases into
    translations (docs/benchmarks/2026-12-canary-language-set.md)."""
    by: dict[str, list[dict]] = {}
    for name in a.args:
        rows = read_jsonl(out / f"{name}.jsonl")
        lang = rows[0]["set_lang"]
        by.setdefault(lang, []).extend(d for r in rows for d in r["decodes"] if d["by"][lang].strip())
    langs = sorted(by)
    lead, spoken, other, weight = [], [], [], []
    for i, x in enumerate(langs):
        for j, y in enumerate(langs):
            if i != j:
                lead += [d["lang"][x] - d["lang"][y] for d in by[x]]
                spoken += [i] * len(by[x])
                other += [j] * len(by[x])
                weight += [1 / len(by[x])] * len(by[x])
    lead, spoken, other, weight = map(np.array, (lead, spoken, other, weight))
    b, slope = np.zeros(len(langs)), 0.5
    for _ in range(20000):
        m = lead + b[spoken] - b[other]
        g = weight / (1 + np.exp(slope * m)) / (len(langs) * (len(langs) - 1))  # the log loss's slope in slope * m
        grad = np.bincount(spoken, g, len(langs)) - np.bincount(other, g, len(langs))
        b, slope = b + 20 * slope * grad, slope + 0.05 * float((g * m).sum())
    bonus = {x: round(float(v - b[langs.index("en")]), 1) for x, v in zip(langs, b)}
    print({x: len(v) for x, v in by.items()}, f"slope {slope:.2f}")
    print(bonus)
    (out / "fit.json").write_text(json.dumps(bonus))


def decode(a, out: Path) -> None:
    rec = Canary(a.work, a.threads, (lambda lang: []) if a.told else partners)
    vad = silero_vad(a.work / "silero_vad.onnx")
    for name in a.args:
        f = out / f"{name}.jsonl"
        if f.exists():
            continue
        lines = []
        for utt in read_jsonl(a.work / "data" / name / "manifest.jsonl")[:a.limit]:
            rec.rows, rec.spoken = [], utt["lang"]
            offline_session(load_audio(utt["audio"]), rec, vad, 1.0, 0.5, OFFLINE_PREROLL_SAMPLES, True,
                            max_decode=max_decode_samples(E.CANARY, utt["lang"], OFFLINE_PREROLL_SAMPLES, ""))
            lines.append(json.dumps({"id": utt["id"], "set_lang": utt["lang"], "ref": utt["text"], "decodes": rec.rows},
                                    ensure_ascii=False) + "\n")
        f.write_text("".join(lines))
        print("done", name, flush=True)


def check(a, out: Path) -> None:
    """The told texts are sherpa-onnx's: the Python here stands in for the app's decoder."""
    vad = silero_vad(a.work / "silero_vad.onnx")
    for name in a.args:
        rows = {r["id"]: r for r in read_jsonl(out / f"{name}.jsonl")}
        utts = read_jsonl(a.work / "data" / name / "manifest.jsonl")[:a.limit or 40]
        lang = utts[0]["lang"]
        native = OfflineTranscriber(E.BY_ID[ENGINE], a.work / "models" / ENGINE, lang, num_threads=a.threads)
        same = total = 0
        for utt in utts:
            got = offline_session(load_audio(utt["audio"]), native, vad, 1.0, 0.5, OFFLINE_PREROLL_SAMPLES, True).finals
            mine = [t for d in rows[utt["id"]]["decodes"] if (t := d["by"][lang].strip())]
            got = [t for t in got if t.strip()]
            same, total = same + (got == mine), total + 1
            if got != mine and total - same <= 3:
                print("  differs:", got, mine)
        print(f"{name}: {same} of {total} clips the same text as sherpa-onnx")


def rows_of(out: Path, name: str) -> list[dict]:
    f = out / f"{name}.jsonl"
    return read_jsonl(f) if f.exists() else []


def pick(d: dict, among, bonus: dict[str, float]) -> str:
    return max(among, key=lambda x: d["lang"][x] + bonus.get(x, 0))


def table(a, out: Path) -> None:
    bonus = json.loads((out / (a.bonus or "bonus.json")).read_text())
    print("Decodes that got a wrong language, %, and in brackets the error against the told text, %")
    print(f"{'spoken':8} {'n':>5} {'of all 25':>9} | {'with en':>14} {'+ bonus':>14} | {'its other pairs':>15} {'+ bonus':>14} | "
          f"{'any second':>10} {'+ bonus':>7}  worst seconds (+ bonus)")
    for kind in a.kinds.split(","):
        total: list[list] = []
        for lang in LANGUAGES:
            ds = [d for r in rows_of(out, f"fleurs-{lang}-{kind}") for d in r["decodes"] if d["by"][lang].strip()]
            if not ds:
                continue
            told = [_units(d["by"][lang], lang) for d in ds]
            words = sum(map(len, told))

            def wrong(others, b, texts=True) -> np.ndarray:
                """(wrong choices, decodes, wrong words, words) over the sets {lang, other}."""
                c = np.zeros(4)
                for x in others:
                    got = [pick(d, [lang, x], b) for d in ds]
                    e = sum(_edits(t, _units(d["by"][g], lang)) for t, d, g in zip(told, ds, got)) if texts else 0
                    c += (sum(g != lang for g in got), len(ds), e, words)
                return c

            en = ["en"] if "en" in partners(lang) else []
            near = [x for x in partners(lang) if x != "en" and x in bonus]
            every = [x for x in LANGUAGES if x != lang and x in bonus]
            cells = [np.array([sum(pick(d, LANGUAGES, {}) != lang for d in ds), len(ds), 0, 0])]
            cells += [wrong(o, b, t) for o, t in ((en, True), (near, True), (every, False)) for b in ({}, bonus)]
            if en:
                total.append(cells)
            worst = sorted(every, key=lambda x: -wrong([x], bonus, False)[0])[:3]
            line(f"{lang} {kind}", len(ds), cells, " ".join(f"{x} {100 * wrong([x], bonus, False)[0] / len(ds):.0f}" for x in worst))
        if total:
            cells = [sum(c) for c in zip(*total)]
            line(f"all {kind}", int(cells[0][1]), cells, "(the ten paired with en)")


def line(name: str, n: int, cells: list, note: str) -> None:
    f = lambda c: f"{100 * c[0] / c[1]:3.0f} ({100 * c[2] / max(c[3], 1):5.1f})" if c[1] else "-"
    g = lambda c: f"{100 * c[0] / c[1]:3.0f}" if c[1] else "-"
    print(f"{name:8} {n:5} {g(cells[0]):>9} | {f(cells[1]):>14} {f(cells[2]):>14} | {f(cells[3]):>15} {f(cells[4]):>14} | "
          f"{g(cells[5]):>10} {g(cells[6]):>7}  {note}")


def pairs(a, out: Path) -> None:
    """Per pair and spoken language: words found and wrong, pieces with letters the language doesn't write."""
    bonus = json.loads((out / a.bonus).read_text()) if a.bonus else {}
    print("| Pair | Spoken | Pieces | Parakeet Ultra | Canary choosing | wrong choices | Canary told | Canary told the other |\n|---|---|---|---|---|---|---|---|")
    for kind in a.kinds.split(","):
        for pair in PAIRS:
            for lang in pair:
                name = f"fleurs-{lang}-{kind}"
                rows = rows_of(out, name)
                f = a.work / a.results / ULTRA / f"{name}@noagc@softagc.jsonl"
                if not rows or not f.exists():
                    continue
                ids = {r["id"] for r in rows}
                texts = lambda among: [{"id": r["id"], "hyp": " ".join(d["by"][pick(d, among, bonus)] for d in r["decodes"])} for r in rows]
                cells = []
                other = [x for x in pair if x != lang]
                for hyps in ([r for r in read_jsonl(f) if r["id"] in ids], texts(pair), texts([lang]), texts(other)):
                    hyps = [dict(r, hyp=app_text(r["hyp"], sigma=True)) for r in hyps]
                    found, wrong = score(a.work, hyps, lang)
                    cells.append(f"{found} + {wrong} ({sum(foreign(r['hyp'], [lang]) for r in hyps)})")
                n = sum(pick(d, pair, bonus) != lang for r in rows for d in r["decodes"])
                m = sum(len(r["decodes"]) for r in rows)
                print(f"| {'+'.join(pair)} | {lang} {kind} | {len(rows)} | {cells[0]} | {cells[1]} | {n}/{m} | {cells[2]} | {cells[3]} |", flush=True)


def sets(a, out: Path) -> None:
    """Wrong choices by the size of the set, from the scores: a language Canary leads in, English, and more."""
    bonus = json.loads((out / (a.bonus or "bonus.json")).read_text())
    mains = [y for x, y in PAIRS if x == "en"]
    print("| Speech | Decodes | with English | and a third | and a fourth | English spoken: two | three | four |\n|---|---|---|---|---|---|---|---|")
    for kind in a.kinds.split(","):
        of = lambda x: [d for r in rows_of(out, f"fleurs-{x}-{kind}") for d in r["decodes"]]
        english, cells = of("en"), []
        for spoken in ("main", "en"):
            for more in (0, 1, 2):
                wrong = total = 0
                for main in mains:
                    ds = english if spoken == "en" else of(main)
                    for extra in itertools.combinations([x for x in COMMON if x != main], more):
                        for d in ds:
                            wrong += pick(d, [main, "en", *extra], bonus) != (main if spoken == "main" else "en")
                            total += 1
                cells.append(f"{100 * wrong / max(1, total):.0f} %")
        print(f"| {kind} | {sum(len(of(m)) for m in mains)} | {' | '.join(cells)} |")


def native(a, out: Path) -> None:
    """sherpa-onnx with patch 0019, per kind and set of languages: told against choosing."""
    d = a.work / a.results

    def texts(engine, name):
        f = d / engine / f"{name}@noagc@softagc.jsonl"
        return {r["id"]: r for r in read_jsonl(f)} if f.exists() else {}

    def words(rows, lang):
        return "{} + {}".format(*score(a.work, [dict(r, hyp=app_text(r["hyp"], sigma=True)) for r in rows], lang)) if rows else "-"

    print("| Spoken | Among | Clips | Text of a wrong choice | Told | Among them | Parakeet Ultra |\n|---|---|---|---|---|---|---|")
    for kind in a.kinds.split(","):
        for lang in LANGUAGES:
            name = f"fleurs-{lang}-{kind}"
            told, ultra = texts(ENGINE, name), texts(ULTRA, name)
            for f in sorted((d / ENGINE).glob(f"{name}@among-*@noagc@softagc.jsonl")):
                among = f.stem.split("@")[1].removeprefix("among-")
                rows = {r["id"]: r for r in read_jsonl(f)}
                ids = [i for i in rows if i in told]
                n = sum(rows[i]["hyp"] != told[i]["hyp"] for i in ids)
                cells = [words([r[i] for i in ids if i in r], lang) for r in (told, rows, ultra)]
                print(f"| {lang} {kind} | {among} | {len(ids)} | {n} ({100 * n / max(1, len(ids)):.0f} %) | {' | '.join(cells)} |")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("prior", "fit", "decode", "check", "table", "pairs", "sets", "native"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--out", default="study-316", help="a directory under $WORK")
    ap.add_argument("--results", default="results-316", help="pairs, native: run.py's results, under $WORK")
    ap.add_argument("--kinds", default="c0,c30,v0", help="table, pairs, sets, native: quiet_sets.py's kinds")
    ap.add_argument("--bonus", help="table, pairs, sets: bonus.json (prior) or fit.json (fit) in --out; default bonus.json, pairs none")
    ap.add_argument("--told", action="store_true", help="decode: the told text alone, for clips only the scores are read of")
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--limit", type=int)
    ap.add_argument("args", nargs="*", help="decode, check, fit: sets")
    a = ap.parse_args()
    out = a.work / a.out
    out.mkdir(parents=True, exist_ok=True)
    {"prior": prior, "fit": fit, "decode": decode, "check": check, "table": table, "pairs": pairs, "sets": sets, "native": native}[a.step](a, out)


if __name__ == "__main__":
    main()
