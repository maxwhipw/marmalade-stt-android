"""Training data for a dictation cleanup tagger (#167): messy dictation in, per-word edits out.

The tagger is the Granite formatter (#33) with one more label per word: delete. Its input is what any
engine's text becomes after lower-casing and stripping punctuation (apostrophes and in-word hyphens
kept), so it can run after every engine, not only Granite.

Pairs are made, not collected. A clean, cased, punctuated sentence from the formatter's corpora gives
the words and their case and punctuation labels; a rule-based injector then inserts speech noise in
front of clean words, and every inserted word is labelled delete:

    filler          "uh", "um", "you know", "i mean", "like", ...
    repeat          "the the", "i want i want to"
    false start     "can you what time is it", "we were so the plan is"
    restart         part of another sentence, abandoned: "how many reserves are there oh no what animals ..."
    correction      a word said wrong first and repaired, with or without an editing term:
                    "meet on monday no wait on tuesday", "the top shelf the bottom shelf"

About a third of the examples get no noise at all, so clean text (and words like "like" or "i mean"
used for their meaning) teaches the model to leave things alone. No text or label comes from a
language model. The labels are exact by construction: deleting the delete-labelled words gives back
the clean sentence's words (`check`).

    python tagger_data.py build --tokenizer tokenizer.json --out data.pt [--exclude gold.jsonl] sentences.txt [...]
    python tagger_data.py show sentences.txt          # print a few injected examples
"""

import argparse
import json
import random
import re
import sys
from pathlib import Path

CASE_LOWER, CASE_CAP, CASE_UPPER = 0, 1, 2
PUNCT = ["", ".", ",", "?", "!", ":"]
PUNCT_ALIASES = {";": ",", "…": "."}
IGNORE = -100  # label of an inserted word's case and mark: never trained, never applied

# A sentence is used only if every token is plain words with edge punctuation: no digits, symbols or
# URLs, whose spoken and written forms differ (the engines and :textproc own those).
_TOKEN = re.compile(r"""^["'“‘(\[]*([A-Za-z]+(?:['’-][A-Za-z]+)*'?)([.,?!:;…]*)["'”’)\]]*([.,?!:;…]*)$""")


def _case(word: str) -> int:
    letters = [c for c in re.sub(r"(?i)(n't|'re|'s|'d|'ll|'ve|'m|')$", "", word) or word if c.isalpha()]
    if len(letters) > 1 and all(c.isupper() for c in letters):
        return CASE_UPPER
    return CASE_CAP if letters[0].isupper() else CASE_LOWER


def _mark(marks: str) -> int:
    if not marks:
        return 0
    first = PUNCT_ALIASES.get(marks[0], marks[0])
    return PUNCT.index(first) if first in PUNCT else 0


def labels(sentence: str) -> tuple[list[str], list[int], list[int]] | None:
    """(words, case, punct) for one cased, punctuated sentence, or None if it has tokens we don't model."""
    words, case, punct = [], [], []
    for tok in sentence.split():
        if tok in ("-", "–", "—"):
            continue
        m = _TOKEN.match(tok)
        if not m:
            return None
        core = m.group(1).replace("’", "'")
        words.append(core.lower())
        case.append(_case(core))
        punct.append(_mark(m.group(2) or m.group(3)))
    if not words or len(words) > 60:
        return None
    return words, case, punct


def strip(text: str) -> list[str]:
    """Any engine's text in the tagger's input shape: lower case, no punctuation, apostrophes and in-word
    hyphens kept."""
    out = []
    for tok in text.replace("’", "'").lower().split():
        tok = re.sub(r"^[^\w']+|[^\w']+$", "", tok).strip("'")
        if tok:
            out.append(tok)
    return out


def apply(words: list[str], delete: list[int], case: list[int], punct: list[int]) -> str:
    """Clean text from per-word labels: drop deleted words, then case and punctuate the rest."""
    out = []
    for w, d, c, p in zip(words, delete, case, punct):
        if d:
            continue
        if c == CASE_UPPER:
            w = w.upper()
        elif c == CASE_CAP or w == "i" or w.startswith("i'"):
            w = w[:1].upper() + w[1:]
        out.append(w + PUNCT[p])
    if out and not out[0][:1].isupper():
        out[0] = out[0][:1].upper() + out[0][1:]
    return " ".join(out)


# ---- the injector ----

def _weighted(table: list[tuple[str, int]]):
    items = [t[0] for t in table]
    weights = [t[1] for t in table]
    return lambda rng: rng.choices(items, weights)[0].split()


FILLER = _weighted([("uh", 30), ("um", 22), ("er", 3), ("ah", 3), ("hmm", 2), ("mm", 2), ("like", 8),
                    ("you know", 6), ("i mean", 5), ("kind of", 2), ("sort of", 2), ("oh", 2), ("uh uh", 2),
                    ("um um", 1), ("basically", 1)])
START_FILLER = _weighted([("so", 4), ("well", 3), ("okay", 2), ("okay so", 1), ("um so", 2), ("uh", 6),
                          ("um", 5), ("so um", 2), ("yeah so", 1), ("right so", 1)])
MARKER = _weighted([("no", 6), ("no wait", 5), ("wait", 2), ("sorry", 5), ("i mean", 5), ("actually", 4),
                    ("or rather", 2), ("no sorry", 2), ("wait no", 2), ("i meant", 1), ("make that", 1),
                    ("uh no", 2), ("no no", 1), ("oops", 1), ("rather", 1), ("um sorry", 1), ("or", 2),
                    ("oh no", 1), ("actually no", 1), ("instead", 1), ("i mean actually", 1)])
OPENERS = ["i think", "can you", "what is the", "so the", "we were", "it was", "i want", "is it", "do you",
           "the thing is", "we need", "there is", "how about", "i was going to", "let me", "when did",
           "they", "she", "he", "it's", "you", "we", "the", "and the", "what"]

CLASSES = [
    "monday tuesday wednesday thursday friday saturday sunday",
    "january february march april may june july august september october november december",
    "one two three four five six seven eight nine ten eleven twelve fifteen twenty thirty forty fifty hundred",
    "first second third fourth fifth last next",
    "red blue green yellow black white orange purple pink brown grey gray",
    "morning afternoon evening tonight tomorrow today yesterday week month year",
    "left right up down north south east west top bottom front back inside outside",
    "he she they we you i him her them us me",
    "big small large little long short old new hot cold early late",
    "always never often sometimes",
    "this that these those",
    "minutes hours days weeks months years",
    "dog cat car house book door table phone city school room",
]
_CLASS_OF = {w: c.split() for c in CLASSES for w in c.split()}
STOP = set("a an the and or but of to in on at for with is are was were be been it its this that i you he she "
           "we they his her my your our their me him us them not do does did have has had will would can could "
           "so as by from if than then there here what who when where why how".split())


def _wrong(word: str, rng: random.Random, vocab: list[str]) -> str:
    """A plausible word said in place of `word`: another of its class, else a random content word."""
    pool = _CLASS_OF.get(word)
    for _ in range(10):
        w = rng.choice(pool) if pool else rng.choice(vocab)
        if w != word:
            return w
    return "uh"


def inject(words: list[str], rng: random.Random, vocab: list[str], p_clean: float = 0.35,
           other: list[str] | None = None, p_vocab_swap: float = 0.3) -> tuple[list[str], list[int], list[int]]:
    """Speech noise inserted in front of clean words. Returns (spoken words, delete labels, source index):
    the source index maps each spoken word to its clean word, or -1 for an inserted one. `other` is another
    sentence's words, for a restart that abandons a whole thought. `p_vocab_swap`: how often a correction
    may swap a word that has no class (CLASSES) for a random content word; r1 used 0.3, r2 none, because
    those unrelated swaps taught the r1 model to drop content words."""
    n = len(words)
    before: list[list[str]] = [[] for _ in range(n + 1)]
    if rng.random() >= p_clean:
        for _ in range(rng.choices((1, 2, 3), (50, 35, 15))[0]):
            op = rng.choices(("filler", "repeat", "false_start", "restart", "correction", "unmarked"),
                             (40, 20, 12, 6, 14, 8))[0]
            i = rng.randrange(n)
            if op == "filler":
                if i == 0 and rng.random() < 0.5:
                    before[0] += START_FILLER(rng)
                else:
                    before[i] += FILLER(rng)
            elif op == "repeat":
                k = min(rng.choices((1, 2, 3), (60, 30, 10))[0], n - i)
                ins = words[i:i + k] * rng.choices((1, 2), (90, 10))[0]
                if rng.random() < 0.2:
                    ins = ins + FILLER(rng)
                before[i] += ins
            elif op == "restart" and other and len(other) >= 5:  # "how many reserves are in warsaw oh no what ..."
                # always cut off well before its end: a whole sentence before another one is a run-on, not a restart
                ins = other[: rng.randint(3, min(10, len(other) - 2))]
                if rng.random() < 0.85:
                    ins = ins + MARKER(rng)
                before[0 if rng.random() < 0.7 else i] += ins
            elif op == "false_start":
                if rng.random() < 0.5:
                    i = 0
                if rng.random() < 0.5:
                    k = rng.randint(1, 3)
                    ins = words[i:i + k] + [rng.choice(OPENERS).split()[0]]
                else:
                    ins = rng.choice(OPENERS).split()
                if rng.random() < 0.25:
                    ins += MARKER(rng)
                before[i] += ins
            else:  # a correction: [context] wrong-word [marker] then the clean words from the context on
                if words[i] in STOP and words[i] not in _CLASS_OF:
                    continue
                if words[i] not in _CLASS_OF and rng.random() >= p_vocab_swap:
                    continue
                j = max(0, i - rng.choices((0, 1, 2), (50, 30, 20))[0])
                ins = words[j:i] + [_wrong(words[i], rng, vocab)]
                if op == "correction":
                    ins += MARKER(rng)
                elif rng.random() < 0.2:
                    ins += ["uh"]
                before[j] += ins
    spoken, delete, src = [], [], []
    for i in range(n + 1):
        spoken += before[i]
        delete += [1] * len(before[i])
        src += [-1] * len(before[i])
        if i < n:
            spoken.append(words[i])
            delete.append(0)
            src.append(i)
    return spoken, delete, src


def check(clean: list[str], spoken: list[str], delete: list[int]) -> bool:
    return [w for w, d in zip(spoken, delete) if not d] == clean


def example(group, rng, vocab, p_clean=0.35, other=None, p_vocab_swap=0.3) -> tuple[list[str], list[int], list[int], list[int]]:
    """One training example from 1-3 labelled sentences: (spoken words, delete, case, punct)."""
    words = [w for g in group for w in g[0]]
    case = [c for g in group for c in g[1]]
    punct = [p for g in group for p in g[2]]
    spoken, delete, src = inject(words, rng, vocab, p_clean, other, p_vocab_swap)
    assert check(words, spoken, delete)
    return (spoken, delete, [case[s] if s >= 0 else IGNORE for s in src],
            [punct[s] if s >= 0 else IGNORE for s in src])


def read_sentences(files: list[Path], exclude: set[str]) -> tuple[list, int]:
    out, dropped = [], 0
    for f in files:
        for line in Path(f).read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line:
                continue
            lab = labels(line)
            if lab is None or " ".join(lab[0]) in exclude:
                dropped += 1
                continue
            out.append(lab)
    return out, dropped


def gold_exclusions(paths: list[Path]) -> set[str]:
    """Every reference and raw text of the test/dev sets, in the tagger's input shape, so none is trained on."""
    out = set()
    for p in paths:
        for line in p.read_text().splitlines():
            if line.strip():
                it = json.loads(line)
                for t in it.get("references", []) + [it.get("raw", "")]:
                    out.add(" ".join(strip(t)))
    return out


def build_vocab(sentences, rng, size=20000) -> list[str]:
    sample = rng.sample(sentences, min(len(sentences), 200000))
    words = [w for s in sample for w in s[0] if w not in STOP and len(w) > 2 and "'" not in w]
    return rng.sample(words, min(size, len(words)))


def build(files, tokenizer_json, out, max_tokens, seed, exclude_paths, p_clean, p_vocab_swap) -> None:
    import torch
    from tokenizers import Tokenizer

    tok = Tokenizer.from_file(str(tokenizer_json))
    rng = random.Random(seed)
    sentences, dropped = read_sentences(files, gold_exclusions(exclude_paths))
    rng.shuffle(sentences)
    vocab = build_vocab(sentences, rng)
    ids, starts, case, punct, delete = [], [], [], [], []
    tok_off, word_off = [0], [0]
    i = n_noisy = 0
    while i < len(sentences):
        k = rng.choice((1, 1, 2, 3))
        group = sentences[i:i + k]
        i += k
        spoken, d, c, p = example(group, rng, vocab, p_clean, rng.choice(sentences)[0], p_vocab_swap)
        e_ids, e_starts = [], []
        for w in spoken:
            e_starts.append(len(e_ids))
            e_ids += tok.encode(" " + w, add_special_tokens=False).ids
        if len(e_ids) > max_tokens:
            continue
        n_noisy += any(d)
        ids += e_ids
        starts += e_starts
        delete += d
        case += c
        punct += p
        tok_off.append(len(ids))
        word_off.append(len(starts))
    torch.save({
        "ids": torch.tensor(ids, dtype=torch.int16), "starts": torch.tensor(starts, dtype=torch.int16),
        "delete": torch.tensor(delete, dtype=torch.int8), "case": torch.tensor(case, dtype=torch.int16),
        "punct": torch.tensor(punct, dtype=torch.int16),
        "tok_off": torch.tensor(tok_off, dtype=torch.int64), "word_off": torch.tensor(word_off, dtype=torch.int64),
    }, out)
    print(f"{len(sentences)} sentences ({dropped} dropped), {len(tok_off) - 1} examples ({n_noisy} with noise), "
          f"{len(ids)} tokens, {sum(delete)}/{len(delete)} words to delete -> {out}", file=sys.stderr)


def show(files, n, seed) -> None:
    rng = random.Random(seed)
    sentences, _ = read_sentences(files, set())
    vocab = build_vocab(sentences, rng)
    for _ in range(n):
        group = rng.sample(sentences, rng.choice((1, 1, 2)))
        spoken, d, c, p = example(group, rng, vocab, other=rng.choice(sentences)[0])
        print(" ".join(w.upper() if x else w for w, x in zip(spoken, d)))
        print("   ->", apply(spoken, d, [0 if v == IGNORE else v for v in c], [0 if v == IGNORE else v for v in p]))


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    b = sub.add_parser("build")
    b.add_argument("files", nargs="+", type=Path)
    b.add_argument("--tokenizer", type=Path, required=True)
    b.add_argument("--out", type=Path, required=True)
    b.add_argument("--exclude", type=Path, nargs="*", default=[], help="jsonl sets never to train on")
    b.add_argument("--max-tokens", type=int, default=192)
    b.add_argument("--p-clean", type=float, default=0.35, help="share of examples left clean (r2: 0.5)")
    b.add_argument("--p-vocab-swap", type=float, default=0.3, help="see inject (r2: 0)")
    b.add_argument("--seed", type=int, default=167)
    s = sub.add_parser("show")
    s.add_argument("files", nargs="+", type=Path)
    s.add_argument("-n", type=int, default=12)
    s.add_argument("--seed", type=int, default=1)
    args = ap.parse_args()
    if args.cmd == "build":
        build(args.files, args.tokenizer, args.out, args.max_tokens, args.seed, args.exclude, args.p_clean,
              args.p_vocab_swap)
    else:
        show(args.files, args.n, args.seed)


if __name__ == "__main__":
    main()
