package app.marmalade.stt.benchmark

import app.marmalade.stt.speech.Df3Denoiser
import app.marmalade.stt.speech.Df3Graph
import app.marmalade.stt.speech.FakeMic
import app.marmalade.stt.speech.HOP
import app.marmalade.stt.speech.MIC_SAMPLE_RATE
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.MicCaptureException
import app.marmalade.stt.speech.NoiseReduction
import app.marmalade.stt.speech.VoiceIsolator
import app.marmalade.stt.speech.VoicePrint
import app.marmalade.stt.speech.VoxLockGraphs
import app.marmalade.stt.speech.TEST_TIMEOUT
import app.marmalade.stt.speech.NearSilence
import app.marmalade.stt.speech.loudHop
import app.marmalade.stt.speech.quietHop
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TakeRecorderTest {

    /** A mic that yields [hop]-filled hops as fast as they are read, for ever, until closed. */
    private class EndlessMic(
        private val hop: FloatArray,
        override val hasPlatformAgc: Boolean = true,
    ) : MicCapture {
        @Volatile
        var closed = false
        var hopsRead = 0

        override val hops: Flow<FloatArray> = flow {
            while (!closed) {
                hopsRead++
                emit(hop.copyOf())
            }
        }

        override fun close() {
            closed = true
        }
    }

    private fun record(recorder: TakeRecorder, onProgress: (Float, Float) -> Unit = { _, _ -> }) =
        runBlocking { withTimeout(TEST_TIMEOUT) { recorder.record(onProgress = onProgress) } }.samples

    @Test
    fun `a take is capped at 30 seconds of samples and the mic is closed`() {
        val mic = EndlessMic(loudHop)
        val elapsed = mutableListOf<Float>()
        val take = record(TakeRecorder({ _, _ -> mic })) { _, e -> elapsed += e }

        assertEquals(TakeRecorder.MAX_TAKE_SECONDS * MIC_SAMPLE_RATE, take.size)
        // Stops on the hop that fills the take, without reading another.
        assertEquals(TakeRecorder.MAX_TAKE_SECONDS * MIC_SAMPLE_RATE / HOP, mic.hopsRead)
        assertTrue(mic.closed)
        assertEquals(TakeRecorder.MAX_TAKE_SECONDS.toFloat(), elapsed.last(), 1e-3f)
    }

    @Test
    fun `a partial last hop is cut to the cap`() {
        val mic = EndlessMic(loudHop)
        val take = record(TakeRecorder({ _, _ -> mic }, maxSamples = 2 * HOP + 100))
        assertEquals(2 * HOP + 100, take.size)
        assertEquals(3, mic.hopsRead)
    }

    @Test
    fun `stop ends the take early with what was heard`() {
        lateinit var recorder: TakeRecorder
        val mic = FakeMic(script = List(5) { loudHop }, afterScript = { recorder.stop() })
        recorder = TakeRecorder({ _, _ -> mic })
        val take = record(recorder)

        // The five scripted hops; the hop read after stop() is dropped.
        assertEquals(5 * HOP, take.size)
        assertTrue(mic.closed)
    }

    @Test
    fun `with noise reduction the mic opens without the platform noise suppressor (169)`() {
        val passThrough = object : Df3Graph {
            override val stateSize = 1
            override fun run(audio: FloatArray, state: FloatArray) = audio
        }
        var platformNs: Boolean? = null
        val recorder = TakeRecorder({ _, ns ->
            platformNs = ns
            FakeMic(script = listOf(loudHop), endAfterScript = true)
        }, newDenoiser = { Df3Denoiser(passThrough) })
        val take = runBlocking { withTimeout(TEST_TIMEOUT) { recorder.record(noiseReduction = true) { _, _ -> } } }
        assertEquals(false, platformNs)
        assertEquals(HOP, take.samples.size)
    }

    @Test
    fun `voice isolation runs only beside a denoiser, and every hop reaches the take (188)`() {
        val passThrough = object : Df3Graph {
            override val stateSize = 1
            override fun run(audio: FloatArray, state: FloatArray) = audio
        }
        // Never locks on three hops, so it never runs a graph: the isolator only delays the audio.
        val graphs = object : VoxLockGraphs {
            override val hop = 256
            override val stateSize = 1
            override fun enroll(sample: FloatArray): VoicePrint = error("no lock expected")
            override fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray = error("no lock expected")
        }
        for (noiseReduction in listOf(true, false)) {
            var made = 0
            val recorder = TakeRecorder(
                { _, _ -> FakeMic(script = List(3) { loudHop.copyOf() }, endAfterScript = true) },
                newDenoiser = { Df3Denoiser(passThrough) },
                newIsolator = { made++; VoiceIsolator(graphs) },
            )
            val take = runBlocking { withTimeout(TEST_TIMEOUT) { recorder.record(noiseReduction = noiseReduction, voiceIsolation = true) { _, _ -> } } }
            assertEquals("noiseReduction=$noiseReduction", if (noiseReduction) 1 else 0, made)
            assertEquals(3 * HOP, take.samples.size)
            // With DF3 (and the isolator) the take before them comes along, lined up with the delayed audio.
            assertEquals(noiseReduction, take.preGain !== take.samples)
            assertEquals(3 * HOP, take.preGain.size)
        }
    }

    @Test
    fun `a noise reduction model that won't load keeps the platform noise suppressor (169)`() {
        val model = File.createTempFile("df3-broken", ".onnx").apply { writeText("not an ONNX model") }
        try {
            NoiseReduction.modelFile = model
            var platformNs: Boolean? = null
            val recorder = TakeRecorder({ _, ns ->
                platformNs = ns
                FakeMic(script = listOf(loudHop), endAfterScript = true)
            })
            val take = runBlocking { withTimeout(TEST_TIMEOUT) { recorder.record(noiseReduction = true) { _, _ -> } } }
            assertEquals(true, platformNs)
            assertEquals(HOP, take.samples.size) // no denoiser: the hop is kept as it is
        } finally {
            NoiseReduction.modelFile = null
            model.delete()
        }
    }

    @Test
    fun `the mic is opened like a live session and closed when it fails`() {
        var opened: Pair<Int, Boolean>? = null
        val mic = FakeMic(script = listOf(loudHop), failAfterScript = MicCaptureException("gone"))
        val recorder = TakeRecorder({ hop, platformNs ->
            opened = hop to platformNs
            mic
        })
        try {
            record(recorder)
            fail("expected the mic failure")
        } catch (e: MicCaptureException) {
            assertEquals("gone", e.message)
        }
        assertEquals(HOP to true, opened)
        assertTrue(mic.closed)
    }

    @Test
    fun `hops are high-passed like the live session, so a DC offset decays`() {
        val dc = FloatArray(HOP) { 0.5f }
        val mic = EndlessMic(dc)
        val take = record(TakeRecorder({ _, _ -> mic }, maxSamples = 5 * HOP))

        // The raw input is a constant 0.5; after the 100 Hz high-pass the
        // tail (half a second in) is essentially zero.
        assertFalse(take.all { it == 0.5f })
        val tail = take.copyOfRange(take.size - HOP, take.size)
        assertTrue("tail should be ~0, max was ${tail.maxOf { abs(it) }}", tail.all { abs(it) < 1e-3f })
    }

    @Test
    fun `progress reports the level in dBFS and the seconds so far`() {
        val mic = EndlessMic(loudHop)
        val progress = mutableListOf<Pair<Float, Float>>()
        record(TakeRecorder({ _, _ -> mic }, maxSamples = 3 * HOP)) { db, e -> progress += db to e }

        assertEquals(listOf(0.1f, 0.2f, 0.3f), progress.map { it.second })
        // The 8 kHz square at 0.5 passes the high-pass: about -6 dBFS.
        progress.forEach { assertEquals(-6f, it.first, 0.5f) }
    }

    @Test
    fun `without a platform AGC the take gets the live session's soft AGC and says so`() {
        fun take(platformAgc: Boolean) = runBlocking {
            withTimeout(TEST_TIMEOUT) {
                TakeRecorder({ _, _ -> EndlessMic(quietHop, hasPlatformAgc = platformAgc) }, maxSamples = 3 * HOP)
                    .record { _, _ -> }
            }
        }
        val plain = take(platformAgc = true)
        val gained = take(platformAgc = false)

        assertFalse(plain.softAgc)
        assertTrue(gained.softAgc)
        // A -60 dBFS hop at mic open gets the full +20 dB, as in SoftAgcTest's session case.
        val first = { t: RecordedTake -> NearSilence.rmsDb(t.samples.copyOfRange(0, HOP)) }
        assertEquals(20f, first(gained) - first(plain), 0.5f)
        // The take before the gain comes along, for near-silence (#144); without the gain it is the take.
        assertTrue(plain.preGain === plain.samples)
        assertArrayEquals(plain.samples, gained.preGain, 0f)
    }

    @Test
    fun `wiping a take zeroes both copies`() {
        val gained = RecordedTake(FloatArray(HOP) { 0.5f }, preGain = FloatArray(HOP) { 0.1f }, softAgc = true)
        gained.wipe()
        assertTrue(gained.samples.all { it == 0f })
        assertTrue(gained.preGain.all { it == 0f })

        val plain = FloatArray(HOP) { 0.5f }.let { RecordedTake(it, preGain = it, softAgc = false) }
        plain.wipe()
        assertTrue(plain.samples.all { it == 0f })
    }
}
