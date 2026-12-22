"""#247: do Cohere Transcribe 2 and Canary name the language they hear?

Both take the language as a prompt token. Trained with the prompt in the loss, the decoder also predicts that token
from the audio once it has read the prompt up to it, and then the best-scoring language of a set is one decoder call
away (what Whisper's language detection does after its first token). This feeds the prompt up to the language and reads
the language tokens' scores: how often the best of them is the set's language, how much of the probability they hold
together (near 0: the model never learned to predict it), and the best of a smaller set (`--among pl,en`).

  python -m asrbench.language_probe --work .. --engine cohere-transcribe-2-nano [--mode clean] fleurs-pl fleurs-pl-c0
  python -m asrbench.language_probe --work .. --engine canary-1b-v2 fleurs-pl fleurs-en
"""

import argparse
import json
from collections import Counter
from pathlib import Path

import numpy as np

from . import cohere2
from .session import agc
from .run import load_audio

CANARY_FILES = {"canary-1b-v2": ("encoder.kv.q4.onnx", "decoder.kv.int8.onnx"),
                "canary-180m-flash": ("encoder.kv.int8.onnx", "decoder.kv.int8.onnx")}
CANARY_PREFIX = {"canary-1b-v2": ["▁"], "canary-180m-flash": []}  # the encoder metadata's prompt_prefix (patch 0009)


class CohereProbe:
    def __init__(self, work: Path, engine: str, threads: int, mode: str):
        e = cohere2.ENGINES[engine]
        self.t = cohere2.Cohere2Transcriber(e, work / "models" / (e.model_subdir or e.id), "", threads, mode)
        self.vocab = self.t.vocab
        self.languages = list(cohere2.LANGUAGES)

    def logits(self, feats: np.ndarray) -> np.ndarray:
        k, v = self.t.encode(feats)
        return self.t.greedy(k, v, self.t.prompt_ids[:-1], 1, keep_logits=True)[1][0]


class CanaryProbe:
    def __init__(self, work: Path, engine: str, threads: int, mode: str):
        d = work / "models" / engine
        enc, dec = CANARY_FILES[engine]
        self.enc, self.dec = cohere2.session(d / enc, threads), cohere2.session(d / dec, threads)
        self.vocab = cohere2.Vocab.load(d / "tokens.txt")
        self.languages = [s[2:-2] for s in self.vocab.symbols if len(s) == 6 and s[:2] == "<|" and s[-2:] == "|>"]
        self.prompt = [self.vocab.ids[s] for s in
                       CANARY_PREFIX[engine] + ["<|startofcontext|>", "<|startoftranscript|>", "<|emo:undefined|>"]]
        self.names = [i.name for i in self.dec.get_inputs()]
        self.mems = {i.name: i.shape for i in self.dec.get_inputs() if i.name.startswith("decoder_mems")}

    def logits(self, feats: np.ndarray) -> np.ndarray:
        outs = dict(zip([o.name for o in self.enc.get_outputs()], self.enc.run(
            None, {"x": feats[None], "x_len": np.array([len(feats)], np.int64)})))
        state = {m: np.zeros((1, 0, s[2]), np.float32) for m, s in self.mems.items()}
        rest = {n: outs[n] for n in self.names if n in outs}
        for pos, tok in enumerate(self.prompt):
            r = self.dec.run(None, {"decoder_input_ids": np.array([[tok, pos]], np.int32), **state, **rest})
            state = dict(zip(self.mems, r[1:]))
        return r[0].reshape(-1)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--engine", required=True)
    ap.add_argument("--mode", default="verbatim", choices=cohere2.TRANSCRIPT_MODES)
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--limit", type=int)
    ap.add_argument("--no-agc", action="store_true", help="the clip at its own level (short quiet pieces)")
    ap.add_argument("--among", default="", help="also the best of these languages, e.g. pl,en")
    ap.add_argument("sets", nargs="+")
    a = ap.parse_args()
    probe = (CanaryProbe if a.engine in CANARY_FILES else CohereProbe)(a.work, a.engine, a.threads, a.mode)
    ids = [probe.vocab.ids[f"<|{x}|>"] for x in probe.languages]
    among = [x for x in a.among.split(",") if x]
    for name in a.sets:
        rows = [json.loads(x) for x in (a.work / "data" / name / "manifest.jsonl").read_text().splitlines()][:a.limit]
        best, limited, mass, top = Counter(), Counter(), [], Counter()
        for r in rows:
            x = load_audio(r["audio"])
            f = cohere2.features(x if a.no_agc else agc(x))
            if not cohere2.has_signal(f):
                continue
            z = probe.logits(f).astype(np.float64)
            p = np.exp(z - z.max())
            p /= p.sum()
            mass.append(p[ids].sum())
            top[probe.vocab.symbols[int(z.argmax())]] += 1
            best[probe.languages[int(np.argmax(z[ids]))]] += 1
            if among:
                limited[max(among, key=lambda l: z[probe.vocab.ids[f"<|{l}|>"]])] += 1
        lang = rows[0]["lang"]
        n = sum(best.values())
        print(f"{a.engine} {a.mode} {name}: right {best[lang]}/{n}, best {dict(best.most_common(6))}, language tokens' "
              f"share {np.median(mass):.3f}, top token {dict(top.most_common(3))}"
              + (f", among {a.among}: {dict(limited)}" if among else ""), flush=True)


if __name__ == "__main__":
    main()
