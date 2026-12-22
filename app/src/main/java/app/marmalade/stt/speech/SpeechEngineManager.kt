package app.marmalade.stt.speech

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Process
import android.util.Log
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.install.InstalledModel
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The one place listening surfaces get a speech engine from: the Dictate
 * screen, the voice IME, the RecognitionService and an audio file's
 * transcription (#137).
 *
 * The active engine is the user's pick on the Engines tab
 * ([SpeechPrefs.activeEngine]: the default unless they chose another, and
 * never a developer engine while those are hidden) with its language hint.
 * The manager builds that engine once its model is installed, keeps it while
 * the choice stays the same, and honours "Keep engine ready". While a
 * listening surface is on screen it [hold]s the model, which then stays
 * loaded between that surface's sessions (#78). A different choice drops the
 * old engine ([SttEngine.drop]: freed after its session, if one runs, and
 * never loaded again by a caller that still holds it). The installer calls
 * [release] before it deletes or replaces an engine's files.
 */
@Singleton
class SpeechEngineManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val installer: ModelInstaller,
    private val settings: SpeechSettings,
    private val smartTurn: SmartTurnModel,
    private val hardware: PhoneHardware,
) {
    /**
     * Which engine runs, with which language hint, the languages it detects
     * among ([SpeechPrefs.detectAmongFor], #247), Whisper's budget language on
     * auto-detect ([SpeechPrefs.budgetLanguageFor], #127), Cohere Transcribe 2's
     * verbatim mode ([SpeechPrefs.cohereVerbatimFor], #209) and Settings →
     * Developer tuning (#31). The tuning it loads with also depends on the files
     * installed ([tuningFor]), which a change replaces only through the
     * installer, which releases the engine first.
     */
    private data class Choice(
        val descriptor: SttEngineDescriptor,
        val language: String,
        val detectAmong: List<String>,
        val budgetLanguage: String,
        val cohereVerbatim: Boolean,
        val tuningOverride: OrtTuning?,
    )

    /** The phone's RAM, which decides whether an engine runs without ONNX Runtime's arena (#47). */
    private val totalMemBytes: Long? by lazy {
        runCatching { hardware.totalMemBytes() }.onFailure { Log.w(TAG, "Couldn't read the phone's RAM", it) }.getOrNull()
    }

    private fun SpeechPrefs.choice() = Choice(
        activeEngine, languageFor(activeEngine), detectAmongFor(activeEngine), budgetLanguageFor(activeEngine),
        cohereVerbatimFor(activeEngine), ortTuningOverride,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Kept current from DataStore for the synchronous callers (isReady,
    // engineOrNull). The first value is read once, blocking, when the manager
    // is created (a small preferences file) so those callers never answer for
    // the wrong engine at startup. An unreadable file reads as the defaults
    // (SpeechSettings.prefs).
    private val prefs: StateFlow<SpeechPrefs> = settings.prefs
        .stateIn(scope, SharingStarted.Eagerly, runBlocking { settings.current() })

    /**
     * The choice now, worked out at each call rather than kept: the language hint and Whisper's budget
     * language can come from the phone's language ([SpeechPrefs.languageFor], e.g. GigaAM Multilingual),
     * and a change of that in Android's settings while the process lives changes no setting (#210).
     */
    private fun wanted(): Choice = prefs.value.choice()

    /** The engine that runs now. Updates when the user picks another or hides developer engines. */
    val activeEngine: StateFlow<SttEngineDescriptor> = prefs
        .map { it.activeEngine }
        .stateIn(scope, SharingStarted.Eagerly, prefs.value.activeEngine)

    // Written under the manager's lock; volatile for isModelLoaded and the holds.
    @Volatile
    private var engine: SttEngine? = null

    @Volatile
    private var engineChoice: Choice? = null

    /** Dropped engines that may still be loading or finishing a session (#119, [swapIfIdle]). */
    private val retired = mutableListOf<SttEngine>()

    /**
     * Engines handed to a session ([takeForSession]) that hasn't ended: busy
     * for [swapIfIdle] before the engine claims the session itself, e.g.
     * while the user's session waits for another app's to give way (#119).
     */
    private val inSession = mutableListOf<SttEngine>()

    /** Engines whose installed files are read outside the manager ([holdFiles]), one entry per hold. */
    private val filesHeld = mutableListOf<String>()

    /**
     * [engineId]'s installed files stay as they are until the returned hold is closed: [swapIfIdle] answers busy.
     * For the A/B benchmark, which loads engines the manager doesn't know of (#302); taken before the files are
     * looked up.
     */
    @Synchronized
    fun holdFiles(engineId: String): AutoCloseable {
        filesHeld += engineId
        val open = AtomicBoolean(true)
        return AutoCloseable { if (open.compareAndSet(true, false)) synchronized(this) { filesHeld -= engineId } }
    }

    /** [engineFor] for a session, which must call [sessionDone] with it when it ends or gives up. */
    @Synchronized
    private fun takeForSession(wanted: Choice): SttEngine? = engineFor(wanted)?.also { inSession += it }

    @Synchronized
    private fun sessionDone(e: SttEngine) {
        inSession.remove(e)
    }

    /** Tests: the active engine taken as [listen] takes it ([takeForSession]), and given back. */
    internal fun takeActiveForSession(): SttEngine? = takeForSession(wanted())

    internal fun endSession(e: SttEngine) = sessionDone(e)

    /** Caller holds the manager's lock. [SttEngine.drop] it, and keep it in [retired] while it may still read its files. */
    private fun retire(e: SttEngine) {
        e.drop()
        retired.removeAll { !it.busy }
        if (e.busy) retired += e
    }

    /** The active engine, or null when its model isn't installed. */
    fun engineOrNull(): SttEngine? = engineFor(wanted())

    /**
     * Whether the active engine's model is loaded now. For the main thread
     * (a surface's first phase): unlike [engineOrNull] it builds, probes and
     * frees nothing, and never waits for the manager's lock.
     */
    fun isModelLoaded(): Boolean {
        val e = engine ?: return false
        return engineChoice == wanted() && e.isLoaded
    }

    private val holds = EngineHolds(
        scope = scope,
        keepLoaded = { settings.current().keepModelLoaded },
        activeEngine = ::engineOrNull,
        // Without the manager's lock: hold() is called on the main thread (#298), and a swap deletes files under it.
        builtEngine = { engine },
        lingerMs = { WarmHold.lingerMs(prefs.value.warmHold, totalMemBytes) },
    )

    init {
        // The warm hold (#91): another engine, language or tuning picked frees the old model now, not when
        // the hold runs out or the next session asks; so does a new phone language (#210). Memory pressure
        // frees a warm-held one.
        scope.launch { prefs.collect { dropIfStale(it.choice()) } }
        // A new warm hold time (Settings → Advanced, #262) applies to a model already waiting.
        scope.launch { prefs.map { it.warmHold }.distinctUntilChanged().drop(1).collect { holds.lingerChanged() } }
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = holds.trimMemory(level)
            override fun onConfigurationChanged(newConfig: Configuration) {
                scope.launch { dropIfStale(wanted()) } // off the main thread: the lock may be held by a build
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = holds.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        })
    }

    @Synchronized
    private fun dropIfStale(wanted: Choice) {
        val cached = engine ?: return
        if (engineChoice == wanted) return
        Log.i(TAG, "${cached.descriptor.id} is no longer the choice: freeing it")
        retire(cached)
        engine = null
        engineChoice = null
    }

    /**
     * Keep the active engine's model loaded between sessions while the
     * returned hold is open (#78): a listening surface takes one while it is
     * on screen and closes it when it goes away. Closing the last hold frees
     * the model, after the running session if any, unless "Keep engine
     * ready" is on. Holds nest; a hold follows engine changes (the new
     * engine is kept instead).
     *
     * @param preload also load the active engine now and warm it up, if it
     *   is installed, whatever "Keep engine ready" says (the Dictate screen,
     *   whose user is about to dictate).
     */
    fun hold(preload: Boolean): EngineHold = holds.hold(preload)

    @Synchronized
    private fun engineFor(wanted: Choice): SttEngine? {
        val cached = engine
        if (cached != null && engineChoice != wanted) {
            // Another engine, language or tuning now: drop this one (freed once its session ends).
            retire(cached)
            engine = null
            engineChoice = null
        }
        val installed = installer.installedModel(wanted.descriptor.id)
        if (installed == null) {
            // Files gone (removed, or never installed): drop a stale engine.
            engine?.let(::retire)
            engine = null
            engineChoice = null
            return null
        }
        engine?.let { cached ->
            if (cached.descriptor.files == installed.descriptor.files) return cached
            // Other files on disk than it loaded (#119: an update swapped them in): load those.
            retire(cached)
            engine = null
            engineChoice = null
        }
        val wantedTuning = tuningFor(wanted.tuningOverride, installed, totalMemBytes)
        if (wantedTuning.arena == false) Log.i(TAG, "${wanted.descriptor.id} runs without ONNX Runtime's memory arena on this phone")
        // #91: debug builds' speed-audit knobs (off in release: nothing sets them).
        val threads = SpeedKnobs.threads ?: RecognizerThreads.count
        val tuning = SpeedKnobs.tuningId?.let { OrtTuning.parse(it) } ?: wantedTuning
        return createEngine(
            installed, wanted.language, wanted.detectAmong, wanted.budgetLanguage, wanted.cohereVerbatim, threads, tuning,
        ).also {
            engine = it
            engineChoice = wanted
        }
    }

    /** Builds an engine on installed files. Tests: fakes. */
    internal var createEngine:
        (
            installed: InstalledModel, language: String, detectAmong: List<String>, budgetLanguage: String,
            cohereVerbatim: Boolean, numThreads: Int, tuning: OrtTuning,
        ) -> SttEngine =
        { installed, language, detectAmong, budgetLanguage, cohereVerbatim, numThreads, tuning ->
            SttEngines.create(
                installed, context.assets, language, numThreads = numThreads, tuning = tuning, budgetLanguage = budgetLanguage,
                cohereVerbatim = cohereVerbatim, detectAmong = detectAmong,
            )
        }

    /** True when the active engine's model is installed. */
    fun isReady(): Boolean = installer.installedModel(prefs.value.activeEngine.id) != null

    /**
     * Load the model ahead of the first session, if it is installed and the
     * user keeps it loaded or a surface [hold]s it (otherwise the first
     * session loads it instead), and decode a moment of silence with it so
     * the first session's decodes are warm ([SttEngine.warmUp], #31). The
     * bundled Smart Turn model (8.7 MB, always kept) is loaded too when a
     * surface uses it, and noise reduction's starts loading when sessions use
     * it (until it has, they keep the platform's: [NoiseReduction.ready]), as
     * does voice isolation's ([VoiceIsolation.ready]); an enrolled voice is read
     * here, off the listen path ([VoiceEnrolment.prefetch]).
     */
    suspend fun warmUp() {
        val prefs = settings.current()
        if (prefs.usesSmartTurn) smartTurn.detectorOrNull()
        if (prefs.noiseReduction) NoiseReduction.ready()
        if (prefs.voiceIsolation) {
            VoiceIsolation.ready()
            VoiceEnrolment.prefetch()
        }
        if (!prefs.keepModelLoaded) return holds.preload()
        val e = engineFor(prefs.choice()) ?: return
        runCatching { e.warmUp() }.onFailure { Log.w(TAG, "Warm-up failed", it) }
    }

    private val _tooSlow = MutableSharedFlow<SttEngineDescriptor>(extraBufferCapacity = 4)

    /**
     * Engines that reported [SttEvent.TooSlow] or [SttEvent.TooFarBehind] in a session: they can't keep
     * up with the mic on this device (#30). [SpeedCalibrator.watch] keeps them
     * as speed-budget evidence (#27). Nothing is replayed.
     */
    val tooSlow: SharedFlow<SttEngineDescriptor> = _tooSlow.asSharedFlow()

    /** Lets the user's own sessions take the engine from another app's (#90); keeps enrolment and sessions apart (#192). */
    private val arbiter = SessionArbiter()

    /**
     * Voice enrolment's recording ([VoiceEnrolment.recordAndStore]) under this manager's [SessionArbiter] (ship gate
     * G3): [VoiceEnrolment.Result.Busy] while a session has the mic, and sessions are turned away busy while it
     * records. Every enrolment screen goes through here.
     */
    internal suspend fun recordVoice(onProgress: (levelDb: Float, seconds: Float) -> Unit = { _, _ -> }): VoiceEnrolment.Result =
        VoiceEnrolment.recordAndStore(arbiter, onProgress = onProgress)

    /**
     * Listen as [request] asks, with the user's current settings; stop
     * through its [ListenRequest.stop]. Emits a single [SttEvent.Error] of
     * kind [SttErrorKind.MODEL] when no model is installed, and one of kind
     * [SttErrorKind.RECOGNITION] for any other failure that isn't the
     * engine's own (A8: no surface crashes on one). With "Keep engine ready"
     * off, the model is freed when the session ends, unless a surface
     * [hold]s it.
     */
    fun listen(request: ListenRequest): Flow<SttEvent> = flow {
        // The reverse never happens: before anything else (the engine choice), another app's request gives
        // way to the user's own session.
        val slot = arbiter.enter(request.preemptible, request.exclusive)
        if (slot == null) {
            emit(SttEvent.Error(SttErrorKind.BUSY, SherpaSttEngine.BUSY_MESSAGE))
            return@flow
        }
        try {
            listenAs(request, slot)
        } finally {
            arbiter.leave(slot)
        }
    }.catch { e ->
        if (e is CancellationException) throw e
        Log.e(TAG, "Listening failed", e)
        emit(SttEvent.Error(SttErrorKind.RECOGNITION, e.message ?: "Listening failed"))
    }

    /**
     * [listen]'s session. [EngineHolds.sessionStarting] stopped the timer that frees a warm-held model, so every
     * way out from there on tells [holds] that the session ended, also one before it took or claimed an engine
     * (#298: the model stayed in memory with nothing left to free it).
     */
    private suspend fun FlowCollector<SttEvent>.listenAs(request: ListenRequest, slot: SessionArbiter.Slot) {
        val session = TakenEngine()
        holds.sessionStarting()
        try {
            listenTaking(session, request, slot)
        } finally {
            // Not when pre-empted: the user's own session takes the engine (and its loaded model) next, and frees it.
            // Also when the collector was cancelled (#140): keepLoaded() reads the settings, which a cancelled
            // coroutine can't, and the model would never be freed.
            if (!slot.preempted) withContext(NonCancellable) {
                (session.engine ?: engine)?.let { holds.sessionEnded(it) }
                if (session.routed) holds.routedSessionEnded()
            }
        }
    }

    /** What a session took ([takeForSession]); [routed]: another engine, language hint or budget language than the user's. */
    private class TakenEngine(var engine: SttEngine? = null, var routed: Boolean = false)

    private suspend fun FlowCollector<SttEvent>.listenTaking(session: TakenEngine, request: ListenRequest, slot: SessionArbiter.Slot) {
        val stored = settings.current()
        val prefs = stored
            .let { if (request.language != null) it.forRequestLanguage(request.language) else it }
            .let { if (request.engine != null) it.copy(selectedEngineId = request.engine.id) else it }
        if (slot.preempted) {
            // The user's own session started meanwhile: don't build (or drop the user's engine for) a routed one.
            emit(SttEvent.Error(SttErrorKind.BUSY, SessionArbiter.PREEMPTED_MESSAGE))
            return
        }
        val e = takeForSession(prefs.choice())
        if (e == null) {
            emit(SttEvent.Error(SttErrorKind.MODEL, "No speech model is installed."))
            return
        }
        session.engine = e
        // The active engine is put back after a routed session (EngineHolds).
        session.routed = prefs.choice() != stored.choice()
        try {
            listenWith(e, request, slot, prefs)
        } finally {
            sessionDone(e)
        }
    }

    private suspend fun FlowCollector<SttEvent>.listenWith(
        e: SttEngine,
        request: ListenRequest,
        slot: SessionArbiter.Slot,
        prefs: SpeechPrefs,
    ) {
        if (!request.preemptible) {
            // The user's own session: another app's gives way, and a release deferred behind it
            // (a surface's hold closed meanwhile) mustn't unload the model this session is about to use.
            e.keep()
            arbiter.makeRoom(preemptible = false)
        }
        // The process's age tells a cold start (the keyboard's process just launched) from a warm one.
        val processAge = request.requestedAt - Process.getStartElapsedRealtime()
        val options = prefs.sessionOptions(request.surface, shortCommand = request.shortCommand).let {
            if (request.pauseSeconds != null) it.copy(end = EndOfDictation.PAUSE, minSilenceSeconds = request.pauseSeconds) else it
        }
        // The end of speech too: recognizer-probe's check.sh reads it (#120).
        val timing = ListenTiming(
            "${request.surface.name.lowercase()} ${e.descriptor.id} loaded=${e.isLoaded} process=${processAge}ms end=${options.end}",
            request.requestedAt,
        )
        // Smart Turn's model loads once the engine has opened the mic (#78): its first load mustn't delay it.
        val smartTurnDetector = if (options.end == EndOfDictation.SMART_TURN) ::smartTurnDetector else null
        // The session's stop reaches this session's mic once the engine has opened it (a stop from before
        // is repeated then), and never another session's (#140).
        val engineOptions = options.copy(
            loadTurnDetector = smartTurnDetector,
            audioInput = request.audioInput,
            stop = request.stop,
            isPhantom = request.isPhantom,
            partials = request.partials,
        )
        emitAll(
            arbiter.session(slot, e.listen(engineOptions))
                .onEach {
                    timing.on(it)
                    if (it == SttEvent.TooSlow || it == SttEvent.TooFarBehind) _tooSlow.tryEmit(e.descriptor)
                }
                .onCompletion { timing.log() },
        )
    }

    /** Logged once per process: Smart Turn is on but its model isn't there. */
    @Volatile
    private var smartTurnMissingLogged = false

    /** Smart Turn's detector, loaded on first use (blocking); null (the session then runs as Pause) if it failed to load. */
    private fun smartTurnDetector() =
        smartTurn.detectorOrNull().also {
            if (it == null && !smartTurnMissingLogged) {
                smartTurnMissingLogged = true
                Log.i(TAG, "Smart Turn model not available: Smart Turn sessions behave as Pause")
            }
        }

    /** Free the loaded model now if no session is running; otherwise when it ends. */
    @Synchronized
    fun releaseModel() {
        engine?.let(::retire)
        engine = null
        engineChoice = null
    }

    /**
     * [release] [engineId]'s engine, then run [swap] (#119: an update deletes
     * the old files and renames the new ones in) under the manager's lock, so
     * no engine is built on the old paths meanwhile; unless an engine of
     * [engineId] is loading, warming up or in a session, the current one or
     * one dropped earlier ([retired]), or handed to a session that hasn't
     * claimed it yet ([inSession]), or its files are held ([holdFiles]):
     * then false, nothing done.
     */
    @Synchronized
    fun swapIfIdle(engineId: String, swap: () -> Unit): Boolean {
        // A voice-cleanup model (#192) is no engine: it waits only for its own load.
        CleanupPack.swapIfNotLoading(engineId, swap)?.let { return it }
        retired.removeAll { !it.busy }
        if ((listOfNotNull(engine) + retired).any { it.descriptor.id == engineId && it.busy }) return false
        if (inSession.any { it.descriptor.id == engineId }) return false
        if (engineId in filesHeld) return false
        release(engineId)
        swap()
        return true
    }

    /** Free [engineId]'s native memory before its files change. */
    @Synchronized
    fun release(engineId: String) {
        val e = engine ?: return
        if (e.descriptor.id != engineId) return
        retire(e)
        engine = null
        engineChoice = null
    }

    companion object {
        private const val TAG = "SpeechEngineManager"

        /**
         * The ONNX Runtime tuning [model] loads with on a phone with
         * [totalMemBytes]: Settings → Developer's [override] (#31), else the
         * installed files' own ([SttEngineDescriptor.ortTuning], #119),
         * without the arena where they fit the phone only that way (#47,
         * [OrtTuning.forPhone]; previous files by their own memory,
         * [SpeedBudget.PREVIOUS_REFERENCE]), as the recommender counted it.
         * Dictation and the A/B benchmark both load with it, with the live RAM.
         */
        internal fun tuningFor(override: OrtTuning?, model: InstalledModel, totalMemBytes: Long?): OrtTuning {
            val reference = if (model.previousFormat) SpeedBudget.REFERENCE + SpeedBudget.PREVIOUS_REFERENCE else SpeedBudget.REFERENCE
            return (override ?: model.descriptor.ortTuning).forPhone(model.descriptor.id, totalMemBytes, reference)
        }
    }
}
