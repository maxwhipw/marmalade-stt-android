"""#196: the Inworld candidates' glue. The model itself needs torch and Inworld's package (its own venv), so
only what the harness venv can check is here: the span copy of cleanup.wer_len, the candidate names, and that
cleanup refuses to make the candidates itself but chains on them."""

import json
import tempfile
import unittest
from pathlib import Path

import numpy as np

from asrbench import cleanup as C
from asrbench import inworld as I


class InworldGlueTest(unittest.TestCase):
    def test_wer_len_matches_cleanup(self):
        for clip in (1, 1_599, 1_600, 24_000, 123_457):
            self.assertEqual(I.wer_len(clip), C.wer_len(clip))
        self.assertEqual((I.SR, I.HOP, I.LEAD, I.TAIL_WER), (C.SR, C.HOP, C.LEAD, C.TAIL_WER))

    def test_span_is_what_decode_reads(self):
        n = C.stream_len(24_000)
        self.assertEqual(I.span({"cell": "clean", "clip": 24_000}, n), C.wer_len(24_000))
        self.assertEqual(I.span({"cell": "krisp-phone_calls", "clip": 24_000}, n), n)

    def test_candidates_known_to_cleanup(self):
        self.assertEqual(set(I.CANDS), C.EXTERNAL)
        for c in ("inw-off", "inw-rt", "inw-off+df3-al6", "inw-rt+df3-al6"):
            self.assertTrue(C.known(c), c)
        with self.assertRaises(SystemExit):
            C.process("inw-off", {}, {}, np.zeros(4, np.float32), np.zeros(4, np.float32), None, {})

    def test_chain_reads_the_external_output(self):
        # cleanup prep --cands inw-rt+df3-al6 loads inw-rt's file and hands it to DF3 (here a stub).
        with tempfile.TemporaryDirectory() as d:
            out = Path(d)
            y = np.linspace(-0.1, 0.1, 100).astype(np.float32)
            (out / "prep" / "inw-rt").mkdir(parents=True)
            np.save(out / "prep" / "inw-rt" / "x.npy", y)
            seen = {}

            class Tools:
                def df3(self, x, limit):
                    seen["x"], seen["limit"] = x, limit
                    return x * 0

            prior = {"inw-rt": np.load(out / "prep" / "inw-rt" / "x.npy")}
            got, _ = C.process("inw-rt+df3-al6", {"id": "x"}, {}, y * 0, y * 0, Tools(), prior)
            np.testing.assert_array_equal(seen["x"], y)
            self.assertEqual(seen["limit"], 6)
            self.assertEqual(len(got), len(y))

    def test_rows_of_filters_cells(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d)
            (out / "corpus").mkdir()
            rows = [{"id": "a/1", "cell": "clean"}, {"id": "b/1", "cell": "road-0"}, {"id": "c/1", "cell": "road-5"}]
            (out / "corpus" / "manifest.jsonl").write_text("".join(json.dumps(r) + "\n" for r in rows))
            self.assertEqual([r["id"] for r in I.rows_of(out, "^road-")], ["b/1", "c/1"])


if __name__ == "__main__":
    unittest.main()
