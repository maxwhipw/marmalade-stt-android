package app.marmalade.stt.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import app.marmalade.stt.install.EngineLanguages
import java.io.File
import java.nio.FloatBuffer

/**
 * "Reduce background noise" (#169): DeepFilterNet3 on each mic hop, after
 * [SoftAgc] and before Silero, with its attenuation capped at
 * [ATTEN_LIM_DB]. Not shipped yet: no setting reaches it and nothing in a
 * release asks for the voice-cleanup pack that holds the model ([CleanupPack],
 * #192), so [modelFile] stays null, no session runs it ([forSession]) and every
 * capture's audio is today's, bit for bit. Debug builds can point it at a
 * pushed model (`debug/ClipMic`'s `DebugKnobs`, `noiseReduction=<file>`) or use
 * the installed pack (`cleanupPack=true`).
 *
 * A session that runs it ([SessionOptions.noiseReduction], with a model that
 * has loaded: [ready]) opens the mic without the platform noise suppressor
 * (`openMicCapture`); a model that won't load leaves the suppressor on. Two suppressors
 * in a row would cut deeper than the 6 dB cap, the kind of loss #166 measured
 * at 12 dB and uncapped. On the Pixel 6a the platform's does nothing to our
 * capture anyway (`docs/benchmarks/2026-11-df3-live-mic.md`). The echo
 * canceller and the gain control stay.
 *
 * The model is the stateful export of `tools/df3-export` (one ONNX graph:
 * 48 kHz audio and a state vector in, cleaned audio and the next state out).
 * It loads on the first session that wants it and stays loaded; each capture
 * gets its own [Df3Denoiser] (the state is per stream).
 */
internal object NoiseReduction {
    /** The cap from #166's bench: 6 dB was never significantly worse, 12 dB was in five cells. */
    const val ATTEN_LIM_DB = 6f

    /** Where the model is: a debug knob's file, else the voice-cleanup pack's install (#192, [CleanupPack]). */
    val source = ModelSource { listOf(it) }

    /**
     * The stateful DF3 model: [source]'s; null: off for every session (#169: not shipped yet). Setting it sets the
     * debug override ([ModelSource.override]: `DebugKnobs`, tests).
     */
    var modelFile: File?
        get() = source.path
        set(value) {
            source.override = value
        }

    /**
     * Where the setting starts (#172, `docs/benchmarks/2026-11-df3-languages.md`; Tamil rechecked and
     * Gujarati added on Omnilingual ASR by #169, `docs/benchmarks/2026-11-df3-omnilingual.md`): the
     * dictation languages whose recommended engines DF3 never made significantly worse. Off for
     * fr de ja tr ko id sk ur kn te, which lost somewhere, and for every language those benches didn't
     * test. The user's choice will override it once the design lab has settled the switch.
     */
    val DEFAULT_ON_LANGUAGES = setOf(
        "en", "es", "pt", "ru", "it", "zh", "hi", "ar", "vi", "pl", "nl", "uk", "th", "fa", "sv", "ro",
        "el", "cs", "hu", "he", "fi", "da", "nb", "bg", "hr", "lt", "sl", "lv", "et", "mt", "ta", "gu",
    )

    /**
     * The default for a dictation [language], a BCP-47 tag or ISO 639 code: its region is ignored and
     * the old tags Android still reports (iw, in, ji, no) count as he, id, yi and nb
     * ([EngineLanguages.normalize]). No language (Auto, `""`) is off: it could be any of them.
     */
    fun onByDefault(language: String?): Boolean =
        !language.isNullOrEmpty() && EngineLanguages.normalize(language) in DEFAULT_ON_LANGUAGES

    /**
     * Whether a session transcribing [language] runs DF3 ([SessionOptions.noiseReduction]): only with
     * the model on the phone ([modelFile]), then as [onByDefault] says.
     */
    fun forSession(language: String?): Boolean = modelFile?.isFile == true && onByDefault(language)

    private val graph = SharedModel<File, OnnxDf3Graph>(
        TAG,
        "Couldn't load the noise reduction model; sessions keep the platform noise suppressor",
    ) { OnnxDf3Graph(it.readBytes(), ATTEN_LIM_DB) }

    /** [SharedModel.ifNotLoading]: for the installer, deleting the model's files (#192). */
    internal fun <R> ifNotLoading(block: () -> R): R? = graph.ifNotLoading(block)

    /**
     * Whether a session can run DF3 now: [modelFile] has loaded. Never waits (#78: the mic opens before
     * anything slow). Before the first load has finished it says no and starts one in the background,
     * so that session keeps the platform noise suppressor and a later one gets DF3; a model that failed
     * to load says no until [modelFile] changes. `SpeechEngineManager.warmUp` asks at app start.
     */
    fun ready(): Boolean = graph.ready(modelFile)

    /** A denoiser for one capture, or null without a model or when it won't load. Loads it the first time (blocking). */
    fun denoiserOrNull(): Df3Denoiser? {
        val file = modelFile ?: return null
        return graph.get(file)?.let { Df3Denoiser(it) }
    }

    private const val TAG = "NoiseReduction"
}

/** The stateful DF3 graph: [run] cleans [audio] (48 kHz, whole 10 ms frames) and updates [state] in place. */
internal interface Df3Graph {
    /** The state vector's length; a fresh stream starts from all zeros. */
    val stateSize: Int

    fun run(audio: FloatArray, state: FloatArray): FloatArray
}

/**
 * The stateful DF3 export on ONNX Runtime's Java API, one intra-op thread
 * (a ten-frame call is 4–5 % of a Pixel 6a core alone, 8 % next to an
 * engine: `docs/benchmarks/2026-11-df3-stateful.md`). Inputs `audio` `[n]`, `state` `[S]` and
 * `atten_lim_db` `[1]`; outputs `enhanced` `[n]` and `new_state` `[S]`. One
 * instance can serve every capture: ORT sessions run concurrently, and the
 * state is the caller's.
 */
internal class OnnxDf3Graph(model: ByteArray, attenLimDb: Float) : Df3Graph, AutoCloseable {

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        env.createSession(model, options)
    }
    private val attenLim = floatArrayOf(attenLimDb)

    override val stateSize: Int

    init {
        val info = session.inputInfo
        val shape = (info["state"]?.info as? TensorInfo)?.shape
        if (shape == null || info.keys != setOf("audio", "state", "atten_lim_db")) {
            session.close()
            error("Not the stateful DF3 export (inputs ${info.keys})")
        }
        stateSize = shape[0].toInt()
    }

    override fun run(audio: FloatArray, state: FloatArray): FloatArray {
        require(state.size == stateSize) { "state has ${state.size} floats, the model $stateSize" }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(audio.size.toLong())).use { a ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(state.size.toLong())).use { s ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(attenLim), longArrayOf(1)).use { lim ->
                    session.run(mapOf("audio" to a, "state" to s, "atten_lim_db" to lim), setOf("enhanced", "new_state")).use { r ->
                        (r.get("new_state").get() as OnnxTensor).floatBuffer.get(state)
                        val out = (r.get("enhanced").get() as OnnxTensor).floatBuffer
                        return FloatArray(out.remaining()).also { out.get(it) }
                    }
                }
            }
        }
    }

    override fun close() {
        session.close()
    }
}

/**
 * DF3 on one capture's 100 ms hops: each 16 kHz hop is resampled to 48 kHz
 * ([Resampler]), its whole 10 ms frames go through [graph] (ten per hop
 * once it runs; the remainder waits for the next hop), and the result comes
 * back to 16 kHz. [process] returns as many samples as it got. The first
 * hop comes up short (the resamplers' reach and the frame remainder), so its
 * output starts with [padding] zeros, and the cleaned audio runs [padding]
 * plus DF3's own delay ([MODEL_DELAY], its STFT and two frames of look-ahead)
 * behind the input: 178 + 480 samples, about 41 ms, for 1600-sample hops.
 *
 * libDF's silent-frame rule, as the `deep-filter` binary the bench used: a
 * frame whose mean square is below [SILENT_MEAN_SQUARE] (-70 dBFS) isn't
 * given to the model, comes out as zeros, and leaves the model's state as it
 * was. Not thread-safe; one per capture.
 */
internal class Df3Denoiser(private val graph: Df3Graph) {

    private val state = FloatArray(graph.stateSize)
    private val up = Resampler(MIC_SAMPLE_RATE, MODEL_RATE)
    private val down = Resampler(MODEL_RATE, MIC_SAMPLE_RATE)
    private var pending48 = FloatArray(0) // 48 kHz input short of a whole frame
    private var pending16 = FloatArray(0) // 16 kHz output not yet returned
    private var started = false

    /** The zeros the first hop's output started with, at 16 kHz. */
    var padding = 0
        private set

    fun process(hop: FloatArray): FloatArray {
        val in48 = pending48 + up.process(hop)
        val whole = in48.size / FRAME * FRAME
        pending48 = in48.copyOfRange(whole, in48.size)
        val out16 = down.process(clean(in48.copyOf(whole)))
        var ready = pending16 + out16
        if (ready.size < hop.size) {
            // Only the first hop comes up short: pad its front, once, for good.
            val shortBy = hop.size - ready.size
            if (started) Log.w(TAG, "short by $shortBy samples after the first hop")
            padding += shortBy
            ready = FloatArray(shortBy) + ready
        }
        started = true
        pending16 = ready.copyOfRange(hop.size, ready.size)
        return ready.copyOf(hop.size)
    }

    /** [audio] (whole frames) through the graph, silent frames left out and zero in the output. */
    private fun clean(audio: FloatArray): FloatArray {
        val frames = audio.size / FRAME
        val loud = BooleanArray(frames) { f -> meanSquare(audio, f * FRAME) >= SILENT_MEAN_SQUARE }
        val count = loud.count { it }
        if (count == 0) return FloatArray(audio.size)
        val input = FloatArray(count * FRAME)
        var j = 0
        for (f in 0 until frames) if (loud[f]) audio.copyInto(input, j++ * FRAME, f * FRAME, (f + 1) * FRAME)
        val cleaned = graph.run(input, state)
        val out = FloatArray(audio.size)
        j = 0
        for (f in 0 until frames) {
            if (!loud[f]) continue
            cleaned.copyInto(out, f * FRAME, j * FRAME, (j + 1) * FRAME)
            j++
        }
        return out
    }

    private fun meanSquare(a: FloatArray, from: Int): Double {
        var sum = 0.0
        for (i in from until from + FRAME) sum += a[i].toDouble() * a[i]
        return sum / FRAME
    }

    companion object {
        const val MODEL_RATE = 48_000

        /** DF3's 10 ms frame at [MODEL_RATE]. */
        const val FRAME = 480

        /** libDF's `rms < 1e-7` (a mean square, despite the name): about -70 dBFS. */
        const val SILENT_MEAN_SQUARE = 1e-7

        /** DF3's own delay at 16 kHz: the STFT's 480 samples plus two frames of look-ahead, at 48 kHz. */
        const val MODEL_DELAY = 1_440 * MIC_SAMPLE_RATE / MODEL_RATE

        private const val TAG = "Df3Denoiser"
    }
}
