package app.marmalade.stt.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** [RecoveringMic]: the mic reopens when its input device goes away (#131, GitHub #21). */
class RecoveringMicTest {

    private companion object {
        const val DEAD_OBJECT = -6 // AudioRecord.ERROR_DEAD_OBJECT
        const val INVALID_OPERATION = -3 // AudioRecord.ERROR_INVALID_OPERATION: a released record
        const val TIMEOUT_MS = 5_000L
    }

    /**
     * Answers reads from [script], each after [readDelayMs]: a positive entry
     * reads that many samples of [tag], anything else is returned as is. Past
     * the script it blocks until closed, like a mic with no audio; with
     * [stuck] it blocks on until [unstick], like a read hung in native code.
     * A closed stream returns [INVALID_OPERATION], like a released `AudioRecord`.
     */
    private class FakeStream(
        private val tag: Short,
        vararg script: Int,
        private val readDelayMs: Long = 0,
        private val stuck: Boolean = false,
    ) : MicStream {
        private val script = ArrayDeque(script.toList())
        private val closedLatch = CountDownLatch(1)
        private val stuckLatch = CountDownLatch(1)
        val closed get() = closedLatch.count == 0L

        /** The script is used up: a read blocks (or is about to). */
        @Volatile
        var blocking = false
            private set

        /** Reads made so far. */
        @Volatile
        var reads = 0
            private set

        override val hasPlatformAgc = true

        override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
            reads++
            if (closed) return INVALID_OPERATION
            Thread.sleep(readDelayMs)
            val next = synchronized(script) { script.removeFirstOrNull() }
            if (next == null) {
                blocking = true
                (if (stuck) stuckLatch else closedLatch).await()
                return INVALID_OPERATION
            }
            if (next <= 0) return next
            val n = minOf(next, size)
            buffer.fill(tag, offset, offset + n)
            return n
        }

        override fun close() = closedLatch.countDown()

        fun unstick() = stuckLatch.countDown()
    }

    /** Hands out [streams] in order, one per open; throws once they run out. [onOpen] runs before each reopen. */
    private class Opener(vararg streams: FakeStream) : () -> MicStream {
        private val queue = ArrayDeque(streams.toList())
        var onOpen: () -> Unit = {}

        @Volatile
        var opens = 0
            private set

        override fun invoke(): MicStream {
            if (opens > 0) onOpen()
            opens++
            return queue.removeFirstOrNull() ?: throw MicCaptureException("busy")
        }
    }

    /** A mic over [opener] that sees a stall after [stallMs] (long by default: no stall) and reopens at once. */
    private fun mic(opener: Opener, stallMs: Long = 10_000) =
        RecoveringMic(HOP, opener, stallMs = stallMs, reopenDelayMs = 0)

    private fun FloatArray.tag() = (first() * 32768).toInt()

    private suspend fun RecoveringMic.collectFailure(): Pair<List<FloatArray>, MicCaptureException> {
        val got = mutableListOf<FloatArray>()
        try {
            hops.collect { got += it }
        } catch (e: MicCaptureException) {
            return got to e
        }
        throw AssertionError("expected MicCaptureException")
    }

    @Test
    fun `partial reads are joined into whole hops`() = runBlocking {
        val mic = mic(Opener(FakeStream(1, 1000, 600, HOP, 300)))
        val hops = withTimeout(TIMEOUT_MS) { mic.hops.take(2).toList() }
        assertEquals(listOf(HOP, HOP), hops.map { it.size })
        assertEquals(listOf(1, 1), hops.map { it.tag() })
        mic.close()
    }

    @Test
    fun `a failed read reopens the mic and the capture carries on`() = runBlocking {
        val headset = FakeStream(1, HOP, 800, DEAD_OBJECT)
        val builtIn = FakeStream(2, HOP, HOP)
        val opener = Opener(headset, builtIn)
        val mic = mic(opener)
        val hops = withTimeout(TIMEOUT_MS) { mic.hops.take(3).toList() }
        // The half hop read before the failure is completed from the new recording.
        assertEquals(listOf(HOP, HOP, HOP), hops.map { it.size })
        assertEquals(listOf(1, 1, 2), hops.map { it.tag() })
        assertEquals(2, opener.opens)
        assertTrue(headset.closed)
        mic.close()
        assertTrue(builtIn.closed)
    }

    @Test
    fun `a reopen that fails ends the capture with a mic error`() = runBlocking {
        val headset = FakeStream(1, HOP, DEAD_OBJECT)
        val mic = mic(Opener(headset))
        val (got, e) = withTimeout(TIMEOUT_MS) { mic.collectFailure() }
        assertTrue(e.message!!, e.message!!.contains("couldn't be reopened"))
        assertEquals(1, got.size)
        assertTrue(headset.closed)
        mic.close()
    }

    @Test
    fun `recordings that keep failing without audio give up after MAX_REOPENS`() = runBlocking {
        val streams = Array(RecoveringMic.MAX_REOPENS + 1) { FakeStream(it.toShort(), DEAD_OBJECT) }
        val opener = Opener(*streams, FakeStream(9, HOP))
        val mic = mic(opener)
        val (_, e) = withTimeout(TIMEOUT_MS) { mic.collectFailure() }
        assertTrue(e.message!!, e.message!!.contains("error $DEAD_OBJECT"))
        assertEquals(RecoveringMic.MAX_REOPENS + 1, opener.opens)
        assertTrue(streams.all { it.closed })
        mic.close()
    }

    @Test
    fun `a second of audio after a reopen resets the reopen budget`() = runBlocking {
        val n = RecoveringMic.MAX_REOPENS + 3
        val steadyHops = RecoveringMic.STEADY_SAMPLES / HOP
        val streams = Array(n) { FakeStream(it.toShort(), *IntArray(steadyHops) { HOP }, DEAD_OBJECT) }
        val mic = mic(Opener(*streams))
        val tags = withTimeout(TIMEOUT_MS) { mic.hops.take(n * steadyHops).toList() }.map { it.tag() }
        assertEquals((0 until n).flatMap { t -> List(steadyHops) { t } }, tags)
        mic.close()
    }

    @Test
    fun `an input that keeps failing after a moment of audio gives up instead of reopening forever`() = runBlocking {
        // Each recording delivers 0.1 s, then fails: a loose connector.
        val streams = Array(RecoveringMic.MAX_REOPENS + 1) { FakeStream(it.toShort(), HOP, DEAD_OBJECT) }
        val opener = Opener(*streams, FakeStream(9, HOP))
        val mic = mic(opener)
        val (got, e) = withTimeout(TIMEOUT_MS) { mic.collectFailure() }
        assertTrue(e.message!!, e.message!!.startsWith("Microphone lost"))
        assertEquals(RecoveringMic.MAX_REOPENS + 1, got.size)
        assertEquals(RecoveringMic.MAX_REOPENS + 1, opener.opens)
        mic.close()
    }

    @Test
    fun `a capture that stops delivering is reopened`() = runBlocking {
        val silent = FakeStream(1, HOP) // then blocks: the input vanished without an error
        val builtIn = FakeStream(2, HOP)
        val mic = mic(Opener(silent, builtIn), stallMs = 200)
        assertEquals(listOf(1, 2), withTimeout(TIMEOUT_MS) { mic.hops.take(2).toList() }.map { it.tag() })
        assertTrue(silent.closed)
        mic.close()
    }

    @Test
    fun `a read hung in native code is left behind and the capture carries on`() = runBlocking {
        val hung = FakeStream(1, HOP, stuck = true) // closing it doesn't return the read
        val builtIn = FakeStream(2, HOP, HOP)
        val mic = mic(Opener(hung, builtIn), stallMs = 200)
        assertEquals(listOf(1, 2, 2), withTimeout(TIMEOUT_MS) { mic.hops.take(3).toList() }.map { it.tag() })
        assertTrue(hung.closed)
        mic.close()
        hung.unstick()
    }

    @Test
    fun `a slow but steady mic is not taken for a stalled one`() = runBlocking {
        val opener = Opener(FakeStream(1, *IntArray(10) { HOP / 2 }, readDelayMs = 50))
        val mic = mic(opener, stallMs = 400)
        assertEquals(5, withTimeout(TIMEOUT_MS) { mic.hops.take(5).toList() }.size)
        assertEquals(1, opener.opens)
        mic.close()
    }

    @Test
    fun `close during a blocked read ends the hops with the partial hop and no reopen`() = runBlocking {
        val stream = FakeStream(1, 700)
        val opener = Opener(stream, FakeStream(2, HOP))
        val mic = mic(opener)
        val hops = async(Dispatchers.Default) { mic.hops.toList() }
        waitUntil { stream.blocking }
        mic.close()
        assertEquals(listOf(700), withTimeout(TIMEOUT_MS) { hops.await() }.map { it.size })
        assertEquals(1, opener.opens)
    }

    @Test
    fun `close during a hung read ends the hops after the close grace, not the stall time`() = runBlocking {
        val hung = FakeStream(1, 700, stuck = true)
        val opener = Opener(hung, FakeStream(2, HOP))
        val mic = RecoveringMic(HOP, opener, stallMs = 10_000, reopenDelayMs = 0, closeGraceMs = 100)
        val hops = async(Dispatchers.Default) { mic.hops.toList() }
        waitUntil { hung.blocking }
        val closedAt = System.nanoTime()
        mic.close()
        assertEquals(listOf(700), withTimeout(TIMEOUT_MS) { hops.await() }.map { it.size })
        val ms = (System.nanoTime() - closedAt) / 1_000_000
        assertTrue("ended $ms ms after close", ms in 100L..2_000L)
        assertEquals(1, opener.opens)
        hung.unstick()
    }

    @Test
    fun `close while a reopen is opening closes the new recording and ends the hops`() = runBlocking {
        val headset = FakeStream(1, HOP, DEAD_OBJECT)
        val builtIn = FakeStream(2, HOP, HOP)
        val opener = Opener(headset, builtIn)
        lateinit var mic: RecoveringMic
        opener.onOpen = { mic.close() }
        mic = mic(opener)
        assertEquals(listOf(1), withTimeout(TIMEOUT_MS) { mic.hops.toList() }.map { it.tag() })
        assertEquals(2, opener.opens)
        assertTrue(builtIn.closed)
    }

    @Test
    fun `close while a reopen is opening still emits the part hop read before the loss`() = runBlocking {
        // 800 samples arrive, then the input fails; the stop lands during the reopen (F15).
        val headset = FakeStream(1, 800, DEAD_OBJECT)
        val opener = Opener(headset, FakeStream(2, HOP))
        lateinit var mic: RecoveringMic
        opener.onOpen = { mic.close() }
        mic = mic(opener)
        val hops = withTimeout(TIMEOUT_MS) { mic.hops.toList() }
        assertEquals(listOf(800), hops.map { it.size })
        assertEquals(listOf(1), hops.map { it.tag() })
    }

    @Test
    fun `close while a reopen is failing is a stop, not a lost mic (284)`() = runBlocking {
        val opener = Opener(FakeStream(1, 800, DEAD_OBJECT)) // no second recording: the reopen fails
        lateinit var mic: RecoveringMic
        opener.onOpen = { mic.close() }
        mic = mic(opener)
        assertEquals(listOf(800), withTimeout(TIMEOUT_MS) { mic.hops.toList() }.map { it.size })
        assertEquals(2, opener.opens)
    }

    @Test
    fun `a recording that keeps returning nothing is not read in a busy loop`() = runBlocking {
        // AudioRecord.read returns 0 after stop() and, on some devices, when the input is lost.
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val empty = object : MicStream {
            override val hasPlatformAgc = true
            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                reads.incrementAndGet()
                return 0
            }

            override fun close() = Unit
        }
        val mic = RecoveringMic(HOP, { empty }, stallMs = 10_000, reopenDelayMs = 0)
        val collector = async(Dispatchers.Default) { mic.hops.toList() }
        try {
            Thread.sleep(300)
            // A short pause per empty read: a few dozen reads, not millions.
            assertTrue("${reads.get()} reads in 300 ms", reads.get() < 300)
        } finally {
            mic.close()
            withTimeout(TIMEOUT_MS) { collector.await() }
        }
    }

    @Test
    fun `a collector that stops collecting ends the reader thread`() = runBlocking {
        val stream = FakeStream(1, *IntArray(1_000) { HOP }, readDelayMs = 5)
        val mic = mic(Opener(stream))
        withTimeout(TIMEOUT_MS) { mic.hops.take(2).toList() }
        // The cancelled channel makes the reader quit at its next read.
        Thread.sleep(100)
        val reads = stream.reads
        Thread.sleep(200)
        assertEquals(reads, stream.reads)
        assertTrue(!stream.closed) // the mic's owner closes it, not the collector
        mic.close()
    }

    @Test
    fun `a mic that can't open throws from the constructor`() {
        try {
            mic(Opener())
            fail("expected MicCaptureException")
        } catch (_: MicCaptureException) {
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(5)
        }
    }
}
