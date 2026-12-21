"""asrbench.loop_guard (#177): the Python port of patch 0007's rule, against the gtest's cases."""

import unittest

from asrbench.loop_guard import first_stop
from test_token_rate import toy_bpe


class FirstStopTest(unittest.TestCase):
    def test_one_token_needs_24_copies(self):
        t = [5, 6, 7] + [9] * 30
        self.assertEqual(first_stop(t), (4, 27, 1))  # stops at the 24th copy, keeps one

    def test_repeats_with_commas_are_speech(self):
        t = [4540] + [11, 645] * 6
        self.assertIsNone(first_stop(t))
        self.assertEqual(first_stop([4540] + [11, 645] * 12), (3, 25, 2))

    def test_three_token_block_needs_eight_copies(self):
        self.assertIsNone(first_stop([1, 2] + [10, 11, 12] * 7))
        self.assertEqual(first_stop([1, 2] + [10, 11, 12] * 8), (5, 26, 3))

    def test_a_loop_left_behind_still_stopped_the_decoder(self):
        # Unlike FindWhisperTailLoop on the whole output, the replay stops where the loop first qualified.
        self.assertEqual(first_stop([4] * 30 + [1, 2]), (1, 24, 1))

    def test_long_blocks(self):
        block16 = list(range(100, 116))
        self.assertEqual(first_stop([1] + block16 * 4), (17, 65, 16))
        block20 = list(range(100, 120))
        t = [1] + block20 * 11
        self.assertIsNone(first_stop(t, max_period=16))  # #177: the old rule misses a 20-token sentence
        self.assertEqual(first_stop(t), (21, 81, 20))
        self.assertIsNone(first_stop([1] + block20 * 3))  # three copies of a sentence aren't a loop

    def test_rotated_restart(self):
        # Whisper's first copy starts without the space its repeats carry: the loop starts one token in,
        # and the kept copy ends with the repeat's first token (a restart, Phantoms.cutRestart's case).
        s = list(range(200, 219))
        t = [99] + s + ([100] + s) * 4
        kept, decoded, period = first_stop(t)
        self.assertEqual((kept, period), (21, 20))
        self.assertEqual(t[:kept], [99] + s + [100])

    def test_empty(self):
        self.assertIsNone(first_stop([]))

    def test_encode_ids(self):
        bpe = toy_bpe([b"ab", b"abc"])
        self.assertEqual(bpe.encode("abc"), [257])
        self.assertEqual(bpe.encode("abd"), [256, 100])
        self.assertEqual(len(bpe.encode("ক")), bpe.count("ক"))


if __name__ == "__main__":
    unittest.main()
