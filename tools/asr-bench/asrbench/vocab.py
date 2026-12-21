"""Vocabulary rescoring after the greedy transducer decode (#149): host-side measurement.

The method is hex's (anomalyco/hex, MIT; the code is anomalyco/transcribe.cpp at 7045d1c,
src/arch/parakeet/vocabulary.cpp and the rescoring in decoder.cpp, MIT, Copyright (c) 2026 The
transcribe.cpp authors). This is a re-implementation in Python, not a copy, but its candidate
finder follows theirs rule for rule (letters, the consonant skeleton, the rank, the inflection and
address skips, the shorter-span rule, the scoring window), so credit them if any of it reaches the
app. In short:

1. The greedy decode is left alone (`TdtModel.greedy`, sherpa-onnx's DecodeOneTDT step for step).
2. `candidates` picks spans of 1-4 written words that look or sound like a listed term, at most 16.
3. For each one, `TdtModel.score` sums the transducer's probability of the written pieces and of the
   term's pieces over the same encoder frames, from the predictor state before the span.
4. The term replaces the span when log P(term) + boost x pieces >= log P(heard) (`apply`); the
   default boost is 2.5 nats per term piece. Overlapping winners: the larger gain stays.

Differences from transcribe.cpp, on purpose: no sounds-like spellings (no user ones in phase A);
`letters` keeps non-ASCII letters and digits only (theirs keeps every non-ASCII byte); the predictor
state before every emitted token is kept from the decode instead of checkpoints plus replay; the term
score is computed exactly (no early stop) so one decode serves every boost of a sweep, with the
row-by-row bounds kept so `Scored.term_rows_at` can count what the early stop would have run; TDT only
(both our transducers are TDT).
"""

from __future__ import annotations

import math
import time
import unicodedata
from dataclasses import dataclass
from pathlib import Path

import numpy as np

SP = "▁"  # SentencePiece's word-start marker
MAX_TERMS = 64
MAX_TERM_PIECES = 12
MAX_SPAN_WORDS = 4
MAX_CANDIDATES = 16
MAX_WINDOW_FRAMES = 96
WINDOW_LEAD = 4  # encoder frames before the span's first token
WINDOW_TAIL = 6  # after its last
MIN_FUZZY_LETTERS = 5
DEFAULT_BOOST = 2.5  # nats per term piece
INFLECTIONS = ("s", "es", "ed", "d", "ing", "er", "ers")
ADDRESS_CHARS = set("./@:\\_")
NEG_INF = -math.inf


# ---------------------------------------------------------------------------------------------
# Text side: pieces, words, terms, candidates


def is_special(piece: str) -> bool:
    return len(piece) >= 2 and piece[0] == "<" and piece[-1] == ">"


def piece_text(piece: str) -> str:
    return piece.replace(SP, " ")


def pieces_text(pieces: list[str]) -> str:
    """sherpa-onnx's text for a NeMo transducer: pieces joined, the marker as a space, one leading
    space dropped."""
    text = "".join(piece_text(p) for p in pieces if not is_special(p))
    return text[1:] if text.startswith(" ") else text


def has_alnum(text: str) -> bool:
    return any(ch.isalnum() for ch in text)


def letters(text: str) -> str:
    """Lowercase letters and digits only: "Forgejo's" -> "forgejos", "open code" -> "opencode"."""
    return "".join(ch.lower() for ch in text if ch.isalnum())


_SKELETON = {"b": "p", "v": "p", "d": "t", "g": "k", "c": "k", "q": "k", "z": "s", "x": "ks"}


def skeleton(word: str) -> str:
    """A rough consonant-sound spelling of `letters` output: vowels, y and w dropped (a leading vowel
    or y becomes "*"), h kept only first, voiced and unvoiced pairs merged, ph -> f, doubles merged."""
    out: list[str] = []

    def push(s: str) -> None:
        for c in s:
            if not out or out[-1] != c:
                out.append(c)

    i = 0
    while i < len(word):
        c = word[i]
        if i == 0 and c in "aeiouy":
            out.append("*")
        elif c in "aeiouyw":
            pass
        elif c == "h":
            if i == 0:
                push("h")
        elif c == "p" and i + 1 < len(word) and word[i + 1] == "h":
            push("f")
            i += 1
        else:
            push(_SKELETON.get(c, c))
        i += 1
    return "".join(out)


def edit_distance(a: str, b: str) -> int:
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        cur = [i] + [0] * len(b)
        for j in range(1, len(b) + 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] != b[j - 1]))
        prev = cur
    return prev[-1]


class Bpe:
    """SentencePiece BPE encoding from tokens.txt alone. In a BPE model the piece scores fall with the
    id, so merging the adjacent pair whose union has the lowest id, until none is a piece, is
    SentencePiece's own encoding (checked against the sentencepiece package on Parakeet v3's model)."""

    def __init__(self, pieces: list[str]):
        self.ids = {p: i for i, p in enumerate(pieces) if not is_special(p)}

    def encode(self, text: str) -> list[int] | None:
        """Pieces of " " + text, or None when a character has no piece."""
        text = " ".join(unicodedata.normalize("NFKC", text).split())
        syms = list(SP + text.replace(" ", SP))
        while len(syms) > 1:
            best, at = None, -1
            for i in range(len(syms) - 1):
                r = self.ids.get(syms[i] + syms[i + 1])
                if r is not None and (best is None or r < best):
                    best, at = r, i
            if best is None:
                break
            syms[at:at + 2] = [syms[at] + syms[at + 1]]
        ids = [self.ids.get(s) for s in syms]
        return None if any(i is None for i in ids) else ids


@dataclass(frozen=True)
class Term:
    text: str
    ids: tuple[int, ...]
    letters: str
    skeleton: str


def compile_terms(texts: list[str], bpe: Bpe) -> list[Term]:
    terms = []
    for raw in texts[:MAX_TERMS]:
        text = raw.strip()
        ids = bpe.encode(text) if text else None
        if not ids or len(ids) > MAX_TERM_PIECES or not letters(text):
            continue
        terms.append(Term(text, tuple(ids), letters(text), skeleton(letters(text))))
    return terms


@dataclass
class Word:
    first: int  # token index of its first piece
    core_end: int  # one past its last piece with a letter or digit
    end: int  # one past its last piece
    text: str = ""


def words_of(pieces: list[str]) -> list[Word]:
    """The written words with their token ranges. Trailing punctuation stays outside a word's core,
    and so does a possessive "'s" ("Forgejo's" -> core "Forgejo")."""
    words: list[Word] = []
    cur: Word | None = None

    def close(end: int) -> None:
        nonlocal cur
        if cur is None:
            return
        cur.end = end
        if (cur.core_end >= cur.first + 3 and piece_text(pieces[cur.core_end - 2]).strip() == "'"
                and letters(piece_text(pieces[cur.core_end - 1])) == "s"):
            cur.core_end -= 2
        if cur.core_end > cur.first:
            cur.text = "".join(piece_text(p) for p in pieces[cur.first:cur.core_end]).strip()
        words.append(cur)
        cur = None

    for i, p in enumerate(pieces):
        if is_special(p):
            close(i)
            continue
        if cur is None or p.startswith(SP):
            close(i)
            cur = Word(first=i, core_end=i, end=i)
        if has_alnum(piece_text(p)):
            cur.core_end = i + 1
    close(len(pieces))
    return words


def rank(span_letters: str, term: Term) -> float | None:
    """How close a span's letters are to a term (lower is closer), or None when not close."""
    if span_letters == term.letters:
        return 0.01
    n, s = len(term.letters), len(span_letters)
    if n < MIN_FUZZY_LETTERS or s * 2 < n or s > n * 2:
        return None
    d_letters = edit_distance(span_letters, term.letters)
    d_skel = edit_distance(skeleton(span_letters), term.skeleton)
    # One consonant sound off is a mishearing only in a long name; in a short one it matches
    # ordinary words.
    max_skel = 1 if len(term.skeleton) >= 5 else 0
    if d_letters > max(1, n // 3) and d_skel > max_skel:
        return None
    return d_letters / n + 0.5 * d_skel


@dataclass(frozen=True)
class Candidate:
    first: int  # token index of the span's first piece
    end: int  # one past its last core piece
    term: int  # index into the term list
    rank: float
    text: str  # the span as written


def candidates(words: list[Word], terms: list[Term]) -> list[Candidate]:
    def is_span(a: int, n: int) -> bool:
        for k in range(a, a + n):
            w = words[k]
            if w.core_end <= w.first or (k < a + n - 1 and w.core_end != w.end) or ADDRESS_CHARS & set(w.text):
                return False
        return True

    def span_letters(a: int, n: int) -> str:
        return "".join(letters(w.text) for w in words[a:a + n])

    out: list[Candidate] = []
    for a in range(len(words)):
        for n in range(1, MAX_SPAN_WORDS + 1):
            if a + n > len(words) or not is_span(a, n):
                break
            sl = span_letters(a, n)
            text = " ".join(w.text for w in words[a:a + n])
            for t, term in enumerate(terms):
                # Already the term, or differing only in case (not an acoustic question); a split or
                # join ("open code") is one.
                if text == term.text or (n == 1 and sl == term.letters):
                    continue
                # An inflection of the term is the term, already written ("Forgejo's" aside, which
                # words_of has cut off).
                if sl.startswith(term.letters) and sl[len(term.letters):] in INFLECTIONS:
                    continue
                r = rank(sl, term)
                if r is None:
                    continue
                # A longer span loses to the shorter one inside it that is at least as close, so a
                # term never swallows a neighbouring word.
                if n > 1 and any(x is not None and x <= r for x in
                                 (rank(span_letters(a + 1, n - 1), term), rank(span_letters(a, n - 1), term))):
                    continue
                out.append(Candidate(words[a].first, words[a + n - 1].core_end, t, r, text))
    out.sort(key=lambda c: c.rank)  # stable
    return out[:MAX_CANDIDATES]


# ---------------------------------------------------------------------------------------------
# The TDT forward score over a window


def tdt_window_logprob(lp_tok: np.ndarray, lp_blank: np.ndarray, lp_dur: np.ndarray,
                       durations: list[int]) -> float:
    """log P(ids | window) under a TDT transducer, summed over alignments.

    lp_tok[u, t]: log P(ids[u]) with u ids already emitted, at window frame t (shape [U, W]);
    lp_blank[u, t] (shape [U + 1, W]); lp_dur[u, t, k]: log P(duration durations[k]).
    An alignment starts at frame 0 with nothing emitted; a token or blank at frame t with duration d
    moves to frame t + d (blanks only with d > 0). It counts once it has emitted every id and stands
    on or past the window's last frame; a blank from the last frame itself is not taken, so no
    alignment is counted twice.
    """
    n_u, w = lp_tok.shape[0], lp_blank.shape[1]
    max_d = max(durations)
    tok, blank, dur = lp_tok.tolist(), lp_blank.tolist(), lp_dur.tolist()
    alpha = [[NEG_INF] * (n_u + 1) for _ in range(w + max_d)]
    alpha[0][0] = 0.0

    def add(t: int, u: int, v: float) -> None:
        a = alpha[t][u]
        if a == NEG_INF:
            alpha[t][u] = v
        else:
            hi = a if a > v else v
            alpha[t][u] = hi + math.log1p(math.exp(-abs(a - v)))

    for t in range(w):
        row = alpha[t]
        for u in range(n_u + 1):
            a = row[u]
            if a == NEG_INF:
                continue
            for k, d in enumerate(durations):
                ld = dur[u][t][k]
                if u < n_u:
                    add(t + d, u + 1, a + tok[u][t] + ld)
                if d > 0 and not (u == n_u and t == w - 1):
                    add(t + d, u, a + blank[u][t] + ld)
    ends = [alpha[t][n_u] for t in range(w - 1, w + max_d) if alpha[t][n_u] != NEG_INF]
    if not ends:
        return NEG_INF
    hi = max(ends)
    return hi + math.log(sum(math.exp(e - hi) for e in ends))


# ---------------------------------------------------------------------------------------------
# The model: features, encoder, greedy decode, window scores (ONNX Runtime on sherpa's files)


@dataclass
class Hyp:
    tokens: list[int]
    frames: list[int]  # encoder frame each token was emitted at
    durations: list[int]  # its predicted duration
    pre_g: np.ndarray  # [n + 1, H]: the predictor output before token i (row n: after the last)
    pre_state: list[np.ndarray]  # each [n + 1, L, H]: the predictor state before token i
    joiner_calls: int
    decoder_calls: int


@dataclass
class Scored:
    cand: Candidate
    window: tuple[int, int]  # encoder frames [s, e]
    heard_lp: float
    term_lp: float
    n_pieces: int  # the term's
    heard_pieces: int
    # Running upper bound on term_lp after each term piece (the sum of each piece's best frame):
    # transcribe.cpp stops scoring a term once it falls below heard_lp - boost x pieces.
    term_bounds: list[float]

    def gain(self, boost: float) -> float:
        return self.term_lp + boost * self.n_pieces - self.heard_lp

    def term_rows_at(self, boost: float) -> int:
        """Predictor/joiner rows the term score would run with transcribe.cpp's early stop."""
        floor = self.heard_lp - boost * self.n_pieces
        for u, b in enumerate(self.term_bounds):
            if b < floor:
                return u + 1
        return self.n_pieces + 1

    def columns_at(self, boost: float) -> int:
        """Joiner columns (frame x predictor row) of this candidate: heard, then term."""
        w = self.window[1] - self.window[0] + 1
        return w * (self.heard_pieces + 1) + w * self.term_rows_at(boost)


def apply(hyp_tokens: list[int], scored: list[Scored], terms: list[Term], boost: float) -> list[int]:
    """The tokens with every winning term swapped in; overlapping winners: the larger gain stays."""
    wins = sorted((s for s in scored if s.gain(boost) >= 0), key=lambda s: -s.gain(boost))
    chosen: list[Scored] = []
    for s in wins:
        if all(s.cand.end <= c.cand.first or c.cand.end <= s.cand.first for c in chosen):
            chosen.append(s)
    out, i = [], 0
    for s in sorted(chosen, key=lambda s: s.cand.first):
        out += hyp_tokens[i:s.cand.first] + list(terms[s.cand.term].ids)
        i = s.cand.end
    return out + hyp_tokens[i:]


def read_tokens(path: Path) -> list[str]:
    pieces = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            piece, idx = line.rsplit(" ", 1) if " " in line else (line, str(len(pieces)))
            assert int(idx) == len(pieces), line
            pieces.append(piece)
    return pieces


class TdtModel:
    """A NeMo TDT transducer from sherpa-onnx's encoder/decoder/joiner files, run with ONNX Runtime the
    way sherpa-onnx v1.13.8 runs it (features, encoder, DecodeOneTDT), with the predictor states kept."""

    MAX_TOKENS_PER_FRAME = 5  # DecodeOneTDT

    def __init__(self, model_dir: Path, encoder: str, decoder: str = "decoder.int8.onnx",
                 joiner: str = "joiner.int8.onnx", tokens: str = "tokens.txt", threads: int = 2):
        import onnxruntime as ort

        from .backends import x64_without_vnni

        def session(name: str):
            so = ort.SessionOptions()
            so.intra_op_num_threads = threads
            so.inter_op_num_threads = 1
            if x64_without_vnni():
                so.add_session_config_entry("session.x64quantprecision", "1")  # #104
            return ort.InferenceSession(str(model_dir / name), so, providers=["CPUExecutionProvider"])

        self.enc, self.dec, self.join = session(encoder), session(decoder), session(joiner)
        self.pieces = read_tokens(model_dir / tokens)
        self.blank = len(self.pieces) - 1
        assert self.pieces[self.blank] == "<blk>", self.pieces[self.blank]
        self.feat_dim = self.enc.get_inputs()[0].shape[1]
        out_dim = self.join.get_outputs()[0].shape[-1]
        self.durations = list(range(out_dim - len(self.pieces)))
        assert self.durations, "not a TDT joiner"
        self.dec_names = [i.name for i in self.dec.get_inputs()]
        layers, _, hidden = self.dec.get_inputs()[2].shape
        self.state_shape = (layers, 1, hidden)
        self.bpe = Bpe(self.pieces)
        # Score window columns one joiner call each (the greedy decode's own rounding) instead of one
        # call per predictor row.
        self.exact_columns = False

    def features(self, samples: np.ndarray) -> np.ndarray:
        """[T, feat_dim]: kaldi-native-fbank as sherpa-onnx configures it for NeMo, then per-feature
        normalisation (sherpa's NemoNormalizePerFeature)."""
        import kaldi_native_fbank as knf

        opts = knf.FbankOptions()
        opts.frame_opts.dither = 0
        opts.frame_opts.snip_edges = False
        opts.frame_opts.samp_freq = 16000
        opts.frame_opts.frame_shift_ms = 10
        opts.frame_opts.frame_length_ms = 25
        opts.frame_opts.remove_dc_offset = False
        opts.frame_opts.window_type = "povey"
        opts.mel_opts.num_bins = self.feat_dim
        opts.mel_opts.low_freq = 0
        opts.mel_opts.high_freq = -400
        opts.mel_opts.is_librosa = True
        fb = knf.OnlineFbank(opts)
        fb.accept_waveform(16000, samples.astype(np.float32).tolist())
        fb.input_finished()
        x = np.array([fb.get_frame(i) for i in range(fb.num_frames_ready)], np.float32)
        mean = x.mean(axis=0)
        std = np.sqrt(((x - mean) ** 2).mean(axis=0))
        return ((x - mean) / (std + 1e-5)).astype(np.float32)

    def encode(self, samples: np.ndarray) -> np.ndarray:
        """[T', D] encoder frames."""
        f = self.features(samples)
        out, n = self.enc.run(None, {self.enc.get_inputs()[0].name: f.T[None],
                                     self.enc.get_inputs()[1].name: np.array([len(f)], np.int64)})
        return np.ascontiguousarray(out[0, :, :int(n[0])].T)

    def predict(self, ids: list[int], state: list[np.ndarray]) -> tuple[np.ndarray, list[np.ndarray]]:
        """Predictor outputs [len(ids), H] after each id, and the state after the last."""
        out = self.dec.run(None, {self.dec_names[0]: np.array([ids], np.int32),
                                  self.dec_names[1]: np.array([len(ids)], np.int32),
                                  self.dec_names[2]: state[0], self.dec_names[3]: state[1]})
        return out[0][0].T, [out[2], out[3]]

    def joint(self, frames: np.ndarray, g: np.ndarray) -> np.ndarray:
        """Logits [W, U, vocab + durations] for encoder frames [W, D] against predictor rows [U, H]."""
        return self.join.run(None, {self.join.get_inputs()[0].name: frames.T[None],
                                    self.join.get_inputs()[1].name: g.T[None]})[0][0]

    def greedy(self, enc: np.ndarray) -> Hyp:
        """sherpa-onnx's DecodeOneTDT."""
        state = [np.zeros(self.state_shape, np.float32), np.zeros(self.state_shape, np.float32)]
        g, state = self.predict([self.blank], state)
        g = g[0]
        tokens, frames, durs, pre_g, pre_s = [], [], [], [], []
        joiner_calls, decoder_calls = 0, 1
        v = len(self.pieces)
        t, per_frame = 0, 0
        while t < len(enc):
            logit = self.joint(enc[t:t + 1], g[None])[0, 0]
            joiner_calls += 1
            y = int(np.argmax(logit[:v]))
            skip = int(np.argmax(logit[v:]))
            if y != self.blank:
                tokens.append(y)
                frames.append(t)
                durs.append(skip)
                pre_g.append(g)
                pre_s.append(np.stack([s[:, 0] for s in state]))
                g, state = self.predict([y], state)
                g = g[0]
                decoder_calls += 1
                per_frame += 1
            if skip > 0:
                per_frame = 0
            if per_frame >= self.MAX_TOKENS_PER_FRAME:
                per_frame, skip = 0, 1
            if y == self.blank and skip == 0:
                per_frame, skip = 0, 1
            t += skip
        pre_g.append(g)
        pre_s.append(np.stack([s[:, 0] for s in state]))
        st = np.stack(pre_s)  # [n + 1, 2, L, H]
        return Hyp(tokens, frames, durs, np.stack(pre_g), [st[:, 0], st[:, 1]], joiner_calls, decoder_calls)

    def text(self, tokens: list[int]) -> str:
        return pieces_text([self.pieces[i] for i in tokens])

    def window(self, hyp: Hyp, cand: Candidate, n_frames: int) -> tuple[int, int] | None:
        """Encoder frames [s, e] for a candidate: a few either side of the span, clipped to the
        neighbouring tokens' frames; None when longer than MAX_WINDOW_FRAMES."""
        s = max(hyp.frames[cand.first] - WINDOW_LEAD, 0)
        if cand.first > 0:
            s = max(s, hyp.frames[cand.first - 1])
        last = cand.end - 1
        e = hyp.frames[last] + max(hyp.durations[last], 1) + WINDOW_TAIL
        if cand.end < len(hyp.tokens):
            e = min(e, hyp.frames[cand.end])
        e = min(e, n_frames - 1)
        if e < s or e - s + 1 > MAX_WINDOW_FRAMES:
            return None
        return s, e

    def span_logprob(self, frames: np.ndarray, g0: np.ndarray, state: list[np.ndarray],
                     ids: list[int]) -> tuple[float, list[float]]:
        """log P(ids | frames) from predictor output g0 and state, plus the running upper bound after
        each id (the sum of each id's best frame)."""
        # One predictor step and one joiner call per row, as the greedy decode and transcribe.cpp do:
        # the int8 files quantize activations dynamically, over the whole call, so a call over
        # [W, U + 1] or over U ids at once rounds differently (#149 README).
        g = [g0]
        for i in ids:
            o, state = self.predict([i], state)
            g.append(o[0])
        if self.exact_columns:
            logits = np.stack([np.stack([self.joint(frames[t:t + 1], gu[None])[0, 0] for gu in g])
                               for t in range(len(frames))])
        else:
            logits = np.concatenate([self.joint(frames, gu[None]) for gu in g], axis=1)
        logits = logits.astype(np.float64)  # [W, U + 1, V + K]
        v = len(self.pieces)
        tok_lp = logits[:, :, :v] - _logsumexp(logits[:, :, :v])
        dur_lp = logits[:, :, v:] - _logsumexp(logits[:, :, v:])
        u_idx = np.arange(len(ids))
        lp_tok = tok_lp[:, u_idx, ids].T  # [U, W]
        lp_blank = tok_lp[:, :, self.blank].T  # [U + 1, W]
        lp_dur = dur_lp.transpose(1, 0, 2)  # [U + 1, W, K]
        bounds = np.cumsum(lp_tok.max(axis=1)).tolist()
        return tdt_window_logprob(lp_tok, lp_blank, lp_dur, self.durations), bounds

    def score(self, enc: np.ndarray, hyp: Hyp, terms: list[Term]) -> tuple[list[Scored], dict]:
        """Every candidate of a decode, scored as heard and as its term. Returns them and timing."""
        t0 = time.perf_counter()
        pieces = [self.pieces[i] for i in hyp.tokens]
        cands = candidates(words_of(pieces), terms)
        t_find = time.perf_counter() - t0
        out = []
        for c in cands:
            win = self.window(hyp, c, len(enc))
            if win is None:
                continue
            frames = enc[win[0]:win[1] + 1]
            g0 = hyp.pre_g[c.first]
            state = [hyp.pre_state[0][c.first][:, None], hyp.pre_state[1][c.first][:, None]]
            heard = hyp.tokens[c.first:c.end]
            heard_lp, _ = self.span_logprob(frames, g0, state, heard)
            term = terms[c.term]
            term_lp, bounds = self.span_logprob(frames, g0, state, list(term.ids))
            out.append(Scored(c, win, heard_lp, term_lp, len(term.ids), len(heard), bounds))
        return out, {"find_s": t_find, "score_s": time.perf_counter() - t0 - t_find, "candidates": len(cands)}


def _logsumexp(x: np.ndarray) -> np.ndarray:
    hi = x.max(axis=-1, keepdims=True)
    return hi + np.log(np.exp(x - hi).sum(axis=-1, keepdims=True))
