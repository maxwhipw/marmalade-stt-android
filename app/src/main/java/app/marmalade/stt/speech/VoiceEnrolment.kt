package app.marmalade.stt.speech

import android.util.Log
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voice enrolment for voice isolation (#189; decided in #187's lab, Max
 * 2026-11-18/19). The user reads aloud for about [READING_SECONDS]; the app
 * keeps the loudest 3 s ([loudSample]) and stores two things made from it,
 * in app-private storage ([VoicePrintStore]):
 * - x7's voice print (the enrol graph's output, [VoicePrint]), which the
 *   isolator locks to instead of learning the voice live. #187's round 2
 *   found it about as revealing as the 3 s of speech, so it counts as a
 *   stored voice sample: the one exception to "audio is never written to
 *   disk" (Max, 2026-11-19; CLAUDE.md, PRIVACY.md);
 * - the owner check's voice ID ([SpeakerCheck]: a CAM++ embedding, a few
 *   hundred numbers that recognise the voice but aren't a recording).
 * The reading itself stays in memory and is cleared once both are made.
 * Nothing here is ever sent anywhere; [delete] removes both.
 *
 * Each dictation with a stored voice decides at the lock ([OwnerCheck], #187
 * round 2–3): the audio passes through until the isolator has heard 3 s of
 * speech, as without a print; then CAM++ compares everything heard so far
 * with the stored voice ID. A match locks to the stored print; no match
 * (someone else is dictating) learns the live voice, so their words are
 * kept. Without the check's model the print isn't used at all.
 *
 * Not shipped: nothing in a release asks for the voice-cleanup pack with x7 and
 * CAM++ ([CleanupPack], #192; [VoiceIsolation.modelDir] and
 * [SpeakerCheck.modelFile] stay null), and only a debug screen records.
 *
 * The stored file names the models it was made with by their files' SHA-256
 * ([modelIds], ship gate G1): after a model change it reads as outdated.
 */
internal object VoiceEnrolment {
    /** How long the setup step asks the user to read (the lab's sketch: about 10 s; the loudest 3 s are kept, [loudSample]). */
    const val READING_SECONDS = 10

    /**
     * Where the print is kept: `Context.noBackupFilesDir`, asked for only when the store is first used (the app
     * sets the provider at start; resolving it creates the directory, which release builds never need while
     * no model ships). Null: no store (tests, before start).
     */
    @Volatile var dir: (() -> File)? = null
        set(value) {
            field = value
            store = null
        }

    @Volatile private var store: VoicePrintStore? = null

    private fun store(): VoicePrintStore? = store ?: synchronized(this) {
        store ?: dir?.let { VoicePrintStore(File(it(), VoicePrintStore.FILE)) { modelIds() } }?.also { store = it }
    }

    /**
     * The models a voice is stored for: x7's files and CAM++'s, by SHA-256 ([VoiceIsolation.modelId],
     * [SpeakerCheck.modelId]; ship gate G1); null unless both are on the phone. Asked at each read and save, so a
     * model installed or swapped since the last one counts. Tests give their own.
     */
    @Volatile internal var modelIds: () -> VoicePrintStore.ModelIds? = {
        val print = VoiceIsolation.modelId()
        val check = SpeakerCheck.modelId()
        if (print != null && check != null) VoicePrintStore.ModelIds(print, check) else null
    }

    /** A copy of the stored voice, if there is one for today's models ([VoicePrintStore.load]); the caller owns it. */
    fun stored(): EnrolledVoice? = store()?.load()

    /** Whether a voice is stored, and for today's models. */
    fun status(): VoicePrintStore.Status = store()?.status() ?: VoicePrintStore.Status.NONE

    /**
     * Whether a voice is known to be stored, without touching the file: the store's last read ([VoicePrintStore.knownStatus]).
     * For [VoiceIsolation.ready], on the listen path (#78: nothing slow before the mic opens).
     */
    fun knownStored(): Boolean = store?.knownStatus() == VoicePrintStore.Status.RECORDED

    /**
     * Reads the store ahead of the first session and, with a voice stored, starts the check's model loading
     * ([SpeakerCheck.ready]). From [SpeechEngineManager.warmUp], off the listen path. Without both models it does
     * nothing (the store isn't even opened).
     */
    suspend fun prefetch() {
        if (VoiceIsolation.modelDir == null || SpeakerCheck.modelFile == null) return
        withContext(Dispatchers.IO) { if (status() == VoicePrintStore.Status.RECORDED) SpeakerCheck.ready() }
    }

    /**
     * Deletes the stored voice (print and voice ID), outdated or not: whether it is gone. Sessions that haven't
     * locked yet see it at the lock ([OwnerCheck]) and learn the voice live, as every session does from then on.
     */
    fun delete(): Boolean = store()?.delete() ?: true

    /**
     * The owner check for one session ([VoiceIsolation.isolatorOrNull]), or null without the check's model
     * ([SpeakerCheck.modelFile]). Nothing is read here, before the mic opens (#78): at the lock, on the warm-up
     * thread, the check reads the stored voice (so a voice deleted since the session began isn't used) and takes the
     * check's model if it has loaded (never waited for: without either, that session learns the voice live).
     */
    fun ownerCheckOrNull(): StoredVoice? {
        if (SpeakerCheck.modelFile == null) return null
        return OwnerCheck(voice = ::stored, embedder = SpeakerCheck::embedderIfLoaded)
    }

    /**
     * Records the reading from the mic ([recordReading]), makes the voice from it ([enrol]) and stores it,
     * replacing any earlier one. Blocking work runs on [Dispatchers.Default]; the models load here if they
     * haven't. [onProgress]: each hop's level (dBFS) and the seconds recorded so far. The reading is cleared
     * however it ends, cancelled included ([ReadingBuffer]).
     *
     * The mic is [arbiter]'s while it records (ship gate G3, [SessionArbiter.enterExclusive]): [Result.Busy] at
     * once while any session runs, the user's or another app's, and every session that starts before the mic
     * closes is turned away busy. A mic that stops delivering audio ends it after [timeoutMs] ([recordReading]).
     */
    suspend fun recordAndStore(
        arbiter: SessionArbiter,
        openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture = ::openMicCapture,
        timeoutMs: Long = READING_TIMEOUT_MS,
        onProgress: (levelDb: Float, seconds: Float) -> Unit = { _, _ -> },
    ): Result {
        val slot = arbiter.enterExclusive() ?: return Result.Busy
        val buffer = ReadingBuffer()
        try {
            val reading = try {
                recordReading(openMic = openMic, timeoutMs = timeoutMs, onProgress = onProgress, into = buffer)
            } catch (e: MicCaptureException) {
                Log.w(TAG, "Couldn't record the reading", e)
                return Result.Failed(e.message ?: "couldn't open the microphone")
            } finally {
                arbiter.leave(slot) // the mic is closed: sessions may start while the models make the voice
            }
            return withContext(Dispatchers.Default) { enrolAndStore(reading) }
        } finally {
            buffer.clear()
        }
    }

    /**
     * How long [recordAndStore] gives the reading before it gives up on the mic: the [READING_SECONDS] plus 5 s
     * (a capture starts within a second; a stalled one would otherwise hold the mic and the screen forever).
     */
    const val READING_TIMEOUT_MS = (READING_SECONDS + 5) * 1000L

    /**
     * [reading] (after the high-pass and SoftAgc, as [recordReading] gives it) into a stored voice.
     * [loadGraphs] and [loadEmbedder]: the two models, loaded if needed (tests give their own).
     */
    fun enrolAndStore(
        reading: FloatArray,
        loadGraphs: () -> VoxLockGraphs? = VoiceIsolation::graphsNow,
        loadEmbedder: () -> SpeakerEmbedder? = SpeakerCheck::embedderNow,
    ): Result {
        val s = store() ?: return Result.Failed("no storage")
        val graphs = loadGraphs() ?: return Result.NoModel
        val embedder = loadEmbedder() ?: return Result.NoModel
        val voice = try {
            when (val r = enrol(reading, graphs, embedder)) {
                is Enrolment.Done -> r.voice
                Enrolment.NotEnoughSpeech -> return Result.NotEnoughSpeech
                is Enrolment.Unusable -> {
                    Log.w(TAG, "The models gave an unusable voice: ${r.reason}")
                    return Result.Failed(r.reason)
                }
            }
        } catch (e: Exception) { // a model that failed, or was closed by a debug knob swapping its file
            Log.w(TAG, "Couldn't make the voice print", e)
            return Result.Failed(e.message ?: "the model failed")
        }
        return try {
            s.save(voice)
            Log.i(TAG, "Voice enrolled and stored")
            Result.Stored
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't store the voice print", e)
            Result.Failed(e.message ?: "couldn't store it")
        } finally {
            voice.wipe() // the store keeps its own copy
        }
    }

    /** How [recordAndStore] went. */
    sealed interface Result {
        /** The voice is stored. */
        data object Stored : Result

        /** Fewer than 3 s of the reading were speech: ask the user to read again, a little louder or closer. */
        data object NotEnoughSpeech : Result

        /** x7 or the check's model isn't on the phone (or won't load). */
        data object NoModel : Result

        /** A session has the mic (the user's or another app's): nothing was recorded. Try again once it ends. */
        data object Busy : Result

        data class Failed(val reason: String) : Result
    }

    private const val TAG = "VoiceEnrolment"
}

/** A stored voice: x7's [print] and the owner check's unit-length [embedding], made from the same 3 s. */
internal class EnrolledVoice(val print: VoicePrint, val embedding: FloatArray) {
    /** A copy that shares nothing with this one (the print in new direct buffers). */
    fun copy() = EnrolledVoice(print.copy(), embedding.copyOf())

    /** Overwrites both with zeros: a voice no longer needed doesn't linger in memory until it is collected. */
    fun wipe() {
        print.wipe()
        embedding.fill(0f)
    }
}

/** A copy of this print in new direct buffers. */
internal fun VoicePrint.copy() = VoicePrint(
    parts.map { p ->
        val d = p.duplicate().apply { rewind() }
        ByteBuffer.allocateDirect(d.remaining() * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(d)
            rewind()
        }
    },
)

/** Overwrites every part with zeros. */
internal fun VoicePrint.wipe() {
    for (p in parts) for (i in 0 until p.limit()) p.put(i, 0f)
}

/** What [enrol] made of a reading. */
internal sealed interface Enrolment {
    class Done(val voice: EnrolledVoice) : Enrolment

    data object NotEnoughSpeech : Enrolment

    /** The models gave a print or voice ID that can't be used (not finite, or all zeros): nothing is stored. */
    data class Unusable(val reason: String) : Enrolment
}

/**
 * The voice in [reading] (16 kHz, after the high-pass and SoftAgc, as the isolator hears a session): its
 * loudest 3 s ([loudSample], the bench's `voxlock.loud_sample` and its setup samples) through x7's enrol graph
 * and the check's [embedder]. [Enrolment.NotEnoughSpeech] when the live lock rule ([SpeechFrames]) finds
 * fewer than 3 s of speech frames in it: the same bar a dictation must clear to lock. [Enrolment.Unusable] when
 * the models' output isn't finite or is all zeros: a voice ID like that would never match, and the user would
 * think their voice was recorded. The 3 s copy and the raw voice ID are cleared before it returns.
 */
internal fun enrol(reading: FloatArray, graphs: VoxLockGraphs, embedder: SpeakerEmbedder): Enrolment {
    val rule = SpeechFrames()
    var voiced = 0
    for (j in 0 until reading.size / SpeechFrames.FRAME) if (rule.voiced(reading, j * SpeechFrames.FRAME)) voiced++
    if (voiced < LiveVoxLock.NEED) return Enrolment.NotEnoughSpeech
    val sample = loudSample(reading)
    return try {
        if (sample.size < VoxLock.SAMPLE) return Enrolment.NotEnoughSpeech
        val print = graphs.enroll(sample)
        val raw = try {
            embedder.embed(sample)
        } catch (e: Exception) {
            print.wipe()
            throw e
        }
        try {
            val problem = unusable(print, raw)
            if (problem != null) {
                print.wipe()
                Enrolment.Unusable(problem)
            } else {
                Enrolment.Done(EnrolledVoice(print, unit(raw)))
            }
        } finally {
            raw.fill(0f)
        }
    } finally {
        sample.fill(0f)
    }
}

/** Why [print] or [embedding] can't be stored, or null when both can: every number finite, and not all zeros. */
private fun unusable(print: VoicePrint, embedding: FloatArray): String? {
    if (!embedding.all { it.isFinite() }) return "the voice ID isn't finite"
    if (embedding.none { it != 0f }) return "the voice ID is all zeros"
    var any = false
    for (p in print.parts) {
        for (i in 0 until p.limit()) {
            val x = p.get(i)
            if (!x.isFinite()) return "the voice print isn't finite"
            if (x != 0f) any = true
        }
    }
    return if (any) null else "the voice print is all zeros"
}

/**
 * The loudest [VoxLock.SAMPLE] samples within the first [within] of [x], on 10 ms frame boundaries (the
 * harness's `voxlock.loud_sample`, VoxLock's `core.loud_sample`); [x] itself (a copy) when it is no longer.
 */
internal fun loudSample(x: FloatArray, within: Int = 15 * MIC_SAMPLE_RATE): FloatArray {
    val n = minOf(x.size, within) / SpeechFrames.FRAME
    val w = VoxLock.SAMPLE / SpeechFrames.FRAME
    if (n <= w) return x.copyOf(minOf(x.size, within))
    val e = DoubleArray(n) { j ->
        var sum = 0.0
        for (i in j * SpeechFrames.FRAME until (j + 1) * SpeechFrames.FRAME) sum += x[i].toDouble() * x[i]
        sum / SpeechFrames.FRAME
    }
    var run = 0.0
    for (j in 0 until w) run += e[j]
    var best = run
    var start = 0
    for (j in w until n) {
        run += e[j] - e[j - w]
        if (run > best) { // the first maximum, as numpy's argmax
            best = run
            start = j - w + 1
        }
    }
    val from = start * SpeechFrames.FRAME
    return x.copyOfRange(from, from + VoxLock.SAMPLE)
}

/**
 * Where [recordReading] keeps the reading while it records, so its caller can clear it however the recording
 * ends: a cancellation just as [recordReading] returns drops its result before the caller sees it, but not the
 * caller's hold on this ([VoiceEnrolment.recordAndStore] clears it in a `finally`).
 */
internal class ReadingBuffer {
    @Volatile var samples: FloatArray? = null

    fun clear() {
        samples?.fill(0f)
        samples = null
    }
}

/**
 * About [seconds] of the mic for the setup step, in memory only: each hop through a [HopPreprocessor] without
 * DF3 or the isolator (the high-pass, then SoftAgc without a platform AGC), which is what the isolator hears
 * in a session. The mic opens without the platform noise suppressor, as for a session running DF3 (voice
 * isolation only runs beside it). Stops once it has [seconds] (or the capture ends); always closes it. Throws
 * [MicCaptureException] when the mic fails.
 *
 * [timeoutMs] after the mic opened, a reading that isn't done (a mic that stopped delivering hops, or never
 * started) closes the capture and throws [MicCaptureException] ([READING_TIMED_OUT]).
 *
 * Every copy of the audio it makes or is handed is cleared once copied: each hop the capture emits (a fresh array
 * per hop, the reader's to keep) and its processed copy. The reading itself lives in [into] until it returns and
 * is cleared on any failure or cancellation. Not reachable from here: the capture's own read buffer and the
 * platform's (the last hop, overwritten by the next recording).
 */
internal suspend fun recordReading(
    seconds: Int = VoiceEnrolment.READING_SECONDS,
    openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture = ::openMicCapture,
    timeoutMs: Long = VoiceEnrolment.READING_TIMEOUT_MS,
    into: ReadingBuffer = ReadingBuffer(),
    onProgress: (levelDb: Float, seconds: Float) -> Unit = { _, _ -> },
): FloatArray = withContext(Dispatchers.IO) {
    val want = seconds * MIC_SAMPLE_RATE
    val out = FloatArray(want).also { into.samples = it }
    var have = 0
    try {
        openMic(StreamingSession.MIC_HOP_SAMPLES, false).use { capture ->
            // A mic that stops sending hops would hold the reading open: past the timeout, closing the capture
            // ends its hops (MicCapture.close), and the reading fails. Cancellation needs no timer.
            val timedOut = AtomicBoolean(false)
            val timer = launch {
                delay(timeoutMs)
                timedOut.set(true)
                capture.close()
            }
            try {
                val pre = HopPreprocessor(capture.hasPlatformAgc)
                // transformWhile, not takeWhile: it stops after the hop that fills the reading, without waiting for one more.
                capture.hops.transformWhile<FloatArray, Unit> { raw ->
                    val hop = pre.process(raw).audio // raw is filtered in place; hop is SoftAgc's copy (raw itself with a platform AGC)
                    val n = minOf(hop.size, want - have)
                    hop.copyInto(out, have, 0, n)
                    have += n
                    val level = NearSilence.rmsDb(hop)
                    hop.fill(0f)
                    raw.fill(0f)
                    onProgress(level, have.toFloat() / MIC_SAMPLE_RATE)
                    have < want
                }.collect()
            } catch (e: MicCaptureException) {
                if (timedOut.get()) throw MicCaptureException(READING_TIMED_OUT, e) else throw e
            } finally {
                timer.cancel()
            }
            if (timedOut.get() && have < want) throw MicCaptureException(READING_TIMED_OUT)
        }
    } catch (e: Throwable) {
        into.clear() // cancelled, failed or timed out: nothing of the reading is kept
        throw e
    }
    if (have == want) out else out.copyOf(have).also { into.samples = it; out.fill(0f) }
}

/** [recordReading]'s failure when the mic stopped delivering audio before the reading was done. */
internal const val READING_TIMED_OUT = "the microphone stopped sending audio"


/**
 * The owner check for one session (#187 round 3): at the lock, CAM++'s embedding of everything the isolator
 * heard ([StoredVoice.printFor]'s `heard`) against the stored one. A cosine of at least [threshold] (≈ 3 %
 * of other people let through on #187's held-out speakers) locks to the stored print; below it, or when the
 * check fails, the session learns the live voice. One per session; runs on the warm-up thread.
 *
 * Both are fetched at the lock, not before the mic opens (#78): [voice] gives the stored voice as it is then (a
 * copy the check owns: null when none is stored, or it was deleted since the session began) and [embedder] the
 * check's model if it has loaded (null: not yet, and that session learns live). The copy's voice ID and the
 * speaker's are cleared after the check, and the copy's print too unless the session locks to it.
 */
internal class OwnerCheck(
    private val voice: () -> EnrolledVoice?,
    private val embedder: () -> SpeakerEmbedder?,
    private val threshold: Float = SpeakerCheck.THRESHOLD,
    private val clock: () -> Long = System::nanoTime,
) : StoredVoice {
    /** The cosine it measured; null before the lock, without a stored voice or when it failed. */
    @Volatile var score: Float? = null
        private set

    /**
     * For the session's debug log line only ([VoiceIsolator.ownerCheck]: whether someone else used the phone is
     * the user's business, so release builds never log it). Null before the lock or without a stored voice.
     */
    @Volatile override var outcome: String? = null
        private set

    override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint? {
        val t0 = clock()
        val stored = try {
            voice()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read the stored voice; this session learns the voice live", e)
            null
        } ?: return null
        var use = false
        try {
            val model = embedder() ?: return null.also { outcome = "not loaded" }
            val s = try {
                val live = model.embed(heard)
                try {
                    cosine(live, stored.embedding).also { check(it.isFinite()) { "the voice ID isn't finite" } }
                } finally {
                    live.fill(0f) // the speaker's own voice ID: not kept either
                }
            } catch (e: Exception) {
                Log.w(TAG, "The owner check failed; this session learns the voice live", e)
                outcome = "failed"
                return null
            }
            val ms = (clock() - t0) / 1_000_000
            score = s
            use = s >= threshold
            outcome = String.format(Locale.ROOT, "%s %.2f %dms", if (use) "match" else "other", s, ms)
            return if (use) stored.print else null
        } finally {
            stored.embedding.fill(0f)
            if (!use) stored.print.wipe()
        }
    }

    private companion object {
        const val TAG = "VoiceEnrolment"
    }
}

/** A speaker-verification model: 16 kHz float audio in, an embedding out (any length; callers normalise). */
internal interface SpeakerEmbedder : AutoCloseable {
    fun embed(audio: FloatArray): FloatArray
}

/**
 * The owner check's model (#187 round 3, `docs/benchmarks/2026-11-speaker-check.md`): 3D-Speaker CAM++
 * trained on VoxCeleb, fp32 (int8 is 4–5× slower on a Pixel 6a), through sherpa-onnx's
 * `SpeakerEmbeddingExtractor` (its 80-dim fbank with global mean normalisation, as the bench). About 80 ms per
 * check on a 6a with two threads. Not shipped: nothing in a release asks for the voice-cleanup pack that holds
 * it ([CleanupPack], #192; the file is `CleanupModels.SPEAKER_CHECK`'s, sherpa-onnx's release file re-hosted on
 * the engines repo, D5); debug builds can point a knob at a pushed file.
 */
internal object SpeakerCheck {
    /** Where the model is: a debug knob's file, else the voice-cleanup pack's install (#192). */
    val source = ModelSource { listOf(it) }

    /**
     * Which model a stored voice ID came from: the file's SHA-256 (ship gate G1, [ModelSource.id]). A voice ID from
     * another model reads as outdated ([THRESHOLD] means nothing on another export). Null without a model.
     */
    fun modelId(): String? = source.id()

    /** Cosine at or above which a voice is the owner's: ≈ 3 % false accepts on #187's held-out speakers. */
    const val THRESHOLD = 0.29f

    /** Two intra-op threads: 81 ms on a 6a (122 ms on one). A one-off per session, on the warm-up thread. */
    const val THREADS = 2

    /**
     * The model on the phone: [source]'s; null: no owner check, so a stored print is never used. Setting it sets
     * the debug override ([ModelSource.override]: `DebugKnobs`, tests).
     */
    var modelFile: File?
        get() = source.path
        set(value) {
            source.override = value
        }

    /** Builds the model from its file; tests give their own. */
    @Volatile internal var load: (File) -> SpeakerEmbedder = { SherpaSpeakerEmbedder(it) }

    private val model = SharedModel<File, SpeakerEmbedder>(
        "SpeakerCheck",
        "Couldn't load the owner check's model; sessions learn the voice live",
    ) { load(it) }

    /** [SharedModel.ifNotLoading]: for the installer, deleting the model's files (#192). */
    internal fun <R> ifNotLoading(block: () -> R): R? = model.ifNotLoading(block)

    /** Whether it has loaded; never waits (starts a background load the first time: [SharedModel.ready]). */
    fun ready(): Boolean = model.ready(modelFile)

    /** The model if it has loaded, else null (and a load starts). */
    fun embedderIfLoaded(): SpeakerEmbedder? = modelFile?.takeIf { model.ready(it) }?.let { model.get(it) }

    /** The model, loading it if needed (blocking). For enrolment. */
    fun embedderNow(): SpeakerEmbedder? = modelFile?.let { model.get(it) }
}

/**
 * A [SpeakerEmbedder] that refuses to run once closed: [embed] then throws [IllegalStateException] (as ONNX
 * Runtime's Java sessions do), which the check and enrolment catch, instead of reaching a freed native model
 * (a crash). [SharedModel] closes the old model when a debug knob swaps the file, while a session's check or an
 * enrolment may still hold it. [embed] and [close] never overlap.
 */
internal abstract class ClosableEmbedder : SpeakerEmbedder {
    private var closed = false

    @Synchronized
    final override fun embed(audio: FloatArray): FloatArray {
        check(!closed) { "the owner check's model was closed" }
        return run(audio)
    }

    @Synchronized
    final override fun close() {
        if (closed) return
        closed = true
        release()
    }

    protected abstract fun run(audio: FloatArray): FloatArray

    protected abstract fun release()
}

/** [SpeakerCheck]'s model through sherpa-onnx (the app's own TTS-off build, D3), on ONNX Runtime 1.28. */
private class SherpaSpeakerEmbedder(file: File) : ClosableEmbedder() {
    private val extractor = SpeakerEmbeddingExtractor(
        config = SpeakerEmbeddingExtractorConfig(model = file.path, numThreads = SpeakerCheck.THREADS),
    )

    override fun run(audio: FloatArray): FloatArray {
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(audio, MIC_SAMPLE_RATE)
            stream.inputFinished()
            check(extractor.isReady(stream)) { "too little audio for a voice ID (${audio.size} samples)" }
            return extractor.compute(stream)
        } finally {
            stream.release()
        }
    }

    override fun release() = extractor.release()
}

/** [v] scaled to unit length (zeros stay zeros). */
internal fun unit(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x.toDouble() * x
    val n = sqrt(sum)
    return if (n < 1e-12) v.copyOf() else FloatArray(v.size) { (v[it] / n).toFloat() }
}

/** Cosine similarity of [a] and [b] (same length). */
internal fun cosine(a: FloatArray, b: FloatArray): Float {
    require(a.size == b.size) { "voice IDs of different lengths: ${a.size} and ${b.size}" }
    var ab = 0.0
    var aa = 0.0
    var bb = 0.0
    for (i in a.indices) {
        ab += a[i].toDouble() * b[i]
        aa += a[i].toDouble() * a[i]
        bb += b[i].toDouble() * b[i]
    }
    return if (aa < 1e-24 || bb < 1e-24) 0f else (ab / sqrt(aa * bb)).toFloat()
}

/**
 * The stored voice ([EnrolledVoice]) in one app-private [file] (`noBackupFilesDir`, so no backup or device
 * transfer ever copies it, beside the app's `allowBackup=false`). Written whole to a temporary file and
 * renamed over the old one; a temporary file left by a kill mid-save (a whole print that no screen would offer
 * to delete) is removed at the next read. A file for other models ([modelIds], asked at each read: the files'
 * SHA-256, G1), or read while either model is missing, is [Status.OUTDATED]: it isn't used, and stays until the user re-records or deletes it (Settings offers both);
 * a damaged one is deleted and counts as none. Cached in memory after the first read; [load] hands out copies,
 * so [delete] can clear the cached one without touching a session's.
 *
 * Format (big-endian): magic, version, the two model ids ([ModelIds]: since #192 the files' SHA-256, `+`-joined
 * for x7's two; #189's labels read as outdated), the print's parts (each a float count and the
 * floats), the embedding (the same), then a CRC32 of everything before it.
 */
internal class VoicePrintStore(
    private val file: File,
    private val modelIds: () -> ModelIds?,
) {
    enum class Status { NONE, RECORDED, OUTDATED }

    /** The models a voice is for (G1): x7's files and CAM++'s, by SHA-256 ([VoiceEnrolment.modelIds]). */
    data class ModelIds(val print: String, val check: String)

    /** A read of the file, valid while the models are still [ids]. */
    private class Read(val status: Status, val voice: EnrolledVoice?, val ids: ModelIds?)

    private val tmp = File(file.path + ".tmp")

    @Volatile private var cached: Read? = null

    @Synchronized
    fun status(): Status = read().status

    /** The status as last read, without reading the file; null before the first read. Never blocks. */
    fun knownStatus(): Status? = cached?.status

    /** A copy of the stored voice (the caller's to keep or clear), or null when there's none for today's models. */
    @Synchronized
    fun load(): EnrolledVoice? = read().voice?.copy()

    /** Writes [voice] for today's models; throws [IOException] without both models ([modelIds] null). */
    @Synchronized
    @Throws(IOException::class)
    fun save(voice: EnrolledVoice) {
        val ids = modelIds() ?: throw IOException("no voice isolation or owner check model to store a voice for")
        val bytes = encode(voice, ids)
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync() // on disk before the rename, so a power loss leaves the old file or the new one
            }
            if (!tmp.renameTo(file)) throw IOException("couldn't replace ${file.name}")
        } catch (e: IOException) {
            tmp.delete() // never leave part of a print behind
            throw e
        } finally {
            bytes.fill(0)
        }
        replaceCache(Read(Status.RECORDED, voice.copy(), ids))
    }

    /**
     * Deletes the stored voice and any temporary file: whether both are gone. When one is still there (the
     * delete failed), nothing is cached, so the next read finds it and the screens still offer Delete.
     */
    @Synchronized
    fun delete(): Boolean {
        tmp.delete()
        file.delete()
        val gone = !file.exists() && !tmp.exists()
        if (gone) replaceCache(Read(Status.NONE, null, modelIds())) else replaceCache(null).also { Log.w(TAG, "Couldn't delete the stored voice print") }
        return gone
    }

    /** Sets the cache, clearing the voice it held (no one else has it: [load] hands out copies). */
    private fun replaceCache(r: Read?) {
        cached?.voice?.wipe()
        cached = r
    }

    /** The file as read for today's models: the cached read unless the models changed since (G1). */
    private fun read(): Read {
        val ids = modelIds()
        cached?.let { if (it.ids == ids) return it else replaceCache(null) }
        if (tmp.exists() && !tmp.delete()) Log.w(TAG, "Couldn't remove a stray temporary voice print")
        if (!file.isFile) return Read(Status.NONE, null, ids).also { cached = it }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read the stored voice print; trying again next time", e)
            return Read(Status.NONE, null, ids) // not cached: a passing read error mustn't lose a good print
        }
        val r = try {
            decode(bytes, ids)
        } catch (e: IOException) {
            // Unusable, and still a stored voice sample: remove it rather than leave it where no screen offers Delete.
            Log.w(TAG, "The stored voice print is damaged; deleting it", e)
            file.delete()
            Read(Status.NONE, null, ids)
        } finally {
            bytes.fill(0)
        }
        cached = r
        return r
    }

    /** A [ByteArrayOutputStream] whose buffer can be cleared. */
    private class ClearableBytes : ByteArrayOutputStream() {
        fun clear() {
            buf.fill(0)
            reset()
        }
    }

    private fun encode(voice: EnrolledVoice, ids: ModelIds): ByteArray {
        val bytes = ClearableBytes()
        var body = ByteArray(0)
        try {
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeUTF(ids.print)
                out.writeUTF(ids.check)
                out.writeInt(voice.print.parts.size)
                for (p in voice.print.parts) {
                    val d = p.duplicate().apply { rewind() }
                    out.writeInt(d.remaining())
                    while (d.hasRemaining()) out.writeFloat(d.get())
                }
                out.writeInt(voice.embedding.size)
                for (x in voice.embedding) out.writeFloat(x)
            }
            body = bytes.toByteArray()
            val crc = CRC32().apply { update(body) }.value
            return body + ByteBuffer.allocate(8).putLong(crc).array()
        } finally {
            bytes.clear()
            body.fill(0)
        }
    }

    /** [ids] null (no models): an intact file is [Status.OUTDATED], kept for the user to delete or re-record. */
    @Throws(IOException::class)
    private fun decode(bytes: ByteArray, ids: ModelIds?): Read {
        if (bytes.size < 8) throw IOException("too short")
        val body = bytes.copyOf(bytes.size - 8)
        try {
            val crc = ByteBuffer.wrap(bytes, bytes.size - 8, 8).long
            if (CRC32().apply { update(body) }.value != crc) throw IOException("checksum mismatch")
            DataInputStream(body.inputStream()).use { input ->
                if (input.readInt() != MAGIC) throw IOException("not a voice print file")
                if (input.readInt() != VERSION) return Read(Status.OUTDATED, null, ids)
                if (ids == null || input.readUTF() != ids.print || input.readUTF() != ids.check) {
                    return Read(Status.OUTDATED, null, ids)
                }
                val parts = List(input.readCount()) {
                    val n = input.readCount()
                    ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                        repeat(n) { put(input.readFloat()) }
                        rewind()
                    }
                }
                val voice = EnrolledVoice(VoicePrint(parts), FloatArray(input.readCount()) { input.readFloat() })
                if (input.available() != 0) throw IOException("trailing bytes").also { voice.wipe() }
                return Read(Status.RECORDED, voice, ids)
            }
        } finally {
            body.fill(0)
        }
    }

    private fun DataInputStream.readCount(): Int = readInt().also { if (it < 0 || it > MAX_COUNT) throw IOException("bad count $it") }

    companion object {
        const val FILE = "voice-enrolment.bin"
        private const val MAGIC = 0x4D535650 // "MSVP"
        private const val VERSION = 1
        private const val MAX_COUNT = 1 shl 22
        private const val TAG = "VoiceEnrolment"
    }
}
