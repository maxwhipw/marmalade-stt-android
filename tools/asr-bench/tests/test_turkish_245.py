"""#245: kulak's input gain reaches the decoder, and report_245's written-form scoring."""

import unittest

import numpy as np

from asrbench import engines as E
from asrbench.backends import OfflineTranscriber
from asrbench.report_245 import errors, words


class _Stream:
    def __init__(self):
        self.samples = None
        self.result = type("R", (), {"text": "x", "event": ""})()

    def set_option(self, k, v):
        pass

    def accept_waveform(self, rate, samples):
        self.samples = samples


class _Recognizer:
    def __init__(self):
        self.stream = _Stream()

    def create_stream(self):
        return self.stream

    def decode_stream(self, stream):
        pass


def transcriber(gain: float) -> OfflineTranscriber:
    """An OfflineTranscriber around a fake recognizer (no native module needed)."""
    t = object.__new__(OfflineTranscriber)
    t.family = "nemo_transducer"
    t.trim_tail, t.input_gain, t.tail, t.bpe = None, gain, np.zeros(3, np.float32), None
    t.stream_options, t.max_new_tokens, t.whisper_budget, t.budget_language = {}, None, None, None
    t.restart_trim, t.loops_stopped = False, 0
    t.recognizer = _Recognizer()
    return t


class InputGain(unittest.TestCase):
    def test_kulak_from_hf_defaults_to_its_cards_gain_and_nothing_else_has_one(self):
        # The app's kulak (#259) runs without one, as the app does.
        self.assertEqual({e.id: e.tags["input_gain"] for e in E.ENGINES + E.CANDIDATES if "input_gain" in e.tags},
                         {"kulak-tdt-hf": 8.0})
        self.assertEqual([f.sha256 for f in E.BY_ID["kulak-tdt"].files], [f.sha256 for f in E.BY_ID["kulak-tdt-hf"].files])

    def test_the_gain_scales_the_speech_not_the_tail_padding(self):
        t = transcriber(8.0)
        t.transcribe(np.full(4, 0.01, np.float32))
        fed = t.recognizer.stream.samples
        np.testing.assert_allclose(fed[:4], 0.08)
        np.testing.assert_array_equal(fed[4:], 0)
        self.assertEqual(fed.dtype, np.float32)

    def test_gain_one_feeds_the_samples_unchanged(self):
        t = transcriber(1.0)
        x = np.array([0.1, -0.2], np.float32)
        t.transcribe(x)
        np.testing.assert_array_equal(t.recognizer.stream.samples[:2], x)


class WrittenForm(unittest.TestCase):
    def test_words_keep_case_join_apostrophes_and_split_marks(self):
        self.assertEqual(words("Haiti'de, 1800'lerden beri!", marks=False), "Haitide 1800lerden beri")
        self.assertEqual(words("Haiti'de, 1800'lerden beri!", marks=True), "Haitide , 1800lerden beri !")
        self.assertEqual(words("“İyi” – dedi.", marks=True), "İyi dedi .")

    def test_case_and_marks_count_as_errors_only_where_asked(self):
        rows = [{"ref": "Ankara'da yağmur var.", "hyp": "ankarada yağmur var"}]
        e, n = errors(rows, marks=False)
        self.assertEqual((e.sum(), n.sum()), (1, 3))
        e, n = errors(rows, marks=True)
        self.assertEqual((e.sum(), n.sum()), (2, 4))

    def test_an_empty_text_is_all_deletions(self):
        e, n = errors([{"ref": "Bir iki.", "hyp": ""}], marks=True)
        self.assertEqual((e.sum(), n.sum()), (3, 3))


if __name__ == "__main__":
    unittest.main()
