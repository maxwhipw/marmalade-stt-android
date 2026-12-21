"""The #165/#166 cleanup bench: streams, mixing, scoring, the VoxLock live rule, and (#186) the hop-256 loop and
Alkove's learning rule (needs the venv)."""

import unittest
from types import SimpleNamespace

import numpy as np

from asrbench import alkove_focus as AF
from asrbench import cleanup as C
from asrbench import voxlock as VL
from asrbench.session import HighPass, mic_hops, offline_session
from asrbench.voxlock import FRAME, SpeechFrames
from test_session import FakeVad, LengthTranscriber


def tone(n: int, amp: float = 0.1) -> np.ndarray:
    return (amp * np.sin(np.arange(n) * 0.05)).astype(np.float32)


def row(cond: dict, clip: int = 24_000, src: str = "/fake/clip.wav", text: str = "a b c") -> dict:
    return {"id": "x/fake", "cell": "x", "lang": "en", "src": src, "text": text, "clip": clip, "cond": cond}


class CleanupTest(unittest.TestCase):
    def setUp(self):
        C._audio_cache.clear()
        C._audio_cache["/fake/clip.wav"] = tone(24_000)
        C._audio_cache["/fake/noise.wav"] = np.random.default_rng(3).standard_normal(5_000).astype(np.float32)
        C._audio_cache["/fake/talk.wav"] = tone(30_000, 0.3)

    def test_clean_stream_is_the_harness_mic_stream(self):
        # With nothing added, the high-passed stream is what run.py --no-agc feeds the session.
        x = C._audio_cache["/fake/clip.wav"]
        hp = C.hop_apply(C.build(row({"kind": "clean"}))["mix"], HighPass())
        ref = np.concatenate([h for h, _ in mic_hops(x, C.TAIL_TURN, C.LEAD)])
        np.testing.assert_array_equal(hp, ref)
        self.assertEqual(len(hp), C.stream_len(len(x)))
        # A WER run's stream is the turn stream cut short, hop-aligned.
        wer = np.concatenate([h for h, _ in mic_hops(x, C.TAIL_WER, C.LEAD)])
        np.testing.assert_array_equal(hp[:C.wer_len(len(x))], wer)

    def test_noise_covers_the_whole_stream_at_the_snr(self):
        p = C.build(row({"kind": "noise", "snr": 10, "file": "/fake/noise.wav", "start": 123}))
        lead = int(C.LEAD * C.SR)
        clip = p["target"][lead:lead + 24_000]
        self.assertAlmostEqual(20 * np.log10(C.rms(clip) / C.rms(p["noise"])), 10.0, places=3)
        self.assertGreater(C.rms(p["noise"][:lead]), 0)  # before the first word
        self.assertGreater(C.rms(p["noise"][-C.SR:]), 0)  # and after the last

    def test_talker_level_is_set_over_the_clip(self):
        r = row({"kind": "talker", "snr": 5, "talk": [{"file": "/fake/talk.wav", "at": 1000, "text": "one two"},
                                                    {"file": "/fake/talk.wav", "at": 60_000, "text": "late words"}]})
        p = C.build(r)
        lead = int(C.LEAD * C.SR)
        span = slice(lead, lead + 24_000)
        self.assertAlmostEqual(20 * np.log10(C.rms(p["target"][span]) / C.rms(p["bg"][span])), 5.0, places=3)
        self.assertEqual(C.bg_words(r), "one two")  # the second utterance starts after the WER run's stop

    def test_fallback_takes_live_lock_on_after_the_lock(self):
        # #187 guard bound: the sample-mode output until x7-live locked, x7-live's from then on.
        r = row({"kind": "clean"})
        a, b = np.zeros(1000, np.float32), np.ones(1000, np.float32)
        tools = SimpleNamespace(live_lock={r["id"]: 400})
        y, st = C.process("x7-sother-fb", r, {}, a, a, tools, {"x7-sother": a, "x7-live": b})
        np.testing.assert_array_equal(y, np.r_[a[:400], b[400:]])
        self.assertEqual(st["switched_s"], round(400 / C.SR, 3))
        tools.live_lock[r["id"]] = None  # never locked: the sample-mode output throughout
        np.testing.assert_array_equal(C.process("x7-sample-fb", r, {}, a, a, tools, {"x7-sample": a, "x7-live": b})[0], a)

    def test_far_talker_goes_through_the_room_at_the_snr(self):
        # #187 talker-near: the other talker through a room, still 6 dB under the user over the clip.
        C._audio_cache["/fake/rir.wav"] = np.r_[np.zeros(10), 1.0, 0.5 * np.exp(-np.arange(800) / 200.0)].astype(np.float32)
        talk = [{"file": "/fake/talk.wav", "at": 1000, "text": "one two"}]
        dry = C.build(row({"kind": "talker", "snr": 6, "talk": talk}))["bg"]
        wet = C.build(row({"kind": "talker", "snr": 6, "talk": talk, "bg_rir": "/fake/rir.wav"}))
        lead = int(C.LEAD * C.SR)
        span = slice(lead, lead + 24_000)
        self.assertAlmostEqual(20 * np.log10(C.rms(wet["target"][span]) / C.rms(wet["bg"][span])), 6.0, places=3)
        self.assertFalse(np.allclose(wet["bg"], dry))

    def test_meeting_windows(self):
        # #170: A talks 0-6 s and 14-20 s, B talks 7-13 s, A's 29-33 s segment crosses the 30 s end.
        segs = [{"id": "a1", "spk": "A", "begin": 0.0, "end": 6.0, "text": "a one"},
                {"id": "b1", "spk": "B", "begin": 7.0, "end": 13.0, "text": "b one"},
                {"id": "a2", "spk": "A", "begin": 14.0, "end": 20.0, "text": "a two"},
                {"id": "a3", "spk": "A", "begin": 29.0, "end": 33.0, "text": "a three"}]
        ws = C.meeting_windows(segs)
        a = [w for w in ws if w["spk"] == "A"]
        self.assertEqual(len(a), 1)
        self.assertEqual((a[0]["start"], a[0]["end"]), (0.0, 29.0))
        self.assertEqual([g["id"] for g in a[0]["own"]], ["a1", "a2"])
        self.assertEqual(a[0]["secondary"], [[7.0, 13.0, "secondary"]])
        b = [w for w in ws if w["spk"] == "B"]  # A's segments after 7 s are B's background
        self.assertEqual([(w["start"], w["end"]) for w in b], [(7.0, 37.0)])
        self.assertEqual(b[0]["secondary"], [[7.0, 13.0, "secondary"], [22.0, 26.0, "secondary"]])
        self.assertEqual(C.meeting_windows(segs, min_alone=7.0), [])

    def test_meeting_levels_are_set_while_each_side_talks(self):
        C._audio_cache["/fake/rir.wav"] = np.array([1.0, 0.0, 0.0], np.float32)
        r = row({"kind": "meeting", "snr": 10, "own": [{"file": "/fake/clip.wav", "at": 0}],
                 "talk": [{"file": "/fake/talk.wav", "at": 30_000, "text": "x"}], "bg_rir": "/fake/rir.wav"},
                clip=70_000, src="")
        p = C.build(r)
        lead = int(C.LEAD * C.SR)
        own = p["target"][lead:lead + 24_000]
        bg = p["bg"][lead + 30_000:lead + 60_000]
        self.assertAlmostEqual(20 * np.log10(C.rms(own) / C.rms(bg)), 10.0, places=3)
        self.assertLess(float(np.abs(p["bg"][lead:lead + 30_000]).max()), 1e-6)  # not before it starts (FFT noise)

    def test_quiet_level(self):
        p = C.build(row({"kind": "level", "dbfs": -45.0}))
        lead = int(C.LEAD * C.SR)
        self.assertAlmostEqual(20 * np.log10(C.rms(p["target"][lead:lead + 24_000])), -45.0, places=3)

    def test_utt_stats_end_deletions_and_leaks(self):
        s = C.utt_stats({"ref": "the cat sat down", "hyp": "cat sat", "lang": "en"})
        self.assertEqual((s["del"], s["first_del"], s["last_del"]), (2, True, True))
        s = C.utt_stats({"ref": "the cat sat down", "hyp": "the cat sat down", "lang": "en"})
        self.assertEqual((s["err"], s["first_del"], s["last_del"]), (0, False, False))
        s = C.utt_stats({"ref": "the cat sat", "hyp": "robbing the cat sat bank", "lang": "en",
                         "bg": "they are robbing the bank"})
        self.assertEqual((s["ins"], s["leaked"]), (2, 2))
        s = C.utt_stats({"ref": "", "hyp": "thank you", "lang": "en"})
        self.assertEqual((s["n"], s["ins"]), (0, 2))

    def test_paired_interval_contains_the_difference(self):
        base = [{"id": str(i), "ref": "a b c d", "hyp": "a b c d", "lang": "en"} for i in range(20)]
        var = [{**r, "hyp": "a b c"} if i < 5 else r for i, r in enumerate(base)]
        p = C.paired(base, var)
        self.assertAlmostEqual(p["diff"], 100 * 5 / 80)
        self.assertLessEqual(p["lo"], p["diff"])
        self.assertGreaterEqual(p["hi"], p["diff"])

    def test_turn_score(self):
        ref = {"first": 0.5, "last": 2.0, "ends_sentence": True, "speech_end": 2.5, "pauses": [[1.0, 1.4, "mid"]]}
        self.assertEqual(C.turn_score(ref, [{"at": 4.0, "reason": "pause"}]),
                         {"early": False, "missed": False, "latency": 1.5})
        self.assertTrue(C.turn_score(ref, [{"at": 1.2, "reason": "complete"}, {"at": 4.0, "reason": "pause"}])["early"])
        self.assertTrue(C.turn_score(ref, [{"at": 8.0, "reason": "flush"}])["missed"])

    def test_session_on_given_hops_matches_mic_hops(self):
        x = np.concatenate([np.zeros(8000, np.float32), tone(16_000, 0.5), np.zeros(16_000, np.float32)])
        a = offline_session(x, LengthTranscriber(), FakeVad())
        hops = list(mic_hops(x, 1.0, 0.5))
        b = offline_session(None, LengthTranscriber(), FakeVad(), hops=hops)
        self.assertEqual(a.finals, b.finals)
        self.assertEqual(len(b.final_spans), len(b.finals))
        s0, s1 = b.final_spans[0]
        self.assertTrue(0.5 * 16_000 + 8000 - 1600 <= s0 < s1)


class VoxLockRuleTest(unittest.TestCase):
    def test_speech_frames_need_a_floor_and_a_margin(self):
        rule = SpeechFrames()
        quiet = np.full(FRAME, 1e-3, np.float32)  # -60 dBFS
        loud = np.full(FRAME, 1e-2, np.float32)  # -40 dBFS: 20 dB above the floor
        self.assertFalse(rule.voiced(loud))  # fewer than 20 frames seen: no floor yet
        for _ in range(25):
            rule.voiced(quiet)
        self.assertTrue(rule.voiced(loud))
        self.assertFalse(rule.voiced(np.full(FRAME, 2e-3, np.float32)))  # 6 dB above: not speech
        # Digital silence stays out of the floor.
        rule2 = SpeechFrames()
        for _ in range(25):
            rule2.voiced(np.zeros(FRAME, np.float32))
        self.assertFalse(rule2.voiced(loud))


class IdentityChunk:
    """A chunk graph that hands each frame back windowed (and at VoxLock's -2x), so the streaming loop's
    overlap-add should rebuild the input exactly."""

    def __init__(self, hop: int):
        self.hop = hop

    def run(self, _, feed):
        seg = feed["wav"][0]
        k = 1 + (len(seg) - VL.NFFT) // self.hop
        fr = np.stack([seg[j * self.hop: j * self.hop + VL.NFFT] * VL.WIN2 / VL.GAIN for j in range(k)])
        return fr[None].astype(np.float32), feed["h"], feed["c"]


def fake_model(hop: int):
    enroll = SimpleNamespace(run=lambda _, feed: [np.zeros(1, np.float32)] * 3)
    return SimpleNamespace(enroll=enroll, chunk=IdentityChunk(hop), state=(1, 1, 1), hop=hop, name=f"fake {hop}")


class VoxLockLoopTest(unittest.TestCase):
    def test_streaming_loop_rebuilds_the_input_at_both_hops(self):
        # #186: the students' 256-sample hop through push() and flush(). (The patch's whole-frame flush only
        # changes edge weighting, which an identity graph can't show: `voxlock-parity` checks that part.)
        x = np.random.default_rng(5).standard_normal(16_000 * 4 + 777).astype(np.float32) * 0.1
        for hop in (128, 256):
            y = VL.run_sample(fake_model(hop), x, np.zeros(3 * VL.SR, np.float32))
            self.assertEqual(len(y), len(x))
            np.testing.assert_allclose(y, x, atol=1e-5, err_msg=f"hop {hop}")

    def test_live_stream_locks_to_a_stored_print_at_the_same_moment(self):
        # #187 x7-lsample: pass-through as live, then the enrol graph gets the stored print, not what it heard.
        env = np.repeat(np.tile([0.003, 0.3], 6), 8_000).astype(np.float32)  # speech-like bursts over a quiet floor
        x = np.random.default_rng(6).standard_normal(len(env)).astype(np.float32) * env
        seen = []
        m = fake_model(256)
        m.enroll = SimpleNamespace(run=lambda _, feed: seen.append(feed["enroll"].copy()) or [np.zeros(1, np.float32)] * 3)
        _, live = VL.run_live(m, x)
        stored = np.full(3 * VL.SR, 0.25, np.float32)
        _, held = VL.run_live(m, x, print_sample=stored)
        self.assertIsNotNone(live.locked_at)
        self.assertEqual(held.locked_at, live.locked_at)
        self.assertFalse(np.allclose(seen[0], stored))
        np.testing.assert_array_equal(seen[1][0], stored)

    def test_lock_point_matches_the_live_stream(self):
        # #187 speaker check: the trial is the audio heard up to the lock, found without running the model.
        for seed, n in ((7, 16_000 * 6), (8, 16_000 * 6 + 777)):
            env = np.repeat(np.tile([0.003, 0.3], 7), 8_000)[:n].astype(np.float32)
            x = np.random.default_rng(seed).standard_normal(n).astype(np.float32) * env
            _, live = VL.run_live(fake_model(256), x)
            self.assertIsNotNone(live.locked_at)
            self.assertEqual(VL.lock_point(x), live.locked_at)
        self.assertIsNone(VL.lock_point(np.full(16_000 * 4, 0.01, np.float32)))  # steady sound never locks



class FakeLearner:
    """VoiceprintLearner's inner learner: accepts every window; a print after 4."""

    def __init__(self):
        self.n = 0

    def learn(self, _timbre, _pcm):
        self.n += 1
        return {"accepted": True, "restarted": False}


class FakeVoiceprintLearner:
    def __init__(self, models, source):
        self.inner = self._l = FakeLearner()
        self._t = None

    @property
    def voiceprint(self):
        return SimpleNamespace(embedding=np.ones(4, np.float32) / 2) if self.inner.n >= 4 else None


def fake_alkove():
    return SimpleNamespace(sdk=SimpleNamespace(VoiceprintLearner=FakeVoiceprintLearner), models=None)


class DelayChain:
    """The SDK chain's shape: 256-sample steps, the input back `delay` samples late, Cue "speaking" above -40 dBFS."""

    def __init__(self, delay: int = AF.HOP):
        self.delay, self.buf, self.speaking, self.prints = delay, np.zeros(delay, np.float32), False, []

    def step(self, hop):
        self.buf = np.concatenate([self.buf, hop])
        out, self.buf = self.buf[:AF.HOP], self.buf[AF.HOP:]
        self.speaking = float(np.sqrt(np.mean(np.square(hop)))) > 0.01
        return out.copy(), []

    def set_voiceprint(self, e):
        self.prints.append(e)


class AlkoveRunTest(unittest.TestCase):
    def test_output_is_aligned_and_the_print_time_is_in_input_samples(self):
        d = 10 * AF.HOP
        chain = DelayChain(d)
        m = SimpleNamespace(chain=lambda vp: chain, embed=lambda s: None, **vars(fake_alkove()))
        x = np.concatenate([np.zeros(16_000, np.float32), np.full(9 * AF.SR + 77, 0.05, np.float32)])
        y, st = AF.run(m, x, "learn")
        np.testing.assert_array_equal(y, x)  # same length, the chain's delay taken out
        self.assertEqual(len(chain.prints), 1)
        # Cue hears speech from the hop at 15872; the first window ends 85 hops later, then one every 3 x 32 hops
        # (the 0.5 s grid, at least 1.5 s apart); the 4th makes the print. Times move back by the delay.
        start, first = 15_872, 15_872 + 85 * AF.HOP
        self.assertEqual(st["print_s"], round((first + 3 * 96 * AF.HOP - d) / AF.SR, 3))
        self.assertEqual(min(st["frames"]), start - d)


class AlkoveLearnTest(unittest.TestCase):
    def feed(self, learn, speaking, seconds, t0=0, level=0.05):
        """Feed `seconds` of 256-sample hops; the times (output samples) at which a window was learned."""
        got, t = [], t0
        for _ in range(int(seconds * AF.SR / AF.HOP)):
            t += AF.HOP
            before = learn.learner.inner.n
            learn.hop(np.full(AF.HOP, level, np.float32), speaking, t)
            if learn.learner.inner.n > before:
                got.append(t)
        return got, t

    def test_windows_while_speaking_one_every_1_5_s(self):
        learn = AF.Learning(fake_alkove())
        got, t = self.feed(learn, False, 3.0)
        self.assertEqual(got, [])  # no speech, no window
        start = t
        got, t = self.feed(learn, True, 7.0, t)
        # the first as soon as 0.9 of a 1.5 s window has filled (85 hops), then at most one per 1.5 s
        self.assertEqual(got[0] - start, 85 * AF.HOP)
        self.assertTrue(all(b - a >= AF.LEARN_GAP for a, b in zip(got, got[1:])))
        self.assertEqual(len(got), 4)
        self.assertIsNotNone(learn.ready_at)

    def test_a_pause_of_1_s_clears_the_window_and_quiet_windows_are_skipped(self):
        learn = AF.Learning(fake_alkove())
        _, t = self.feed(learn, True, 1.2)  # not yet 0.9 of a window
        _, t = self.feed(learn, False, 1.1, t)  # 1 s without speech: cleared
        got, t = self.feed(learn, True, 0.5, t)
        self.assertEqual(got, [])
        got, _ = self.feed(AF.Learning(fake_alkove()), True, 5.0, level=0.001)  # under -46 dBFS
        self.assertEqual(got, [])

    def test_the_same_print_is_not_sent_twice(self):
        learn = AF.Learning(fake_alkove())
        learn.learner.inner.n = 3
        sent = [learn.hop(np.full(AF.HOP, 0.05, np.float32), True, t) for t in range(AF.HOP, 12 * AF.SR, AF.HOP)]
        self.assertEqual(sum(s is not None for s in sent), 1)


if __name__ == "__main__":
    unittest.main()
