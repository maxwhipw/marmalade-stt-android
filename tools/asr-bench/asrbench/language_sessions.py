"""#247: whole sessions where the engine chooses the language: does the live text flip, does a new Final choose anew?

  # live partials, told / free / held to a set, on the same clips
  python -m asrbench.language_sessions partials --work .. --engine cohere-transcribe-2-nano --among pl,en fleurs-pl-q0
  # one session that changes language at every pause: pieces of the two sets in turn
  python -m asrbench.language_sessions switch --work .. --engine cohere-transcribe-2-nano --among pl,en \\
      fleurs-pl-c0 fleurs-en-c0

`partials` runs `offline_session(partials=True)` on virtual time (a decode costs --overhead + --rtf x its audio) with
SoftAgc, and prints `partials.py`'s flicker (words shown and then taken back) over the text the app would show, once
told the language, once detecting freely and once among the set. Every decode chooses on its own, so a flip between
two partials shows as flicker. For the Nano and Canary 1B v2 it also counts the utterances whose live text or Final was
decoded in more than one language of the set. Canary (#316; --modes told,among: it has no free detection) runs in
Python here (canary_set_study.py), with --partial-budget 0 and its own --rtf.

`switch` joins --turns pieces of the sets in turn, 1.5 s of room noise between them, into one session per clip, and
prints how many Finals chose their piece's language (the two that note their choice). A session with another number
of Finals than pieces (a piece the VAD heard no speech in, or split) is left out.
"""

import argparse
from pathlib import Path

import numpy as np

from . import canary_set_study, cohere2, engines as E
from .backends import SAMPLE_RATE, OfflineTranscriber, silero_vad
from .partials import clip_metrics, _record
from .run import load_audio, read_jsonl
from .session import PartialPace, SimClock, max_decode_samples, offline_session, OFFLINE_PREROLL_SAMPLES


class Nano(cohere2.Cohere2Transcriber):
    """Cohere2Transcriber that notes the language each decode chose from the set."""

    chosen: list[str]

    def language_scores(self, k, v):
        z = super().language_scores(k, v)
        by = dict(zip(cohere2.LANGUAGES, z))
        self.chosen.append(max(self.among, key=lambda x: by[x] + self.among[x]))
        return z

    def transcribe(self, samples):
        n = len(self.chosen)
        text = super().transcribe(samples)
        if self.among and len(self.chosen) == n:
            self.chosen.append("")  # nothing heard: no choice made
        return text


class Canary(canary_set_study.Canary):
    """Canary 1B v2 told `hint`, or choosing among a set as sherpa patch 0019 does; notes each decode's language."""

    def __init__(self, work: Path, threads: int, hint: str, among: list[str] | None):
        super().__init__(work, threads)
        self.hint, self.among, self.chosen = hint, among or [], []

    def transcribe(self, samples):
        feats = cohere2.features(samples, "sherpa")
        audio = self.encode(feats)
        z, pos, state = self.languages(audio)
        lang = self.hint or max(self.among, key=lambda x: z[self.lang_ids[x]] + E.CANARY_1B_V2_LANGUAGE_BONUS[x])
        self.chosen.append(lang)
        return self.text(lang, pos, state, audio, cohere2.has_signal(feats))


def load(work: Path, name: str, hint: str, among: list[str] | None, threads: int):
    if name in cohere2.ENGINES:
        e = cohere2.ENGINES[name]
        rec = Nano(e, work / "models" / (e.model_subdir or e.id), hint, threads, "clean", among=among)
        rec.chosen = []
        return rec, e
    e = E.BY_ID[name]
    if name == canary_set_study.ENGINE:
        if not (hint or among):
            raise SystemExit(f"{name} can't detect freely: --modes told,among")
        return Canary(work, threads, hint, among), e
    return OfflineTranscriber(e, work / "models" / e.id, hint, num_threads=threads, among=among), e


def session(rec, engine, vad, x, hint: str, a, partials: bool):
    clock = SimClock(lambda audio_s, _wall: a.overhead + a.rtf * audio_s) if partials else None
    return offline_session(x, rec, vad, 1.5, 0.5, partials=partials, clock=clock, soft_agc=True,
                           max_decode=max_decode_samples(engine.family, hint, OFFLINE_PREROLL_SAMPLES, ""),
                           pace=PartialPace() if partials else None, partial_budget=a.partial_budget if partials else 0.0)


def partials(a, vad) -> None:
    among = a.among.split(",")
    print(f"{'set':15} {'mode':10} {'utterances':>10} {'partials':>8} {'flicker words/utterance':>24}  mixed languages")
    for mode in a.modes.split(","):
        for name in a.sets:
            rows = read_jsonl(a.work / "data" / name / "manifest.jsonl")[:a.limit]
            hint = rows[0]["lang"] if mode == "told" else ""
            rec, engine = load(a.work, a.engine, hint, among if mode == "among" else None, a.threads)
            utts, mixed = [], 0
            for utt in rows:
                x = load_audio(utt["audio"])
                if hasattr(rec, "chosen"):
                    rec.chosen.clear()
                res = session(rec, engine, vad, x, hint, a, True)
                utts += clip_metrics(_record(utt["id"], len(x) / SAMPLE_RATE, res, {}), "after")
                mixed += len({c for c in getattr(rec, "chosen", []) if c}) > 1
            n = max(1, len(utts))
            print(f"{name:15} {mode:10} {len(utts):10} {sum(u['partials'] for u in utts):8} "
                  f"{sum(u['flicker'] for u in utts) / n:24.2f}  "
                  + (f"{mixed} of {len(rows)} clips" if mode == "among" and hasattr(rec, "chosen") else ""), flush=True)


def switch(a, vad) -> None:
    among = a.among.split(",")
    sets = [read_jsonl(a.work / "data" / s / "manifest.jsonl") for s in a.sets]
    langs = [s[0]["lang"] for s in sets]
    rec, engine = load(a.work, a.engine, "", among, a.threads)
    if not hasattr(rec, "chosen"):
        raise SystemExit("switch reads the choice itself, so it is for the Nano and Canary 1B v2")
    rng = np.random.default_rng(247)
    right = total = left_out = 0
    for c in range(a.limit or 30):
        turns = [t % len(sets) for t in range(a.turns)]
        parts = []
        for i, t in enumerate(turns):
            piece = sets[t][(c * a.turns + i) % len(sets[t])]
            parts += [load_audio(piece["audio"]), rng.normal(0, 10 ** (-70 / 20), int(1.5 * SAMPLE_RATE)).astype(np.float32)]
        rec.chosen.clear()
        session(rec, engine, vad, np.concatenate(parts), "", a, False)
        got = [x for x in rec.chosen if x]
        if len(got) != len(turns):
            left_out += 1
            continue
        right += sum(g == langs[t] for g, t in zip(got, turns))
        total += len(turns)
    print(f"{a.engine} {'+'.join(a.sets)}: {right} of {total} Finals in their piece's language, "
          f"{left_out} sessions left out (another number of Finals than pieces)")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("step", choices=("partials", "switch"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--engine", required=True)
    ap.add_argument("--among", required=True)
    ap.add_argument("--modes", default="told,auto,among")
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--limit", type=int)
    ap.add_argument("--turns", type=int, default=6)
    ap.add_argument("--overhead", type=float, default=0.05, help="virtual seconds per decode")
    ap.add_argument("--rtf", type=float, default=0.1, help="virtual decode seconds per second (the Nano on a Pixel 6a)")
    ap.add_argument("--partial-budget", type=float, default=1.0, help="partialBudgetMs in seconds; 0: a fixed 6 s window")
    ap.add_argument("sets", nargs="+")
    a = ap.parse_args()
    vad = silero_vad(a.work / "silero_vad.onnx")
    (partials if a.step == "partials" else switch)(a, vad)


if __name__ == "__main__":
    main()
