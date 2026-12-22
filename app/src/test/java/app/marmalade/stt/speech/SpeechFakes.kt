package app.marmalade.stt.speech

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals

/** Every session test finishes in well under a second; a hang is a failure, not a 60 s wait. */
internal val TEST_TIMEOUT = 10.seconds

/** The session's 100 ms mic hop. */
internal const val HOP = StreamingSession.MIC_HOP_SAMPLES

/** 100 ms of an 8 kHz square wave: passes the 100 Hz high-pass unchanged. */
internal fun squareHop(amplitude: Float) = FloatArray(HOP) { if (it % 2 == 0) amplitude else -amplitude }

internal val loudHop = squareHop(0.5f) // about -6 dBFS
internal val quietHop = squareHop(0.001f) // about -60 dBFS: near-silent and silent
internal val softHop = squareHop(0.0018f) // about -55 dBFS: near-silent, not silent (#57)

/**
 * Mic that plays [script] (a copy of each hop: the session filters in place),
 * then runs [afterScript], then ends if [endAfterScript] (as the session's
 * stop ends it: what was heard is still transcribed), or else either throws
 * [failAfterScript] or emits silent hops every 5 ms until it is closed. By
 * default it reports a platform AGC, so the session applies no [SoftAgc]. As
 * with a real mic, a stop (the session's flag, or the engine closing the
 * mic), not the flow running dry, is what ends capture. [emitted] counts the
 * hops it has delivered.
 *
 * It delivers its script at once, so a live session soon reads as behind
 * it (see `catchUp`), and 30 s or more of script can reach the backlog's cap
 * (#154) and stop the mic early, depending on how fast the session runs.
 * [live] false makes the session read it in step: for long scripts in tests
 * that don't measure lag.
 */
internal class FakeMic(
    private val script: List<FloatArray> = emptyList(),
    private val afterScript: (() -> Unit)? = null,
    private val failAfterScript: Exception? = null,
    override val hasPlatformAgc: Boolean = true,
    private val endAfterScript: Boolean = false,
    override val live: Boolean = true,
) : MicCapture {
    @Volatile
    var closed = false
        private set

    val emitted = java.util.concurrent.atomic.AtomicInteger()

    override val hops: Flow<FloatArray> = flow {
        for (hop in script) {
            if (closed) return@flow
            emitted.incrementAndGet()
            emit(hop.copyOf())
        }
        afterScript?.invoke()
        if (endAfterScript) {
            closed = true
            return@flow
        }
        failAfterScript?.let { throw it }
        while (!closed) {
            delay(5)
            if (closed) break
            emitted.incrementAndGet()
            emit(FloatArray(HOP))
        }
    }

    override fun close() {
        closed = true
    }
}

/**
 * Deterministic VAD, a pure function of the number of samples accepted:
 * speech is "detected" while that count is in [speechFromSample,
 * speechUntilSample). A segment completes each time the count reaches the
 * next entry of [segmentsAt]; it holds every window accepted since the
 * previous segment, except windows starting before [segmentFrom] (Silero
 * starts its segment only shortly before it detects speech, and at mic open
 * after the first word has begun). [VadSegment.start] is its first window's
 * sample index.
 */
internal class FakeVad(
    private val speechFromSample: Int,
    private val speechUntilSample: Int = Int.MAX_VALUE,
    segmentsAt: List<Int> = emptyList(),
    private val segmentFrom: Int = 0,
) : SpeechVad {
    private val boundaries = ArrayDeque(segmentsAt)
    private var accepted = 0
    private var collectedFrom = -1 // sample index of the first collected window
    private val collected = mutableListOf<FloatArray>() // windows since the last segment
    private val segments = ArrayDeque<VadSegment>()

    @Volatile
    var resetCalls = 0
        private set

    @Volatile
    var releaseCalls = 0
        private set

    override fun acceptWaveform(samples: FloatArray) {
        assertEquals(StreamingSession.VAD_WINDOW_SIZE, samples.size)
        if (accepted >= segmentFrom) {
            if (collected.isEmpty()) collectedFrom = accepted
            collected += samples.copyOf()
        }
        accepted += samples.size
        if (boundaries.isNotEmpty() && accepted >= boundaries.first()) {
            boundaries.removeFirst()
            completeSegment()
        }
    }

    private fun completeSegment() {
        if (collected.isEmpty()) return
        segments.addLast(VadSegment(collectedFrom, collected.reduce { a, b -> a + b }))
        collected.clear()
    }

    override fun isSpeechDetected() = accepted in speechFromSample until speechUntilSample
    override fun empty() = segments.isEmpty()
    override fun front() = segments.first()
    override fun pop() {
        segments.removeFirst()
    }

    override fun flush() = completeSegment()

    override fun reset() {
        resetCalls++
    }

    /** Each [resetModel] call's position: the samples accepted so far (#239). */
    val modelResets = mutableListOf<Int>()

    override fun resetModel() {
        modelResets += accepted
    }

    override fun release() {
        releaseCalls++
    }
}

/** Transcriber answering with [respond]; records every call's samples. */
internal class FakeTranscriber(private val respond: (FloatArray) -> String) : OfflineTranscriber {
    /** Answers [texts] in call order, then the last one for ever. */
    constructor(texts: List<String>) : this(ScriptedAnswers(texts)::next)

    val calls: MutableList<FloatArray> = java.util.Collections.synchronizedList(mutableListOf())

    @Volatile
    var releaseCalls = 0
        private set

    override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean): String {
        assertEquals(MIC_SAMPLE_RATE, sampleRate)
        calls += samples
        return respond(samples)
    }

    /** Runs inside [release]: a test may hold the free there. */
    @Volatile
    var onRelease: () -> Unit = {}

    override fun release() {
        releaseCalls++
        onRelease()
    }

    private class ScriptedAnswers(private val texts: List<String>) {
        private var n = 0
        fun next(@Suppress("UNUSED_PARAMETER") samples: FloatArray): String = texts[minOf(n++, texts.lastIndex)]
    }
}

/** Clock that never crosses the 200 ms partial gate (1 ms per reading). */
internal fun slowClock(): () -> Long {
    var t = 0L
    return { ++t }
}

/** Clock that crosses the 200 ms partial gate at every check (300 ms per reading). */
internal fun fastClock(): () -> Long {
    var t = 0L
    return { t += 300; t }
}

/** A session's mic as [SessionStop] sees it: counts the stops that reach it. */
internal class MicStops {
    @Volatile
    var count = 0
        private set

    val stop: () -> Unit = { count++ }
}

/**
 * The platform under [HeadsetMic] (#246). An accepted request routes at once
 * unless [slowLink]; tests move [current] themselves too. Each name in
 * [throwing] ("mode", "devices", "set", "clear", "current", "later",
 * "watch", "unwatch") makes that call throw a [SecurityException]. Checks
 * scheduled with [later] run on [elapse].
 */
internal class FakeHeadsetAudio : HeadsetAudio {
    private var modeValue = android.media.AudioManager.MODE_NORMAL
    private var deviceList = listOf(SPEAKER, EARPIECE)
    private var currentId: Int? = null

    val throwing = HashSet<String>()
    val refuse = HashSet<Int>()
    var slowLink = false
    val requests = mutableListOf<Int>()
    var clears = 0
    var watching = 0
    private var onChange: (() -> Unit)? = null
    private val pending = mutableListOf<() -> Unit>()

    private fun maybeThrow(what: String) {
        if (what in throwing) throw SecurityException("$what not allowed")
    }

    override var mode: Int
        get() = modeValue.also { maybeThrow("mode") }
        set(value) {
            modeValue = value
        }

    override var devices: List<CommDevice>
        get() = deviceList.also { maybeThrow("devices") }
        set(value) {
            deviceList = value
        }

    override var current: Int?
        get() = currentId.also { maybeThrow("current") }
        set(value) {
            currentId = value
        }

    override fun setDevice(id: Int): Boolean {
        requests += id
        maybeThrow("set")
        if (id in refuse || deviceList.none { it.id == id }) return false
        if (!slowLink) currentId = id
        return true
    }

    override fun clearDevice() {
        clears++
        maybeThrow("clear")
        currentId = null
    }

    override fun later(ms: Long, block: () -> Unit): AutoCloseable {
        maybeThrow("later")
        var live = true
        pending += { if (live) block() }
        return AutoCloseable { live = false }
    }

    /** Runs every check that was due ([HeadsetMic.CONFIRM_MS] passed). */
    fun elapse() {
        val due = pending.toList()
        pending.clear()
        due.forEach { it() }
    }

    override fun watch(onChange: () -> Unit): AutoCloseable {
        maybeThrow("watch")
        watching++
        this.onChange = onChange
        return AutoCloseable {
            watching--
            this.onChange = null
            maybeThrow("unwatch")
        }
    }

    /** A device came or went, the mode or the communication device changed. */
    fun changed() = onChange?.invoke()

    companion object {
        val SPEAKER = CommDevice(2, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val EARPIECE = CommDevice(1, android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        val SCO = CommDevice(10, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        val BLE = CommDevice(20, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}
