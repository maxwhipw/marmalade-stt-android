package app.marmalade.stt.speech

import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [VoiceIsolator] (#188) with stand-in graphs: the live lock rule, the enrol
 * sample, the warm-up, the fixed delay across the lock, the stored-print seam,
 * the failure and too-slow fallbacks; its place in [HopPreprocessor] and
 * [micSession] (only beside DF3, only on a live mic); and [VoiceIsolation]'s
 * rule for which sessions run it, off by default. The real model against the
 * harness: [VoiceIsolationParityTest].
 */
class VoiceIsolationTest {

    /**
     * A chunk graph that returns its input times [scale] (1: a pass-through): each frame is its input times
     * the squared window times −2 × [scale], so the overlap-add and [VoxLock.GAIN] give that back. Counts
     * frames per call in [calls] and in h[0]; advances [now] by [nanosPerFrame] per frame (the isolator's
     * clock in the load tests); throws on call number [failAt] (from 0). [enroll] keeps every sample it gets.
     */
    private class FakeGraphs(
        private val failAt: Int = -1,
        var nanosPerFrame: Long = 0,
        private val scale: Float = 1f,
    ) : VoxLockGraphs {
        override val hop = 256
        override val stateSize = 2
        val calls = mutableListOf<Int>()
        val samples = mutableListOf<FloatArray>()
        val voices = mutableSetOf<VoicePrint>()
        var now = 0L
        var state: FloatArray? = null

        override fun enroll(sample: FloatArray): VoicePrint {
            assertEquals(VoxLock.SAMPLE, sample.size)
            samples += sample.copyOf()
            return VoicePrint(listOf(FloatBuffer.wrap(floatArrayOf(sample.size.toFloat()))))
        }

        override fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray {
            val k = 1 + (wav.size - VoxLock.NFFT) / hop
            assertEquals((k - 1) * hop + VoxLock.NFFT, wav.size)
            if (calls.size == failAt) throw IllegalStateException("model failed")
            calls += k
            voices += voice
            h[0] += k.toFloat()
            state = h
            now += nanosPerFrame * k
            return FloatArray(k * VoxLock.NFFT) { -2f * scale * VoxLock.WIN2[it % VoxLock.NFFT] * wav[it / VoxLock.NFFT * hop + it % VoxLock.NFFT] }
        }
    }

    /** One Df3Graph stand-in: scales by [gain]; throws on call [failAt]. */
    private class FakeDf3(private val gain: Float = 0.5f, private val failAt: Int = -1) : Df3Graph {
        override val stateSize = 1
        private var n = 0

        override fun run(audio: FloatArray, state: FloatArray): FloatArray {
            if (n++ == failAt) throw IllegalStateException("model failed")
            return FloatArray(audio.size) { audio[it] * gain }
        }
    }

    /** An isolator whose enrol and warm-up run inline, so the switch comes at the hop after the lock, as VoxLock's. */
    private fun isolator(
        graphs: VoxLockGraphs,
        storedVoice: StoredVoice? = null,
        clock: () -> Long = System::nanoTime,
    ) = VoiceIsolator(graphs, storedVoice, runWarmUp = { it() }, clock = clock)

    private fun noise(samples: Int, amplitude: Double, seed: Int) =
        Random(seed).let { rng -> FloatArray(samples) { ((rng.nextDouble() * 2 - 1) * amplitude).toFloat() } }

    /**
     * Speech-like: [lead] s of quiet noise (−63 dBFS), then [cycles] × (0.5 s loud noise, −25 dBFS, then 0.3 s
     * quiet). Every loud frame is speech to the rule (the quiet ones keep the 2 s floor low): 50 a cycle, so
     * the 300th (the lock) ends 6 cycles in.
     */
    private fun speechLike(lead: Double = 1.0, cycles: Int = 12, seed: Int = 1): FloatArray {
        val sr = MIC_SAMPLE_RATE
        val parts = mutableListOf(noise((lead * sr).toInt(), 0.001, seed))
        repeat(cycles) { i ->
            parts += noise(sr / 2, 0.1, seed * 100 + 2 * i)
            parts += noise(3 * sr / 10, 0.001, seed * 100 + 2 * i + 1)
        }
        return parts.reduce(FloatArray::plus)
    }

    private fun hops(signal: FloatArray) = (0 until signal.size / HOP).map { signal.copyOfRange(it * HOP, (it + 1) * HOP) }

    private fun run(iso: VoiceIsolator, signal: FloatArray): FloatArray {
        val out = hops(signal).map { hop -> iso.process(hop).also { assertEquals(HOP, it.size) } }
        return out.reduce(FloatArray::plus)
    }

    /** [out] is [input] [VoiceIsolator.LATENCY] samples late, within float rounding, from the first sample to the last. */
    private fun assertDelayedCopy(input: FloatArray, out: FloatArray) {
        val d = VoiceIsolator.LATENCY
        assertTrue(out.copyOf(d).all { it == 0f })
        var worst = 0f
        for (n in 0 until out.size - d) worst = maxOf(worst, abs(out[n + d] - input[n]))
        assertTrue("worst difference $worst", worst < 1e-5f)
    }

    @Test
    fun `it locks after 3 s of speech frames, enrolling exactly those frames`() {
        val graphs = FakeGraphs()
        val iso = isolator(graphs)
        val signal = speechLike()
        val lockHop = 88_000 / HOP // 1 s lead + 6 cycles of 0.8 s, less the last cycle's 0.3 s gap
        for ((i, hop) in hops(signal).withIndex()) {
            iso.process(hop)
            assertEquals("hop $i", i + 1 >= lockHop, iso.locked)
        }
        assertEquals(1, graphs.samples.size)
        // The sample is the loud parts, in order: 50 frames from each of the first six cycles.
        val loud = (0 until 6).map { c -> signal.copyOfRange(16_000 + c * 12_800, 16_000 + c * 12_800 + 8_000) }.reduce(FloatArray::plus)
        assertArrayEquals(loud, graphs.samples[0], 0f)
        // The state carries across calls.
        assertEquals(graphs.calls.sum().toFloat(), graphs.state!![0])
    }

    @Test
    fun `steady noise and silence never lock, and pass through unchanged`() {
        for (signal in listOf(noise(10 * MIC_SAMPLE_RATE, 0.1, 3), FloatArray(10 * MIC_SAMPLE_RATE))) {
            val graphs = FakeGraphs()
            val iso = isolator(graphs)
            val out = run(iso, signal)
            assertFalse(iso.locked)
            assertTrue(graphs.calls.isEmpty())
            for (n in 0 until out.size - VoiceIsolator.LATENCY) assertEquals(signal[n], out[n + VoiceIsolator.LATENCY], 0f)
        }
    }

    @Test
    fun `the output is the input, a fixed delay late, across the lock`() {
        val graphs = FakeGraphs()
        val iso = isolator(graphs)
        val signal = speechLike()
        val out = run(iso, signal)
        assertTrue(iso.locked)
        assertNull(iso.stopped)
        assertTrue(graphs.calls.isNotEmpty())
        assertDelayedCopy(signal, out)
    }

    @Test
    fun `the lock warms the stream up on the last 30 s, in runs of at most 100 frames`() {
        val graphs = FakeGraphs()
        val iso = isolator(graphs)
        val signal = speechLike(lead = 35.0)
        var before = 0
        for (hop in hops(signal)) {
            val wasLocked = iso.locked
            iso.process(hop)
            if (!wasLocked && iso.locked) {
                val warm = graphs.calls.drop(before)
                assertTrue(warm.all { it <= 100 })
                // 30 s plus the 256-sample reflect padding, in whole 256-sample hops of 512-sample frames.
                assertEquals(1 + (30 * MIC_SAMPLE_RATE + VoxLock.PAD - VoxLock.NFFT) / 256, warm.sum())
                return
            }
            before = graphs.calls.size
        }
        error("never locked")
    }

    @Test
    fun `a stored print replaces the live one at the lock, asked with the live sample and all audio heard`() {
        val graphs = FakeGraphs()
        var asked: FloatArray? = null
        var trial: FloatArray? = null
        val stored = VoicePrint(listOf(FloatBuffer.wrap(floatArrayOf(7f))))
        val iso = isolator(
            graphs,
            storedVoice = object : StoredVoice {
                override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint {
                    asked = liveSample.copyOf()
                    trial = heard.copyOf()
                    return stored
                }
            },
        )
        val signal = speechLike()
        run(iso, signal)
        assertTrue(iso.locked)
        assertEquals(VoxLock.SAMPLE, asked!!.size)
        // The trial is everything heard up to the lock: the input from the first sample to the lock's hop.
        val lockedAt = Math.round(iso.lockedAtSeconds!! * MIC_SAMPLE_RATE).toInt()
        assertArrayEquals(signal.copyOf(lockedAt), trial, 0f)
        assertTrue("the enrol graph isn't run", graphs.samples.isEmpty())
        // A seam that has no print enrols the live sample, as without one.
        val graphs2 = FakeGraphs()
        run(isolator(graphs2, storedVoice = object : StoredVoice {
            override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint? = null
        }), speechLike())
        assertEquals(1, graphs2.samples.size)
    }

    @Test
    fun `the check is asked with at most the last 30 s heard`() {
        var trial: FloatArray? = null
        val check = object : StoredVoice {
            override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint? {
                trial = heard.copyOf()
                return null
            }
        }
        val iso = isolator(FakeGraphs(), storedVoice = check)
        val signal = speechLike(lead = 35.0)
        run(iso, signal)
        val lockedAt = Math.round(iso.lockedAtSeconds!! * MIC_SAMPLE_RATE).toInt()
        assertTrue(lockedAt > LiveVoxLock.WARM)
        assertArrayEquals(signal.copyOfRange(lockedAt - LiveVoxLock.WARM, lockedAt), trial, 0f)
    }

    @Test
    fun `a slow check delays the switch without counting against the warm-up, up to its own 5 s`() {
        for ((seconds, stops) in listOf(6L to false, 8L to true)) {
            val graphs = FakeGraphs()
            graphs.now = 1_000_000_000L
            val check = object : StoredVoice {
                override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint? {
                    graphs.now += seconds * 1_000_000_000L // past the warm-up's own 2 s allowance
                    return null
                }
            }
            val iso = isolator(graphs, storedVoice = check, clock = { graphs.now })
            run(iso, speechLike())
            assertTrue(iso.locked)
            if (stops) {
                // 8 s: 3 s past the check's allowance, more than the warm-up's 2 s: given up as too slow.
                assertEquals("too slow", iso.stopped)
            } else {
                assertNull("$seconds s: still isolating", iso.stopped)
                assertTrue(iso.switchMillis!! >= seconds * 1000)
            }
        }
    }

    @Test
    fun `a check that hangs is given up 7 s after the lock, its time counted while it runs, up to 5 s`() {
        val graphs = FakeGraphs()
        val now = AtomicLong(1_000_000_000L)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val check = object : StoredVoice {
            override fun printFor(liveSample: FloatArray, heard: FloatArray): VoicePrint? {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
                return null
            }
        }
        val done = CountDownLatch(1)
        val iso = VoiceIsolator(
            graphs,
            check,
            runWarmUp = { job -> thread(name = "test-warm-up") { try { job() } finally { done.countDown() } } },
            clock = { now.get() },
        )
        try {
            val signal = speechLike(cycles = 20)
            var lockHop = -1
            val (_, stoppedAtHop, out) = runWatched(iso, signal) { i ->
                if (lockHop < 0 && iso.locked) {
                    lockHop = i
                    assertTrue("the check started", started.await(10, TimeUnit.SECONDS)) // at the lock's clock reading
                }
                if (lockHop >= 0) now.addAndGet(100_000_000) // 100 ms a hop from the lock on, while the check hangs
            }
            assertEquals("too slow", iso.stopped)
            // Hop lockHop + k sees k × 100 ms since the lock, all of it the check's while it runs, credited up to 5 s:
            // past the warm-up's 2 s at k = 71. Without the running check's credit it would stop at k = 21; without
            // the cap, never.
            assertEquals(lockHop + 71, stoppedAtHop)
            assertDelayedCopy(signal, out)
        } finally {
            release.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        }
        assertTrue("the warm-up stopped before any graph call", graphs.calls.isEmpty() && graphs.samples.isEmpty())
    }

    @Test
    fun `with no model nothing opens the stored voice, and with both the listen path still doesn't`() = runTest(timeout = TEST_TIMEOUT) {
        var opened = 0
        VoiceEnrolment.dir = { opened++; error("the store must not be opened here") }
        val dir = createModelDir()
        try {
            // Release builds today: no x7, no CAM++.
            assertFalse(VoiceIsolation.ready())
            assertNull(VoiceIsolation.isolatorOrNull())
            assertNull(VoiceEnrolment.ownerCheckOrNull())
            assertFalse(VoiceEnrolment.knownStored())
            VoiceEnrolment.prefetch()
            // Both models on the phone: what runs before the mic opens still reads nothing (#78); the check reads at the lock.
            VoiceIsolation.modelDir = dir
            SpeakerCheck.modelFile = File(dir, "campplus.onnx")
            assertNull(VoiceIsolation.isolatorOrNull()) // junk files: no isolator, but the check was made
            assertFalse(VoiceIsolation.ready())
            assertTrue(VoiceEnrolment.ownerCheckOrNull() is OwnerCheck)
            assertEquals(0, opened)
        } finally {
            VoiceEnrolment.dir = null
            VoiceIsolation.modelDir = null
            SpeakerCheck.modelFile = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun `with an enrolled voice the owner gets the stored print and someone else the live one`() {
        val stored = EnrolledVoice(VoicePrint(listOf(FloatBuffer.wrap(floatArrayOf(7f)))), unit(floatArrayOf(1f, 0f)))
        // The check's model stand-in: the owner's voice ID for the owner's audio, a far one for anyone else's.
        fun session(ownerSpeaks: Boolean): Pair<FakeGraphs, OwnerCheck> {
            val embedder = object : SpeakerEmbedder {
                override fun embed(audio: FloatArray) = if (ownerSpeaks) floatArrayOf(0.9f, 0.1f) else floatArrayOf(0.1f, 0.9f)
                override fun close() = Unit
            }
            val graphs = FakeGraphs()
            val check = OwnerCheck({ stored.copy() }, { embedder })
            val signal = speechLike()
            assertDelayedCopy(signal, run(isolator(graphs, storedVoice = check), signal))
            return graphs to check
        }
        val (ownerGraphs, ownerCheck) = session(ownerSpeaks = true)
        assertEquals(7f, ownerGraphs.voices.single().parts[0].get(0))
        assertTrue("no live enrol", ownerGraphs.samples.isEmpty())
        assertTrue(ownerCheck.outcome!!.startsWith("match"))

        val (otherGraphs, otherCheck) = session(ownerSpeaks = false)
        assertEquals(1, otherGraphs.samples.size)
        assertEquals("the live print", VoxLock.SAMPLE.toFloat(), otherGraphs.voices.single().parts[0].get(0))
        assertTrue(otherCheck.outcome!!.startsWith("other"))
    }

    @Test
    fun `a model that fails stops isolating, and no sample is lost`() {
        for (failAt in listOf(0, 30)) { // in the warm-up, and after it
            val iso = isolator(FakeGraphs(failAt = failAt))
            val signal = speechLike()
            val out = run(iso, signal)
            assertEquals("failed", iso.stopped)
            assertDelayedCopy(signal, out)
        }
    }

    /** The hop at which [iso] first [VoiceIsolator.locked] and first [VoiceIsolator.stopped], and its output, over [signal]. */
    private fun runWatched(iso: VoiceIsolator, signal: FloatArray, each: (Int) -> Unit = {}): Triple<Int, Int, FloatArray> {
        var lockedAtHop = -1
        var stoppedAtHop = -1
        val out = hops(signal).mapIndexed { i, hop ->
            iso.process(hop).also {
                if (lockedAtHop < 0 && iso.locked) lockedAtHop = i
                if (stoppedAtHop < 0 && iso.stopped != null) stoppedAtHop = i
                each(i)
            }
        }.reduce(FloatArray::plus)
        return Triple(lockedAtHop, stoppedAtHop, out)
    }

    @Test
    fun `after the switch, it stops when it can't keep up, judged from the switch on`() {
        // ~6.25 frames per 100 ms hop: 9.6 ms a frame is 60 % of real time, 4.8 ms is 30 %.
        val slow = FakeGraphs(nanosPerFrame = 9_600_000)
        val iso = isolator(slow, clock = { slow.now })
        val signal = speechLike()
        val (lockedAtHop, stoppedAtHop, out) = runWatched(iso, signal)
        assertEquals("too slow", iso.stopped)
        assertTrue("it switched first", iso.switchMillis != null)
        // The first window is the 2 s (20 hops) from the switch, the hop after the lock: the warm-up isn't in it.
        assertEquals(lockedAtHop + 20, stoppedAtHop)
        assertDelayedCopy(signal, out)

        val fine = FakeGraphs(nanosPerFrame = 4_800_000)
        val iso2 = isolator(fine, clock = { fine.now })
        run(iso2, speechLike())
        assertTrue(iso2.locked)
        assertNull(iso2.stopped)

        // A warm-up at 60 % of real time (under the warm-up's own limit) followed by a stream at 30 %: fine.
        val mixed = FakeGraphs(nanosPerFrame = 9_600_000)
        val iso3 = isolator(mixed, clock = { mixed.now })
        runWatched(iso3, speechLike()) { if (iso3.locked) mixed.nanosPerFrame = 4_800_000 }
        assertTrue(iso3.switchMillis != null)
        assertNull("judged on the stream after the switch", iso3.stopped)
    }

    @Test
    fun `a warm-up slower than half of real time gives up, between its graph calls`() {
        // Each graph call takes 100 frames, 1.6 s of audio. Before call m + 1 the job has taken m × 100 × nanosPerFrame
        // for 1.6 m s of audio, and gives up once that exceeds 2 s + 0.5 × 1.6 m s. (Round 1 allowed 2 s + 2 × the
        // audio, a load of 2: the 1.5 and 0.8 cases never gave up.) A 20 s lead makes a 24.5 s warm-up, 16 calls.
        data class Case(val load: Double, val lead: Double, val callsBeforeGivingUp: Int?)
        val cases = listOf(
            Case(2.5, 1.0, 1), // 4 s > 2.8 s before the second call
            Case(1.5, 1.0, 2), // 4.8 s > 3.6 s before the third (2.4 s ≤ 2.8 s before the second)
            Case(0.8, 20.0, 5), // 6.4 s > 6 s before the sixth (5.12 s ≤ 5.2 s before the fifth)
            Case(0.45, 20.0, null), // under half of real time: it never gives up, and the stream after it is fine
        )
        for (case in cases) {
            val graphs = FakeGraphs(nanosPerFrame = (case.load * 16_000_000).toLong()) // a frame is 16 ms of audio
            val iso = isolator(graphs, clock = { graphs.now })
            val signal = speechLike(lead = case.lead)
            val (lockedAtHop, stoppedAtHop, out) = runWatched(iso, signal)
            val want = case.callsBeforeGivingUp
            if (want != null) {
                assertEquals("$case", "too slow", iso.stopped)
                assertNull("$case never switched", iso.switchMillis)
                assertEquals("$case", List(want) { 100 }, graphs.calls)
                assertEquals("$case", lockedAtHop + 1, stoppedAtHop) // the inline job gave up at the lock; the next hop sees it
            } else {
                assertNull("$case", iso.stopped)
                assertTrue("$case switched", iso.switchMillis != null)
            }
            assertDelayedCopy(signal, out)
        }
    }

    @Test
    fun `a warm-up that gets no CPU is given up 2 s after the lock, on the clock, not on queued audio`() {
        val graphs = FakeGraphs()
        var job: (() -> Unit)? = null
        var now = 0L
        val iso = VoiceIsolator(graphs, runWarmUp = { job = it }, clock = { now })
        val signal = speechLike(cycles = 14)
        var lockHop = -1
        val (_, stoppedAtHop, out) = runWatched(iso, signal) { i ->
            if (lockHop < 0 && iso.locked) lockHop = i
            // A burst of 30 queued hops right after the lock takes no time: that isn't slowness.
            if (lockHop >= 0 && i > lockHop + 30) now += 100_000_000
        }
        assertEquals("too slow", iso.stopped)
        // 100 ms a hop from lockHop + 31 on, so hop lockHop + 31 + k sees k × 100 ms: past 2 s at k = 21.
        assertEquals(lockHop + 31 + 21, stoppedAtHop)
        assertDelayedCopy(signal, out)
        job!!() // the thread finally runs: it stops before its first graph call
        assertTrue(graphs.calls.isEmpty())
        assertTrue(graphs.samples.isEmpty())
    }

    @Test
    fun `after the switch the audio is the model's, faded in over 160 samples`() {
        val graphs = FakeGraphs(scale = 0.5f)
        val iso = isolator(graphs)
        val signal = speechLike()
        val (lockedAtHop, _, out) = runWatched(iso, signal)
        assertNull(iso.stopped)
        val switchAt = (lockedAtHop + 1) * HOP // inline: the hop after the lock is the first isolated one
        val d = VoiceIsolator.LATENCY
        for (n in 0 until out.size - d) {
            val x = signal[n]
            val want = when {
                n < switchAt -> x
                n < switchAt + LiveVoxLock.FADE -> {
                    val r = (n - switchAt + 1).toFloat() / LiveVoxLock.FADE
                    r * 0.5f * x + (1 - r) * x
                }
                else -> 0.5f * x
            }
            assertEquals("sample $n", want, out[n + d], 1e-6f)
        }
    }

    @Test
    fun `a stop fades back from the model's audio to the input over 160 samples`() {
        val graphs = FakeGraphs(scale = 0.5f)
        val iso = isolator(graphs)
        val signal = speechLike()
        val stopHop = 60
        val (lockedAtHop, _, out) = runWatched(iso, signal) { i -> if (i == stopHop) iso.stop("noise reduction stopped") }
        assertTrue(lockedAtHop + 1 < stopHop)
        val d = VoiceIsolator.LATENCY
        val fade = LiveVoxLock.FADE
        // The fade ends where the stream's output did, up to NFFT − 1 samples before the input at the stop.
        val nIn = (stopHop + 1) * HOP
        fun matches(end: Int): Boolean = ((lockedAtHop + 1) * HOP + fade until out.size - d).all { n ->
            val x = signal[n]
            val want = when {
                n < end - fade -> 0.5f * x
                n < end -> {
                    val r = (n - (end - fade) + 1).toFloat() / fade
                    (1 - r) * 0.5f * x + r * x
                }
                else -> x
            }
            abs(want - out[n + d]) <= 1e-6f
        }
        val ends = (nIn - VoxLock.NFFT + 1..nIn).filter(::matches)
        assertEquals("one place the fade fits: $ends", 1, ends.size)
    }

    @Test
    fun `a model that fails after the switch fades back too`() {
        val graphs = FakeGraphs(failAt = 25, scale = 0.5f) // hop 76: inside a loud part, 7.6 s in
        val iso = isolator(graphs)
        val signal = speechLike()
        val (_, stoppedAtHop, out) = runWatched(iso, signal)
        assertEquals("failed", iso.stopped)
        val d = VoiceIsolator.LATENCY
        // From the failed hop on, the input; just before it, a ramp from half to whole.
        val failedAt = stoppedAtHop * HOP
        for (n in failedAt until out.size - d) assertEquals("sample $n", signal[n], out[n + d], 1e-6f)
        val ratios = (failedAt - LiveVoxLock.FADE - VoxLock.NFFT until failedAt).filter { abs(signal[it]) > 0.02f }.map { out[it + d] / signal[it] }
        assertTrue("a ramp, not a step: ${ratios.size} ratios", ratios.any { it > 0.55f && it < 0.95f })
    }
    @Test
    fun `while the warm-up runs elsewhere the audio passes through, then the stream catches up seamlessly`() {
        val graphs = FakeGraphs()
        var job: (() -> Unit)? = null
        val iso = VoiceIsolator(graphs, runWarmUp = { job = it })
        val signal = speechLike()
        val all = hops(signal)
        val out = ArrayList<FloatArray>()
        var lockHop = -1
        for ((i, hop) in all.withIndex()) {
            out += iso.process(hop)
            if (lockHop < 0 && iso.locked) lockHop = i
            if (lockHop >= 0 && i == lockHop + 8) {
                assertTrue("nothing ran on this thread", graphs.calls.isEmpty())
                assertNull(iso.switchMillis)
                job!!() // the warm-up finishes 8 hops after the lock
            }
        }
        assertTrue(graphs.calls.isNotEmpty())
        assertTrue(iso.switchMillis != null)
        assertNull(iso.stopped)
        assertDelayedCopy(signal, out.reduce(FloatArray::plus))
        // The stream saw every sample from the warm-up's start on: the warm-up's frames plus the catch-up's.
        val streamFrames = graphs.calls.sum()
        assertTrue(streamFrames >= (88_000 + (all.size - lockHop - 1) * HOP) / 256 - 2)
    }

    @Test
    fun `closed during the warm-up, the warm-up stops at its next graph call`() {
        val graphs = FakeGraphs()
        var job: (() -> Unit)? = null
        val iso = VoiceIsolator(graphs, runWarmUp = { job = it })
        for (hop in hops(speechLike())) {
            iso.process(hop)
            if (iso.locked) break
        }
        iso.close()
        job!!()
        assertTrue(graphs.calls.isEmpty())
        assertTrue("no enrol after close", graphs.samples.isEmpty())
    }

    @Test
    fun `on its own thread, the warm-up hands over and the audio stays whole`() {
        val graphs = FakeGraphs()
        val done = CountDownLatch(1)
        val iso = VoiceIsolator(graphs, runWarmUp = { job -> thread(name = "test-warm-up") { try { job() } finally { done.countDown() } } })
        val signal = speechLike()
        var lockHop = -1
        try {
            val (_, _, out) = runWatched(iso, signal) { i ->
                if (lockHop < 0 && iso.locked) lockHop = i
                // The capture thread pushes on meanwhile; three hops after the lock it waits for the job.
                if (lockHop >= 0 && i == lockHop + 3) assertTrue("warm-up done", done.await(30, TimeUnit.SECONDS))
            }
            assertTrue("switched", iso.switchMillis != null)
            assertNull(iso.stopped)
            assertDelayedCopy(signal, out)
        } finally {
            iso.close()
        }
    }

    /** A [ThreadPriority] that counts raises and restores, per thread too: [raisedHere] between the two. */
    private class RecordingPriority : ThreadPriority {
        private val depth = ThreadLocal.withInitial { 0 }
        val raises = AtomicInteger()
        val restores = AtomicInteger()
        val raisedHere: Boolean get() = depth.get() > 0

        override fun raise(): Int {
            raises.incrementAndGet()
            depth.set(depth.get() + 1)
            return 0
        }

        override fun restore(previous: Int) {
            restores.incrementAndGet()
            depth.set(depth.get() - 1)
        }
    }

    /** [inner], noting each graph call's thread and whether [priority] had raised it. */
    private class WatchedGraphs(private val inner: FakeGraphs, private val priority: RecordingPriority) : VoxLockGraphs by inner {
        val unraised = AtomicInteger()
        val threads: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private fun note() {
            if (!priority.raisedHere) unraised.incrementAndGet()
            threads += Thread.currentThread().name
        }

        override fun enroll(sample: FloatArray): VoicePrint = inner.enroll(sample).also { note() }

        override fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray {
            note()
            return inner.chunk(wav, voice, h, c)
        }
    }

    @Test
    fun `x7's work on the capture thread runs raised, given back after every hop, also when the model throws`() {
        val priority = RecordingPriority()
        val graphs = WatchedGraphs(FakeGraphs(failAt = 30), priority)
        val iso = VoiceIsolator(graphs, runWarmUp = { it() }, priority = priority)
        var raisesAtStop = -1
        for (hop in hops(speechLike(cycles = 20))) {
            iso.process(hop)
            assertFalse("given back after the hop", priority.raisedHere)
            if (raisesAtStop < 0 && iso.stopped != null) raisesAtStop = priority.raises.get()
        }
        assertEquals("failed", iso.stopped)
        assertEquals("every graph call ran raised", 0, graphs.unraised.get())
        assertTrue(raisesAtStop > 0)
        assertEquals("none after the stop", raisesAtStop, priority.raises.get())
        assertEquals(priority.raises.get(), priority.restores.get())
    }

    @Test
    fun `the default warm-up thread runs raised`() {
        val priority = RecordingPriority()
        val graphs = WatchedGraphs(FakeGraphs(), priority)
        val iso = VoiceIsolator(graphs, priority = priority)
        try {
            for (hop in hops(speechLike(cycles = 8))) {
                iso.process(hop)
                if (iso.locked) Thread.sleep(5) // the warm-up runs on its own thread meanwhile
            }
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (iso.switchMillis == null && iso.stopped == null && System.nanoTime() < end) {
                iso.process(FloatArray(HOP))
                Thread.sleep(5)
            }
            assertNull(iso.stopped)
            assertTrue("switched", iso.switchMillis != null)
            assertTrue(graphs.threads.toString(), "VoiceIsolation-warm-up" in graphs.threads)
            assertEquals("every graph call ran raised", 0, graphs.unraised.get())
        } finally {
            iso.close()
        }
    }

    @Test
    fun `stopped by the caller, it passes everything through from there`() {
        val iso = isolator(FakeGraphs())
        val signal = speechLike()
        val out = hops(signal).mapIndexed { i, hop -> iso.process(hop).also { if (i == 60) iso.stop("noise reduction stopped") } }
            .reduce(FloatArray::plus)
        assertEquals("noise reduction stopped", iso.stopped)
        assertDelayedCopy(signal, out)
    }

    @Test
    fun `voice isolation is off by default`() {
        assertNull(VoiceIsolation.modelDir)
        assertFalse(VoiceIsolation.hasModel())
        assertFalse(VoiceIsolation.ready())
        assertFalse(VoiceIsolation.loadNow())
        assertNull(VoiceIsolation.isolatorOrNull())
        for (language in listOf("en", "en-US", "fr", "", null)) assertFalse("$language", VoiceIsolation.forSession(language, true, 1.0))
    }

    @Test
    fun `with the model, English beside noise reduction on a fast enough phone`() {
        val dir = createModelDir()
        try {
            VoiceIsolation.modelDir = dir
            assertTrue(VoiceIsolation.hasModel())
            for (on in listOf("en", "en-GB", "EN_us")) assertTrue(on, VoiceIsolation.forSession(on, true, 0.56))
            for (off in listOf("fr", "de", "es", "", null)) assertFalse("$off", VoiceIsolation.forSession(off, true, 1.0))
            assertFalse("only beside DF3", VoiceIsolation.forSession("en", false, 1.0))
            assertFalse("speed not measured yet", VoiceIsolation.forSession("en", true, null))
            assertFalse("too slow", VoiceIsolation.forSession("en", true, VoiceIsolation.MIN_SPEED_FACTOR - 0.01))
            assertTrue(VoiceIsolation.forSession("en", true, VoiceIsolation.MIN_SPEED_FACTOR))
            File(dir, VoiceIsolation.CHUNK_FILE).delete()
            assertFalse("one file missing is no model", VoiceIsolation.forSession("en", true, 1.0))
        } finally {
            VoiceIsolation.modelDir = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the slow-phone gate passes a Pixel 6a and stops phones much slower`() {
        val pixel6a = 157.0 / 282 // SpeedBudget.speedFactor of the 6a's probe, 282 ms
        assertTrue(VoiceIsolation.fastEnough(pixel6a))
        assertTrue(VoiceIsolation.fastEnough(1.0))
        assertFalse(VoiceIsolation.fastEnough(157.0 / 400))
        assertFalse(VoiceIsolation.fastEnough(null))
    }

    @Test
    fun `model files that won't load give no isolator, and the session runs DF3 alone`() = runTest(timeout = TEST_TIMEOUT) {
        val dir = createModelDir()
        try {
            VoiceIsolation.modelDir = dir
            assertTrue(VoiceIsolation.forSession("en", true, 1.0))
            assertNull(VoiceIsolation.isolatorOrNull())
            assertFalse(VoiceIsolation.ready()) // the failed load is remembered, not retried per session
            assertFalse(VoiceIsolation.loadNow())
            val raw = List(4) { noise(HOP, 0.01, it) }
            val got = mutableListOf<FloatArray>()
            micSession(
                { _, _ -> FakeMic(script = raw.map { it.copyOf() }, endAfterScript = true) },
                isStopRequested = { false },
                noiseReduction = true,
                newDenoiser = { Df3Denoiser(FakeDf3()) },
                voiceIsolation = true,
            ) { queue, _, _ -> for (h in queue) got += h.audio }.toList()
            val pre = HopPreprocessor(hasPlatformAgc = true, denoiser = Df3Denoiser(FakeDf3()))
            for (i in raw.indices) assertArrayEquals("hop $i", pre.process(raw[i].copyOf()).audio, got[i], 0f)
        } finally {
            VoiceIsolation.modelDir = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun `isolation runs after SoftAgc and before DF3, and preGain stays before all of them`() {
        val signal = speechLike(cycles = 8)
        val pre = HopPreprocessor(hasPlatformAgc = false, denoiser = Df3Denoiser(FakeDf3()), isolator = isolator(FakeGraphs()))
        assertTrue(pre.isolates)
        val highPass = AudioPreprocessor()
        val agc = SoftAgc()
        val iso = isolator(FakeGraphs())
        val df3 = Df3Denoiser(FakeDf3())
        for ((i, raw) in hops(signal).withIndex()) {
            val filtered = highPass.process(raw.copyOf())
            val hop = pre.process(raw.copyOf())
            assertArrayEquals("hop $i", df3.process(iso.process(agc.process(filtered.copyOf()))), hop.audio, 0f)
        }
    }

    @Test
    fun `preGain trails the filtered input as the audio does, also after DF3 fails`() {
        val signal = speechLike(cycles = 8)
        val failHop = 40
        val pre = HopPreprocessor(hasPlatformAgc = false, denoiser = Df3Denoiser(FakeDf3(failAt = failHop)), isolator = isolator(FakeGraphs()))
        val highPass = AudioPreprocessor()
        val filtered = ArrayList<FloatArray>()
        val preGain = ArrayList<FloatArray>()
        val delays = ArrayList<Int>()
        for (raw in hops(signal)) {
            filtered += highPass.process(raw.copyOf())
            preGain += pre.process(raw.copyOf()).preGain
            delays += pre.audioDelay
        }
        assertFalse(pre.denoises)
        val full = delays[0]
        assertTrue("isolator and DF3 delays: $full", full > VoiceIsolator.LATENCY + Df3Denoiser.MODEL_DELAY)
        assertEquals(VoiceIsolator.LATENCY, delays.last())
        // DF3 runs one graph call per hop, so it fails on hop failHop: from there only the isolator's delay is left.
        val firstShort = delays.indexOfFirst { it != full }
        assertEquals(failHop, firstShort)
        val f = filtered.reduce(FloatArray::plus)
        val g = preGain.reduce(FloatArray::plus)
        for (n in g.indices) {
            val delay = if (n < firstShort * HOP) full else VoiceIsolator.LATENCY
            assertEquals("sample $n", if (n >= delay) f[n - delay] else 0f, g[n], 0f)
        }
    }

    @Test
    fun `a denoiser that fails stops the isolator too`() {
        val iso = isolator(FakeGraphs())
        val pre = HopPreprocessor(hasPlatformAgc = true, denoiser = Df3Denoiser(FakeDf3(failAt = 3)), isolator = iso)
        repeat(6) { pre.process(noise(HOP, 0.05, it)) }
        assertFalse(pre.denoises)
        assertFalse(pre.isolates)
        assertEquals("noise reduction stopped", iso.stopped)
    }

    @Test
    fun `off, every hop is today's, bit for bit`() {
        for (platformAgc in listOf(false, true)) {
            val pre = HopPreprocessor(platformAgc, denoiser = null, isolator = null)
            assertFalse(pre.isolates)
            val highPass = AudioPreprocessor()
            val agc = if (platformAgc) null else SoftAgc()
            for ((i, raw) in hops(speechLike(cycles = 4)).withIndex()) {
                val filtered = highPass.process(raw.copyOf())
                val expected = agc?.process(filtered.copyOf()) ?: filtered
                val hop = pre.process(raw.copyOf())
                assertArrayEquals("hop $i", expected, hop.audio, 0f)
                assertArrayEquals(filtered, hop.preGain, 0f)
            }
        }
    }

    @Test
    fun `a session isolates only beside a loaded denoiser, and only a live mic`() = runTest(timeout = TEST_TIMEOUT) {
        val raw = hops(speechLike(cycles = 2))
        // (noise reduction, the denoiser loads, live) to the isolator being made and used
        val cases = listOf(
            Triple(true, true, true) to true,
            Triple(false, true, true) to false,
            Triple(true, false, true) to false,
            Triple(true, true, false) to false,
        )
        for ((case, wantIsolated) in cases) {
            val (noiseReduction, loads, live) = case
            var made = 0
            val got = mutableListOf<FloatArray>()
            micSession(
                { _, _ -> FakeMic(script = raw.map { it.copyOf() }, endAfterScript = true, live = live) },
                isStopRequested = { false },
                noiseReduction = noiseReduction,
                newDenoiser = { if (loads) Df3Denoiser(FakeDf3(gain = 1f)) else null },
                voiceIsolation = true,
                newIsolator = { made++; isolator(FakeGraphs()) },
            ) { queue, _, _ -> for (h in queue) got += h.audio }.toList()
            val df3 = if (noiseReduction && loads && live) Df3Denoiser(FakeDf3(gain = 1f)) else null
            val pre = HopPreprocessor(true, df3, if (wantIsolated) isolator(FakeGraphs()) else null)
            assertEquals("$case", raw.size, got.size)
            for (i in raw.indices) assertArrayEquals("$case hop $i", pre.process(raw[i].copyOf()).audio, got[i], 0f)
            // Made whenever DF3 loaded (before the mic opens, when liveness isn't known yet), used only on a live mic.
            assertEquals("$case", if (noiseReduction && loads) 1 else 0, made)
        }
    }

    /** A folder with two files named as the model's, holding junk (enough for [VoiceIsolation.hasModel]; they won't load). */
    private fun createModelDir(): File = File.createTempFile("x7-model", "").let { f ->
        f.delete()
        f.mkdirs()
        File(f, VoiceIsolation.ENROLL_FILE).writeText("not an ONNX model")
        File(f, VoiceIsolation.CHUNK_FILE).writeText("not an ONNX model")
        f
    }

    private companion object {
        const val HOP = StreamingSession.MIC_HOP_SAMPLES
    }
}
