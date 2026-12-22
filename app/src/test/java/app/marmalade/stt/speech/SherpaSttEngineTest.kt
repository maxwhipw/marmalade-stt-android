package app.marmalade.stt.speech

import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.speech.turn.TurnDetector
import java.io.FileNotFoundException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [SherpaSttEngine]'s lifecycle rules (one session at a time, deferred
 * release, VAD reuse, stop during load) through its internal constructor,
 * with fake model loaders, the offline [StreamingSession] and a fake mic. The
 * sherpa-backed loaders need the native library and are exercised on device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SherpaSttEngineTest {

    // These tests follow the main VAD; the early one (#91, SpeedKnobs) has SpeculativeFinalTest and SessionArbiterTest.
    @Before
    fun noEarlyVad() {
        SpeedKnobs.speculativeFinal = false
        SpeedKnobs.trimAtStop = false
    }

    @After
    fun resetKnobs() = SpeedKnobs.reset()

    private val transcriber = FakeTranscriber(listOf("unused"))
    private val vadSilences: MutableList<Float> = Collections.synchronizedList(mutableListOf())
    private val vads: MutableList<FakeVad> = Collections.synchronizedList(mutableListOf())
    private val micOpens = AtomicInteger()
    private val micPlatformNs: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    private fun engine(
        loadTranscriber: () -> OfflineTranscriber = { transcriber },
        mic: () -> MicCapture = { FakeMic() },
        descriptor: SttEngineDescriptor = SttEngineCatalog.default,
        vad: () -> FakeVad = { FakeVad(speechFromSample = Int.MAX_VALUE) },
        newSession: SherpaSttEngine.NewSession<OfflineTranscriber> =
            SherpaSttEngine.NewSession { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
        usesEarlyVad: Boolean = true,
        noiseReductionReady: () -> Boolean = { true },
        voiceIsolationReady: () -> Boolean = { true },
    ): SherpaSttEngine<OfflineTranscriber> =
        SherpaSttEngine(
            descriptor = descriptor,
            loadModel = loadTranscriber,
            createVad = { silence ->
                vadSilences += silence
                vad().also { vads += it }
            },
            openMic = { _, platformNs ->
                micOpens.incrementAndGet()
                micPlatformNs += platformNs
                mic()
            },
            newSession = newSession,
            usesEarlyVad = usesEarlyVad,
            noiseReductionReady = noiseReductionReady,
            voiceIsolationReady = voiceIsolationReady,
        )

    /** A mic that ends as soon as it opens, as a stop ends it: each listen ends with NoSpeech. */
    private val selfStoppingMic: () -> MicCapture = { FakeMic(endAfterScript = true) }

    @Test
    fun `a model load failure closes the mic and emits Error MODEL_LOAD last`() = runTest(timeout = TEST_TIMEOUT) {
        val mic = FakeMic()
        val engine = engine(loadTranscriber = { throw FileNotFoundException("Model files missing for x") }, mic = { mic })

        val events = engine.listen(SessionOptions()).toList()

        assertEquals(SttEvent.Listening, events.first())
        assertEquals(SttEvent.Error(SttErrorKind.MODEL_LOAD, "Model files missing for x"), events.last())
        assertTrue(events.drop(1).dropLast(1).all { it is SttEvent.Level })
        assertTrue(mic.closed)
        assertFalse(engine.isLoaded)
    }

    /** #141 (F11): the early VAD (#91) is native too; a failure building it is the load's failure, not a raw throw. */
    @Test
    fun `an early VAD that fails to build is Error MODEL_LOAD, not a throw (141)`() = runTest(timeout = TEST_TIMEOUT) {
        SpeedKnobs.speculativeFinal = true
        val mic = FakeMic()
        val built = AtomicInteger()
        val engine = engine(
            mic = { mic },
            vad = { if (built.incrementAndGet() > 1) throw IllegalStateException("no early VAD") else FakeVad(speechFromSample = Int.MAX_VALUE) },
        )

        val events = engine.listen(SessionOptions()).toList()

        assertEquals(SttEvent.Error(SttErrorKind.MODEL_LOAD, "no early VAD"), events.last())
        assertTrue(mic.closed)
        // The claim was given back.
        assertEquals(SttEvent.Error(SttErrorKind.MODEL_LOAD, "no early VAD"), engine.listen(SessionOptions()).toList().last())
    }

    /** #313: since sherpa patch 0017 the VAD's native constructor throws where it ended the process. */
    @Test
    fun `a VAD that fails to build is Error MODEL_LOAD (313)`() = runTest(timeout = TEST_TIMEOUT) {
        val mic = FakeMic()
        val engine = engine(mic = { mic }, vad = { throw RuntimeException("Vad_newFromAsset: Protobuf parsing failed") })

        val events = engine.listen(SessionOptions()).toList()

        assertEquals(SttEvent.Error(SttErrorKind.MODEL_LOAD, "Vad_newFromAsset: Protobuf parsing failed"), events.last())
        assertTrue(mic.closed)
    }

    /** #141 (F11): a session that can't be built (a broken native library is a LinkageError) is an Error too. */
    @Test
    fun `a session that fails to build is Error MODEL_LOAD, a LinkageError too (141)`() = runTest(timeout = TEST_TIMEOUT) {
        val mic = FakeMic()
        val engine = engine(mic = { mic }, newSession = { _, _, _, _, _ -> throw UnsatisfiedLinkError("no libsherpa") })

        val events = engine.listen(SessionOptions()).toList()

        assertEquals(SttEvent.Error(SttErrorKind.MODEL_LOAD, "Speech runtime failed to load: no libsherpa"), events.last())
        assertTrue(mic.closed)
    }

    /** #141 (A15): a session that doesn't use the early VAD (the streaming family's) must not get one built. */
    @Test
    fun `an engine whose sessions take no early VAD builds none (141)`() = runTest(timeout = TEST_TIMEOUT) {
        SpeedKnobs.speculativeFinal = true
        engine(mic = selfStoppingMic).listen(SessionOptions()).toList()
        assertEquals("an engine whose sessions take one builds it", 2, vadSilences.size)
        vadSilences.clear()

        engine(mic = selfStoppingMic, usesEarlyVad = false).listen(SessionOptions()).toList()

        assertEquals(listOf(SessionOptions.DEFAULT_MIN_SILENCE_SECONDS), vadSilences)
    }

    /** #169: DeepFilterNet3 replaces the platform noise suppressor, on the engine's mic and on a caller's audio input. */
    @Test
    fun `noise reduction opens the mic without the platform noise suppressor (169)`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(mic = selfStoppingMic)
        engine.listen(SessionOptions()).toList()
        engine.listen(SessionOptions(noiseReduction = true)).toList()
        val inputNs = mutableListOf<Boolean>()
        val input = SessionOptions(noiseReduction = true, audioInput = { _, platformNs -> selfStoppingMic().also { inputNs += platformNs } })
        engine.listen(input).toList()
        engine.listen(input.copy(noiseReduction = false)).toList()

        assertEquals(listOf(true, false), micPlatformNs)
        assertEquals(listOf(false, true), inputNs)
    }

    /** #169: until the model has loaded (or when it won't), a session wanting noise reduction keeps the platform's and runs without DF3. */
    @Test
    fun `noise reduction whose model isn't ready keeps the platform noise suppressor (169)`() = runTest(timeout = TEST_TIMEOUT) {
        val sessionNoiseReduction = mutableListOf<Boolean>()
        val engine = engine(
            mic = selfStoppingMic,
            noiseReductionReady = { false },
            newSession = SherpaSttEngine.NewSession { model, vad, options, openMic, _ ->
                sessionNoiseReduction += options.noiseReduction
                StreamingSession(model, vad, options, openMic)
            },
        )
        engine.listen(SessionOptions(noiseReduction = true)).toList()
        val inputNs = mutableListOf<Boolean>()
        engine.listen(SessionOptions(noiseReduction = true, audioInput = { _, platformNs -> selfStoppingMic().also { inputNs += platformNs } })).toList()

        assertEquals(listOf(true), micPlatformNs)
        assertEquals(listOf(true), inputNs)
        assertEquals(listOf(false, false), sessionNoiseReduction)
    }

    /** #188: a session gets voice isolation only beside DF3, and only once both models have loaded. */
    @Test
    fun `voice isolation needs noise reduction and its model loaded (188)`() = runTest(timeout = TEST_TIMEOUT) {
        // (noise reduction ready, isolation ready, isolation asked) to the session's (noise reduction, isolation)
        val cases = listOf(
            Triple(true, true, true) to (true to true),
            Triple(true, false, true) to (true to false),
            Triple(false, true, true) to (false to false),
            Triple(true, true, false) to (true to false),
        )
        for ((case, want) in cases) {
            val (df3Ready, isoReady, asked) = case
            var got: Pair<Boolean, Boolean>? = null
            val engine = engine(
                mic = selfStoppingMic,
                noiseReductionReady = { df3Ready },
                voiceIsolationReady = { isoReady },
                newSession = SherpaSttEngine.NewSession { model, vad, options, openMic, _ ->
                    got = options.noiseReduction to options.voiceIsolation
                    StreamingSession(model, vad, options, openMic)
                },
            )
            engine.listen(SessionOptions(noiseReduction = true, voiceIsolation = asked)).toList()
            assertEquals("$case", want, got)
        }
    }

    @Test
    fun `a mic that can't open is Error MIC, and no model is loaded`() = runTest(timeout = TEST_TIMEOUT) {
        val loads = AtomicInteger()
        var micWorks = false
        val engine = engine(
            loadTranscriber = { loads.incrementAndGet(); transcriber },
            mic = { if (micWorks) FakeMic(endAfterScript = true) else throw MicCaptureException("Microphone permission not granted") },
        )

        val events = engine.listen(SessionOptions()).toList()

        assertEquals(listOf(SttEvent.Error(SttErrorKind.MIC, "Microphone permission not granted")), events)
        assertEquals(0, loads.get())
        assertFalse(engine.isLoaded)
        // The claim was given back: the next listen runs.
        micWorks = true
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), engine.listen(SessionOptions()).toList())
    }

    /** Hears "hello" in audio holding nearly all of the 1 s of loud hops spoken during the load. */
    private val hearsTheLoad = FakeTranscriber { samples -> if (samples.count { abs(it) > 0.1f } >= 15_000) "hello" else "" }

    @Test
    fun `words spoken while the model loads reach the session, and a stop during the load keeps them (#78)`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val spoken = CountDownLatch(1)
        val mic = FakeMic(List(10) { loudHop }, afterScript = { spoken.countDown() })
        val engine = engine(
            loadTranscriber = {
                loading.countDown()
                finishLoad.await(5, TimeUnit.SECONDS)
                hearsTheLoad
            },
            mic = { mic },
            vad = { FakeVad(speechFromSample = 1) }, // speech from the start until the stop flushes it
        )
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val stop = SessionStop()
        val job = launch { engine.listen(SessionOptions(stop = stop)).collect { events += it } }
        withContext(Dispatchers.IO) {
            assertTrue(loading.await(5, TimeUnit.SECONDS))
            assertTrue(spoken.await(5, TimeUnit.SECONDS))
        }

        stop.stop() // a short phrase, and stop before the model is ready
        runCurrent()
        assertEquals("the model is still loading", listOf(SttEvent.Listening), events.filterNot { it is SttEvent.Level })
        assertTrue("the meter moved during the load", events.count { it is SttEvent.Level } >= 10)
        assertTrue(mic.closed)

        finishLoad.countDown()
        job.join()
        assertEquals(
            listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.SpeechStarted, SttEvent.SpeechEnded, SttEvent.Final("hello", nearSilent = false)),
            events.filterNot { it is SttEvent.Level || it is SttEvent.Partial },
        )
        // One level per hop: the session doesn't repeat the ones sent during the load.
        assertEquals(mic.emitted.get(), events.count { it is SttEvent.Level })
    }

    @Test
    fun `levels flow during the load and after it, once per hop`() = runTest(timeout = TEST_TIMEOUT) {
        val finishLoad = CountDownLatch(1)
        val spoken = CountDownLatch(1)
        val mic = FakeMic(List(5) { loudHop }, afterScript = { spoken.countDown() })
        val engine = engine(loadTranscriber = { finishLoad.await(5, TimeUnit.SECONDS); transcriber }, mic = { mic })
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val ready = CompletableDeferred<Unit>()
        val stop = SessionStop()
        val job = launch {
            engine.listen(SessionOptions(stop = stop)).collect {
                events += it
                if (it == SttEvent.Ready) ready.complete(Unit)
            }
        }
        withContext(Dispatchers.IO) { assertTrue(spoken.await(5, TimeUnit.SECONDS)) }
        runCurrent()
        assertTrue(events.count { it is SttEvent.Level } >= 5)

        finishLoad.countDown()
        ready.await()
        // Live hops (silence every 5 ms) after the backlog.
        val atReady = mic.emitted.get()
        withContext(Dispatchers.IO) { while (mic.emitted.get() < atReady + 20) Thread.sleep(5) }
        stop.stop()
        job.join()

        assertEquals(mic.emitted.get(), events.count { it is SttEvent.Level })
        assertEquals(SttEvent.NoSpeech, events.last())
    }

    /** #283: a native load can't be interrupted, so the mic must not wait for it. */
    @Test
    fun `cancelling during the load closes the mic at once and emits no Error (283)`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val mic = FakeMic()
        val engine = engine(loadTranscriber = {
            loading.countDown()
            finishLoad.await(5, TimeUnit.SECONDS)
            transcriber
        }, mic = { mic })
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val job = launch { engine.listen(SessionOptions()).collect { events += it } }
        try {
            withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }

            job.cancel()
            runCurrent()
            assertTrue("the mic closes while the model still loads", mic.closed)
            assertFalse("the load still runs", job.isCompleted)
        } finally {
            finishLoad.countDown()
        }
        job.join()

        assertEquals(SttEvent.Listening, events.first())
        assertTrue("$events", events.none { it is SttEvent.Error || it == SttEvent.Ready })
    }

    /** #283, after the load: Parakeet's decode has no cancel point either. */
    @Test
    fun `cancelling during a decode closes the mic at once (283)`() = runTest(timeout = TEST_TIMEOUT) {
        val decoding = CountDownLatch(1)
        val finishDecode = CountDownLatch(1)
        val slow = FakeTranscriber { _ ->
            decoding.countDown()
            finishDecode.await(5, TimeUnit.SECONDS)
            "late"
        }
        val mic = FakeMic(List(4) { loudHop })
        val engine = engine(
            loadTranscriber = { slow },
            mic = { mic },
            vad = { FakeVad(speechFromSample = 1, speechUntilSample = 2 * HOP, segmentsAt = listOf(2 * HOP)) },
        )
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val job = launch { engine.listen(SessionOptions(end = EndOfDictation.PAUSE)).collect { events += it } }
        try {
            withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }

            job.cancel()
            runCurrent()
            assertTrue("the mic closes while the decode still runs", mic.closed)
            assertFalse(job.isCompleted)
        } finally {
            finishDecode.countDown()
        }
        job.join()

        assertTrue("$events", events.none { it is SttEvent.Error || it is SttEvent.Final })
    }

    @Test
    fun `a stop before the mic has opened closes it as soon as it opens`() = runTest(timeout = TEST_TIMEOUT) {
        lateinit var mic: FakeMic
        val stop = SessionStop()
        // The stop arrives while the mic is being opened.
        val engine = engine(mic = { stop.stop(); FakeMic(List(3) { loudHop }).also { mic = it } })

        val events = engine.listen(SessionOptions(stop = stop)).toList()

        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), events)
        assertTrue(mic.closed)
    }

    @Test
    fun `warmUp loads the model and decodes half a second of silence once`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine()

        engine.warmUp()
        engine.warmUp()

        assertTrue(engine.isLoaded)
        assertEquals(1, transcriber.calls.size)
        assertEquals(WARM_UP_SAMPLES, transcriber.calls.single().size)
        assertTrue(transcriber.calls.single().all { it == 0f })
    }

    @Test
    fun `load alone decodes nothing, and warmUp after it doesn't either`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine()

        engine.load()
        engine.warmUp()

        assertTrue(engine.isLoaded)
        assertEquals(0, transcriber.calls.size)
    }

    /** A transcriber whose warm-up decode (silence of [WARM_UP_SAMPLES]) signals [started] and holds until [finish]. */
    private fun holdingWarmUp(started: CountDownLatch, finish: CountDownLatch) = FakeTranscriber { samples ->
        if (samples.size == WARM_UP_SAMPLES) {
            started.countDown()
            finish.await(5, TimeUnit.SECONDS)
        }
        ""
    }

    @Test
    fun `a session that starts during the warm-up decode waits for it, then runs`() = runTest(timeout = TEST_TIMEOUT) {
        val decoding = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val warmTranscriber = holdingWarmUp(decoding, finish)
        val engine = engine(loadTranscriber = { warmTranscriber }, mic = selfStoppingMic)
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }

        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val job = launch { engine.listen(SessionOptions()).collect { events += it } }
        runCurrent() // the session claims the engine, opens the mic and suspends on the warm-up
        assertEquals(1, micOpens.get())
        assertEquals(listOf(SttEvent.Listening), events.toList())

        finish.countDown()
        warm.join()
        job.join()
        assertEquals(1, micOpens.get())
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), events.toList())
    }

    @Test
    fun `a session waiting for the load skips the warm-up decode`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val engine = engine(loadTranscriber = {
            loading.countDown()
            finishLoad.await(5, TimeUnit.SECONDS)
            transcriber
        }, mic = selfStoppingMic)
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }
        val job = launch { engine.listen(SessionOptions()).toList() }
        runCurrent() // the session claims the engine and suspends on the load

        finishLoad.countDown()
        warm.join()
        job.join()
        assertEquals(0, transcriber.calls.size)
    }

    @Test
    fun `release during a load drops the new model instead of keeping it`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val loads = AtomicInteger()
        val engine = engine(loadTranscriber = {
            if (loads.incrementAndGet() == 1) {
                loading.countDown()
                finishLoad.await(5, TimeUnit.SECONDS)
            }
            transcriber
        })
        val load = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }

        engine.release() // the manager dropped the engine (another engine was picked)
        finishLoad.countDown()
        load.join()
        assertFalse(engine.isLoaded)
        assertEquals(1, transcriber.releaseCalls)
        assertEquals(0, transcriber.calls.size)

        engine.load()
        assertTrue(engine.isLoaded)
        assertEquals(2, loads.get())
    }

    @Test
    fun `release during the warm-up decode waits for it`() = runTest(timeout = TEST_TIMEOUT) {
        val decoding = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val warmTranscriber = holdingWarmUp(decoding, finish)
        val engine = engine(loadTranscriber = { warmTranscriber })
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }

        engine.release()
        assertEquals(0, warmTranscriber.releaseCalls)
        finish.countDown()
        warm.join()
        assertEquals(1, warmTranscriber.releaseCalls)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `an Error in the warm-up decode leaves the engine loaded and usable`() = runTest(timeout = TEST_TIMEOUT) {
        val failing = FakeTranscriber { samples -> if (samples.size == WARM_UP_SAMPLES) throw OutOfMemoryError("test") else "" }
        val engine = engine(loadTranscriber = { failing }, mic = selfStoppingMic)

        assertTrue(runCatching { engine.warmUp() }.exceptionOrNull() is OutOfMemoryError)
        assertTrue(engine.isLoaded)
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), engine.listen(SessionOptions()).toList())
        engine.release()
        assertEquals(1, failing.releaseCalls)
    }

    @Test
    fun `release while a session waits on the warm-up frees the model after the session`() = runTest(timeout = TEST_TIMEOUT) {
        val decoding = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val warmTranscriber = holdingWarmUp(decoding, finish)
        // The session resumes as the warm-up completes `done`, before `warm` itself ends: a self-stopping
        // session can finish (and rightly free the model) before warm.join() returns. Hold it open past the check.
        val endSession = CountDownLatch(1)
        val engine = engine(loadTranscriber = { warmTranscriber }, mic = {
            FakeMic(afterScript = { endSession.await(5, TimeUnit.SECONDS) }, endAfterScript = true)
        })
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val job = launch { engine.listen(SessionOptions()).collect { events += it } }
        runCurrent()

        engine.release()
        finish.countDown()
        warm.join()
        assertEquals("released under a waiting session", 0, warmTranscriber.releaseCalls)
        assertTrue(engine.isLoaded)
        endSession.countDown()
        job.join()
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), events.toList())
        assertEquals(1, warmTranscriber.releaseCalls)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `a waiting session cancelled with a release pending leaves it to the warm-up`() = runTest(timeout = TEST_TIMEOUT) {
        val decoding = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val warmTranscriber = holdingWarmUp(decoding, finish)
        val mic = FakeMic()
        val engine = engine(loadTranscriber = { warmTranscriber }, mic = { mic })
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(decoding.await(5, TimeUnit.SECONDS)) }
        val job = launch { engine.listen(SessionOptions()).toList() }
        runCurrent()

        engine.release()
        job.cancel()
        job.join()
        assertEquals("released under the warm-up decode", 0, warmTranscriber.releaseCalls)
        finish.countDown()
        warm.join()
        assertEquals(1, warmTranscriber.releaseCalls)
        assertFalse(engine.isLoaded)
        assertTrue("the mic opened before the wait, and closed with the session", mic.closed)
    }

    @Test
    fun `release during a session's load runs the session, then frees the model`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val engine = engine(loadTranscriber = {
            loading.countDown()
            finishLoad.await(5, TimeUnit.SECONDS)
            transcriber
        }, mic = selfStoppingMic)
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val job = launch { engine.listen(SessionOptions()).collect { events += it } }
        withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }

        engine.release()
        finishLoad.countDown()
        job.join()
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), events.toList())
        assertEquals(1, transcriber.releaseCalls)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `a dropped engine's warm-up loads nothing`() = runTest(timeout = TEST_TIMEOUT) {
        // The manager handed the engine to warmUp, then dropped it before the load started.
        val loads = AtomicInteger()
        val engine = engine(loadTranscriber = { loads.incrementAndGet(); transcriber })

        engine.drop()
        engine.warmUp()
        engine.load()
        assertEquals(0, loads.get())
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `a dropped engine still runs a session it was handed, then frees the model`() = runTest(timeout = TEST_TIMEOUT) {
        // The manager handed the engine to listen, then dropped it before the session claimed it.
        val engine = engine(mic = selfStoppingMic)

        engine.drop()
        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), engine.listen(SessionOptions()).toList())
        assertEquals(1, transcriber.releaseCalls)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `drop during a warm-up's load frees the model, and nothing reloads it`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val loads = AtomicInteger()
        val engine = engine(loadTranscriber = {
            loads.incrementAndGet()
            loading.countDown()
            finishLoad.await(5, TimeUnit.SECONDS)
            transcriber
        })
        val warm = launch(Dispatchers.Default) { engine.warmUp() }
        withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }

        engine.drop()
        finishLoad.countDown()
        warm.join()
        engine.warmUp()
        assertEquals(1, loads.get())
        assertEquals(1, transcriber.releaseCalls)
        assertEquals(0, transcriber.calls.size)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `Whisper loads without the warm-up decode`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(descriptor = checkNotNull(SttEngineCatalog.byId("whisper-turbo")))

        engine.warmUp()

        assertTrue(engine.isLoaded)
        assertEquals(0, transcriber.calls.size)
    }

    @Test
    fun `a second concurrent listen is refused as busy and the first keeps running`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine()
        val first = Collections.synchronizedList(mutableListOf<SttEvent>())
        val ready = CompletableDeferred<Unit>()
        val stop = SessionStop()
        val job = launch {
            engine.listen(SessionOptions(stop = stop)).collect {
                first += it
                if (it == SttEvent.Ready) ready.complete(Unit)
            }
        }
        ready.await()

        val second = engine.listen(SessionOptions()).toList()
        stop.stop()
        job.join()

        assertEquals(listOf(SttEvent.Error(SttErrorKind.BUSY, SherpaSttEngine.BUSY_MESSAGE)), second)
        assertEquals(SttEvent.NoSpeech, first.last())
        assertEquals(1, micOpens.get())
    }

    /** #140 (F3): the sheet closed during the load and opened again; the closed one's load can't be interrupted. */
    @Test
    fun `a listen waits for a cancelled session still loading, instead of busy`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val loadGate = CountDownLatch(1)
        val engine = engine(
            loadTranscriber = {
                loading.countDown()
                check(loadGate.await(10, TimeUnit.SECONDS)) { "the load was never let through" }
                transcriber
            },
            mic = selfStoppingMic,
        )
        try {
            val closed = launch(Dispatchers.Default) { engine.listen(SessionOptions()).collect {} }
            withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }
            closed.cancel()

            val reopened = async(Dispatchers.Default) { engine.listen(SessionOptions()).toList() }
            withContext(Dispatchers.IO) { Thread.sleep(100) }
            assertFalse(reopened.isCompleted) // waiting, not answered busy
            loadGate.countDown()

            assertEquals(SttEvent.NoSpeech, reopened.await().last())
            assertEquals(2, micOpens.get())
        } finally {
            loadGate.countDown() // a failure above must not leave the load blocked (the test would never end)
        }
    }

    /**
     * #140: the session waiting for a cancelled claim may resume inline as the claim is released
     * (an Unconfined or Main.immediate collector). Nothing after that may touch its claim: cancelled
     * in turn while still setting up, it must still be waited for, not answered busy.
     */
    @Test
    fun `a waiter that resumes inline keeps its claim`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val loadGate = CountDownLatch(1)
        val vadBuilding = CountDownLatch(1)
        val vadGate = CountDownLatch(1)
        val mics = AtomicInteger()
        val engine = engine(
            loadTranscriber = {
                loading.countDown()
                check(loadGate.await(10, TimeUnit.SECONDS)) { "the load was never let through" }
                transcriber
            },
            mic = { if (mics.incrementAndGet() < 3) FakeMic() else FakeMic(endAfterScript = true) },
            vad = {
                vadBuilding.countDown()
                check(vadGate.await(10, TimeUnit.SECONDS)) { "the VAD was never let through" }
                FakeVad(speechFromSample = Int.MAX_VALUE)
            },
        )
        try {
            val first = launch(Dispatchers.Default) { engine.listen(SessionOptions()).collect {} }
            withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }
            first.cancel()

            // Resumes on the thread that releases the first claim, inside its unclaim().
            val waiter = launch(Dispatchers.Unconfined) { engine.listen(SessionOptions()).collect {} }
            loadGate.countDown()
            withContext(Dispatchers.IO) { assertTrue(vadBuilding.await(5, TimeUnit.SECONDS)) }
            waiter.cancel() // still building its VAD: it holds the engine until that returns

            val next = async(Dispatchers.Default) { engine.listen(SessionOptions()).toList() }
            withContext(Dispatchers.IO) { Thread.sleep(100) }
            assertFalse("answered busy: the waiter's claim was lost", next.isCompleted)
            vadGate.countDown()

            assertEquals(SttEvent.NoSpeech, next.await().last())
            first.join()
            waiter.join()
        } finally {
            // A failure above must not leave a load or VAD build blocked: the test would never end.
            loadGate.countDown()
            vadGate.countDown()
        }
    }

    @Test
    fun `release during a session waits until the session ends`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine()
        val ready = CompletableDeferred<Unit>()
        val stop = SessionStop()
        val job = launch {
            engine.listen(SessionOptions(stop = stop)).collect { if (it == SttEvent.Ready) ready.complete(Unit) }
        }
        ready.await()

        engine.release()
        assertEquals("released under a running session", 0, transcriber.releaseCalls)
        assertTrue(engine.isLoaded)

        stop.stop()
        job.join()
        assertEquals(1, transcriber.releaseCalls)
        assertEquals(1, vads.single().releaseCalls)
        assertFalse(engine.isLoaded)
    }

    @Test
    fun `keep undoes a release deferred by a running session, but not a drop (#90)`() = runTest(timeout = TEST_TIMEOUT) {
        suspend fun sessionWith(between: (SherpaSttEngine<OfflineTranscriber>) -> Unit): SherpaSttEngine<OfflineTranscriber> {
            val engine = engine()
            val ready = CompletableDeferred<Unit>()
            val stop = SessionStop()
            val job = launch { engine.listen(SessionOptions(stop = stop)).collect { if (it == SttEvent.Ready) ready.complete(Unit) } }
            ready.await()
            between(engine)
            stop.stop()
            job.join()
            return engine
        }

        // A surface's hold closed (release deferred), then the model was wanted again.
        assertTrue(sessionWith { it.release(); it.keep() }.isLoaded)
        assertEquals(0, transcriber.releaseCalls)
        // Dropped: done with for good, keep or not.
        assertFalse(sessionWith { it.drop(); it.keep() }.isLoaded)
        assertEquals(1, transcriber.releaseCalls)
    }

    @Test
    fun `the VAD is reused for the same silence and rebuilt when it changes`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(mic = selfStoppingMic)

        engine.listen(SessionOptions(minSilenceSeconds = 0.9f)).toList()
        engine.listen(SessionOptions(minSilenceSeconds = 0.9f)).toList()
        engine.listen(SessionOptions(minSilenceSeconds = 1.2f)).toList()

        assertEquals(listOf(0.9f, 1.2f), vadSilences)
        assertEquals(listOf(1, 0), vads.map { it.releaseCalls })
        assertEquals("each session resets the VAD", listOf(2, 1), vads.map { it.resetCalls })
    }

    @Test
    fun `Smart Turn with a detector proposes at its patience's pause, without one the slider applies`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(mic = selfStoppingMic)

        for (patience in Patience.entries) {
            engine.listen(SessionOptions(end = EndOfDictation.SMART_TURN, minSilenceSeconds = 1.2f, turnDetector = { 0f }, patience = patience)).toList()
        }
        engine.listen(SessionOptions(end = EndOfDictation.SMART_TURN, minSilenceSeconds = 1.2f, patience = Patience.RELAXED)).toList()
        engine.listen(SessionOptions(end = EndOfDictation.END_WORD, minSilenceSeconds = 0.9f)).toList()

        // A VAD is built only when the pause changes: Quick 0.5 s, Normal 1.2 s,
        // Relaxed 1.5 s, then the slider's 1.2 s without a detector, then 0.9 s.
        assertEquals(listOf(0.5f, 1.2f, 1.5f, 1.2f, 0.9f), vadSilences)
    }

    @Test
    fun `Smart Turn's detector loads after the mic has opened, and a failed load means Pause`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(mic = selfStoppingMic)
        val opensAtLoad = Collections.synchronizedList(mutableListOf<Int>())

        engine.listen(SessionOptions(end = EndOfDictation.SMART_TURN, loadTurnDetector = {
            opensAtLoad += micOpens.get()
            TurnDetector { 0f }
        })).toList()
        engine.listen(SessionOptions(end = EndOfDictation.SMART_TURN, minSilenceSeconds = 0.9f, loadTurnDetector = { null })).toList()

        assertEquals(listOf(1), opensAtLoad.toList())
        // Normal's proposal pause with the detector; the slider's 0.9 s without one.
        assertEquals(listOf(Patience.NORMAL.proposeSeconds, 0.9f), vadSilences)
    }

    @Test
    fun `a silence outside the callers' range is clamped`() = runTest(timeout = TEST_TIMEOUT) {
        val engine = engine(mic = selfStoppingMic)

        engine.listen(SessionOptions(minSilenceSeconds = 9f)).toList()
        engine.listen(SessionOptions(minSilenceSeconds = 0.1f)).toList()

        assertEquals(listOf(SessionOptions.MAX_CALLER_SILENCE_SECONDS, SessionOptions.MIN_SILENCE_RANGE_START), vadSilences)
    }

    @Test
    fun `stop while the model loads ends the session once it has read what was kept`() = runTest(timeout = TEST_TIMEOUT) {
        val loading = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val engine = engine(loadTranscriber = {
            loading.countDown()
            finishLoad.await(5, TimeUnit.SECONDS)
            transcriber
        })
        val events = Collections.synchronizedList(mutableListOf<SttEvent>())
        val stop = SessionStop()
        val job = launch { engine.listen(SessionOptions(stop = stop)).collect { events += it } }

        withContext(Dispatchers.IO) { assertTrue(loading.await(5, TimeUnit.SECONDS)) }
        stop.stop()
        finishLoad.countDown()
        job.join()

        assertEquals(listOf(SttEvent.Listening, SttEvent.Ready, SttEvent.NoSpeech), events.filterNot { it is SttEvent.Level })
    }

    @Test
    fun `concurrent loads build the model once`() = runTest(timeout = TEST_TIMEOUT) {
        val loads = AtomicInteger()
        val engine = engine(loadTranscriber = {
            loads.incrementAndGet()
            Thread.sleep(50)
            transcriber
        })

        List(4) { async(Dispatchers.Default) { engine.load() } }.awaitAll()

        assertEquals(1, loads.get())
        assertTrue(engine.isLoaded)
    }

    @Test
    fun `release when idle frees the model and a later listen reloads it`() = runTest(timeout = TEST_TIMEOUT) {
        val loads = AtomicInteger()
        val engine = engine(loadTranscriber = { loads.incrementAndGet(); transcriber }, mic = selfStoppingMic)

        engine.load()
        engine.release()
        assertFalse(engine.isLoaded)
        assertEquals(1, transcriber.releaseCalls)

        engine.listen(SessionOptions()).toList()
        assertEquals(2, loads.get())
        assertTrue(engine.isLoaded)
    }
}
