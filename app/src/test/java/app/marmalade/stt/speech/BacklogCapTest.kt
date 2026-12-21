package app.marmalade.stt.speech

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live backlog stops at 30 s behind the mic (#154): an engine stuck in a
 * decode doesn't let the mic's queue grow without limit. The mic stops,
 * everything captured until then is still transcribed, and
 * [SttEvent.TooFarBehind] says why.
 */
class BacklogCapTest {

    private companion object {
        const val SCRIPT_HOPS = 400 // 40 s: past the cap
        const val SEGMENT_HOPS = 50 // the VAD closes a segment every 5 s
        const val LEAD_HOPS = 2 // how far the mic runs ahead of a session that keeps up
        val CAP_HOPS = LagMonitor.MAX_BEHIND_HOPS
    }

    /** Polls [done] for up to 5 s (a real thread may be blocked here: never wait for ever). */
    private fun waitUntil(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(1)
        }
    }

    /** [FakeVad] that counts the samples the session has fed it. */
    private class CountingVad(private val inner: FakeVad) : SpeechVad by inner {
        @Volatile
        var accepted = 0
            private set

        override fun acceptWaveform(samples: FloatArray) {
            inner.acceptWaveform(samples)
            accepted += samples.size
        }
    }

    /**
     * A capture of [total] loud hops. The first [backlogHops] come at once
     * (kept while the model loaded, as [EarlyMic]'s). After them it runs at
     * most [LEAD_HOPS] ahead of the hops the session has dealt with
     * ([keptUpTo]), as real time would against a session that keeps up, and
     * freely up to hop [freeUntil] while the engine is stuck: then only the
     * engine is slow. Ends after its script, as a stop would end it.
     */
    private inner class PacedMic(
        private val total: Int = SCRIPT_HOPS,
        override val backlogHops: Int = 0,
        override val live: Boolean = true,
        override val pendingHops: Int = 0,
        val freeUntil: AtomicInteger = AtomicInteger(0),
        private val keptUpTo: () -> Int,
    ) : MicCapture {
        @Volatile
        var closed = false
            private set

        val emitted = AtomicInteger()

        override val paced: Boolean get() = true

        override val hops: Flow<FloatArray> = flow {
            for (k in 0 until total) {
                if (k >= backlogHops) {
                    waitUntil("the session to take hop ${k - LEAD_HOPS}") {
                        closed || k < freeUntil.get() || keptUpTo() >= k - LEAD_HOPS
                    }
                }
                if (closed) return@flow
                emitted.incrementAndGet()
                emit(loudHop.copyOf())
            }
            closed = true
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `an engine stuck in a decode lets the mic run at most 30 s ahead, and every captured word comes`() =
        runTest(timeout = TEST_TIMEOUT) {
            val vad = CountingVad(FakeVad(speechFromSample = 1, segmentsAt = (1..SCRIPT_HOPS / SEGMENT_HOPS).map { it * SEGMENT_HOPS * HOP }))
            val mic = PacedMic { vad.accepted / HOP }
            var hopsAtStuck = -1
            val transcriber = FakeTranscriber { samples ->
                if (hopsAtStuck < 0) {
                    // The first segment's Final: the engine is stuck until the mic has stopped.
                    hopsAtStuck = mic.emitted.get()
                    mic.freeUntil.set(Int.MAX_VALUE)
                    waitUntil("the mic to stop") { mic.closed }
                }
                "${samples.size}"
            }
            val s = StreamingSession(
                transcriber, vad, options = SessionOptions(), openMic = { _, _ -> mic }, nowMs = slowClock(),
            )
            val events = s.run().toList().filterNot { it is SttEvent.Level }

            // Stopped at the cap: 30 s past what the session had dealt with when the engine got stuck.
            val ahead = mic.emitted.get() - hopsAtStuck
            assertTrue("the mic ran $ahead hops ahead of a stuck engine", ahead in CAP_HOPS - LEAD_HOPS - 1..CAP_HOPS + 1)
            assertEquals(events.toString(), 1, events.count { it == SttEvent.TooFarBehind })
            // Every sample the VAD saw (all but the last part-window captured) is in a Final.
            assertTrue(vad.accepted > mic.emitted.get() * HOP - StreamingSession.VAD_WINDOW_SIZE)
            val finals = events.filterIsInstance<SttEvent.Final>()
            assertEquals(events.toString(), vad.accepted, finals.sumOf { it.text.toInt() })
            assertTrue(events.toString(), events.last() is SttEvent.Final)
        }

    /**
     * [micSession] over [capture] with a consumer that reports each hop to
     * the lag monitor, as the sessions do. At hop [stallAt] the engine is
     * stuck until the mic has delivered hop [stallUntil] (or stopped).
     * Returns the events (no Levels) and the hops it got.
     */
    private suspend fun consume(capture: PacedMic, processed: AtomicInteger, stallAt: Int = -1, stallUntil: Int = Int.MAX_VALUE): Pair<List<SttEvent>, Int> {
        var got = 0
        val events = micSession({ _, _ -> capture }, isStopRequested = { false }) { hops, captured, lag ->
            for (h in hops) {
                if (h.index == stallAt) {
                    capture.freeUntil.set(stallUntil)
                    waitUntil("the mic to deliver hop $stallUntil") { capture.closed || capture.emitted.get() >= stallUntil }
                }
                got++
                processed.set(h.index + 1)
                for (event in lag.update(captured(), h.index + 1)) send(event)
            }
        }.toList().filterNot { it is SttEvent.Level }
        return events to got
    }

    @Test
    fun `the audio kept while the model loaded doesn't count towards the cap`() = runTest(timeout = TEST_TIMEOUT) {
        val backlog = CAP_HOPS + 50 // 35 s kept while the model loaded

        // Stuck for 5 s early on while draining it (a long decode): behind 35 + 5 s, and it keeps up after.
        val processed = AtomicInteger()
        val lumpy = PacedMic(total = backlog + 200, backlogHops = backlog) { processed.get() }
        val (events, got) = consume(lumpy, processed, stallAt = 15, stallUntil = backlog + 50)
        assertFalse(events.toString(), SttEvent.TooFarBehind in events)
        assertEquals(backlog + 200, got)

        // Stuck at the first hop: the mic stops 30 s past the load's backlog, and every hop captured comes.
        val processed2 = AtomicInteger()
        val stuck = PacedMic(total = backlog + CAP_HOPS + 100, backlogHops = backlog) { processed2.get() }
        val (stuckEvents, stuckGot) = consume(stuck, processed2, stallAt = 0)
        assertTrue(stuckEvents.toString(), SttEvent.TooFarBehind in stuckEvents)
        assertEquals(backlog + CAP_HOPS, stuck.emitted.get())
        assertEquals(stuck.emitted.get(), stuckGot)
    }

    @Test
    fun `a caller's paced stream is never stopped, however far behind`() = runTest(timeout = TEST_TIMEOUT) {
        // #118: the caller paces its pipe, and the hops waiting in EarlyMic count as lag.
        val processed = AtomicInteger()
        val stream = PacedMic(total = 50, live = false, pendingHops = CAP_HOPS * 2) { processed.get() }
        val (events, got) = consume(stream, processed)
        assertFalse(events.toString(), SttEvent.TooFarBehind in events)
        assertEquals(50, got)
    }
}
