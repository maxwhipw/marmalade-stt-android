package app.marmalade.stt.speech

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.DataStoreTextProcSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.recognizer.ServiceRequests
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #140: sessions own their stop. The manager runs real [SherpaSttEngine]s
 * over fake models, VADs and mics (no native code), with a load that waits
 * for the test where it says so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SpeechEngineManagerSessionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val sessions = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
    private val canary = SttEngineCatalog.byId(SttEngineCatalog.CANARY_1B_V2)!!
    private val turbo = SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO)!!

    @After
    fun close() {
        loadGate?.countDown() // a failed test must not leave a load blocked
        sessions.cancel()
    }

    private val filesDir by lazy { tmp.newFolder("files") }

    /** [d]'s files as empty stand-ins at the catalog's sizes, recorded as installed. */
    private fun install(d: SttEngineDescriptor) {
        val dir = File(filesDir, "${ModelInstaller.MODELS_DIR}/${d.id}")
        dir.mkdirs()
        for (f in d.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            d.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
    }

    /**
     * The settings file, through a gate the next read in a coroutine named [GATED] waits at after [arm].
     * [readers] names the coroutine of every read.
     */
    private class GatedStore(private val inner: DataStore<Preferences>) : DataStore<Preferences> {
        private val gate = AtomicReference<Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>?>(null)
        val readers = MutableStateFlow<List<String?>>(emptyList())

        /** The next read waits until the returned gate opens; [reached] completes when it gets there. */
        fun arm(reached: CompletableDeferred<Unit>): CompletableDeferred<Unit> =
            CompletableDeferred<Unit>().also { gate.set(it to reached) }

        override val data: Flow<Preferences> = flow {
            val reader = currentCoroutineContext()[CoroutineName]?.name
            readers.update { it + reader }
            val gated = reader == GATED
            if (gated) gate.getAndSet(null)?.let { (open, reached) ->
                reached.complete(Unit)
                open.await()
            }
            emitAll(inner.data)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            inner.updateData(transform)
    }

    private val store by lazy {
        GatedStore(stores.open(File(tmp.root, "s.preferences_pb")))
    }
    private val settings by lazy { SpeechSettings(store) }

    /** Every model the fakes loaded, every mic they opened, per engine id. */
    private val models = CopyOnWriteArrayList<Pair<String, FakeTranscriber>>()
    private val mics = CopyOnWriteArrayList<Pair<String, FakeMic>>()

    /** Every engine built: its id, language hint and budget language. */
    private val built = CopyOnWriteArrayList<Triple<String, String, String>>()

    /** Every engine built: its id and whether Cohere decodes verbatim (#209). */
    private val builtVerbatim = CopyOnWriteArrayList<Pair<String, Boolean>>()

    /** Every engine built: its language hint and the languages it detects among (#247). */
    private val builtAmong = CopyOnWriteArrayList<Pair<String, List<String>>>()

    /** Set: the next loads wait until it counts down. */
    @Volatile
    private var loadGate: CountDownLatch? = null

    private fun releases(id: String = ultra.id) = models.filter { it.first == id }.sumOf { it.second.releaseCalls }
    private fun micsOf(id: String) = mics.filter { it.first == id }.map { it.second }

    private fun manager(): SpeechEngineManager {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30 // no warm hold: a session's end frees the model at once
            override fun probeMs() = error("not measured here")
        }
        // Pause for other apps: Smart Turn would load ONNX Runtime.
        runBlocking { settings.setAppsEnd(EndOfDictation.PAUSE) }
        return SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware).also {
            it.createEngine = { installed, language, detectAmong, budgetLanguage, cohereVerbatim, _, _ ->
                val id = installed.descriptor.id
                built += Triple(id, language, budgetLanguage)
                builtVerbatim += id to cohereVerbatim
                builtAmong += language to detectAmong
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = {
                        loadGate?.let { check(it.await(10, TimeUnit.SECONDS)) { "the load was never let through" } }
                        FakeTranscriber(listOf("")).also { m -> models += id to m }
                    },
                    createVad = { FakeVad(speechFromSample = Int.MAX_VALUE) },
                    openMic = { _, _ -> FakeMic().also { m -> mics += id to m } },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
    }

    /** A session collected in the background, like a surface's. */
    private class Collected(val events: MutableStateFlow<List<SttEvent>>) {
        lateinit var job: Job

        suspend fun awaitEvent(event: SttEvent) {
            events.first { event in it }
        }

        val list get() = events.value
    }

    private fun collect(events: Flow<SttEvent>, name: String = "session"): Collected {
        val c = Collected(MutableStateFlow(emptyList()))
        c.job = sessions.launch(CoroutineName(name)) { events.collect { e -> if (e !is SttEvent.Level) c.events.update { it + e } } }
        return c
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(TEST_TIMEOUT) { body() } }

    private companion object {
        const val GATED = "gated"
    }

    private val busy = SttEvent.Error(SttErrorKind.BUSY, SherpaSttEngine.BUSY_MESSAGE)
    private val preempted = SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE)

    /**
     * F1: the keyboard's next session waits for the aborted one, which is still loading. A Done in that
     * wait must end the new session once its mic opens.
     */
    @Test
    fun `a stop before the session starts, while a cancelled one still loads, ends the new session`() = test {
        install(ultra)
        val m = manager()
        loadGate = CountDownLatch(1)
        val aborted = collect(m.listen(ListenRequest(ListenSurface.KEYBOARD)))
        aborted.awaitEvent(SttEvent.Listening)
        aborted.job.cancel()

        // VoiceInputService.startListening: previous?.join(), then listen.
        val stop = SessionStop()
        val next = collect(flow { aborted.job.join(); emitAll(m.listen(ListenRequest(ListenSurface.KEYBOARD, stop = stop))) })
        stop.stop() // Done, while the panel shows "Loading model…"
        loadGate!!.countDown()

        next.job.join() // on main: its mic stays open for ever
        assertTrue(next.list.toString(), SttEvent.Listening in next.list)
        assertTrue(micsOf(ultra.id).all { it.closed })
    }

    /**
     * #246: the voice keyboard's session through the headset route, as VoiceInputService starts it
     * (its mic as `audioInput`). Every way out reaches the routed mic's close and clears the headset:
     * the keyboard's abort (Cancel, the panel hidden, and onDestroy, which aborts and cancels the
     * service's scope: the same job cancel), one during the model load, and a stop (Done, a mic tap).
     */
    private fun headsetSession(m: SpeechEngineManager, headset: HeadsetMic, stop: SessionStop = SessionStop()) =
        m.listen(
            ListenRequest(
                ListenSurface.KEYBOARD,
                stop = stop,
                audioInput = { _, _ -> headset.around { FakeMic().also { mic -> mics += "headset" to mic } } },
            ),
        )

    private suspend fun awaitCleared(audio: FakeHeadsetAudio) {
        withTimeoutOrNull(1_000) { while (audio.clears == 0) delay(10) }
        assertEquals("the headset given back once", 1, audio.clears)
        assertNull(audio.current)
        assertTrue("the routed mic closed", micsOf("headset").single().closed)
    }

    private fun headsetThere(): Pair<FakeHeadsetAudio, HeadsetMic> {
        val audio = FakeHeadsetAudio().apply { devices = devices + FakeHeadsetAudio.SCO }
        return audio to HeadsetMic(audio).also { it.want(true) }
    }

    @Test
    fun `the keyboard's abort mid-capture gives the headset back`() = test {
        install(ultra)
        val (audio, headset) = headsetThere()
        val session = collect(headsetSession(manager(), headset))
        session.awaitEvent(SttEvent.Ready)
        assertEquals(FakeHeadsetAudio.SCO.id, audio.current)
        session.job.cancel()
        session.job.join()
        awaitCleared(audio)
    }

    @Test
    fun `an abort during the model load (the service destroyed as it starts) gives the headset back`() = test {
        install(ultra)
        val (audio, headset) = headsetThere()
        loadGate = CountDownLatch(1)
        val session = collect(headsetSession(manager(), headset))
        session.awaitEvent(SttEvent.Listening)
        assertEquals(FakeHeadsetAudio.SCO.id, audio.current)
        session.job.cancel()
        awaitCleared(audio) // while the model still loads (#283)
        loadGate!!.countDown()
        session.job.join()
        awaitCleared(audio)
    }

    @Test
    fun `a stop (Done, a mic tap) gives the headset back`() = test {
        install(ultra)
        val (audio, headset) = headsetThere()
        val stop = SessionStop()
        val session = collect(headsetSession(manager(), headset, stop))
        session.awaitEvent(SttEvent.Ready)
        stop.stop()
        session.job.join()
        awaitCleared(audio)
    }

    /** #137: a file's session runs alone, and its cancel frees the model. */
    @Test
    fun `a file is busy during dictation, every session is busy during the file, and its cancel frees the model`() = test {
        install(ultra)
        val m = manager()
        val dictation = collect(m.listen(ListenRequest(ListenSurface.DICTATE)))
        dictation.awaitEvent(SttEvent.Ready)
        val refused = collect(fileSession(m, FakeMic(live = false)))
        refused.job.join()
        assertEquals(listOf(busy), refused.list)
        dictation.job.cancel()
        dictation.job.join()
        withTimeoutOrNull(1_000) { while (releases() == 0) delay(10) }

        val fileMic = FakeMic(live = false) // silence until closed
        val file = collect(fileSession(m, fileMic))
        file.awaitEvent(SttEvent.Ready)
        for (surface in ListenSurface.entries) {
            val other = collect(m.listen(ListenRequest(surface, preemptible = surface == ListenSurface.APPS)))
            other.job.join()
            assertEquals("$surface", listOf(busy), other.list)
        }
        file.job.cancel()
        file.job.join()
        assertTrue("the file's capture closed", fileMic.closed)
        withTimeoutOrNull(1_000) { while (releases() < 2) delay(10) }
        assertEquals("the model went with the cancelled file's session", 2, releases())

        val next = collect(m.listen(ListenRequest(ListenSurface.DICTATE)))
        next.awaitEvent(SttEvent.Ready)
        next.job.cancel()
    }

    private fun fileSession(m: SpeechEngineManager, capture: MicCapture) =
        m.listen(ListenRequest(ListenSurface.DICTATE, audioInput = { _, _ -> capture }, exclusive = true, partials = false))

    /** F2: another app's session (no hold, Keep engine ready off) cancelled once it runs frees the model. */
    @Test
    fun `a cancelled session without a hold frees the model`() = test {
        install(ultra)
        val m = manager()
        val app = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
        app.awaitEvent(SttEvent.Ready)
        app.job.cancel()
        app.job.join()

        withTimeoutOrNull(1_000) { while (releases() == 0) delay(10) }
        assertEquals(1, releases())
    }

    /**
     * #298: a request cancelled while it still reads the settings stopped the warm hold's timer and never
     * reached an engine. The model it found waiting must go on waiting to be freed.
     */
    @Test
    fun `a session cancelled before it takes an engine leaves the warm-held model to be freed`() = test {
        install(ultra)
        settings.setWarmHold(WarmHoldTime.MINUTES_5)
        val m = manager()
        val first = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
        first.awaitEvent(SttEvent.Ready)
        first.job.cancel()
        first.job.join()
        assertTrue(m.isModelLoaded())

        val reached = CompletableDeferred<Unit>()
        val gate = store.arm(reached)
        val second = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)), GATED)
        reached.await()
        second.job.cancel()
        gate.complete(Unit)
        second.job.join()
        assertTrue("still warm", m.isModelLoaded())

        // Off frees a model that is waiting, and only one that is.
        settings.setWarmHold(WarmHoldTime.OFF)
        withTimeoutOrNull(1_000) { while (releases() == 0) delay(10) }
        assertEquals(1, releases())
    }

    /**
     * #298: a file run pre-empts another app's request that is still loading the model, and is cancelled
     * while it waits for it. The app's session leaves the model to the file's, so the file's must free it.
     */
    @Test
    fun `a file cancelled while another app's request gives way frees the model`() = test {
        install(ultra)
        val m = manager()
        loadGate = CountDownLatch(1)
        val app = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
        app.awaitEvent(SttEvent.Listening)
        val file = collect(fileSession(m, FakeMic(live = false)), "file")
        store.readers.first { "file" in it }
        delay(200) // past the settings: it waits for the app's load
        file.job.cancel()
        file.job.join()
        loadGate!!.countDown()

        app.job.join()
        assertEquals(preempted, app.list.last())
        withTimeoutOrNull(1_000) { while (releases() == 0) delay(10) }
        assertEquals(1, releases())
        assertFalse(m.isModelLoaded())
    }

    /** #298: a surface opens on the main thread, where an update deleting files or a model being freed must not hold it up. */
    @Test
    fun `a hold opens while an update swaps files and while a model is freed`() = test {
        install(ultra)
        install(canary)
        val m = manager()
        val open = CountDownLatch(1)
        suspend fun holdsAtOnce(whileWhat: String) {
            val hold = sessions.async { m.hold(preload = false) }
            val opened = withTimeoutOrNull(2_000) { hold.await() }
            assertTrue("a hold opens while $whileWhat", opened != null)
            opened!!.close()
        }
        try {
            val swapping = CompletableDeferred<Unit>()
            val swap = sessions.launch(Dispatchers.IO) {
                m.swapIfIdle(canary.id) { swapping.complete(Unit); check(open.await(10, TimeUnit.SECONDS)) }
            }
            swapping.await()
            holdsAtOnce("another engine's files are swapped")
            open.countDown()
            swap.join()

            val session = collect(m.listen(ListenRequest(ListenSurface.DICTATE)))
            session.awaitEvent(SttEvent.Ready)
            val freeing = CompletableDeferred<Unit>()
            val freed = CountDownLatch(1)
            models.last().second.onRelease = { freeing.complete(Unit); freed.await(10, TimeUnit.SECONDS) }
            session.job.cancel()
            freeing.await()
            try {
                holdsAtOnce("the model is freed")
            } finally {
                freed.countDown()
            }
            session.job.join()
        } finally {
            open.countDown()
        }
    }

    /**
     * #262: a warm hold picked in Settings → Advanced applies on any phone (this one has 4 GB, where
     * Automatic frees at once), and a model already waiting follows a new choice.
     */
    @Test
    fun `a chosen warm hold keeps the model on a small phone, and Off frees the waiting one`() = test {
        install(ultra)
        settings.setWarmHold(WarmHoldTime.MINUTES_5)
        val m = manager()
        val app = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
        app.awaitEvent(SttEvent.Ready)
        app.job.cancel()
        app.job.join()
        delay(300)
        assertEquals("five minutes, not Automatic's none on 4 GB", 0, releases())
        assertTrue(m.isModelLoaded())

        settings.setWarmHold(WarmHoldTime.OFF)
        withTimeoutOrNull(1_000) { while (releases() == 0) delay(10) }
        assertEquals(1, releases())
    }

    /** F3: the sheet closed during the model load and opened again doesn't answer busy. */
    @Test
    fun `a session reopened while the cancelled one still loads waits for it, not busy`() = test {
        install(ultra)
        val m = manager()
        loadGate = CountDownLatch(1)
        val closed = collect(m.listen(ListenRequest(ListenSurface.APPS)))
        closed.awaitEvent(SttEvent.Listening)
        closed.job.cancel()

        val reopened = collect(m.listen(ListenRequest(ListenSurface.APPS)))
        delay(200)
        loadGate!!.countDown()
        reopened.events.first { SttEvent.Ready in it || busy in it }
        assertFalse(reopened.list.toString(), busy in reopened.list)
        reopened.job.cancel()
    }

    /** S3/F8: another app's stop during its language route doesn't end the user's dictation. */
    @Test
    fun `another app's stop before it listens leaves the user's session running`() = test {
        install(ultra)
        val m = manager()
        val user = collect(m.listen(ListenRequest(ListenSurface.KEYBOARD)))
        user.awaitEvent(SttEvent.Ready)

        val requests = ServiceRequests(sessions)
        val routing = CompletableDeferred<Unit>()
        requests.start(null) {
            routing.complete(Unit)
            awaitCancellation() // MarmaladeRecognitionService: routeLanguage on IO
        }
        routing.await()
        requests.stop()
        delay(200)

        assertTrue(user.job.isActive)
        assertFalse(micsOf(ultra.id).single().closed)
        requests.cancel()
        user.job.cancel()
    }

    /**
     * F9: another app's request (routed to another engine) passes the busy check, then the user starts
     * while it reads the settings. The user's session runs and the app's never claims an engine.
     */
    @Test
    fun `another app's request racing the user's start never claims an engine`() = test {
        install(ultra)
        install(canary)
        val m = manager()
        val reached = CompletableDeferred<Unit>()
        val gate = store.arm(reached)
        val app = collect(m.listen(ListenRequest(ListenSurface.APPS, engine = canary, preemptible = true)), GATED)
        reached.await()

        val user = collect(m.listen(ListenRequest(ListenSurface.KEYBOARD)), "user")
        store.readers.first { "user" in it } // it has entered: the app's request was asked to give way
        gate.complete(Unit)
        user.awaitEvent(SttEvent.Ready)
        withTimeoutOrNull(1_000) { app.job.join() }

        assertTrue(micsOf(canary.id).isEmpty()) // on main: the app's session claimed the other engine, its mic open
        assertEquals(preempted, app.list.last())
        user.job.cancel()
    }

    @Test
    fun `a session's stop ends it, and what it heard is still transcribed`() = test {
        install(ultra)
        val m = manager()
        val stop = SessionStop()
        assertFalse(m.isModelLoaded())
        val dictate = collect(m.listen(ListenRequest(ListenSurface.DICTATE, stop = stop)))
        dictate.awaitEvent(SttEvent.Ready)
        assertTrue(m.isModelLoaded())
        stop.stop()
        dictate.job.join()
        assertEquals(SttEvent.NoSpeech, dictate.list.last())
        assertTrue(micsOf(ultra.id).single().closed)
    }

    /**
     * #210: an engine told the phone's language (GigaAM Multilingual, as Cohere's Nano) follows a change of it
     * while the process lives: the next session loads the new language's engine, and nothing after it (a
     * hold's [SpeechEngineManager.engineOrNull], the next session) loads the old one again. Before, the
     * manager's choice was the settings' only, so it took the Russian engine back after each Kazakh session.
     */
    @Test
    fun `a phone-language change reaches GigaAM Multilingual, and no session reloads it after`() = test {
        val ml = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_MULTILINGUAL)!!
        install(ml)
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru-RU"))
            settings.setSelectedEngine(ml.id)
            val m = manager()
            suspend fun dictate() {
                val stop = SessionStop()
                val s = collect(m.listen(ListenRequest(ListenSurface.DICTATE, stop = stop)))
                s.awaitEvent(SttEvent.Ready)
                assertTrue(m.isModelLoaded())
                stop.stop()
                s.job.join()
            }
            dictate()
            Locale.setDefault(Locale.forLanguageTag("kk-KZ")) // Android settings → Languages, app still running
            dictate()
            m.engineOrNull() // the Dictate screen's hold
            dictate()
            assertEquals(listOf(ml.id to "ru", ml.id to "kk"), built.map { it.first to it.second })
        } finally {
            Locale.setDefault(saved)
        }
    }

    /**
     * #127: turbo detects Tamil (no hint since #127), and loads with Tamil's token budget; Hindi it takes as
     * the hint, whose budget is the hint's.
     */
    @Test
    fun `turbo on auto-detect loads with the spoken language's budget`() = test {
        install(turbo)
        val m = manager()
        for (language in listOf("ta-IN", "hi-IN")) {
            val s = collect(m.listen(ListenRequest(ListenSurface.APPS, language = language, engine = turbo, preemptible = true)))
            s.awaitEvent(SttEvent.Ready)
            s.job.cancel()
            s.job.join()
        }
        assertEquals(listOf(Triple(turbo.id, "", "ta"), Triple(turbo.id, "hi", "")), built)
    }

    /**
     * #209: turning Remove filler words off reloads a Cohere engine to decode verbatim, and back on to clean;
     * other engines aren't reloaded for it.
     */
    @Test
    fun `the filler switch reloads Cohere in its mode and no other engine`() = test {
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        install(nano)
        install(ultra)
        val m = manager()
        val textProc = DataStoreTextProcSettings(store, settings)
        // The user's own engine (no request language: a routed one is put back after), in Robolectric's en-US.
        suspend fun listenOnce() {
            val s = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
            s.awaitEvent(SttEvent.Ready)
            s.job.cancel()
            s.job.join()
        }
        for (engine in listOf(nano, ultra)) {
            settings.setSelectedEngine(engine.id)
            listenOnce()
            textProc.setRemoveFillers(false)
            listenOnce()
            textProc.setRemoveFillers(true)
            listenOnce()
        }
        assertEquals(
            listOf(nano.id to false, nano.id to true, nano.id to false, ultra.id to false),
            builtVerbatim,
        )
    }

    /**
     * #247: a language added to or taken off "Languages you speak" reloads the engine held to them; the list's
     * order doesn't.
     */
    @Test
    fun `the user's languages reload an engine that detects among them`() = test {
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        install(nano)
        settings.setSelectedEngine(nano.id)
        val m = manager()
        for (languages in listOf(listOf("pl-PL"), listOf("pl-PL", "en-US"), listOf("en-US", "pl-PL"), listOf("en-US", "pl-PL", "de-DE"))) {
            settings.setAutoLanguages(languages)
            val s = collect(m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)))
            s.awaitEvent(SttEvent.Ready)
            s.job.cancel()
            s.job.join()
        }
        assertEquals(listOf("pl" to emptyList(), "" to listOf("en", "pl"), "" to listOf("de", "en", "pl")), builtAmong)
    }

    /** A8: a failure that isn't the engine's own ends the session with one error, never an exception. */
    @Test
    fun `a failure outside the engine becomes one recognition error`() = test {
        install(ultra)
        val m = manager()
        m.createEngine = { _, _, _, _, _, _, _ -> error("no engine today") }
        val events = mutableListOf<SttEvent>()
        m.listen(ListenRequest(ListenSurface.APPS, preemptible = true)).collect { events += it }
        assertEquals(listOf(SttEvent.Error(SttErrorKind.RECOGNITION, "no engine today")), events)
    }
}
