"""#247: how should Cohere Transcribe 2 choose among the user's languages?

`decode` runs a set through the app's session (offline_session, SoftAgc) and writes, for every decode the session asks
for, everything a rule could use: the 14 language tokens' logits (language_probe.py), and for each language of `--among`
and for auto-detect (`<|unklang|>`) the text, its tokens and their log-probabilities. `table` then applies each rule to
the same decodes, so rules are compared without decoding again.

  python -m asrbench.cohere_set_study decode --work .. --out study-247 --among pl,en fleurs-pl-c0
  python -m asrbench.cohere_set_study table --work .. --out study-247

The table's error is against the text the same decode gives when told the right language (the pieces of quiet_sets.py
have no reference text): WER, or CER in Chinese and Japanese. In brackets, the decodes that got a wrong language. The
rules: free detection, the best-scoring language of the set, and that with NANO_LANGUAGE_BONUS, which the app uses.
Decodes that write nothing when told the language (no speech in the piece) are left out.
"""

import argparse
import json
import re
from pathlib import Path

import numpy as np

from . import cohere2
from .backends import SAMPLE_RATE, silero_vad
from .run import load_audio
from .session import OFFLINE_PREROLL_SAMPLES, max_decode_samples, offline_session

ENGINE = cohere2.ENGINES["cohere-transcribe-2-nano"]


def log_softmax(z: np.ndarray) -> np.ndarray:
    z = z.astype(np.float64)
    return z - z.max() - np.log(np.exp(z - z.max()).sum())


class Study(cohere2.Cohere2Transcriber):
    def __init__(self, work: Path, among: list[str], threads: int, mode: str):
        super().__init__(ENGINE, work / "models" / ENGINE.model_subdir, "", threads, mode)
        self.among, self.rows = among, []

    def _decode(self, k, v, lang: str, budget: int) -> dict:
        ids, logits = self.greedy(k, v, self.vocab.prompt(lang, self.transcript_mode), budget, keep_logits=True)
        lp = [float(log_softmax(z).max()) for z in logits]
        return {"text": self.vocab.decode(ids), "tokens": len(ids), "first": round(lp[0], 4), "total": round(sum(lp), 4)}

    def transcribe(self, samples: np.ndarray) -> str:
        feats = cohere2.features(samples, self.frontend)
        if not cohere2.has_signal(feats):
            return ""
        k, v = self.encode(feats)
        budget = cohere2.token_budget(len(samples), self.max_seq_len)
        row = {"s": round(len(samples) / SAMPLE_RATE, 2),
               "lang": {x: round(z, 4) for x, z in zip(cohere2.LANGUAGES, self.language_scores(k, v))},
               "by": {x: self._decode(k, v, x, budget) for x in ["", *self.among]}}
        self.rows.append(row)
        return row["by"][""]["text"]


def _units(text: str, lang: str) -> list[str]:
    words = re.sub(r"[^\w\s]", "", text.lower()).split()
    return list("".join(words)) if lang in ("ja", "zh") else words


def _edits(a: list[str], b: list[str]) -> int:
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        new = [i]
        for j, y in enumerate(b, 1):
            new.append(min(row[j] + 1, new[-1] + 1, row[j - 1] + (x != y)))
        row = new
    return row[-1]


def table(out: Path) -> None:
    bonus = cohere2.NANO_LANGUAGE_BONUS
    print(f"{'set':15} {'languages':12} {'n':>4} {'free':>6} {'best of set':>13} {'with bonus':>13}")
    for f in sorted(out.glob("*@*.jsonl")):
        name, among = f.stem.split("@")
        among = among.split("-")
        rows = [json.loads(x) for x in f.read_text().splitlines()]
        if not rows:
            continue
        lang = rows[0]["set_lang"]
        ds = [d for r in rows for d in r["decodes"] if d["by"][lang]["text"].strip()]
        others = [x for x in among if x != lang]
        for chosen in [[lang, x] for x in others] + ([among] if len(among) > 2 else []):
            total = max(1, sum(len(_units(d["by"][lang]["text"], lang)) for d in ds))

            def error(pick) -> str:
                got = [pick(d) for d in ds]
                e = sum(_edits(_units(d["by"][lang]["text"], lang), _units(d["by"][g]["text"], lang)) for d, g in zip(ds, got))
                return f"{100 * e / total:5.1f}" + ("" if got and got[0] == "" else f" ({sum(g != lang for g in got):3})")

            print(f"{name:15} {'+'.join(chosen):12} {len(ds):4} {error(lambda d: ''):>6} "
                  f"{error(lambda d: max(chosen, key=lambda x: d['lang'][x])):>13} "
                  f"{error(lambda d: max(chosen, key=lambda x: d['lang'][x] + bonus[x])):>13}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("decode", "table"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--out", required=True, help="a directory under $WORK")
    ap.add_argument("--among", default="pl,en")
    ap.add_argument("--mode", default="clean", choices=cohere2.TRANSCRIPT_MODES, help="the app's default is clean (#209)")
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--limit", type=int)
    ap.add_argument("sets", nargs="*")
    a = ap.parse_args()
    out = a.work / a.out
    if a.step == "table":
        return table(out)
    out.mkdir(parents=True, exist_ok=True)
    among = a.among.split(",")
    rec = Study(a.work, among, a.threads, a.mode)
    vad = silero_vad(a.work / "silero_vad.onnx")
    for name in a.sets:
        rows = [json.loads(x) for x in (a.work / "data" / name / "manifest.jsonl").read_text().splitlines()][:a.limit]
        with (out / f"{name}@{'-'.join(among)}.jsonl").open("w") as f:
            for utt in rows:
                rec.rows = []
                offline_session(load_audio(utt["audio"]), rec, vad, 1.0, 0.5, OFFLINE_PREROLL_SAMPLES, True,
                                max_decode=max_decode_samples(cohere2.COHERE2, "", OFFLINE_PREROLL_SAMPLES, ""))
                f.write(json.dumps({"id": utt["id"], "set_lang": utt["lang"], "ref": utt["text"], "decodes": rec.rows},
                                   ensure_ascii=False) + "\n")
        print("done", name, flush=True)


if __name__ == "__main__":
    main()
