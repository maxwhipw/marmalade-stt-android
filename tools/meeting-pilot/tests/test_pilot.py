"""Unit tests for pilot.py's pure parts (no audio, no models): python -m unittest discover -s tests"""
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import pilot as P  # noqa: E402


class Words(unittest.TestCase):
    def test_space_prefixed_tokens_open_words(self):
        w = P.tokens_to_words([" He", "llo", " world", "."], [0.0, 0.1, 0.5, 0.9], [0.1, 0.2, 0.3, 0.05], 10.0)
        self.assertEqual([x["w"] for x in w], ["Hello", "world."])
        self.assertEqual((w[0]["s"], w[0]["e"]), (10.0, 10.3))
        self.assertEqual((w[1]["s"], w[1]["e"]), (10.5, 10.95))

    def test_sentencepiece_marker_and_zero_duration(self):
        w = P.tokens_to_words(["▁a", "▁b"], [1.0, 2.0], [0.0, 0.0], 0.0)
        self.assertEqual([(x["w"], x["e"]) for x in w], [("a", 1.04), ("b", 2.04)])


class Turns(unittest.TestCase):
    def test_windows_cover_regions(self):
        self.assertEqual(P.windows([(0.0, 0.3)]), [])
        self.assertEqual(P.windows([(0.0, 1.0)]), [(0.0, 1.0)])
        w = P.windows([(0.0, 3.0)])
        self.assertEqual(w[0], (0.0, 1.5))
        self.assertEqual(w[-1], (1.5, 3.0))

    def test_windows_to_turns_splits_at_midpoints(self):
        regions = [(0.0, 3.0)]
        wins = [(0.0, 1.5), (0.75, 2.25), (1.5, 3.0)]
        turns = P.windows_to_turns(regions, wins, np.array([0, 0, 1]))
        self.assertEqual([t[2] for t in turns], ["spk0", "spk1"])
        self.assertAlmostEqual(turns[0][1], 1.88, places=2)  # between centres 1.5 and 2.25
        self.assertEqual(turns[-1][1], 3.0)

    def test_rttm_round_trip(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "x.rttm"
            P.write_rttm(f, [(1.0, 2.5, "a"), (0.5, 1.0, "b")])
            self.assertEqual(P.read_rttm(f), [(0.5, 1.0, "b"), (1.0, 2.5, "a")])


class Assign(unittest.TestCase):
    def test_most_overlap_then_nearest_within_reach(self):
        turns = [(0.0, 1.0, "A"), (0.9, 3.0, "B"), (10.0, 11.0, "C")]
        words = [{"w": "x", "s": 0.8, "e": 1.2}, {"w": "y", "s": 3.2, "e": 3.4}, {"w": "z", "s": 5.0, "e": 5.2}]
        self.assertEqual([w["spk"] for w in P.assign_words(words, turns)], ["B", "B", "?"])

    def test_long_turn_starting_long_before(self):
        turns = [(0.0, 500.0, "A")] + [(t, t + 1.0, "B") for t in range(100, 400, 5)]
        self.assertEqual(P.assign_words([{"w": "x", "s": 450.0, "e": 450.5}], turns)[0]["spk"], "A")


class Score(unittest.TestCase):
    REF = {"start": 0.0, "end": 10.0, "kinds": {"h1": "host", "h2": "host", "c": "clip"},
           "turns": [[0, 4, "h1"], [4, 6, "c"], [6, 9, "h2"]], "music": [[9, 10]]}

    def test_perfect(self):
        r = P.score_excerpt(self.REF, [(0, 4, "a"), (4, 6, "b"), (6, 9, "c")])
        self.assertEqual((r["missed_s"], r["fa_s"], r["conf_s"], r["der"]), (0, 0, 0, 0))
        self.assertEqual(r["clips"], {"c": "kept-apart"})
        self.assertEqual(r["fa_music_s"], 0)
        self.assertEqual(r["music_as_speaker_s"], 0)

    def test_clip_merged_and_music_labelled(self):
        r = P.score_excerpt(self.REF, [(0, 6, "a"), (6, 10, "b")])
        self.assertAlmostEqual(r["conf_s"], 2.0)  # the clip's 2 s went to host a
        self.assertAlmostEqual(r["fa_s"], 1.0)  # music given to b
        self.assertEqual(r["clips"], {"c": "merged-into-host"})
        self.assertAlmostEqual(r["music_as_speaker_s"], 1.0)
        self.assertEqual((r["ref_speakers"], r["hyp_speakers"]), (3, 2))

    def test_missed_and_overlap(self):
        ref = {"start": 0.0, "end": 4.0, "turns": [[0, 4, "x"], [1, 2, "y"]]}
        r = P.score_excerpt(ref, [(0, 4, "a")])
        self.assertAlmostEqual(r["missed_s"], 1.0)  # y's overlapped second has no second speaker
        self.assertAlmostEqual(r["der"], 0.2)


class Reference(unittest.TestCase):
    WORDS = [{"w": "a", "s": 0.0, "e": 0.4}, {"w": "b", "s": 0.5, "e": 0.9}, {"w": "la", "s": 2.0, "e": 2.4},
             {"w": "c", "s": 3.0, "e": 3.4}, {"w": "d", "s": 3.5, "e": 3.9}]

    def test_labels_override_and_bridge(self):
        spec = {"kinds": {"h": "host", "g": "host"}, "excerpts": [{
            "name": "x", "start": 0, "end": 5, "labels": [[0, 5, "h"], [1.9, 2.5, "music"], [3.45, 5, "g"]],
            "music": [[1.5, 2.9]], "exclude": [[4, 5]]}]}
        ex = P.build_reference(self.WORDS, spec)["excerpts"][0]
        self.assertEqual(ex["turns"], [[0.0, 0.9, "h"], [3.0, 3.4, "h"], [3.5, 3.9, "g"]])
        self.assertEqual((ex["music"], ex["exclude"], ex["kinds"]), ([[1.5, 2.9]], [[4, 5]], spec["kinds"]))

    def test_unlabelled_word_is_an_error(self):
        spec = {"kinds": {}, "excerpts": [{"name": "x", "start": 0, "end": 5, "labels": [[0, 1, "h"]]}]}
        with self.assertRaises(ValueError):
            P.build_reference(self.WORDS, spec)

    def test_excluded_and_music_as_host(self):
        ref = {"start": 0.0, "end": 6.0, "kinds": {"h": "host"}, "turns": [[0, 4, "h"]],
               "music": [[4, 6]], "exclude": [[0, 1]]}
        r = P.score_excerpt(ref, [(0, 5, "a"), (5, 6, "b")])
        self.assertAlmostEqual(r["speech_s"], 3.0)
        self.assertAlmostEqual(r["music_as_host_s"], 1.0)  # 4-5 s went to a, the host's label
        self.assertAlmostEqual(r["music_as_speaker_s"], 2.0)
        self.assertAlmostEqual(r["fa_music_s"], 2.0)

    def test_speaker_only_in_excluded_span_not_counted(self):
        ref = {"start": 0.0, "end": 4.0, "kinds": {"h": "host", "c": "clip"}, "turns": [[0, 1, "c"], [1, 4, "h"]],
               "exclude": [[0, 1]]}
        r = P.score_excerpt(ref, [(0, 1, "z"), (1, 4, "a")])
        self.assertEqual((r["ref_speakers"], r["hyp_speakers"], r["clips"]), (1, 1, {}))


class Answers(unittest.TestCase):
    SPEC = {"kinds": {"h": "host"}, "snippets": [
        {"id": "s1", "excerpt": "x", "s": 1.0, "e": 2.0}, {"id": "s2", "excerpt": "x", "s": 5.0, "e": 6.0},
        {"id": "s3", "excerpt": "x", "s": 8.0, "e": 9.0}],
        "excerpts": [{"name": "x", "start": 0, "end": 10, "labels": [[0, 10, "h"]], "music": [[0, 1.5]],
                      "exclude": [[0.5, 2.5], [5.0, 6.0], [8.0, 9.0]]}]}

    def test_answers_label_and_unexclude(self):
        spec = P.apply_answers(self.SPEC, {"s1": "g", "s2": "music", "s3": "unsure"})
        ex = spec["excerpts"][0]
        self.assertEqual(ex["labels"][1:], [[1.0, 2.0, "g"], [5.0, 6.0, "music"]])
        self.assertEqual(ex["music"], [[0, 1.0], [5.0, 6.0]])  # s1 isn't music any more
        self.assertEqual(ex["exclude"], [[0.5, 1.0], [2.0, 2.5], [8.0, 9.0]])
        self.assertEqual(spec["kinds"]["g"], "clip")
        self.assertEqual(self.SPEC["excerpts"][0]["exclude"][0], [0.5, 2.5])  # input untouched

    def test_speech_and_silence_on_wordless_spans(self):
        spec = P.apply_answers(self.SPEC, {"s1": "speech", "s3": "silence"})
        ex = spec["excerpts"][0]
        self.assertEqual(ex["labels"], [[0, 10, "h"]])
        self.assertEqual(ex["music"], [[0, 1.0]])
        self.assertEqual(ex["exclude"], [[0.5, 1.0], [2.0, 2.5], [5.0, 6.0], [1.0, 2.0]])  # speech: unscorable
        self.assertNotIn("speech", spec["kinds"])
        self.assertNotIn("silence", spec["kinds"])

    def test_spec_from_lab_page(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "x-lab.html"
            f.write_text('<p>hi</p><script type="application/json" id="spec">{"kinds": {}}</script><script>1</script>')
            self.assertEqual(P.load_spec(f), {"kinds": {}})


class Cluster(unittest.TestCase):
    def test_finds_three_speakers_without_being_told(self):
        rng = np.random.default_rng(0)
        centres = rng.normal(size=(3, 192))
        emb = np.concatenate([c + 0.35 * rng.normal(size=(n, 192)) for c, n in zip(centres, (120, 80, 30))])
        emb /= np.linalg.norm(emb, axis=1, keepdims=True)
        labels = P.spectral_labels(emb)
        self.assertEqual(len(set(labels)), 3)
        self.assertEqual(len(set(labels[:120])), 1)

    def test_tiny_cluster_folded(self):
        rng = np.random.default_rng(1)
        a, b = rng.normal(size=(2, 16))
        emb = np.concatenate([a + 0.1 * rng.normal(size=(60, 16)), b + 0.1 * rng.normal(size=(3, 16))])
        emb /= np.linalg.norm(emb, axis=1, keepdims=True)
        self.assertEqual(len(set(P._fold_small(emb, np.array([0] * 60 + [1] * 3), 4, 0.99))), 1)


if __name__ == "__main__":
    unittest.main()
