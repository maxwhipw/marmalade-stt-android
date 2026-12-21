"""Vocabulary rescoring (#149): the TDT window score, the candidate finder, BPE encoding, apply."""

import math
import unittest

import numpy as np

from asrbench.vocab import (Bpe, Candidate, Scored, Term, apply, candidates, compile_terms, edit_distance,
                            letters, pieces_text, skeleton, tdt_window_logprob, words_of)
import json
import re
import tempfile
from argparse import Namespace
from pathlib import Path

from asrbench.vocab_bench import count_term, lab, lab_truth, read_truth, said_count

SP = "▁"


def brute_force(lp_tok, lp_blank, lp_dur, durations):
    """Sum over every alignment by enumeration: a step is (token or blank, duration index)."""
    n_u, w = lp_tok.shape[0], lp_blank.shape[1]
    total = []

    def walk(t, u, acc):
        if u == n_u and t >= w - 1:
            total.append(acc)  # finished: on or past the last frame with every id out
            if t > w - 1:
                return
        if t >= w:
            return
        for k, d in enumerate(durations):
            if u < n_u:
                walk(t + d, u + 1, acc + lp_tok[u, t] + lp_dur[u, t, k])
            if d > 0 and not (u == n_u and t == w - 1):
                walk(t + d, u, acc + lp_blank[u, t] + lp_dur[u, t, k])

    walk(0, 0, 0.0)
    hi = max(total)
    return hi + math.log(sum(math.exp(x - hi) for x in total))


def random_lattice(rng, n_u, w, n_d):
    def logsm(x):
        return x - np.log(np.exp(x).sum(axis=-1, keepdims=True))
    tok = logsm(rng.standard_normal((n_u + 1, w, 4)))  # column 0: the next id, column 3: blank
    dur = logsm(rng.standard_normal((n_u + 1, w, n_d)))
    return tok[:n_u, :, 0], tok[:, :, 3], dur


class TdtWindowTest(unittest.TestCase):
    def test_matches_enumeration(self):
        rng = np.random.default_rng(14)
        for n_u, w, durations in [(1, 1, [0, 1]), (1, 3, [0, 1, 2]), (2, 3, [0, 1, 2]), (3, 4, [0, 1, 2, 3]),
                                  (2, 5, [0, 1, 2, 3, 4])]:
            lp_tok, lp_blank, lp_dur = random_lattice(rng, n_u, w, len(durations))
            self.assertAlmostEqual(tdt_window_logprob(lp_tok, lp_blank, lp_dur, durations),
                                   brute_force(lp_tok, lp_blank, lp_dur, durations), places=9)

    def test_sure_path_scores_zero(self):
        # One id, two frames: emit at frame 0 with duration 1 lands on the last frame. Everything else
        # has probability 0.
        lp_tok = np.array([[0.0, -np.inf]])
        lp_blank = np.full((2, 2), -np.inf)
        lp_dur = np.full((2, 2, 2), -np.inf)
        lp_dur[0, 0, 1] = 0.0
        self.assertEqual(tdt_window_logprob(lp_tok, lp_blank, lp_dur, [0, 1]), 0.0)


class TextTest(unittest.TestCase):
    def test_letters_and_skeleton(self):
        self.assertEqual(letters("Forgejo's!"), "forgejos")
        self.assertEqual(letters("open code"), "opencode")
        self.assertEqual(skeleton("phone"), "fn")
        self.assertEqual(skeleton("aoife"), "*f")
        self.assertEqual(skeleton("ifyou"), "*f")
        self.assertEqual(skeleton("cappuccino"), "kpkn")
        self.assertEqual(skeleton("hex"), "hks")
        self.assertEqual(edit_distance("forgeo", "forgejo"), 1)

    def test_bpe_merges_by_lowest_id(self):
        pieces = ["<unk>", f"{SP}t", "he", f"{SP}the", SP, "t", "h", "e", "<blk>"]
        bpe = Bpe(pieces)
        self.assertEqual(bpe.encode("the"), [3])
        self.assertEqual(bpe.encode("eh"), [4, 7, 6])
        self.assertIsNone(bpe.encode("tx"))  # no piece for "x"

    def test_pieces_text(self):
        self.assertEqual(pieces_text([f"{SP}Hi", ",", f"{SP}there", "<blk>"]), "Hi, there")


def pieces_of(text):
    """One piece per word, a separate piece for each trailing punctuation mark and for "'s"."""
    out = []
    for word in text.split():
        core = word.rstrip(".,?!")
        tail = word[len(core):]
        if core.endswith("'s"):
            out += [SP + core[:-2], "'", "s"]
        else:
            out.append(SP + core)
        out += list(tail)
    return out


TERMS = [Term(t, (0,), letters(t), skeleton(letters(t))) for t in ["Forgejo", "open code", "Kit"]]


def found(text, terms=TERMS):
    return [(c.text, terms[c.term].text) for c in candidates(words_of(pieces_of(text)), terms)]


class CandidatesTest(unittest.TestCase):
    def test_words_cut_punctuation_and_possessive(self):
        words = words_of(pieces_of("Send it to Forgeo's place."))
        self.assertEqual([w.text for w in words], ["Send", "it", "to", "Forgeo", "place"])
        self.assertEqual((words[3].first, words[3].core_end, words[3].end), (3, 4, 6))
        self.assertEqual((words[4].core_end, words[4].end), (7, 8))

    def test_close_spelling_is_a_candidate(self):
        self.assertEqual(found("an issue on Forgeo for the bug"), [("Forgeo", "Forgejo")])

    def test_split_word_is_one_span(self):
        self.assertIn(("for gejo", "Forgejo"), found("I pushed to for gejo last night"))

    def test_skips(self):
        self.assertEqual(found("pushed to forgejo today"), [])  # case only
        self.assertEqual(found("both Forgejos are down"), [])  # an inflection
        self.assertEqual(found("see forgejo.org now"), [])  # an address
        self.assertEqual(found("I wrote Forgejo"), [])  # already the term

    def test_short_terms_need_exact_letters(self):
        self.assertEqual(found("the kid is here"), [])  # 3 letters: no fuzzy match
        self.assertEqual(found("use open code here"), [])  # the term itself
        self.assertEqual(found("use opencode here"), [])  # one word with the term's letters: spelling only
        self.assertIn(("open coat", "open code"), found("use open coat here"))

    def test_longer_span_loses_to_inner_one(self):
        # "to Forgeo" is no closer than "Forgeo", so only the one-word span is kept.
        self.assertNotIn(("to Forgeo", "Forgejo"), found("pushed to Forgeo"))

    def test_trailing_punctuation_only_on_the_last_word(self):
        self.assertEqual(found("open, code"), [])

    def test_compile_terms_drops_unwritable(self):
        pieces = ["<unk>", f"{SP}k", "it", f"{SP}kit", SP, "k", "i", "t", "<blk>"]
        terms = compile_terms(["Kit", "Kix", "  "], Bpe(pieces))
        self.assertEqual([t.text for t in terms], [])  # "Kit" needs "K", which this vocabulary lacks
        terms = compile_terms(["kit"], Bpe(pieces))
        self.assertEqual([(t.text, t.ids) for t in terms], [("kit", (3,))])


class ApplyTest(unittest.TestCase):
    def test_overlapping_winners_keep_the_larger_gain(self):
        terms = [Term("A", (100,), "a", ""), Term("B", (200, 201), "b", "")]
        tokens = [1, 2, 3, 4, 5]

        def sc(first, end, term, heard, term_lp, n):
            return Scored(Candidate(first, end, term, 0.0, ""), (0, 1), heard, term_lp, n, end - first, [])

        scored = [sc(1, 3, 0, -1.0, -3.0, 1), sc(2, 4, 1, -1.0, -2.0, 2), sc(4, 5, 0, 0.0, -9.0, 1)]
        # gains at boost 2.5: 0.5, 4.0, -6.5
        self.assertEqual(apply(tokens, scored, terms, 2.5), [1, 2, 200, 201, 5])
        self.assertEqual(apply(tokens, scored, terms, 0.0), tokens)
        self.assertEqual(apply(tokens, scored, terms, 10.0), [1, 2, 200, 201, 100])


class CountTermTest(unittest.TestCase):
    def test_count(self):
        self.assertEqual(count_term("Pushed to forgejo, then Forgejo's page.", "Forgejo"), 2)
        self.assertEqual(count_term("the agent wiki page", "agent-wiki"), 1)
        self.assertEqual(count_term("the agentwiki page", "agent-wiki"), 0)
        self.assertEqual(count_term("Forgejos", "Forgejo"), 0)


class TruthTest(unittest.TestCase):
    def test_confirmed_counts_replace_the_reference(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "truth.jsonl"
            path.write_text("".join(json.dumps(r) + "\n" for r in (
                {"id": "a", "term": "Forgejo", "said": 2}, {"id": "b", "term": "Forgejo", "said": 0})))
            truth = read_truth(path)
        self.assertEqual(truth, {("a", "Forgejo"): 2, ("b", "Forgejo"): 0})
        # Phase B: the confirmed count, whatever the reference text says.
        r = {"ref": "forge yo", "_said": {"Forgejo": truth[("a", "Forgejo")]}}
        self.assertEqual(said_count(r, "Forgejo"), 2)
        # Phase A: the reference text.
        self.assertEqual(said_count({"ref": "Forgejo and Forgejo's"}, "Forgejo"), 2)


class LabTest(unittest.TestCase):
    def test_page_state_and_truth_round_trip(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "a.wav").write_bytes(b"")
            spot = {"audio": str(d / "a.wav"), "texts": {"lab": "forge yo"}}
            spots = [{"id": "a", "term": "Forgejo", "counts": {"lab": 0, "x@5": 1},
                      "candidates": [{"engine": "x", "heard": "forge yo", "swaps_at": 2.0}], **spot},
                     # No text writes it and the guess is 0: changes no number, left off the page.
                     {"id": "a", "term": "Tadhg", "counts": {"lab": 0},
                      "candidates": [{"engine": "x", "heard": "tag", "swaps_at": 7.0}], **spot}]
            (d / "spots.jsonl").write_text("".join(json.dumps(s) + "\n" for s in spots))
            (d / "guess.jsonl").write_text("".join(json.dumps(g) + "\n" for g in (
                {"id": "a", "term": "Forgejo", "said": 1, "unsure": True}, {"id": "a", "term": "Tadhg", "said": 0})))
            lab(Namespace(spots=d / "spots.jsonl", guess=d / "guess.jsonl", key="k", out=d / "lab", audio_dir=None))
            page = (d / "lab" / "index.html").read_text()
            cards = json.loads(re.search(r"const SPOTS = (.*), KEY", page).group(1))
            self.assertEqual([(c["k"], c["guess"], c["term"]) for c in cards], [("a|1", 1, "Forgejo (unsure)")])
            self.assertTrue((d / "lab" / "audio" / "a.wav").is_symlink())
            # The person heard it twice; the state file holds clip ids and term numbers only.
            (d / "state.json").write_text(json.dumps({"spots": [{"k": "a|1", "said": 2, "changed": True}]}))
            lab_truth(Namespace(spots=d / "spots.jsonl", guess=d / "guess.jsonl", state=d / "state.json",
                                out=d / "truth.jsonl"))
            self.assertEqual(read_truth(d / "truth.jsonl"), {("a", "Forgejo"): 2, ("a", "Tadhg"): 0})


if __name__ == "__main__":
    unittest.main()
