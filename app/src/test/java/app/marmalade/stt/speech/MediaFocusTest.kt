package app.marmalade.stt.speech

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** [MediaFocus]: other apps' media pauses while the mic is open (#134, GitHub #19). */
class MediaFocusTest {

    private class FakeFocus(
        var playing: Boolean = true,
        var grant: Boolean = true,
        val failRequest: Boolean = false,
    ) : FocusSystem {
        val calls = mutableListOf<String>()
        val held get() = calls.count { it.startsWith("request:granted") } - calls.count { it.startsWith("abandon") }
        private var grants = 0

        override fun isMediaPlaying() = playing

        override fun request(): (() -> Unit)? {
            if (failRequest) throw IllegalStateException("audio service gone")
            if (!grant) {
                calls += "request:denied"
                return null
            }
            val n = ++grants
            calls += if (n == 1) "request:granted" else "request:granted$n"
            return { calls += if (n == 1) "abandon" else "abandon$n" }
        }
    }

    @Test
    fun `media playing - focus is taken before the mic opens and given back when it closes`() {
        val focus = FakeFocus()
        val mic = MediaFocus.around({ focus.calls += "open"; FakeMic() }, focus)
        assertEquals(listOf("request:granted", "open"), focus.calls)
        assertEquals(1, focus.held)
        mic.close()
        assertEquals(listOf("request:granted", "open", "abandon"), focus.calls)
        assertEquals(0, focus.held)
    }

    @Test
    fun `close twice gives focus back once`() {
        val focus = FakeFocus()
        val mic = MediaFocus.around({ FakeMic() }, focus)
        mic.close()
        mic.close()
        assertEquals(1, focus.calls.count { it == "abandon" })
    }

    @Test
    fun `two captures each give back their own focus`() {
        val focus = FakeFocus()
        val first = MediaFocus.around({ FakeMic() }, focus)
        val second = MediaFocus.around({ FakeMic() }, focus)
        first.close()
        assertEquals(listOf("request:granted", "request:granted2", "abandon"), focus.calls)
        second.close()
        assertEquals("abandon2", focus.calls.last())
        assertEquals(0, focus.held)
    }

    @Test
    fun `focus is given back even when closing the mic throws, and only once`() {
        val focus = FakeFocus()
        val throwing = object : MicCapture {
            override val hops = FakeMic().hops
            override fun close() {
                throw IllegalStateException("close failed")
            }
        }
        val mic = MediaFocus.around({ throwing }, focus)
        repeat(2) {
            try {
                mic.close()
                fail("expected the close to throw")
            } catch (e: IllegalStateException) {
                assertEquals("close failed", e.message)
            }
        }
        assertEquals(listOf("request:granted", "abandon"), focus.calls)
    }

    @Test
    fun `closing the wrapper closes the mic`() {
        val inner = FakeMic()
        MediaFocus.around({ inner }, FakeFocus()).close()
        assertTrue(inner.closed)
    }

    @Test
    fun `nothing playing - no focus asked, the mic comes back unwrapped`() {
        val focus = FakeFocus(playing = false)
        val inner = FakeMic()
        val mic = MediaFocus.around({ inner }, focus)
        assertSame(inner, mic)
        mic.close()
        assertEquals(emptyList<String>(), focus.calls)
    }

    @Test
    fun `focus denied - listening goes on, nothing to give back`() {
        // Android 16: a target-SDK-35+ process that doesn't count as foreground is refused.
        val focus = FakeFocus(grant = false)
        val inner = FakeMic()
        val mic = MediaFocus.around({ inner }, focus)
        assertSame(inner, mic)
        mic.close()
        assertEquals(listOf("request:denied"), focus.calls)
    }

    @Test
    fun `a failing focus request doesn't stop the mic opening`() {
        val inner = FakeMic()
        assertSame(inner, MediaFocus.around({ inner }, FakeFocus(failRequest = true)))
    }

    @Test
    fun `the mic failing to open gives focus back and rethrows`() {
        val focus = FakeFocus()
        try {
            MediaFocus.around({ throw MicCaptureException("busy") }, focus)
            fail("expected MicCaptureException")
        } catch (e: MicCaptureException) {
            assertEquals("busy", e.message)
        }
        assertEquals(listOf("request:granted", "abandon"), focus.calls)
        assertEquals(0, focus.held)
    }

    @Test
    fun `no focus system - the mic opens as before`() {
        val inner = FakeMic()
        assertSame(inner, MediaFocus.around({ inner }, focus = null))
    }

    @Test
    fun `the wrapper passes the capture through`() = runBlocking {
        val hop = squareHop(0.5f)
        val inner = FakeMic(script = listOf(hop, hop), hasPlatformAgc = false, endAfterScript = true, live = false)
        val mic = MediaFocus.around({ inner }, FakeFocus())
        assertFalse(mic.hasPlatformAgc)
        assertFalse(mic.live)
        assertFalse(mic.paced)
        assertEquals(2, withTimeout(5_000) { mic.hops.toList() }.size)
    }

    /** Every session exit path ends in close(): a capture failing mid-session gives focus back too. */
    @Test
    fun `a session that fails mid-capture gives focus back`() = runBlocking {
        val focus = FakeFocus()
        val events = withTimeout(5_000) {
            micSession(
                openMic = { _, _ -> MediaFocus.around({ FakeMic(failAfterScript = MicCaptureException("unplugged")) }, focus) },
                isStopRequested = { false },
            ) { hops, _, _ -> for (h in hops) Unit }.toList()
        }
        assertTrue(events.any { it is SttEvent.Error && it.kind == SttErrorKind.MIC })
        assertEquals(0, focus.held)
        assertEquals("abandon", focus.calls.last())
    }

    @Test
    fun `a stopped session gives focus back`() = runBlocking {
        val focus = FakeFocus()
        val stop = AtomicBoolean(false)
        withTimeout(5_000) {
            micSession(
                openMic = { _, _ -> MediaFocus.around({ FakeMic(script = List(3) { squareHop(0.1f) }) }, focus) },
                isStopRequested = { stop.get() },
            ) { hops, _, _ ->
                var n = 0
                for (h in hops) if (++n == 2) stop.set(true)
            }.toList()
        }
        assertEquals(0, focus.held)
    }

    @Test
    fun `a cancelled session gives focus back`() = runBlocking {
        val focus = FakeFocus()
        val opened = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            micSession(
                openMic = { _, _ -> MediaFocus.around({ FakeMic() }, focus).also { opened.complete(Unit) } },
                isStopRequested = { false },
            ) { hops, _, _ -> for (h in hops) Unit }.collect { }
        }
        withTimeout(5_000) { opened.await() }
        assertEquals(1, focus.held)
        withTimeout(5_000) { job.cancelAndJoin() }
        assertEquals(0, focus.held)
    }
}
