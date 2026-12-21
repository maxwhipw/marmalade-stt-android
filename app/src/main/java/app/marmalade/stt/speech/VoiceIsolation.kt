package app.marmalade.stt.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.Process
import android.util.Log
import app.marmalade.stt.install.EngineLanguages
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.concurrent.thread
import kotlin.math.log10

/**
 * Voice isolation (#186, #187, #188): x7-longcall, a distilled VoxLock student
 * (YamiSukkehirho/voxlock-distill at 5fe7d0f2, int8, Apache-2.0), keeps the
 * voice that speaks first and quiets other people talking. It runs on each mic
 * hop after [SoftAgc] and before DeepFilterNet3, only in sessions that run DF3
 * too (the pair #186 benched: `docs/benchmarks/2026-11-voice-isolation.md`).
 *
 * Not shipped yet: nothing in a release asks for the voice-cleanup pack
 * ([CleanupPack], #192), so [modelDir] stays null, no session runs it
 * ([forSession]) and every capture's audio is today's, bit for bit. Debug
 * builds can point it at a pushed folder (`debug/ClipMic`'s `DebugKnobs`,
 * `voiceIsolation=<folder>`) or use the installed pack (`cleanupPack=true`). Once the model ships it is on by
 * default for English (Max, 2026-11-18), on phones fast enough for it
 * ([fastEnough]); the setting and the enrolment step's screens come from the
 * #187 lab.
 *
 * The folder holds the student's two plain ONNX files ([ENROLL_FILE],
 * [CHUNK_FILE]), which run on the app's ONNX Runtime 1.28 as they are. They
 * load on the first session that wants them and stay loaded; each capture gets
 * its own [VoiceIsolator] (the stream's state and the voice are per capture).
 * The voice a session locks onto ([VoicePrint]) stays in memory and dies with
 * the capture, unless it is the user's enrolled print ([VoiceEnrolment], #189):
 * then [isolatorOrNull]'s owner check ([StoredVoice]) decides at the lock
 * whether this session's voice is the user's.
 */
internal object VoiceIsolation {
    const val ENROLL_FILE = "enroll.onnx"
    const val CHUNK_FILE = "chunk_int8.onnx"

    /** Where the model is: a debug knob's folder, else the voice-cleanup pack's install (#192, [CleanupPack]). */
    val source = ModelSource { dir -> listOf(File(dir, ENROLL_FILE), File(dir, CHUNK_FILE)) }

    /**
     * The folder with [ENROLL_FILE] and [CHUNK_FILE]: [source]'s; null: off for every session (#188: not shipped
     * yet). Setting it sets the debug override ([ModelSource.override]: `DebugKnobs`, tests).
     */
    var modelDir: File?
        get() = source.path
        set(value) {
            source.override = value
        }

    /**
     * Which enrol and chunk graphs a stored print ([VoiceEnrolment]) is for: their files' SHA-256 (ship gate G1,
     * [ModelSource.id]). A print from other files is useless to these, so it reads as outdated. Null without a model.
     */
    fun modelId(): String? = source.id()

    /** Trained and benched on English only; #186 found other languages worse with road noise (German +7.7). */
    val LANGUAGES = setOf("en")

    /**
     * The slowest phone that runs it, as a speed factor (`SpeedBudget.speedFactor`: 1.0 = a Pixel 8a).
     * On a Pixel 6a with the app in front (probe 191 ms, factor 0.82), x7 took a median 24 % of real
     * time over a session beside Parakeet Ultra's decodes, at most 29 %
     * (`docs/benchmarks/2026-11-voice-isolation-device.md`). Cost scales with the factor, so at 0.5 that is
     * about 39 % and 48 %. Busy 2 s windows run higher than the session average, so phones near this line
     * will sometimes cross [VoiceIsolator.MAX_LOAD] and stop isolating by themselves ([VoiceIsolator]), as
     * the 6a did in the benchmark service's slower cpuset (5 of 6 sessions); slower phones skip it. The 6a's
     * probe has read 191–282 ms (#186: 0.56); both pass.
     */
    const val MIN_SPEED_FACTOR = 0.5

    /**
     * The default for a dictation [language] (a BCP-47 tag or ISO 639 code, region ignored,
     * [EngineLanguages.normalize]): English only. No language (Auto) is off.
     */
    fun onByDefault(language: String?): Boolean =
        !language.isNullOrEmpty() && EngineLanguages.normalize(language) in LANGUAGES

    /** The phone is fast enough ([MIN_SPEED_FACTOR]); not before its speed has been measured. */
    fun fastEnough(speedFactor: Double?): Boolean = speedFactor != null && speedFactor >= MIN_SPEED_FACTOR

    /** Both files are on the phone. */
    fun hasModel(): Boolean = modelDir?.let { File(it, ENROLL_FILE).isFile && File(it, CHUNK_FILE).isFile } == true

    /**
     * Whether a session transcribing [language] runs voice isolation ([SessionOptions.voiceIsolation]):
     * only beside DF3 ([noiseReduction], `NoiseReduction.forSession`), with the model on the phone, for
     * English, on a phone fast enough ([speedFactor]).
     */
    fun forSession(language: String?, noiseReduction: Boolean, speedFactor: Double?): Boolean =
        noiseReduction && hasModel() && onByDefault(language) && fastEnough(speedFactor)

    private val graphs = SharedModel<File, OnnxVoxLockGraphs>(
        TAG,
        "Couldn't load the voice isolation model; sessions go without it",
    ) { OnnxVoxLockGraphs(File(it, ENROLL_FILE), File(it, CHUNK_FILE)) }

    /** [SharedModel.ifNotLoading]: for the installer, deleting the model's files (#192). */
    internal fun <R> ifNotLoading(block: () -> R): R? = graphs.ifNotLoading(block)

    /**
     * Whether a session can run it now: [modelDir] has loaded. Never waits; before the first load has
     * finished it says no and starts one in the background ([SharedModel.ready]). With a voice known to be
     * enrolled it starts the owner check's model loading too ([SpeakerCheck.ready]), so the session's check can
     * run; known from the store's last read ([VoiceEnrolment.knownStored]: no file is read here, on the listen
     * path; [VoiceEnrolment.prefetch] or a session's check reads it).
     */
    fun ready(): Boolean {
        if (modelDir != null && SpeakerCheck.modelFile != null && VoiceEnrolment.knownStored()) SpeakerCheck.ready()
        return graphs.ready(modelDir)
    }

    /** Loads the model (blocking): whether it is usable. For the speed bench, which runs it in every session. */
    fun loadNow(): Boolean = graphsNow() != null

    /** The graphs (blocking: loads them the first time), or null without a model or when it won't load. For enrolment. */
    fun graphsNow(): VoxLockGraphs? = modelDir?.let { graphs.get(it) }

    /**
     * An isolator for one capture, or null without a model or when it won't load. Loads it the first time
     * (blocking). [storedVoice]: the owner check, with the check's model on the phone
     * ([VoiceEnrolment.ownerCheckOrNull]); at the lock it uses the user's enrolled print when there is one, the
     * check's model has loaded and the voice is theirs. Otherwise the session learns the voice live.
     */
    fun isolatorOrNull(storedVoice: StoredVoice? = VoiceEnrolment.ownerCheckOrNull()): VoiceIsolator? {
        val g = graphsNow() ?: return null
        return VoiceIsolator(g, storedVoice)
    }

    private const val TAG = "VoiceIsolation"
}

/**
 * The enrol graph's output for one voice, held in memory for one capture.
 * Treat it as audio: #187's round 2 found it about as revealing as the 3 s
 * of speech it came from, so it is never logged or sent. The one place it may be stored is the enrolment print
 * (Max, 2026-11-19: app-private, user-deletable, a stated exception to "audio is never written to disk";
 * [VoicePrintStore], #189). Direct buffers, so each chunk call hands them to ONNX Runtime without a copy;
 * read-only to everyone (the chunk call reads duplicates), so one stored print serves every session.
 */
internal class VoicePrint(val parts: List<FloatBuffer>)

/**
 * [LiveVoxLock]'s seam for a stored voice (#189): asked once, at the lock, on the warm-up thread.
 * [liveSample] is the 3 s of speech frames the session would enrol; [heard] is everything the isolator
 * heard up to the lock (after the high-pass and SoftAgc, at most [LiveVoxLock.WARM]), the owner check's
 * trial (#187 round 3). Neither may be changed. Returns the print to lock to, or null to enrol [liveSample]
 * as without one.
 */
internal interface StoredVoice {
    fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint?

    /** What the check decided, for the session log (numbers and words only); null before it ran. */
    val outcome: String? get() = null
}

/** VoxLock's two graphs: [enroll] makes a voice from a 3 s sample, [chunk] isolates it in a run of frames. */
internal interface VoxLockGraphs {
    /** The model's frame hop in samples (256 for x7-longcall: 16 ms). */
    val hop: Int

    /** The length of each LSTM state, `h` and `c`; a fresh stream starts from zeros. */
    val stateSize: Int

    /** The voice in [sample], exactly [VoxLock.SAMPLE] samples. */
    fun enroll(sample: FloatArray): VoicePrint

    /**
     * [wav] ((k − 1) × [hop] + [VoxLock.NFFT] samples) through the chunk graph for [voice]: k windowed
     * output frames of [VoxLock.NFFT] samples, one after another. Updates [h] and [c] in place.
     */
    fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray
}

/** The student's ONNX files on ONNX Runtime's Java API, one intra-op thread each. Sessions run concurrently; the state is the caller's. */
internal class OnnxVoxLockGraphs(
    enrollFile: File,
    chunkFile: File,
    sessionConfig: Map<String, String> = emptyMap(),
) : VoxLockGraphs, AutoCloseable {

    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        for ((k, v) in sessionConfig) addConfigEntry(k, v)
    }
    private val enrollSession: OrtSession
    private val chunkSession: OrtSession
    private val voiceShapes: List<LongArray>
    private val stateShape: LongArray

    override val hop = HOP
    override val stateSize: Int

    init {
        enrollSession = try {
            env.createSession(enrollFile.path, options)
        } catch (e: Exception) {
            options.close()
            throw e
        }
        chunkSession = try {
            env.createSession(chunkFile.path, options)
        } catch (e: Exception) {
            enrollSession.close()
            options.close()
            throw e
        }
        try {
            val inputs = chunkSession.inputInfo
            val outputs = enrollSession.outputInfo
            check(
                inputs.keys == setOf("wav") + VOICE + STATE && outputs.keys == VOICE.toSet() &&
                    enrollSession.inputInfo.keys == setOf("enroll") &&
                    chunkSession.outputInfo.keys == setOf("frames", "h_out", "c_out"),
            ) { "Not a VoxLock enrol and chunk pair (inputs ${inputs.keys}, enrol outputs ${outputs.keys})" }
            voiceShapes = VOICE.map { (outputs.getValue(it).info as TensorInfo).shape }
            stateShape = (inputs.getValue("h").info as TensorInfo).shape
            stateSize = stateShape.fold(1L) { a, b -> a * b }.toInt()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    override fun enroll(sample: FloatArray): VoicePrint {
        require(sample.size == VoxLock.SAMPLE) { "the voice sample must be ${VoxLock.SAMPLE} samples, got ${sample.size}" }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(sample), longArrayOf(1, sample.size.toLong())).use { s ->
            enrollSession.run(mapOf("enroll" to s)).use { r ->
                return VoicePrint(
                    VOICE.map { name ->
                        val out = (r.get(name).get() as OnnxTensor).floatBuffer
                        ByteBuffer.allocateDirect(out.remaining() * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                            put(out)
                            rewind()
                        }
                    },
                )
            }
        }
    }

    override fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray {
        val tensors = ArrayList<OnnxTensor>(6)
        try {
            fun add(buffer: FloatBuffer, shape: LongArray) = OnnxTensor.createTensor(env, buffer, shape).also { tensors += it }
            val inputs = mapOf(
                "wav" to add(FloatBuffer.wrap(wav), longArrayOf(1, wav.size.toLong())),
                // Duplicates share the direct memory: no copy, and the print's own positions stay at 0.
                VOICE[0] to add(voice.parts[0].duplicate(), voiceShapes[0]),
                VOICE[1] to add(voice.parts[1].duplicate(), voiceShapes[1]),
                VOICE[2] to add(voice.parts[2].duplicate(), voiceShapes[2]),
                "h" to add(FloatBuffer.wrap(h), stateShape),
                "c" to add(FloatBuffer.wrap(c), stateShape),
            )
            chunkSession.run(inputs, setOf("frames", "h_out", "c_out")).use { r ->
                (r.get("h_out").get() as OnnxTensor).floatBuffer.get(h)
                (r.get("c_out").get() as OnnxTensor).floatBuffer.get(c)
                val out = (r.get("frames").get() as OnnxTensor).floatBuffer
                return FloatArray(out.remaining()).also { out.get(it) }
            }
        } finally {
            tensors.forEach { it.close() }
        }
    }

    override fun close() {
        enrollSession.close()
        chunkSession.close()
        options.close()
    }

    private companion object {
        /** x7-longcall's hop; the other students and VoxLock itself use 128. */
        const val HOP = 256
        val VOICE = listOf("enroll_n", "k", "v")
        val STATE = setOf("h", "c")
    }
}

/** VoxLock's streaming constants (VoxLock 1.3.0 `core.py`, Apache-2.0; the harness's `asrbench/voxlock.py`). */
internal object VoxLock {
    const val NFFT = 512

    /** torch.stft's reflect padding at the start, dropped from the output. */
    const val PAD = 256

    /** The network takes a voice sample of exactly 3 s. */
    const val SAMPLE = 3 * MIC_SAMPLE_RATE

    /** The network returns the voice at about −2×; this restores the input level. */
    const val GAIN = -0.5f

    /** The squared Hann window, the overlap-add's normaliser. */
    val WIN2 = FloatArray(NFFT) { n -> (0.5 - 0.5 * cos(2 * PI * n / NFFT)).toFloat().let { it * it } }
}

/**
 * VoxLock's `Stream` (the harness's `asrbench/voxlock.py`, parity-checked
 * against the voxlock package): isolation of [voice] from the first sample on.
 * Causal: 512-sample frames every [VoxLockGraphs.hop] samples, overlap-added;
 * [push] returns the output time-aligned with the input, as far as whole
 * frames reach (at most [VoxLock.NFFT] − 1 samples behind). No flush: a
 * capture's last few milliseconds don't matter. Not thread-safe.
 */
internal class VoxLockStream(private val graphs: VoxLockGraphs, private val voice: VoicePrint) {
    private val hop = graphs.hop
    private val h = FloatArray(graphs.stateSize)
    private val c = FloatArray(graphs.stateSize)
    private var head = FloatArray(0) // the first samples, until the start padding can be built
    private var buf: FloatArray? = null // padded input not yet consumed by a frame
    private var ola = FloatArray(VoxLock.NFFT)
    private var env = FloatArray(VoxLock.NFFT)
    private var dropped = 0 // leading padded samples still to drop from the output

    /** Samples the frames have moved past so far (the warm-up's progress, [LiveVoxLock]). */
    @Volatile var consumed = 0L
        private set

    /**
     * [chunk] in; the output it completes out. [framesPerRun]: the most frames one graph call takes.
     * [shouldStop] is asked between graph calls; true throws [CancellationException].
     */
    fun push(chunk: FloatArray, framesPerRun: Int = 100, shouldStop: () -> Boolean = { false }): FloatArray {
        val b = buf
        if (b == null) {
            head += chunk
            if (head.size <= VoxLock.PAD) return FloatArray(0)
            // torch.stft's reflect padding: head[PAD], head[PAD - 1], ..., head[1], then head.
            buf = FloatArray(VoxLock.PAD + head.size).also { p ->
                for (i in 0 until VoxLock.PAD) p[i] = head[VoxLock.PAD - i]
                head.copyInto(p, VoxLock.PAD)
            }
            head = FloatArray(0)
            dropped = VoxLock.PAD
        } else {
            buf = b + chunk
        }
        return run(framesPerRun, shouldStop)
    }

    private fun run(framesPerRun: Int, shouldStop: () -> Boolean): FloatArray {
        val b = buf ?: return FloatArray(0)
        val nfft = VoxLock.NFFT
        val out = ArrayList<FloatArray>()
        var pos = 0
        while (b.size - pos >= nfft) {
            if (shouldStop()) throw CancellationException("voice isolation closed")
            val k = minOf(framesPerRun, 1 + (b.size - pos - nfft) / hop)
            val frames = graphs.chunk(b.copyOfRange(pos, pos + (k - 1) * hop + nfft), voice, h, c)
            check(frames.size == k * nfft) { "the chunk graph returned ${frames.size} samples for $k frames" }
            val o = ola.copyOf(nfft + k * hop)
            val e = env.copyOf(nfft + k * hop)
            for (j in 0 until k) {
                for (i in 0 until nfft) {
                    o[j * hop + i] += frames[j * nfft + i]
                    e[j * hop + i] += VoxLock.WIN2[i]
                }
            }
            val done = k * hop // samples no later frame will touch
            ola = o.copyOfRange(done, o.size)
            env = e.copyOfRange(done, e.size)
            pos += done
            consumed += done
            val cut = minOf(dropped, done)
            dropped -= cut
            out += FloatArray(done - cut) { i ->
                val n = cut + i
                o[n] / (if (e[n] > 1e-11f) e[n] else 1f) * VoxLock.GAIN
            }
        }
        buf = b.copyOfRange(pos, b.size)
        return concat(out)
    }
}

/**
 * The live lock rule's speech frames (VoxLock's `LiveStream`): a 10 ms frame
 * is speech when it is at least [marginDb] above the quietest of the last 2 s
 * of frames (frames below −90 dBFS, digital silence, are left out of that
 * floor), once 20 frames have been seen.
 */
internal class SpeechFrames(private val marginDb: Double = 10.0) {
    private val energy = ArrayDeque<Double>()

    fun voiced(x: FloatArray, from: Int): Boolean {
        var sum = 0.0
        for (i in from until from + FRAME) {
            val s = x[i] * x[i]
            sum += s
        }
        val e = 10 * log10(sum / FRAME + 1e-10)
        if (e > -90) {
            energy.addLast(e)
            if (energy.size > FLOOR) energy.removeFirst()
        }
        return energy.size >= 20 && e >= energy.min() + marginDb
    }

    companion object {
        /** Live mode's 10 ms frames. */
        const val FRAME = 160
        const val FLOOR = 200
    }
}

/**
 * VoxLock's `LiveStream`: passes the audio through until it has heard 3 s of
 * speech ([SpeechFrames]), takes those frames as the voice sample, warms a
 * [VoxLockStream] up on everything heard so far (up to 30 s, its output
 * dropped) and fades the isolated audio in over 10 ms. Before the switch
 * [push] returns its input; after it, the stream's time-aligned output.
 *
 * The enrol and the warm-up run through [runWarmUp], on a thread of their own
 * by default: they take up to seconds on a phone, which the capture thread
 * can't stop for. Until they're done the audio passes through, and the same
 * job also feeds the stream every hop that arrives meanwhile, until it has
 * caught up; the next push then switches, dropping the stream's output for
 * everything that already went out as it was. So the capture thread never
 * runs more than one hop through the stream. The stream sees the same audio
 * as VoxLock's (the warm-up, then every sample after it); only the switch
 * comes a little later. Run inline (tests, the parity check), the switch
 * comes at the next push, exactly as VoxLock's.
 *
 * The job gives up, and [push] throws [TooSlow], when it falls behind: once the
 * time since the lock (less the stored-voice check's, up to 5 s: [storedVoice])
 * exceeds [WARM_SLACK_NANOS] plus half the audio it has run
 * through the stream ([VoiceIsolator.MAX_LOAD] of it: on average it took more
 * than half of real time, beyond 2 s for the enrol and start-up), the same load
 * the capture thread is held to after the switch. The job checks between graph calls and the
 * capture thread on every hop while it waits, so a job that gets no CPU at all
 * is given up too; either way the thread stops at its next graph call and the
 * hops it hadn't taken are dropped. Counted on wall-clock progress, not on the
 * audio that arrived, so a burst of queued hops (the engine's early mic) isn't
 * mistaken for slowness.
 *
 * @param storedVoice the seam for a stored voice (#189, [VoiceEnrolment]'s
 *   owner check): asked at the lock, on the warm-up thread, with the live
 *   sample and everything heard so far; its print replaces the live one. Null,
 *   or null from it, enrols the live sample as without one. Up to
 *   [CHECK_ALLOWANCE_NANOS] of its time doesn't count toward the warm-up's
 *   allowance: it is a one-off whose cost grows with how long the session took
 *   to lock (≤ 30 s of audio, under a second on a Pixel 6a), and a slow check
 *   should cost a later switch, not isolation. A check that hangs past that is
 *   given up like a warm-up that fell behind, so the missed hops stay bounded.
 * @param priority the default warm-up thread's priority ([ThreadPriority], #193).
 * @param clock nanoseconds, for [busyNanos] and the warm-up's progress check.
 */
internal class LiveVoxLock(
    private val graphs: VoxLockGraphs,
    private val storedVoice: StoredVoice? = null,
    priority: ThreadPriority = UrgentAudioPriority,
    private val runWarmUp: (job: () -> Unit) -> Unit = { job ->
        thread(name = "VoiceIsolation-warm-up", isDaemon = true) { priority.raised(job) }
    },
    private val clock: () -> Long = System::nanoTime,
) {
    private var stream: VoxLockStream? = null // set at the switch: isolating from then on
    private val rule = SpeechFrames()
    private val voiced = ArrayList<FloatArray>()
    private var rest = FloatArray(0)
    private val recent = ArrayDeque<FloatArray>()
    private var nRecent = 0
    private var nIn = 0L
    private var skip = 0
    private var after = FloatArray(0)
    private var faded = 0
    @Volatile private var closed = false
    @Volatile private var lockNanos = 0L
    @Volatile private var progress = 0L // samples the job has run through the stream
    @Volatile private var checking = false // the stored-voice check is running, since checkFrom
    @Volatile private var checkFrom = 0L
    @Volatile private var checkNanos = 0L // what the check took, left out of the warm-up's allowance (up to CHECK_ALLOWANCE_NANOS)

    // Shared with the warm-up job: guarded by handOver. The job sets warmDone (under it) once it has run
    // the warm-up and every missed hop, or failed; its other fields are final by then.
    private val handOver = Any()
    private val missed = ArrayList<FloatArray>() // input since the lock that the job hasn't taken yet
    private var warmDone = false
    private var warmStream: VoxLockStream? = null
    private var warmError: Exception? = null
    private var warmIn = 0L // samples the job ran through the stream (the warm-up and the missed hops)
    private var warmOut = 0L // what the stream gave back for them, all dropped
    private var warmBusy = 0L

    /** Input samples heard when it locked; null until then. */
    var lockedAt: Long? = null
        private set

    /** From the lock to the switch to isolated audio, in ms (the enrol, the warm-up, the catch-up); null until then. */
    var switchMillis: Long? = null
        private set

    /** Time spent in the stream on the capture thread since the switch, and the audio it took then: its cost per sample. */
    var busyNanos = 0L
        private set
    var busySamples = 0L
        private set

    /** The same for the warm-up job (the warm-up and the catch-up), known from the switch on. */
    var warmUpNanos = 0L
        private set
    var warmUpSamples = 0L
        private set

    /** It has switched to isolated audio. */
    val isolating: Boolean get() = stream != null

    /** Stops a warm-up in progress (at its next graph call) and every later push. */
    fun close() {
        closed = true
    }

    fun push(chunk: FloatArray, framesPerRun: Int = 100): FloatArray {
        check(!closed) { "closed" }
        nIn += chunk.size
        stream?.let { s ->
            if (faded < FADE) after += chunk
            return out(timed(s, chunk, framesPerRun))
        }
        if (lockedAt != null) {
            synchronized(handOver) {
                if (!warmDone) {
                    if (behind()) {
                        closed = true // the job stops at its next graph call
                        missed.clear()
                        throw TooSlow("the warm-up fell behind")
                    }
                    missed += chunk
                    return chunk
                }
            }
            warmError?.let { throw it }
            val s = checkNotNull(warmStream)
            warmUpNanos = warmBusy
            warmUpSamples = warmIn
            // Everything before this chunk went out as it was: drop the stream's output for it.
            skip = (warmIn - warmOut).toInt()
            after = chunk.copyOf()
            faded = 0
            stream = s
            val y = out(timed(s, chunk, framesPerRun))
            switchMillis = (clock() - lockNanos) / 1_000_000
            return y
        }
        recent.addLast(chunk)
        nRecent += chunk.size
        while (nRecent - recent.first().size >= WARM) nRecent -= recent.removeFirst().size
        val x = rest + chunk
        val n = x.size / SpeechFrames.FRAME
        for (j in 0 until n) {
            if (rule.voiced(x, j * SpeechFrames.FRAME)) voiced += x.copyOfRange(j * SpeechFrames.FRAME, (j + 1) * SpeechFrames.FRAME)
        }
        rest = x.copyOfRange(n * SpeechFrames.FRAME, x.size)
        if (voiced.size >= NEED) lock(framesPerRun)
        return chunk
    }

    /**
     * The warm-up job is behind: since the lock, the stored-voice check's time left out (up to
     * [CHECK_ALLOWANCE_NANOS]), it has taken longer
     * than [WARM_SLACK_NANOS] plus [VoiceIsolator.MAX_LOAD] of the audio it has run through the stream.
     */
    private fun behind(): Boolean {
        val now = clock()
        // Read before checkNanos, which the job writes before clearing it: at worst the check counts twice, which
        // only makes this more lenient.
        val running = if (checking) now - checkFrom else 0L
        val check = minOf(checkNanos + running, CHECK_ALLOWANCE_NANOS)
        return now - lockNanos - check > WARM_SLACK_NANOS + progress * NANOS_PER_SAMPLE * VoiceIsolator.MAX_LOAD
    }

    private fun lock(framesPerRun: Int) {
        val sample = concat(voiced.subList(0, NEED))
        voiced.clear()
        lockedAt = nIn
        lockNanos = clock()
        val all = concat(recent)
        val warm = if (all.size > WARM) all.copyOfRange(all.size - WARM, all.size) else all
        recent.clear()
        nRecent = 0
        runWarmUp {
            var handedOver = false
            var error: Exception? = null
            var fed = 0L
            var got = 0L
            var busy = 0L
            var tooSlow = false
            try {
                if (closed) throw CancellationException("voice isolation closed")
                val stored = storedVoice?.let { check ->
                    checkFrom = clock()
                    checking = true
                    try {
                        check.printFor(sample, warm)
                    } finally {
                        checkNanos = clock() - checkFrom
                        checking = false
                    }
                }
                if (closed) throw CancellationException("voice isolation closed")
                val voice = stored ?: graphs.enroll(sample)
                val s = VoxLockStream(graphs, voice)
                var next: FloatArray? = warm
                while (next != null) {
                    val t0 = clock()
                    got += s.push(next, framesPerRun) {
                        progress = s.consumed
                        tooSlow = !closed && behind()
                        closed || tooSlow
                    }.size // dropped
                    busy += clock() - t0
                    fed += next.size
                    progress = s.consumed
                    next = synchronized(handOver) {
                        if (missed.isEmpty()) {
                            handedOver = true
                            finish(s, null, fed, got, busy)
                            null
                        } else {
                            concat(missed).also { missed.clear() }
                        }
                    }
                }
            } catch (e: Exception) {
                error = if (tooSlow) TooSlow("the warm-up fell behind") else e
            } finally {
                if (!handedOver) synchronized(handOver) { finish(null, error ?: IllegalStateException("warm-up ended"), fed, got, busy) }
            }
        }
    }

    /** The warm-up job's result, under [handOver]. */
    private fun finish(s: VoxLockStream?, error: Exception?, fed: Long, got: Long, busy: Long) {
        warmStream = s
        warmError = error
        warmIn = fed
        warmOut = got
        warmBusy = busy
        warmDone = true
        missed.clear()
    }

    /**
     * [x] through the stream on the capture thread, counting its wall-clock time into [busyNanos]: time the
     * thread was preempted counts too, on purpose, since the load check asks whether the capture thread
     * keeps up, not how much CPU the model used.
     */
    private fun timed(s: VoxLockStream, x: FloatArray, framesPerRun: Int): FloatArray {
        val t0 = clock()
        val y = s.push(x, framesPerRun)
        busyNanos += clock() - t0
        busySamples += x.size
        return y
    }

    private fun out(y: FloatArray): FloatArray {
        val cut = minOf(skip, y.size)
        skip -= cut
        val z = if (cut == 0) y else y.copyOfRange(cut, y.size)
        if (faded < FADE && z.isNotEmpty()) {
            val n = minOf(z.size, FADE - faded)
            for (i in 0 until n) {
                val r = (faded + i + 1).toFloat() / FADE
                z[i] = r * z[i] + (1 - r) * after[faded + i]
            }
            faded += n
            if (faded >= FADE) after = FloatArray(0)
        }
        return z
    }

    /** The warm-up fell behind: [VoiceIsolator] stops as "too slow". */
    class TooSlow(message: String) : Exception(message)

    companion object {
        /** 3 s of 10 ms speech frames make the voice sample. */
        const val NEED = VoxLock.SAMPLE / SpeechFrames.FRAME

        /** The most audio the warm-up runs over: 30 s. */
        const val WARM = 30 * MIC_SAMPLE_RATE

        /** The fade from the input to the isolated audio, and back at a stop: 10 ms. */
        const val FADE = 160

        /** The warm-up's allowance beyond its share of real time: the enrol and the start-up. 2 s. */
        const val WARM_SLACK_NANOS = 2_000_000_000L

        /** The stored-voice check's own allowance, on top of [WARM_SLACK_NANOS]: 5 s. */
        const val CHECK_ALLOWANCE_NANOS = 5_000_000_000L

        private const val NANOS_PER_SAMPLE = 1e9 / MIC_SAMPLE_RATE
    }
}

/**
 * Voice isolation on one capture's 100 ms hops ([LiveVoxLock]). [process]
 * returns as many samples as it got, [LATENCY] samples behind the input from
 * the first hop on: the stream's output trails its input by up to
 * [VoxLock.NFFT] − 1 samples, and a stop fades back over the last
 * [LiveVoxLock.FADE] samples not yet returned, so a fixed delay keeps every
 * hop whole and both switches seamless. 42 ms, on top of DF3's 41 ms.
 *
 * It stops isolating ([stop], then [stopped] says why) and passes the audio
 * through, still [LATENCY] behind and without losing a sample, after a
 * 10 ms crossfade from the isolated audio back to the input, when:
 * - the model throws;
 * - it is too slow: the warm-up fell behind ([LiveVoxLock.TooSlow]), or after
 *   the switch, in any [WINDOW_SAMPLES] of audio the stream takes (2 s), its
 *   time exceeds [MAX_LOAD] of that audio's (windows start at the switch);
 * - the caller says so ([HopPreprocessor]: DF3 stopped; x7 alone is the
 *   combination #186 found worse in steady noise).
 *
 * [close] it when the capture ends: that stops a warm-up still running. Not
 * thread-safe; one per capture.
 *
 * @param storedVoice [LiveVoxLock]'s seam for a stored voice (#189).
 * @param runWarmUp where [LiveVoxLock]'s enrol and warm-up run: a thread of
 *   their own by default (at [priority]); tests and the parity check run them inline.
 * @param priority the priority x7's work runs at ([ThreadPriority], #193): its calls on the capture thread, and
 *   the default warm-up thread.
 * @param clock nanoseconds, for the load checks (tests give their own).
 */
internal class VoiceIsolator(
    graphs: VoxLockGraphs,
    private val storedVoice: StoredVoice? = null,
    runWarmUp: ((job: () -> Unit) -> Unit)? = null,
    private val priority: ThreadPriority = UrgentAudioPriority,
    clock: () -> Long = System::nanoTime,
) {
    private val live = if (runWarmUp == null) {
        LiveVoxLock(graphs, storedVoice, priority, clock = clock)
    } else {
        LiveVoxLock(graphs, storedVoice, priority, runWarmUp, clock)
    }
    private var pending = FloatArray(LATENCY) // output not yet returned; starts with the delay's zeros
    private val tail = FloatArray(TAIL) // the last TAIL input samples, to pass through what the stream still held
    private var nIn = 0L
    private var nOut = 0L // output produced, aligned with the input
    private var windowNanos = 0L // the stream's cost at the start of the current window
    private var windowSamples = 0L

    /** Why it stopped isolating ("failed", "too slow", the caller's reason); null while it runs. */
    var stopped: String? = null
        private set

    /** It has locked onto a voice (its isolated audio may still be warming up: [LiveVoxLock]). */
    val locked: Boolean get() = live.lockedAt != null

    /** Seconds of input it had heard when it locked; null until then. */
    val lockedAtSeconds: Double? get() = live.lockedAt?.let { it.toDouble() / MIC_SAMPLE_RATE }

    /** From the lock to isolated audio, in ms; null until then. */
    val switchMillis: Long? get() = live.switchMillis

    /**
     * The owner check's decision ([StoredVoice.outcome]): null without a stored voice or before the lock. Debug
     * logs only: whether someone else dictated is the user's business (release builds strip Log.d).
     */
    val ownerCheck: String? get() = storedVoice?.outcome

    /** The stream's time per sample as a share of real time (0.12: 12 % of a core), warm-up included, over the capture; 0 before any. */
    val load: Double get() {
        val samples = live.busySamples + live.warmUpSamples
        return if (samples == 0L) 0.0 else (live.busyNanos + live.warmUpNanos) / (samples * NANOS_PER_SAMPLE)
    }

    fun process(hop: FloatArray): FloatArray {
        val input = hop.copyOf()
        remember(input)
        if (stopped != null) {
            emit(input)
        } else {
            val y = try {
                priority.raised { live.push(input) }
            } catch (e: LiveVoxLock.TooSlow) {
                Log.i(TAG, "Voice isolation can't keep up here (${e.message}); the rest of this session goes without it")
                stop("too slow")
                null
            } catch (e: Exception) {
                Log.w(TAG, "Voice isolation failed; the rest of this session goes without it", e)
                stop("failed")
                null
            }
            if (y != null) {
                emit(y)
                checkLoad()
            }
        }
        check(pending.size >= hop.size) { "voice isolation fell ${hop.size - pending.size} samples short" }
        val out = pending.copyOf(hop.size)
        pending = pending.copyOfRange(hop.size, pending.size)
        return out
    }

    /**
     * Stop isolating for the rest of the capture: the last [LiveVoxLock.FADE] samples not yet returned
     * crossfade to the input at the same instants, then what the stream still held passes through, then
     * every hop.
     */
    fun stop(reason: String) {
        if (stopped != null) return
        stopped = reason
        live.close()
        val fade = LiveVoxLock.FADE
        check(pending.size >= fade) { "only ${pending.size} samples left to fade over" }
        // pending's last sample is the input's sample nOut − 1, which tail holds at TAIL − (nIn − nOut + 1).
        val from = pending.size - fade
        val inputAt = TAIL - (nIn - nOut).toInt() - fade
        for (i in 0 until fade) {
            val r = (i + 1).toFloat() / fade
            pending[from + i] = (1 - r) * pending[from + i] + r * tail[inputAt + i]
        }
        val held = (nIn - nOut).toInt().coerceAtMost(TAIL)
        emit(tail.copyOfRange(TAIL - held, TAIL))
    }

    /** The capture has ended: a warm-up still running stops at its next graph call. */
    fun close() {
        live.close()
    }

    private fun checkLoad() {
        val samples = live.busySamples - windowSamples
        if (samples < WINDOW_SAMPLES) return
        val nanos = live.busyNanos - windowNanos
        windowSamples = live.busySamples
        windowNanos = live.busyNanos
        if (nanos > MAX_LOAD * samples * NANOS_PER_SAMPLE) stop("too slow")
    }

    private fun remember(input: FloatArray) {
        nIn += input.size
        if (input.size >= TAIL) {
            input.copyInto(tail, 0, input.size - TAIL, input.size)
        } else {
            tail.copyInto(tail, 0, input.size, TAIL)
            input.copyInto(tail, TAIL - input.size)
        }
    }

    private fun emit(y: FloatArray) {
        pending += y
        nOut += y.size
    }

    companion object {
        /** The fixed delay: the most the stream's output can trail its input, rounded up, plus the stop's fade. 42 ms. */
        const val LATENCY = VoxLock.NFFT + LiveVoxLock.FADE

        /** The share of real time it may take (#186: 12 % alone and 24 % beside a decode on a Pixel 6a). */
        const val MAX_LOAD = 0.5

        /** The audio each load judgement covers: 2 s. */
        const val WINDOW_SAMPLES = 2L * MIC_SAMPLE_RATE

        private const val NANOS_PER_SAMPLE = 1e9 / MIC_SAMPLE_RATE

        /** Enough for the stream's backlog, a failed hop and the stop's fade. */
        private const val TAIL = 4 * VoxLock.NFFT + 2 * StreamingSession.MIC_HOP_SAMPLES

        private const val TAG = "VoiceIsolation"
    }
}

private fun concat(parts: Collection<FloatArray>): FloatArray {
    val out = FloatArray(parts.sumOf { it.size })
    var at = 0
    for (p in parts) {
        p.copyInto(out, at)
        at += p.size
    }
    return out
}

/**
 * The priority x7's work runs at (#193): its calls on the capture thread (a pooled thread, so raised per call and
 * restored after) and its warm-up thread. [VoiceIsolator]'s load guard counts the capture thread's wall-clock time,
 * time it waited for a core included; raised, it waits less behind other work.
 */
internal interface ThreadPriority {
    /** Raises the calling thread; the priority to give back, or null when nothing changed. */
    fun raise(): Int?

    /** Gives the calling thread back [previous]. */
    fun restore(previous: Int)
}

/** [block] with the calling thread raised ([ThreadPriority.raise]), given back after, even when it throws. */
internal inline fun <T> ThreadPriority.raised(block: () -> T): T {
    val previous = raise() ?: return block()
    try {
        return block()
    } finally {
        restore(previous)
    }
}

/**
 * Android's urgent-audio priority (`THREAD_PRIORITY_URGENT_AUDIO`, nice −19), what audio apps give their audio
 * threads. On a Pixel 6a, in the recognition service's slower cpuset (another app calling it: cores 0–5), it cut the
 * guard's stops from 26 of 40 sessions to 14 of 39, with no later results
 * (`docs/benchmarks/2026-11-voice-isolation-service-path.md`). A phone that refuses it keeps the thread as it was.
 */
internal object UrgentAudioPriority : ThreadPriority {
    @Volatile private var refusedLogged = false

    override fun raise(): Int? {
        val was = Process.getThreadPriority(Process.myTid())
        if (was <= Process.THREAD_PRIORITY_URGENT_AUDIO) return null
        return try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            was
        } catch (e: RuntimeException) { // SecurityException, IllegalArgumentException
            if (!refusedLogged) Log.i("VoiceIsolation", "Voice isolation runs at the thread's own priority (${e.javaClass.simpleName})")
            refusedLogged = true
            null
        }
    }

    override fun restore(previous: Int) {
        runCatching { Process.setThreadPriority(previous) } // lowering it isn't refused; nothing to do if it were
    }
}
