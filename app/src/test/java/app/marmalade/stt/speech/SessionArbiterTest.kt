package app.marmalade.stt.speech

import app.marmalade.stt.install.SttEngineCatalog
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SessionArbiter] (#90, "your own use wins"): the user's own session takes
 * the engine from another app's, never the other way round. Run against a
 * real [SherpaSttEngine] with a fake model, VAD and mic.
 */
class SessionArbiterTest {

    private val loads = AtomicInteger()
    private val arbiter = SessionArbiter()

    private fun engine(mic: () -> MicCapture): SherpaSttEngine<OfflineTranscriber> =
        SherpaSttEngine(
            descriptor = SttEngineCatalog.default,
            loadModel = {
                loads.incrementAndGet()
                FakeTranscriber(listOf("unused"))
            },
            createVad = { FakeVad(speechFromSample = Int.MAX_VALUE) },
            openMic = { _, _ -> mic() },
            newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
        )

    /** [events] as one session, entered and left as SpeechEngineManager.listen does; busy when turned away. */
    private fun arbitrated(preemptible: Boolean, events: Flow<SttEvent>): Flow<SttEvent> = flow {
        val slot = arbiter.enter(preemptible)
        if (slot == null) {
            emit(SttEvent.Error(SttErrorKind.BUSY, SherpaSttEngine.BUSY_MESSAGE))
            return@flow
        }
        try {
            arbiter.makeRoom(preemptible)
            emitAll(arbiter.session(slot, events))
        } finally {
            arbiter.leave(slot)
        }
    }

    /** Another app's session, collected in the background; [ready] completes once it runs. */
    private fun kotlinx.coroutines.CoroutineScope.appSession(engine: SttEngine, options: SessionOptions = SessionOptions()) =
        CompletableDeferred<Unit>().let { ready ->
            ready to async(Dispatchers.Default) {
                arbitrated(preemptible = true, engine.listen(options))
                    .onEach { if (it == SttEvent.Ready) ready.complete(Unit) }
                    .toList()
            }
        }

    /** The user's own session, the way SpeechEngineManager.listen runs it; its mic stops itself. */
    private suspend fun ownSession(engine: SttEngine): List<SttEvent> {
        engine.keep()
        return arbitrated(preemptible = false, engine.listen(SessionOptions())).toList()
    }

    @Test
    fun `while voice enrolment holds the mic, every session ends busy at once, and enrolment waits for none`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine { FakeMic(endAfterScript = true) }
        val hold = arbiter.enterExclusive()!!
        assertNull("one enrolment at a time", arbiter.enterExclusive())
        for (preemptible in listOf(false, true)) {
            val events = arbitrated(preemptible, engine.listen(SessionOptions())).toList()
            val busy = events.single() as SttEvent.Error
            assertEquals("preemptible $preemptible", SttErrorKind.BUSY, busy.kind)
        }
        assertEquals("no model was loaded for them", 0, loads.get())
        arbiter.leave(hold)

        // Then sessions run again, and enrolment is turned away while one does (the user's or another app's).
        for (preemptible in listOf(false, true)) {
            val slot = arbiter.enter(preemptible)!!
            assertNull("preemptible $preemptible", arbiter.enterExclusive())
            assertFalse("nothing is pre-empted for it", slot.preempted)
            arbiter.leave(slot)
        }
        arbiter.leave(arbiter.enterExclusive()!!)
    }

    @Test
    fun `a file runs alone - refused while the user's own session runs, and every session refused while it runs`() {
        val own = arbiter.enter(preemptible = false)!!
        assertNull("not while the user dictates", arbiter.enter(preemptible = false, exclusive = true))
        arbiter.leave(own)
        val enrolment = arbiter.enterExclusive()!!
        assertNull("not while enrolment records", arbiter.enter(preemptible = false, exclusive = true))
        arbiter.leave(enrolment)

        val app = arbiter.enter(preemptible = true)!!
        val file = arbiter.enter(preemptible = false, exclusive = true)!!
        assertTrue("another app's session gives way to it", app.preempted)
        for (preemptible in listOf(false, true)) assertNull("preemptible $preemptible", arbiter.enter(preemptible))
        assertNull("one file at a time", arbiter.enter(preemptible = false, exclusive = true))
        assertNull("nor enrolment", arbiter.enterExclusive())
        arbiter.leave(app)
        arbiter.leave(file)

        // Then everything runs again.
        arbiter.leave(arbiter.enter(preemptible = false)!!)
        arbiter.leave(arbiter.enter(preemptible = true)!!)
        arbiter.leave(arbiter.enterExclusive()!!)
        arbiter.leave(arbiter.enter(preemptible = false, exclusive = true)!!)
    }

    @Test
    fun `the user's own session pre-empts another app's mic session, without a model reload`() = runTest(timeout = TEST_TIMEOUT) {
        val appMic = FakeMic() // listens until closed
        var own = false
        val engine = engine { if (own) FakeMic(endAfterScript = true) else appMic }
        val (ready, app) = appSession(engine)
        ready.await()

        own = true
        val mine = ownSession(engine)

        // The user's session ran from start to end: no busy.
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), mine.filterNot { it is SttEvent.Level })
        // The app's ended busy, its mic closed.
        assertEquals(SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE), app.await().last())
        assertTrue(appMic.closed)
        assertEquals(1, loads.get())
        assertTrue(engine.isLoaded)
    }

    @Test
    fun `a release deferred behind the pre-empted session doesn't unload the model the user's session takes over`() = runTest(timeout = TEST_TIMEOUT) {
        var own = false
        val engine = engine { if (own) FakeMic(endAfterScript = true) else FakeMic() }
        val (ready, app) = appSession(engine)
        ready.await()
        // The user left Dictate while the app listened: its hold closed, the release waits for the session.
        engine.release()

        own = true
        ownSession(engine)

        app.await()
        assertEquals(1, loads.get())
        assertTrue(engine.isLoaded)
    }

    /** A caller's pipe that never sends anything: a read blocks until it is closed. */
    private class SilentPipe : InputStream() {
        val closed = CountDownLatch(1)
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            // Sends a little silence now and then, like a live caller.
            if (closed.await(20, TimeUnit.MILLISECONDS)) throw IOException("closed")
            b.fill(0, off, off + minOf(len, 640))
            return minOf(len, 640)
        }

        override fun close() = closed.countDown()
    }

    @Test
    fun `pre-empting another app's stream session closes its stream`() = runTest(timeout = TEST_TIMEOUT) {
        val pipe = SilentPipe()
        val engine = engine { FakeMic(endAfterScript = true) }
        val streamOptions = SessionOptions(audioInput = { hop, _ -> StreamCapture(pipe, PcmFormat(), hop) })
        val (ready, app) = appSession(engine, streamOptions)
        ready.await()

        val mine = ownSession(engine)

        assertFalse(mine.any { it is SttEvent.Error })
        assertEquals(SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE), app.await().last())
        assertEquals(0L, pipe.closed.count)
    }

    @Test
    fun `another app's request during the user's own session is still turned away busy`() = runTest(timeout = TEST_TIMEOUT) {
        val ownMic = FakeMic()
        val engine = engine { ownMic }
        val ownReady = CompletableDeferred<Unit>()
        val ownStop = SessionStop()
        val mine = async(Dispatchers.Default) {
            arbitrated(preemptible = false, engine.listen(SessionOptions(stop = ownStop)))
                .onEach { if (it == SttEvent.Ready) ownReady.complete(Unit) }
                .toList()
        }
        ownReady.await()

        val app = arbitrated(preemptible = true, engine.listen(SessionOptions())).toList()

        assertEquals(listOf(SttEvent.Error(SttErrorKind.BUSY, SherpaSttEngine.BUSY_MESSAGE)), app)
        assertFalse(ownMic.closed)
        ownStop.stop()
        assertFalse(mine.await().any { it is SttEvent.Error })
    }

    @Test
    fun `with nothing running the user's session starts at once`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine { FakeMic(endAfterScript = true) }
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), ownSession(engine).filterNot { it is SttEvent.Level })
    }

    @Test
    fun `another app's session that ended on its own isn't pre-empted afterwards`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine { FakeMic(endAfterScript = true) }
        val app = arbitrated(preemptible = true, engine.listen(SessionOptions())).toList()
        assertEquals(SttEvent.NoSpeech, app.last())
        ownSession(engine) // returns: nothing left to wait for
    }

    @Test
    fun `another app's request routed to another engine is turned away before it picks one`() = runTest(timeout = TEST_TIMEOUT) {
        // The user dictates on engine A; the app's language would route it to engine B.
        val userMic = FakeMic()
        val engineA = engine { userMic }
        val bMics = AtomicInteger()
        val engineB = engine { bMics.incrementAndGet(); FakeMic() }
        val userReady = CompletableDeferred<Unit>()
        val userStop = SessionStop()
        val mine = async(Dispatchers.Default) {
            arbitrated(preemptible = false, engineA.listen(SessionOptions(stop = userStop)))
                .onEach { if (it == SttEvent.Ready) userReady.complete(Unit) }
                .toList()
        }
        userReady.await()

        // SpeechEngineManager.listen(preemptible = true) enters before choosing an engine.
        assertNull(arbiter.enter(preemptible = true))
        assertEquals(0, bMics.get())
        assertFalse(userMic.closed)

        // The user's stop reaches the user's session, which ends normally.
        userStop.stop()
        assertFalse(mine.await().any { it is SttEvent.Error })
        arbiter.leave(arbiter.enter(preemptible = true)!!)
    }

    /** #140 (F9): another app's request that entered but has no engine yet still gives way, and never claims one. */
    @Test
    fun `another app's request still choosing its engine is pre-empted before it claims one`() = runTest(timeout = TEST_TIMEOUT) {
        val appMics = AtomicInteger()
        var own = false
        val engine = engine { if (own) FakeMic(endAfterScript = true) else FakeMic().also { appMics.incrementAndGet() } }
        val app = arbiter.enter(preemptible = true)!!

        own = true
        val mine = async(Dispatchers.Default) { ownSession(engine) }
        withContext(Dispatchers.Default) { while (!app.preempted) delay(5) } // the user's session waits for it to let go
        val theirs = arbiter.session(app, engine.listen(SessionOptions())).toList()
        arbiter.leave(app)

        assertEquals(listOf(SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE)), theirs)
        assertEquals(0, appMics.get())
        assertFalse(mine.await().any { it is SttEvent.Error })
    }
    @Test
    fun `a pre-empted session drops its speculative decode`() = runTest(timeout = TEST_TIMEOUT) {
        // Another app's Tap stop session (#91): its early VAD has ended the
        // utterance, and the speculative decode of it is running when the
        // user's own session starts.
        val decoding = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val calls = AtomicInteger()
        val cancels = AtomicInteger()
        val transcriber = object : OfflineTranscriber {
            override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean): String {
                calls.incrementAndGet()
                decoding.countDown()
                check(stopped.await(60, TimeUnit.SECONDS)) { "the decode was never cancelled" }
                return "speculative"
            }

            override fun cancel() {
                cancels.incrementAndGet()
                stopped.countDown()
            }

            override fun release() = Unit
        }
        var own = false
        val engine: SherpaSttEngine<OfflineTranscriber> = SherpaSttEngine(
            descriptor = SttEngineCatalog.default,
            loadModel = { transcriber },
            // The main VAD (1.2 s) is still in the utterance; the early one (~0.6 s) has closed it.
            createVad = { minSilence ->
                if (minSilence < 1f) FakeVad(speechFromSample = 1, speechUntilSample = 3 * HOP, segmentsAt = listOf(5 * HOP))
                else FakeVad(speechFromSample = 1, speechUntilSample = 3 * HOP)
            },
            openMic = { _, _ -> if (own) FakeMic(endAfterScript = true) else FakeMic(List(3) { loudHop }) },
            newSession = { model, vad, options, openMic, earlyVad ->
                StreamingSession(model, vad, options, openMic, livePartials = false, earlyVad = earlyVad)
            },
        )
        val (_, app) = appSession(engine, SessionOptions(end = EndOfDictation.TAP_STOP))
        withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }

        own = true
        val mine = ownSession(engine)
        val theirs = app.await()

        assertTrue("$mine", mine.none { it is SttEvent.Error })
        assertEquals(SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE), theirs.last())
        assertTrue("$theirs", theirs.none { it is SttEvent.Final })
        assertEquals(1, cancels.get())
        assertEquals(1, calls.get())
    }
}
