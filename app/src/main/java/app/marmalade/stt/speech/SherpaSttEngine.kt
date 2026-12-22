package app.marmalade.stt.speech

/*
 * Data flow:
 *   listen(options)
 *     -> claim the engine (one session at a time; a second listen gets
 *        Error(BUSY) and opens no mic, unless the first was cancelled and is
 *        only finishing its load: then it waits for it)
 *     -> open the mic before anything slow (#78); failure -> Error(MIC), end
 *        -> Listening; EarlyMic.record() keeps the hops in memory and sends
 *           their Level while the model loads
 *        -> SessionOptions.withTurnDetector() alongside (Smart Turn's first load)
 *     -> wait for a warm-up decode in progress
 *     -> load(): the model's files from modelDir -> a sherpa-onnx recognizer
 *        (kept in memory until release()); which one depends on the family,
 *        see SttEngines.create
 *        failure -> mic closed, Error(MODEL), end
 *     -> Silero VAD from the bundled asset, rebuilt only when its minimum
 *        silence changes (the slider, or Smart Turn's proposal pause from
 *        its Patience: SessionOptions.vadMinSilenceSeconds)
 *     -> newSession(model, vad, options, the EarlyMic).run(): Ready, then the
 *        kept hops, then live ones
 *        offline families: StreamingSession (VAD segments -> re-decode)
 *        streaming family: OnlineSession (model decodes as audio arrives)
 *     the session's SessionOptions.stop, at any point: the mic closes (at once
 *        if it came before the mic opened); the session still reads what was
 *        kept, then flushes
 *     -> session ends: mic closed, unclaim; run a release() that arrived
 *        meanwhile, or free the model of a dropped engine
 */

import android.util.Log
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.SttEngineDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Every engine (ARCHITECTURE.md D4): one model [M] plus the bundled Silero
 * VAD, run by the [ListeningSession] its family needs. The model is a
 * sherpa-onnx one, except Granite's, which runs on ONNX Runtime's Java API
 * ([GraniteOfflineTranscriber]). Build one with [SttEngines.create].
 *
 * Concurrency, beyond the [SttEngine] contract:
 * - **One session at a time.** A [listen] collected while another session
 *   runs emits [SttEvent.Error] ([SttErrorKind.BUSY], [BUSY_MESSAGE])
 *   and ends; the running session is not disturbed. Cancel the first
 *   collector before starting another: a session whose collector was
 *   cancelled keeps the engine until its model load returns (a native load
 *   can't be interrupted), and a [listen] then waits for it instead of
 *   answering busy (#140: the sheet closed and opened again mid-load).
 * - The mic opens before the model loads ([SttEvent.Listening], then
 *   [SttEvent.Ready] once the session runs); its audio waits in memory
 *   ([EarlyMic]). The session's stop ([SessionOptions.stop], #140) closes
 *   the mic at once, even during the load: the session still transcribes
 *   everything captured until then. One that came before the mic opened
 *   closes it as soon as it opens.
 * - [release] during a session is deferred until the session ends; until
 *   then [isLoaded] stays true. A [release] racing a plain [load] outside a
 *   session: whichever finishes last wins (nothing leaks either way).
 * - [drop] is [release] for good: no model is kept after it except for a
 *   session's lifetime, so a load that started before the drop, or a
 *   [warmUp] that comes after it, leaves nothing loaded.
 *
 * @param loadModel blocking native load of the model (seconds).
 * @param createVad Silero VAD for a minimum-silence setting.
 * @param openMic mic factory, called as a listen starts (before the model
 *   loads); tests pass a fake.
 * @param newSession the session type for this family.
 * @param usesEarlyVad whether [newSession]'s sessions run the early VAD
 *   (#91, [SpeedKnobs.earlyVadFor]); without it none is built (#141: the
 *   streaming family's sessions take none).
 * @param noiseReductionReady whether a session that asks for noise reduction
 *   gets it ([NoiseReduction.ready]: a model that has loaded); asked as the
 *   listen starts, never waited for.
 * @param voiceIsolationReady the same for voice isolation ([VoiceIsolation.ready]),
 *   asked only when the session gets noise reduction.
 */
class SherpaSttEngine<M : LoadedModel> internal constructor(
    override val descriptor: SttEngineDescriptor,
    private val loadModel: () -> M,
    private val createVad: (minSilenceSeconds: Float) -> SpeechVad,
    private val openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture,
    private val newSession: NewSession<M>,
    internal val usesEarlyVad: Boolean = true,
    private val noiseReductionReady: () -> Boolean = NoiseReduction::ready,
    private val voiceIsolationReady: () -> Boolean = VoiceIsolation::ready,
) : SttEngine {

    /** Builds the session for one listen: (model, vad, options, mic factory). */
    internal fun interface NewSession<M> {
        fun create(
            model: M,
            vad: SpeechVad,
            options: SessionOptions,
            openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture,
            earlyVad: SpeechVad?,
        ): ListeningSession
    }

    companion object {
        const val BUSY_MESSAGE = "busy: another listening session is running"
        private const val TAG = "SherpaSttEngine"
    }

    /**
     * Serialises native loads (the recognizer and the VAD). A session waits
     * on it only after its mic is open, and needs the model before it can
     * start anyway, so the VAD sharing it (behind a warm-up's load) costs
     * nothing extra.
     */
    private val loadMutex = Mutex()

    /** Guards the fields below. */
    private val lock = Any()

    @Volatile
    private var model: M? = null
    private var vad: SpeechVad? = null
    private var vadMinSilence = Float.NaN
    private var earlyVad: SpeechVad? = null // #91 SpeedKnobs.earlyVadFor
    private var earlyVadMinSilence = Float.NaN
    private var sessionActive = false

    /** The session holding the claim: its coroutine, and the claim's release. */
    private class Claim(val session: Job) {
        val released = CompletableDeferred<Unit>()
    }

    private var claim: Claim? = null

    /** Volatile for [keep], which clears it without [lock]. */
    @Volatile
    private var releasePending = false

    /** Bumped by every release, so a load that a release overtook drops its model instead of publishing it. */
    private var generation = 0

    /** Set while [warmUp]'s silence decode runs; a session waits for it before decoding. */
    private var warmingUp: CompletableDeferred<Unit>? = null

    /** [drop] was called: a model is kept only while a session holds the claim. */
    private var dropped = false

    /** Nothing may keep a model now: dropped, and no session to serve. Caller holds [lock]. */
    private val unwanted: Boolean get() = dropped && !sessionActive

    override val isLoaded: Boolean get() = model != null

    override val busy: Boolean get() = synchronized(lock) { sessionActive || warmingUp != null } || loadMutex.isLocked

    override suspend fun load() {
        loadModelIfNeeded()
    }

    /**
     * Loads, publishes the model, then decodes 0.5 s of silence with it,
     * outside [loadMutex]: a session that wants the model never waits for the
     * warm-up to start. The decode is skipped when a session has claimed the
     * engine meanwhile (it was waiting for this load), and a session that
     * starts during it waits only for that one decode before its own, so the
     * two never decode on the recognizer at once. [release] is deferred
     * until it ends.
     *
     * Not for Whisper: its 30 s window makes the silence decode cost as much
     * as a real one, and the Pixel 8a showed no first-dictation gain (#31,
     * docs/benchmarks/2026-10-pixel8a-ort.md).
     */
    override suspend fun warmUp() {
        if (!loadModelIfNeeded() || descriptor.family == EngineFamily.WHISPER) return
        val (warm, done) = synchronized(lock) {
            val current = model
            if (sessionActive || warmingUp != null || current == null) return
            current to CompletableDeferred<Unit>().also { warmingUp = it }
        }
        val startedAt = System.nanoTime()
        try {
            withContext(Dispatchers.Default) { warmUpDecode(warm) }
            Log.i(TAG, "Warm-up decode of ${descriptor.id}: ${(System.nanoTime() - startedAt) / 1_000_000} ms")
        } finally {
            synchronized(lock) {
                warmingUp = null
                if ((releasePending || dropped) && !sessionActive) {
                    releasePending = false
                    releaseNow()
                }
            }
            done.complete(Unit)
        }
    }

    /**
     * Loads the model unless it is loaded; true when this call published it.
     * Loads nothing for a dropped engine outside a session. A [release] or
     * [drop] while it loads (e.g. the user picked another engine meanwhile)
     * frees the new model instead, unless a session holds the claim.
     */
    private suspend fun loadModelIfNeeded(): Boolean {
        if (model != null || synchronized(lock) { unwanted }) return false
        return withContext(Dispatchers.Default) {
            loadMutex.withLock {
                val startGeneration = synchronized(lock) {
                    if (model != null || unwanted) return@withLock false
                    generation
                }
                val startedAt = System.nanoTime()
                val loaded = loadModel()
                val published = synchronized(lock) {
                    (generation == startGeneration && !unwanted).also { if (it) model = loaded }
                }
                if (!published) {
                    loaded.release()
                    Log.i(TAG, "Released ${descriptor.id}: released or dropped while it loaded")
                    return@withLock false
                }
                Log.i(TAG, "Loaded ${descriptor.id} in ${(System.nanoTime() - startedAt) / 1_000_000} ms")
                true
            }
        }
    }

    override fun listen(options: SessionOptions): Flow<SttEvent> = channelFlow {
        if (!claim(coroutineContext.job)) {
            send(SttEvent.Error(SttErrorKind.BUSY, BUSY_MESSAGE))
            return@channelFlow
        }
        try {
            // DF3 replaces the platform's noise suppressor (#169), but only with a model that has loaded:
            // before its first load ends, or after one failed, the session keeps the platform's.
            val df3 = options.noiseReduction && noiseReductionReady()
            // Voice isolation only beside DF3 (#186's pair), and the same way: a model that has loaded (#188).
            val isolate = df3 && options.voiceIsolation && voiceIsolationReady()
            val listenOptions = if (df3 == options.noiseReduction && isolate == options.voiceIsolation) {
                options
            } else {
                options.copy(noiseReduction = df3, voiceIsolation = isolate)
            }
            // Before anything slow (#78): users start talking as soon as they tap the mic.
            val capture = try {
                options.audioInput?.invoke(StreamingSession.MIC_HOP_SAMPLES, !df3)
                    ?: openMic(StreamingSession.MIC_HOP_SAMPLES, !df3)
            } catch (e: MicCaptureException) {
                Log.w(TAG, "Couldn't open the microphone", e)
                send(SttEvent.Error(SttErrorKind.MIC, e.message ?: "Couldn't open the microphone"))
                return@channelFlow
            }
            // A file (an audio file, #137, or a caller's regular file, #90) waits for its reader: nothing is lost
            // by reading it only a few hops ahead, memory stays small, and what was read is a file run's progress.
            val ahead = if (!capture.live && !capture.paced) NON_LIVE_QUEUED_HOPS else EarlyMic.MAX_QUEUED_HOPS
            val early = EarlyMic(capture, onLevel = { trySend(SttEvent.Level(it)) }, maxQueuedHops = ahead)
            // Cancelled (the surface closed), the mic closes now: the finally below may come only after a
            // native load or decode, which no cancellation interrupts (#283).
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    early.close()
                }
            }
            try {
                // The capture, not the ListeningSession's stop(): that would drop the hops it hasn't read yet.
                options.stop?.bind(early::stopRecording) // stops at once if asked to already
                send(SttEvent.Listening)
                val recorder = launch(Dispatchers.IO) { early.record() }
                val sessionOptions = async(Dispatchers.Default) { listenOptions.withTurnDetector() }

                suspend fun fail(error: SttEvent.Error) {
                    early.close()
                    recorder.cancelAndJoin() // no Level may follow the Error
                    send(error)
                }

                // A warm-up decode in progress finishes first: one recognizer, one decode at a time.
                synchronized(lock) { warmingUp }?.await()
                // Everything native the session needs is built here: a failure is the load's (#141).
                val created = try {
                    load()
                    // Not null: release() is deferred while this session holds the claim.
                    val loaded = checkNotNull(model) { "model released during load" }
                    val opts = sessionOptions.await()
                    val minSilence = opts.vadMinSilenceSeconds
                    val sessionVad = vadFor(minSilence)
                    val sessionEarlyVad = if (usesEarlyVad && SpeedKnobs.earlyVadFor(opts.effectiveEnd)) {
                        EarlyVad.minSilenceSeconds(minSilence)?.let { earlyVadFor(it) }
                    } else {
                        null
                    }
                    // The session reads the open mic: the hops kept during the load first.
                    newSession.create(loaded, sessionVad, opts, { _, _ -> early }, sessionEarlyVad)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Couldn't load ${descriptor.id}", e)
                    fail(SttEvent.Error(SttErrorKind.MODEL_LOAD, e.message ?: "Couldn't load the speech model"))
                    return@channelFlow
                } catch (e: LinkageError) {
                    // The sherpa-onnx native library is missing or broken (e.g. no build for this ABI).
                    Log.e(TAG, "Speech runtime failed to load", e)
                    fail(SttEvent.Error(SttErrorKind.MODEL_LOAD, "Speech runtime failed to load: ${e.message}"))
                    return@channelFlow
                }
                // Only the mic judges the engine's speed: a caller's stream is timed by the caller (#118).
                created.run().collect { if (it != SttEvent.TooSlow || capture.live) send(it) }
            } finally {
                options.stop?.unbind()
                early.close()
                closer.cancel()
            }
        } finally {
            unclaim()
        }
    }

    override fun release() {
        synchronized(lock) {
            if (sessionActive || warmingUp != null) {
                releasePending = true
                return
            }
            releaseNow()
        }
    }

    /**
     * Without [lock]: a surface opening calls this on the main thread, and [releaseNow] frees the native model under
     * the lock (#298). A dropped engine is freed whatever this says ([dropped] is checked beside [releasePending]).
     */
    override fun keep() {
        releasePending = false
    }

    override fun drop() {
        synchronized(lock) { dropped = true }
        release()
    }

    /** Claims the engine for [session]'s coroutine; false (busy) while another live session holds it. */
    private suspend fun claim(session: Job): Boolean {
        while (true) {
            val holder = synchronized(lock) {
                if (!sessionActive) {
                    sessionActive = true
                    claim = Claim(session)
                    return true
                }
                claim
            }
            // Cancelled, it only finishes its load and gives the engine back (#140).
            if (holder == null || holder.session.isActive) return false
            holder.released.await()
        }
    }

    private fun unclaim() {
        val released = synchronized(lock) {
            sessionActive = false
            val ended = claim
            claim = null
            if ((releasePending || dropped) && warmingUp == null) {
                releasePending = false
                releaseNow()
            }
            ended?.released
        }
        // Last, outside the lock: a session waiting for this claim may resume right here and claim it.
        released?.complete(Unit)
    }

    /** Caller holds [lock]. */
    private fun releaseNow() {
        generation++
        val t = model
        val v = vad
        val ev = earlyVad
        model = null
        vad = null
        vadMinSilence = Float.NaN
        earlyVad = null
        earlyVadMinSilence = Float.NaN
        // Release all even if one throws.
        try {
            t?.release()
        } finally {
            try {
                v?.release()
            } finally {
                ev?.release()
            }
        }
        if (t != null) Log.i(TAG, "Released ${descriptor.id}")
    }

    /** #91: the early VAD ([EarlyVad]) for this session, cached like [vadFor]'s. */
    private suspend fun earlyVadFor(minSilence: Float): SpeechVad = withContext(Dispatchers.Default) {
        loadMutex.withLock {
            val (current, currentMinSilence) = synchronized(lock) { earlyVad to earlyVadMinSilence }
            if (current != null && currentMinSilence == minSilence) return@withLock current
            synchronized(lock) {
                earlyVad = null
                earlyVadMinSilence = Float.NaN
            }
            current?.release()
            val created = createVad(minSilence)
            synchronized(lock) {
                earlyVad = created
                earlyVadMinSilence = minSilence
            }
            Log.i(TAG, "Early Silero VAD ready (minSilence=${minSilence}s)")
            created
        }
    }

    /**
     * The VAD for this session, with [minSilence] seconds of minimum silence
     * (already clamped by [SessionOptions.vadMinSilenceSeconds]). Only called
     * while a session holds the claim.
     */
    private suspend fun vadFor(minSilence: Float): SpeechVad {
        return withContext(Dispatchers.Default) {
            loadMutex.withLock {
                val (current, currentMinSilence) = synchronized(lock) { vad to vadMinSilence }
                if (current != null && currentMinSilence == minSilence) return@withLock current
                if (current != null) {
                    // Forget it before releasing, so a failed rebuild can't leave a dead VAD cached.
                    synchronized(lock) {
                        vad = null
                        vadMinSilence = Float.NaN
                    }
                    current.release()
                }
                val created = createVad(minSilence)
                synchronized(lock) {
                    vad = created
                    vadMinSilence = minSilence
                }
                Log.i(TAG, "Silero VAD ready (minSilence=${minSilence}s)")
                created
            }
        }
    }
}
