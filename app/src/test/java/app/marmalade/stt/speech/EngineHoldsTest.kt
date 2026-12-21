package app.marmalade.stt.speech

import android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
import android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
import android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
import android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
import android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
import android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
import android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
import app.marmalade.stt.install.SttEngineCatalog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EngineHolds] (#78): while a surface holds the engine, its sessions don't
 * free the model; the last hold to close frees it unless Keep engine ready is
 * on; a preloading hold loads and warms up the active engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineHoldsTest {

    /** Counts loads, warm-ups and releases. A session loads the model if needed, as the real engine does. */
    private class CountingEngine : SttEngine {
        override val descriptor = SttEngineCatalog.default
        override var isLoaded = false
            private set
        var loads = 0
        var warmUps = 0
        var releases = 0
        var keeps = 0

        override suspend fun load() {
            if (isLoaded) return
            loads++
            isLoaded = true
        }

        override suspend fun warmUp() {
            warmUps++
            load()
        }

        override fun listen(options: SessionOptions): Flow<SttEvent> = flow {
            emit(SttEvent.Listening)
            load()
            emit(SttEvent.Ready)
            emit(SttEvent.NoSpeech)
        }

        override fun release() {
            if (!isLoaded) return
            releases++
            isLoaded = false
        }

        override fun drop() = release()

        override fun keep() {
            keeps++
        }
    }

    private val engine = CountingEngine()
    private var keepLoaded = false
    private var installed = true

    private var built: SttEngine? = engine

    /** The warm hold's time now: [holds] starts it, a test may change it ([EngineHolds.lingerChanged]). */
    private var lingerMs = 0L

    private fun TestScope.holds(lingerMs: Long = 0L) = EngineHolds(
        scope = this,
        keepLoaded = { keepLoaded },
        activeEngine = { engine.takeIf { installed } },
        builtEngine = { built },
        lingerMs = { this@EngineHoldsTest.lingerMs },
        now = { testScheduler.currentTime },
    ).also { this@EngineHoldsTest.lingerMs = lingerMs }

    /** One session, ended the way SpeechEngineManager.listen ends it. */
    private suspend fun EngineHolds.session() {
        engine.listen(SessionOptions()).onCompletion { sessionEnded(engine) }.toList()
    }

    @Test
    fun `two sessions under one hold load the model once, and closing the hold frees it`() = runTest {
        val holds = holds()
        val hold = holds.hold(preload = false)
        holds.session()
        holds.session()
        assertEquals(1, engine.loads)
        assertEquals(0, engine.releases)
        assertTrue(engine.isLoaded)

        hold.close()
        advanceUntilIdle()
        assertEquals(1, engine.releases)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `with Keep engine ready on, neither a session nor the last hold frees the model`() = runTest {
        keepLoaded = true
        val holds = holds()
        holds.session()
        val hold = holds.hold(preload = false)
        holds.session()
        hold.close()
        advanceUntilIdle()
        assertEquals(1, engine.loads)
        assertEquals(0, engine.releases)
        assertTrue(engine.isLoaded)
    }

    @Test
    fun `a session without a hold frees the model when it ends, as before`() = runTest {
        val holds = holds()
        holds.session()
        holds.session()
        assertEquals(2, engine.loads)
        assertEquals(2, engine.releases)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `holds nest, and closing one twice counts once`() = runTest {
        val holds = holds()
        val keyboard = holds.hold(preload = false)
        val dictate = holds.hold(preload = false)
        holds.session()

        keyboard.close()
        keyboard.close()
        advanceUntilIdle()
        assertTrue(holds.held)
        assertTrue(engine.isLoaded)

        dictate.close()
        advanceUntilIdle()
        assertFalse(holds.held)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a hold opened again before the freeing runs keeps the model`() = runTest {
        val holds = holds()
        val hold = holds.hold(preload = false)
        holds.session()
        hold.close()
        val again = holds.hold(preload = false) // the panel shown again at once
        advanceUntilIdle()
        assertTrue(engine.isLoaded)
        assertEquals(0, engine.releases)
        again.close()
        advanceUntilIdle()
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `a preloading hold loads and warms up the active engine`() = runTest {
        val holds = holds()
        val hold = holds.hold(preload = true)
        advanceUntilIdle()
        assertEquals(1, engine.warmUps)
        assertTrue(engine.isLoaded)

        holds.session() // instant: already loaded, and kept
        assertEquals(1, engine.loads)
        assertTrue(engine.isLoaded)

        hold.close()
        advanceUntilIdle()
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `a preloading hold with no engine installed loads nothing`() = runTest {
        installed = false
        val holds = holds()
        val hold = holds.hold(preload = true)
        advanceUntilIdle()
        assertEquals(0, engine.warmUps)
        assertEquals(0, engine.loads)
        hold.close()
        advanceUntilIdle()
        assertEquals(0, engine.releases)
    }

    @Test
    fun `a preload that runs after its hold closed loads nothing`() = runTest {
        val holds = holds()
        holds.hold(preload = true).close()
        advanceUntilIdle()
        assertEquals(0, engine.loads)
    }

    @Test
    fun `an already loaded engine isn't warmed up again`() = runTest {
        keepLoaded = true
        val holds = holds()
        holds.session()
        holds.hold(preload = true)
        advanceUntilIdle()
        assertEquals(0, engine.warmUps)
        assertEquals(1, engine.loads)
    }

    @Test
    fun `the manager's warm-up preloads under a hold with Keep engine ready off, and not without one`() = runTest {
        val holds = holds()
        holds.preload()
        assertEquals(0, engine.loads)
        holds.hold(preload = false)
        holds.preload()
        assertEquals(1, engine.warmUps)
        assertTrue(engine.isLoaded)
    }

    // ── after a routed session (#90) ─────────────────────────────────────────

    /** Another app's language ran another engine, which took the active one's place in memory. */
    private fun routedAway() = engine.release()

    @Test
    fun `with Keep engine ready on, the active engine is put back a minute after a routed session`() = runTest {
        keepLoaded = true
        val holds = holds()
        holds.session()
        routedAway()
        holds.routedSessionEnded()
        advanceTimeBy(EngineHolds.RESTORE_DELAY_MS - 1)
        runCurrent()
        assertFalse(engine.isLoaded)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(engine.isLoaded)
        assertEquals(1, engine.warmUps)
    }

    @Test
    fun `another routed session within the minute pushes the restore back, so the language app stays warm`() = runTest {
        keepLoaded = true
        val holds = holds()
        routedAway()
        holds.routedSessionEnded()
        advanceTimeBy(40_000)
        holds.sessionStarting()
        holds.routedSessionEnded()
        advanceTimeBy(40_000)
        runCurrent()
        assertEquals(0, engine.warmUps)
        advanceUntilIdle()
        assertEquals(1, engine.warmUps)
    }

    @Test
    fun `a session starting cancels the restore`() = runTest {
        keepLoaded = true
        val holds = holds()
        holds.routedSessionEnded()
        holds.sessionStarting()
        advanceUntilIdle()
        assertEquals(0, engine.warmUps)
    }

    @Test
    fun `nothing is put back where nothing is kept loaded, and a hold puts it back`() = runTest {
        val holds = holds()
        holds.routedSessionEnded()
        advanceUntilIdle()
        assertEquals(0, engine.loads)

        holds.hold(preload = false)
        holds.routedSessionEnded()
        advanceUntilIdle()
        assertEquals(1, engine.warmUps)
    }

    @Test
    fun `a still loaded active engine isn't warmed up again`() = runTest {
        keepLoaded = true
        val holds = holds()
        holds.session()
        holds.routedSessionEnded()
        advanceUntilIdle()
        assertEquals(0, engine.warmUps)
    }

    @Test
    fun `opening a hold keeps the built engine, undoing a release deferred behind a session (#90)`() = runTest {
        val holds = holds()
        holds.hold(preload = false)
        assertEquals(1, engine.keeps)
    }
    // The warm hold (#91): a model stays WarmHold.LINGER_MS after its last use on a big enough phone.

    /** One session as SpeechEngineManager.listen runs it: sessionStarting first. */
    private suspend fun EngineHolds.warmSession() {
        sessionStarting()
        session()
    }

    private fun TestScope.justBefore(ms: Long) {
        advanceTimeBy(ms - 1)
        runCurrent()
    }

    @Test
    fun `with the warm hold a session's model stays until the hold runs out`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        holds.warmSession()
        justBefore(WarmHold.LINGER_MS)
        assertTrue(engine.isLoaded)
        assertEquals(0, engine.releases)

        advanceTimeBy(2)
        runCurrent()
        assertFalse(engine.isLoaded)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a session inside the warm hold reuses the model, and the hold starts again from its end`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        holds.warmSession()
        advanceTimeBy(WarmHold.LINGER_MS - 1_000)
        holds.warmSession()
        assertEquals(1, engine.loads)

        justBefore(WarmHold.LINGER_MS)
        assertTrue(engine.isLoaded)
        advanceUntilIdle()
        assertEquals(1, engine.releases)
    }

    @Test
    fun `closing the last surface hold starts the warm hold, and opening one cancels it`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        val keyboard = holds.hold(preload = false)
        holds.warmSession()
        keyboard.close()
        runCurrent()
        advanceTimeBy(WarmHold.LINGER_MS / 2)
        assertTrue(engine.isLoaded)

        val again = holds.hold(preload = false)
        advanceTimeBy(WarmHold.LINGER_MS)
        runCurrent()
        assertTrue("an open hold keeps the model", engine.isLoaded)

        again.close()
        runCurrent()
        justBefore(WarmHold.LINGER_MS)
        assertTrue(engine.isLoaded)
        advanceUntilIdle()
        assertFalse(engine.isLoaded)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `memory pressure frees a warm-held model at once, the keyboard going away doesn't`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        holds.warmSession()
        @Suppress("DEPRECATION")
        for (level in listOf(TRIM_MEMORY_UI_HIDDEN, TRIM_MEMORY_BACKGROUND)) {
            holds.trimMemory(level)
        }
        runCurrent()
        assertTrue(engine.isLoaded)

        holds.trimMemory(TRIM_MEMORY_COMPLETE)
        assertTrue("freed on the scope, not the caller's thread", engine.isLoaded)
        runCurrent()
        assertFalse(engine.isLoaded)
        assertEquals(1, engine.releases)
        advanceUntilIdle()
        assertEquals("the cancelled timer frees nothing more", 1, engine.releases)
    }

    @Test
    fun `memory pressure leaves a model a surface holds or Keep engine ready keeps`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        val hold = holds.hold(preload = false)
        holds.warmSession()
        holds.trimMemory(TRIM_MEMORY_COMPLETE)
        runCurrent()
        assertTrue(engine.isLoaded)
        hold.close()

        keepLoaded = true
        advanceUntilIdle()
        holds.warmSession()
        holds.trimMemory(TRIM_MEMORY_COMPLETE)
        runCurrent()
        assertTrue(engine.isLoaded)
        assertEquals(0, engine.releases)
    }

    @Test
    fun `an engine that is no longer the built one is freed at once, not held`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        engine.load()
        built = null // another engine was picked meanwhile
        holds.sessionEnded(engine)
        assertFalse(engine.isLoaded)
    }

    // #262: Settings → Advanced picks the warm hold's time.

    @Test
    fun `a shorter time frees a waiting model that long after its last use`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        holds.warmSession()
        advanceTimeBy(10_000)
        lingerMs = WarmHoldTime.SECONDS_30.ms!!
        holds.lingerChanged()
        justBefore(20_000) // 30 s after the session's end
        assertTrue(engine.isLoaded)
        advanceTimeBy(2)
        runCurrent()
        assertFalse(engine.isLoaded)
        advanceUntilIdle()
        assertEquals("the old timer frees nothing more", 1, engine.releases)
    }

    @Test
    fun `a time that has already passed, or Off, frees a waiting model at once`() = runTest {
        for (time in listOf(WarmHoldTime.SECONDS_30, WarmHoldTime.OFF)) {
            val holds = holds(WarmHold.LINGER_MS)
            holds.warmSession()
            advanceTimeBy(60_000)
            assertTrue(engine.isLoaded)
            lingerMs = time.ms!!
            holds.lingerChanged()
            runCurrent()
            assertFalse("$time", engine.isLoaded)
        }
        assertEquals(2, engine.releases)
    }

    @Test
    fun `a longer time keeps a waiting model longer`() = runTest {
        val holds = holds(WarmHoldTime.SECONDS_30.ms!!)
        holds.warmSession()
        advanceTimeBy(20_000)
        lingerMs = WarmHoldTime.MINUTES_5.ms!!
        holds.lingerChanged()
        justBefore(WarmHold.LINGER_MS - 20_000)
        assertTrue(engine.isLoaded)
        advanceUntilIdle()
        assertFalse(engine.isLoaded)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a new time with nothing waiting frees nothing, and a held model stays`() = runTest {
        val holds = holds(WarmHold.LINGER_MS)
        holds.lingerChanged()
        val hold = holds.hold(preload = false)
        holds.warmSession()
        lingerMs = 0L
        holds.lingerChanged()
        advanceUntilIdle()
        assertTrue(engine.isLoaded)
        hold.close()
        advanceUntilIdle()
        assertFalse("Off: the last hold's closing frees it at once", engine.isLoaded)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `each choice on each phone size, and Automatic is the 6 GB rule`() {
        val big = 5_876_191_232L // a Pixel 6a's totalMem (6 GB)
        val small = 3_800_000_000L // a 4 GB phone
        for (mem in listOf(big, small, null, 7_600_000_000L, 5L * 1024 * 1024 * 1024 - 1)) {
            assertEquals("$mem", WarmHold.lingerMs(mem), WarmHold.lingerMs(WarmHoldTime.AUTOMATIC, mem))
            assertEquals(0L, WarmHold.lingerMs(WarmHoldTime.OFF, mem))
            assertEquals(30_000L, WarmHold.lingerMs(WarmHoldTime.SECONDS_30, mem))
            assertEquals(60_000L, WarmHold.lingerMs(WarmHoldTime.MINUTE_1, mem))
            assertEquals(5 * 60_000L, WarmHold.lingerMs(WarmHoldTime.MINUTES_5, mem))
        }
        assertEquals(WarmHold.LINGER_MS, WarmHold.lingerMs(WarmHoldTime.AUTOMATIC, big))
        assertEquals(0L, WarmHold.lingerMs(WarmHoldTime.AUTOMATIC, small))
        assertEquals(
            "Settings lists them in this order, Automatic first (the default)",
            listOf("AUTOMATIC", "OFF", "SECONDS_30", "MINUTE_1", "MINUTES_5"),
            WarmHoldTime.entries.map { it.name },
        )
    }

    @Test
    fun `the warm hold is for phones of 6 GB and more, and only memory pressure ends it early`() {
        val gib = 1024L * 1024 * 1024
        assertEquals(WarmHold.LINGER_MS, WarmHold.lingerMs(5_876_191_232L)) // a Pixel 6a's totalMem (6 GB)
        assertEquals(WarmHold.LINGER_MS, WarmHold.lingerMs(7_600_000_000L)) // an 8 GB phone
        assertEquals(0L, WarmHold.lingerMs(3_800_000_000L)) // a 4 GB phone
        assertEquals(0L, WarmHold.lingerMs(5 * gib - 1))
        assertEquals(0L, WarmHold.lingerMs(null))
        assertEquals(5 * 60_000L, WarmHold.LINGER_MS)

        @Suppress("DEPRECATION")
        val pressure = listOf(TRIM_MEMORY_RUNNING_LOW, TRIM_MEMORY_RUNNING_CRITICAL, TRIM_MEMORY_MODERATE, TRIM_MEMORY_COMPLETE)
        @Suppress("DEPRECATION")
        val routine = listOf(TRIM_MEMORY_RUNNING_MODERATE, TRIM_MEMORY_UI_HIDDEN, TRIM_MEMORY_BACKGROUND)
        pressure.forEach { assertTrue("$it", WarmHold.releasesOnTrim(it)) }
        routine.forEach { assertFalse("$it", WarmHold.releasesOnTrim(it)) }
    }
}
