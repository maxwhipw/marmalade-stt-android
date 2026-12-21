package app.marmalade.stt.speech

import java.util.Collections
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StreamingSession]'s live-partial schedule (#20) on virtual time: the VAD
 * advances the clock 32 ms per window (the audio's own duration) and every
 * decode advances it by its cost, both on the consumer thread, so the
 * schedule is deterministic. The mic queues the whole script at once, as a
 * real mic's hops queue up behind a slow decode.
 */
class PartialSchedulingTest {

    private class VirtualClock {
        @Volatile
        var ms = 0L
    }

    private class ClockedVad(private val inner: FakeVad, private val clock: VirtualClock) : SpeechVad by inner {
        override fun acceptWaveform(samples: FloatArray) {
            inner.acceptWaveform(samples)
            clock.ms += samples.size * 1000L / MIC_SAMPLE_RATE
        }
    }

    /** One decode: when it started (virtual ms), its cost, its audio, and whether a closed segment was waiting (then it is a Final). */
    private data class Decode(val startMs: Long, val costMs: Long, val samples: Int, val final: Boolean)

    /** Each decode costs [cost] of (its samples, whether it is a Final) in virtual ms. */
    private class CostTranscriber(
        private val clock: VirtualClock,
        private val vad: SpeechVad,
        private val cost: (samples: Int, final: Boolean) -> Long,
    ) : OfflineTranscriber {
        val decodes: MutableList<Decode> = Collections.synchronizedList(mutableListOf())

        override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean): String {
            val final = !vad.empty()
            val costMs = cost(samples.size, final)
            decodes += Decode(clock.ms, costMs, samples.size, final)
            clock.ms += costMs
            return "w${decodes.size}"
        }

        override fun release() = Unit
    }

    private suspend fun run(hops: Int, fakeVad: FakeVad, costMs: Long): Pair<List<SttEvent>, List<Decode>> =
        run(hops, fakeVad, cost = { _, _ -> costMs })

    private suspend fun run(
        hops: Int,
        fakeVad: FakeVad,
        cost: (samples: Int, final: Boolean) -> Long,
        pace: PartialPace? = null,
        budgetMs: Long = 0L,
        script: List<FloatArray> = List(hops) { loudHop },
    ): Pair<List<SttEvent>, List<Decode>> {
        val clock = VirtualClock()
        val vad = ClockedVad(fakeVad, clock)
        val transcriber = CostTranscriber(clock, vad, cost)
        lateinit var s: StreamingSession
        val mic = FakeMic(script, afterScript = { s.stop() })
        // The script is queued at once, so the session starts far "behind" the
        // mic; catch-up mode (#30) would skip the partials under test.
        s = StreamingSession(
            transcriber, vad, options = SessionOptions(), openMic = { _, _ -> mic }, nowMs = { clock.ms }, catchUp = false,
            partialPace = pace, partialBudgetMs = budgetMs,
        )
        return s.run().toList() to transcriber.decodes
    }

    /** A decode cost of [msPerSecond] per second of audio, nothing fixed. */
    private fun linear(msPerSecond: Long): (Int, Boolean) -> Long = { samples, _ -> samples * msPerSecond / MIC_SAMPLE_RATE }

    @Test
    fun `a segment the VAD has closed is decoded before any partial`() = runTest(timeout = TEST_TIMEOUT) {
        // Continuous speech cut into segments of uneven length, so segments
        // close at every phase of the partial cadence.
        val window = StreamingSession.VAD_WINDOW_SIZE
        val gaps = listOf(23, 29, 31, 37, 41, 43, 47, 53)
        val boundaries = gaps.runningReduce(Int::plus).map { it * window }
        val (events, decodes) = run(hops = 110, FakeVad(speechFromSample = 1, segmentsAt = boundaries), costMs = 60)

        // One decode per segment ran while it waited: its Final. None was a partial.
        assertEquals(gaps.size + 1, events.count { it is SttEvent.Final }) // + the flush on stop
        assertEquals(gaps.size + 1, decodes.count { it.final })
        assertTrue("partials ran", decodes.count { !it.final } > gaps.size)
    }

    @Test
    fun `partials are spaced at least as far apart as the last one took`() = runTest(timeout = TEST_TIMEOUT) {
        val (_, decodes) = run(hops = 60, FakeVad(speechFromSample = 1), costMs = 1_000)

        val partials = decodes.filterNot { it.final }
        assertTrue(partials.size >= 2)
        for ((a, b) in partials.zipWithNext()) {
            assertTrue("gap ${b.startMs - (a.startMs + a.costMs)} ms after a ${a.costMs} ms decode", b.startMs - (a.startMs + a.costMs) >= a.costMs)
        }
    }

    @Test
    fun `a long utterance's partials decode at most the window, the Final all of it`() = runTest(timeout = TEST_TIMEOUT) {
        val (events, decodes) = run(hops = 250, FakeVad(speechFromSample = 1), costMs = 10) // 25 s, flushed on stop

        val partials = decodes.filterNot { it.final }
        assertTrue(partials.all { it.samples <= StreamingSession.PARTIAL_WINDOW_SAMPLES + 2 * HOP })
        assertTrue(decodes.single { it.final }.samples >= 24 * MIC_SAMPLE_RATE)
        // The last partial shows the committed text of the older audio, then the window's.
        val shown = events.filterIsInstance<SttEvent.Partial>().last().text.split(" ")
        assertTrue("partial was $shown", shown.size >= 3)
        assertEquals(shown, shown.distinct())
    }

    @Test
    fun `with a budget a long utterance's partials decode what fits it`() = runTest(timeout = TEST_TIMEOUT) {
        // 200 ms per second of audio and a 1 s budget: a 5 s window, shorter than the fixed 6 s.
        val (events, decodes) = run(hops = 250, FakeVad(speechFromSample = 1), cost = linear(200), pace = PartialPace(), budgetMs = 1_000)

        val partials = decodes.filterNot { it.final }
        val longest = partials.maxOf { it.samples }
        assertTrue("longest partial $longest samples", longest <= 5 * MIC_SAMPLE_RATE + 2 * HOP)
        assertTrue("longest partial $longest samples", longest > 9 * MIC_SAMPLE_RATE / 2)
        assertTrue("partial took ${partials.maxOf { it.costMs }} ms", partials.all { it.costMs <= 1_000 + 2 * 20 })
        assertTrue(decodes.single { it.final }.samples >= 24 * MIC_SAMPLE_RATE)
        assertTrue(events.filterIsInstance<SttEvent.Partial>().size > 10)
    }

    @Test
    fun `partials pause when even the shortest window would take longer than the budget`() = runTest(timeout = TEST_TIMEOUT) {
        // 400 ms per second of audio: 4 s would take 1.6 s against a 1 s budget.
        val (events, decodes) = run(hops = 100, FakeVad(speechFromSample = 1), cost = linear(400), pace = PartialPace(), budgetMs = 1_000)

        val partials = decodes.filterNot { it.final }
        // Two decodes long enough to measure, both too slow; none after them.
        val measured = partials.indexOfFirst { it.samples >= PartialPace.MIN_MEASURED_SAMPLES }
        assertTrue(measured >= 0)
        assertEquals(measured + 2, partials.size)
        assertTrue(partials.last().samples < PartialPace.MIN_WINDOW_SAMPLES)
        // The Final still decodes the whole utterance.
        assertEquals(1, events.count { it is SttEvent.Final })
        assertTrue(decodes.single { it.final }.samples >= 9 * MIC_SAMPLE_RATE)
    }

    @Test
    fun `a paused engine's next session has no partials until a decode is fast again`() = runTest(timeout = TEST_TIMEOUT) {
        val pace = PartialPace()
        run(hops = 60, FakeVad(speechFromSample = 1), cost = linear(400), pace = pace, budgetMs = 1_000)
        assertTrue(pace.tooSlow(1_000))

        // The next session: still slow until its first Final, which is fast; the utterance after it gets partials again.
        var fast = false
        val (_, decodes) = run(
            hops = 120,
            FakeVad(speechFromSample = 1, segmentsAt = listOf(60 * HOP)),
            cost = { samples, final ->
                if (final) fast = true
                samples * (if (fast) 50L else 400L) / MIC_SAMPLE_RATE
            },
            pace = pace,
            budgetMs = 1_000,
        )
        val firstFinal = decodes.indexOfFirst { it.final }
        assertEquals("no partial before the fast Final", 0, decodes.take(firstFinal).count { !it.final })
        assertTrue("partials after it", decodes.drop(firstFinal + 1).count { !it.final } > 5)
        assertTrue(!pace.tooSlow(1_000))
    }

    @Test
    fun `with a budget no partial starts in the quiet after the speech`() = runTest(timeout = TEST_TIMEOUT) {
        // 4 s of speech, then 1.5 s of silence the VAD still counts as the utterance (its minimum silence).
        val script = List(40) { loudHop } + List(15) { FloatArray(HOP) }
        val vad = { FakeVad(speechFromSample = 1, speechUntilSample = 55 * HOP, segmentsAt = listOf(55 * HOP)) }
        val (_, plain) = run(hops = 55, vad(), cost = { _, _ -> 10L }, script = script)
        val (_, paced) = run(hops = 55, vad(), cost = { _, _ -> 10L }, pace = PartialPace(), budgetMs = 1_000, script = script)

        val speechEnd = 40 * HOP
        assertTrue("the fixed schedule decodes the silence", plain.any { !it.final && it.samples > speechEnd + 3 * HOP })
        val late = paced.filter { !it.final && it.samples > speechEnd + 2 * HOP }
        assertTrue("paced partials into the silence: ${late.map { it.samples }}", late.isEmpty())
        assertTrue(paced.count { !it.final } > 5)
        assertEquals(1, paced.count { it.final })
    }

    @Test
    fun `with a budget a commit right after the speech still lets the rest show`() = runTest(timeout = TEST_TIMEOUT) {
        // 2 s decodes space partials about 2 s of audio apart (at ~0.3, 2.3, 4.3, 6.3 s ...): the one at 4.3 s
        // is shown, the one at ~6.3 s commits (past the 6 s window), after the speech ended at 6.2 s. A
        // commit shows nothing: the speech after the last shown partial must still get one, though the
        // audio since the commit is quiet.
        val script = List(62) { loudHop } + List(48) { FloatArray(HOP) }
        val vad = FakeVad(speechFromSample = 1, speechUntilSample = 110 * HOP, segmentsAt = listOf(110 * HOP))
        val (events, decodes) = run(hops = 110, vad, cost = { _, _ -> 2_000L }, pace = PartialPace(), budgetMs = 100_000, script = script)

        // Each decode returns one word; a partial after the commit shows the committed word and its own.
        val shown = events.filterIsInstance<SttEvent.Partial>().last().text.split(" ")
        assertTrue("last partial $shown, decodes ${decodes.map { it.samples }}", shown.size >= 2)
    }

    @Test
    fun `with a budget one loud bump doesn't silence the partials for good`() = runTest(timeout = TEST_TIMEOUT) {
        // Speech at about -40 dBFS with one hop at -6 dBFS (a tap on the phone) after 1 s: 34 dB above it.
        // 5.9 s in all, under the 6 s window, so every partial decodes from the utterance's start.
        val speech = squareHop(0.01f)
        val script = List(10) { speech } + listOf(loudHop) + List(48) { speech }
        val (_, decodes) = run(hops = 59, FakeVad(speechFromSample = 1), cost = { _, _ -> 10L }, pace = PartialPace(), budgetMs = 1_000, script = script)

        val partials = decodes.filterNot { it.final }.map { it.samples }
        // While the bump is the reference, the speech counts as quiet; once it is older than 3 s, partials run again.
        assertTrue("partials $partials", partials.none { it in 13 * HOP until 40 * HOP })
        val bumpAged = (11 + StreamingSession.PARTIAL_QUIET_REFERENCE_HOPS + 2) * HOP
        assertTrue("partials $partials", partials.count { it > bumpAged } > 3)
    }
}

