package app.marmalade.stt.speech

import app.marmalade.stt.speech.Df3Denoiser.Companion.FRAME
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * [Df3Denoiser] (#169) with a stand-in graph: hop sizes, the frame batching,
 * the delay, libDF's silent-frame rule, the state; its place in
 * [HopPreprocessor], bit for bit today's audio when off; and [NoiseReduction]'s
 * rule for which sessions run it, off by default.
 */
class Df3DenoiserTest {

    /**
     * Passes its input through (times [gain]); records the frames per call; counts frames in state[0], which the
     * denoiser must carry. Throws on call number [failAt] (from 0), as a model that fails mid-session.
     */
    private class FakeGraph(private val gain: Float = 1f, private val failAt: Int = -1) : Df3Graph {
        override val stateSize = 3
        val calls = mutableListOf<Int>()
        var state: FloatArray? = null

        override fun run(audio: FloatArray, state: FloatArray): FloatArray {
            assertEquals(0, audio.size % FRAME)
            if (calls.size == failAt) throw IllegalStateException("model failed")
            this.state = state
            calls += audio.size / FRAME
            state[0] += (audio.size / FRAME).toFloat()
            return FloatArray(audio.size) { audio[it] * gain }
        }
    }

    private fun noise(seed: Int, amplitude: Double = 0.1): FloatArray {
        val rng = Random(seed)
        return FloatArray(HOP) { ((rng.nextDouble() * 2 - 1) * amplitude).toFloat() }
    }

    private fun sine(hops: Int, hz: Double, amplitude: Double) =
        FloatArray(hops * HOP) { (amplitude * sin(2 * PI * hz * it / MIC_SAMPLE_RATE)).toFloat() }

    private fun hops(signal: FloatArray) = (signal.indices step HOP).map { signal.copyOfRange(it, it + HOP) }

    @Test
    fun `every hop comes back whole, ten frames per call once it runs`() {
        val graph = FakeGraph()
        val d = Df3Denoiser(graph)
        repeat(40) { assertEquals(HOP, d.process(noise(it)).size) }
        // The first hop's 48 kHz audio is short of ten frames (the up-sampler's reach); every later hop has ten.
        assertEquals(9, graph.calls.first())
        assertEquals(List(39) { 10 }, graph.calls.drop(1))
        assertEquals(178, d.padding)
    }

    @Test
    fun `a pass-through graph gives the input back, padding samples late`() {
        val input = sine(30, 440.0, 0.3)
        val d = Df3Denoiser(FakeGraph())
        val out = hops(input).flatMap { d.process(it).asIterable() }.toFloatArray()
        assertTrue(out.copyOf(d.padding).all { it == 0f })
        var worst = 0f
        for (n in HOP until input.size - d.padding - HOP) worst = maxOf(worst, abs(out[n + d.padding] - input[n]))
        assertTrue("16 -> 48 -> 16 kHz round trip error $worst", worst < 2e-3f)
    }

    @Test
    fun `frames below -70 dBFS skip the model, come out as zeros and leave its state alone`() {
        val graph = FakeGraph(gain = 2f)
        val d = Df3Denoiser(graph)
        // -80 dBFS: mean square 5e-9, under libDF's 1e-7.
        for (hop in hops(sine(10, 300.0, 1.4e-4))) assertTrue(d.process(hop).all { it == 0f })
        assertTrue(graph.calls.isEmpty())
        // -20 dBFS: every frame reaches the model, and its state counts them.
        repeat(10) { d.process(noise(100 + it)) }
        assertTrue(graph.calls.isNotEmpty())
        assertEquals(graph.calls.sum().toFloat(), graph.state!![0])
    }

    @Test
    fun `a hop half silent sends only its loud frames`() {
        val graph = FakeGraph()
        val d = Df3Denoiser(graph)
        repeat(3) { d.process(noise(it)) }
        val half = noise(9).also { it.fill(0f, 0, HOP / 2) }
        d.process(half)
        // This call's ten frames start 160 samples before the hop (the frame remainder). Three lie wholly
        // in the silent half; the two at its edges catch the resampler's reach into the noise.
        assertEquals(7, graph.calls.last())
    }

    @Test
    fun `noise reduction is off by default`() {
        assertNull(NoiseReduction.modelFile)
        assertNull(NoiseReduction.denoiserOrNull())
        for (language in listOf("en", "en-US", "es", "ta", "fr", "", null)) assertFalse("$language", NoiseReduction.forSession(language))
    }

    @Test
    fun `with the model, a session follows the language's default`() {
        val model = File.createTempFile("df3", ".onnx")
        try {
            NoiseReduction.modelFile = model
            for (on in listOf("en", "iw", "pt-BR")) assertTrue(on, NoiseReduction.forSession(on))
            for (off in listOf("fr", "tr", "", null)) assertFalse("$off", NoiseReduction.forSession(off))
            model.delete()
            assertFalse("a file that isn't there is no model", NoiseReduction.forSession("en"))
        } finally {
            NoiseReduction.modelFile = null
            model.delete()
        }
    }

    @Test
    fun `a session with noise reduction opens its mic without the platform noise suppressor, once the model has loaded`() = runTest(timeout = TEST_TIMEOUT) {
        // (noise reduction, the model loads) to the platform suppressor attached
        val cases = mapOf((false to true) to true, (true to true) to false, (true to false) to true)
        for ((case, wantNs) in cases) {
            val (noiseReduction, loads) = case
            var platformNs: Boolean? = null
            val mic = FakeMic(script = List(3) { noise(it) }, endAfterScript = true)
            var hops = 0
            micSession(
                { _, ns -> platformNs = ns; mic },
                isStopRequested = { false },
                noiseReduction = noiseReduction,
                newDenoiser = { if (loads) Df3Denoiser(FakeGraph()) else null },
            ) { queue, _, _ ->
                for (h in queue) hops++
            }.toList()
            assertEquals("$case", wantNs, platformNs)
            assertEquals(3, hops)
        }
    }

    @Test
    fun `a model file that won't load gives no denoiser, and the session keeps the platform noise suppressor`() = runTest(timeout = TEST_TIMEOUT) {
        val model = File.createTempFile("df3-broken", ".onnx").apply { writeText("not an ONNX model") }
        try {
            NoiseReduction.modelFile = model
            assertTrue("the language's default still says on", NoiseReduction.forSession("en"))
            assertNull(NoiseReduction.denoiserOrNull())
            assertFalse(NoiseReduction.ready()) // the failed load is remembered, not retried per session
            val raw = List(3) { noise(it) }
            var platformNs: Boolean? = null
            val got = mutableListOf<FloatArray>()
            val mic = FakeMic(script = raw.map { it.copyOf() }, endAfterScript = true)
            micSession({ _, ns -> platformNs = ns; mic }, isStopRequested = { false }, noiseReduction = true) { queue, _, _ ->
                for (h in queue) got += h.audio
            }.toList()
            assertEquals(true, platformNs)
            val pre = HopPreprocessor(hasPlatformAgc = true)
            for (i in raw.indices) assertArrayEquals("hop $i is today's", pre.process(raw[i].copyOf()).audio, got[i], 0f)
        } finally {
            NoiseReduction.modelFile = null
            model.delete()
        }
    }

    @Test
    fun `a denoiser that fails mid-session is dropped and the hops go on without it`() = runTest(timeout = TEST_TIMEOUT) {
        val raw = List(6) { noise(it, amplitude = 0.01) }
        val got = mutableListOf<FloatArray>()
        val mic = FakeMic(script = raw.map { it.copyOf() }, endAfterScript = true)
        micSession(
            { _, _ -> mic },
            isStopRequested = { false },
            noiseReduction = true,
            newDenoiser = { Df3Denoiser(FakeGraph(gain = 0.5f, failAt = 2)) },
        ) { queue, _, _ ->
            for (h in queue) got += h.audio
        }.toList() // no MicCaptureException: the session carries on
        val highPass = AudioPreprocessor()
        val reference = Df3Denoiser(FakeGraph(gain = 0.5f))
        val expected = raw.mapIndexed { i, hop ->
            val filtered = highPass.process(hop.copyOf())
            if (i < 2) reference.process(filtered) else filtered // hop 2 failed: it and the rest pass uncleaned
        }
        assertEquals(expected.size, got.size)
        for (i in expected.indices) assertArrayEquals("hop $i", expected[i], got[i], 0f)

        val pre = HopPreprocessor(hasPlatformAgc = true, denoiser = Df3Denoiser(FakeGraph(failAt = 0)))
        assertTrue(pre.denoises)
        pre.process(noise(0, amplitude = 0.01))
        assertFalse(pre.denoises)
    }

    @Test
    fun `with noise reduction a live mic's hops go through the denoiser, a caller's stream doesn't`() = runTest(timeout = TEST_TIMEOUT) {
        val raw = List(5) { noise(it, amplitude = 0.01) }
        for (live in listOf(true, false)) {
            val mic = FakeMic(script = raw.map { it.copyOf() }, endAfterScript = true, live = live)
            val got = mutableListOf<FloatArray>()
            micSession(
                { _, _ -> mic },
                isStopRequested = { false },
                noiseReduction = true,
                newDenoiser = { Df3Denoiser(FakeGraph(gain = 0.5f)) },
            ) { queue, _, _ ->
                for (h in queue) got += h.audio
            }.toList()
            val pre = HopPreprocessor(hasPlatformAgc = true, denoiser = if (live) Df3Denoiser(FakeGraph(gain = 0.5f)) else null)
            val expected = raw.map { pre.process(it.copyOf()).audio }
            assertEquals(expected.size, got.size)
            for (i in expected.indices) assertArrayEquals("live=$live hop $i", expected[i], got[i], 0f)
        }
    }

    @Test
    fun `the old language tags Android reports count as the new ones`() {
        // Hebrew phones may report iw, Norwegian ones no: both on, as he and nb.
        for (tag in listOf("iw", "iw-IL", "iw_IL", "he-IL", "no", "no-NO", "nb_NO")) assertTrue(tag, NoiseReduction.onByDefault(tag))
        // in (Indonesian, which lost on SVQ) and ji (Yiddish, untested) stay off, as id and yi.
        for (tag in listOf("in", "in-ID", "id", "ji", "yi")) assertFalse(tag, NoiseReduction.onByDefault(tag))
    }

    @Test
    fun `the default follows #172's verdicts and #169's Omnilingual recheck`() {
        for (on in listOf("en", "en-US", "es", "zh", "nb", "he", "ta", "gu", "PT-br")) assertTrue(on, NoiseReduction.onByDefault(on))
        for (off in listOf("fr", "de", "ja", "tr", "ko", "id", "sk", "ur", "kn", "te", "is", "", null)) {
            assertTrue("$off", !NoiseReduction.onByDefault(off))
        }
        // 30 from #172 (Tamil rechecked on Omnilingual), English from #166, Gujarati from #169.
        assertEquals(32, NoiseReduction.DEFAULT_ON_LANGUAGES.size)
    }

    @Test
    fun `off, every hop is today's, bit for bit`() {
        for (platformAgc in listOf(false, true)) {
            val pre = HopPreprocessor(platformAgc) // no denoiser, as every session without noise reduction
            val highPass = AudioPreprocessor()
            val agc = if (platformAgc) null else SoftAgc()
            for (i in 0 until 50) {
                val raw = noise(i, amplitude = if (i < 10) 0.001 else 0.2)
                val filtered = highPass.process(raw.copyOf())
                val expected = agc?.process(filtered.copyOf()) ?: filtered
                val hop = pre.process(raw.copyOf())
                assertArrayEquals(expected, hop.audio, 0f)
                assertArrayEquals(filtered, hop.preGain, 0f)
            }
        }
    }

    @Test
    fun `on, DF3 runs after SoftAgc, and preGain stays before both, as late as DF3's audio`() {
        val pre = HopPreprocessor(hasPlatformAgc = false, denoiser = Df3Denoiser(FakeGraph(gain = 0.5f)))
        val highPass = AudioPreprocessor()
        val agc = SoftAgc()
        val reference = Df3Denoiser(FakeGraph(gain = 0.5f))
        val filtered = ArrayList<FloatArray>()
        val preGain = ArrayList<FloatArray>()
        for (i in 0 until 20) {
            val raw = noise(i, amplitude = 0.01)
            filtered += highPass.process(raw.copyOf())
            val hop = pre.process(raw.copyOf())
            assertArrayEquals(reference.process(agc.process(filtered.last().copyOf())), hop.audio, 0f)
            preGain += hop.preGain
        }
        // #188: the near-silence copy runs DF3's delay (its padding and its model's) behind, as the audio does.
        val delay = reference.padding + Df3Denoiser.MODEL_DELAY
        assertEquals(delay, pre.audioDelay)
        val f = filtered.reduce(FloatArray::plus)
        val g = preGain.reduce(FloatArray::plus)
        for (n in g.indices) assertEquals("sample $n", if (n >= delay) f[n - delay] else 0f, g[n], 0f)
    }

    /**
     * The real export on the JVM's ONNX Runtime, when one is given:
     * `DF3_MODEL=<df3_stream.onnx>` in the environment (not in the repo). Checks the wiring
     * (names, shapes, the state carried) and that it reduces steady noise.
     */
    @Test
    fun `the exported model cleans steady noise`() {
        val path = System.getenv("DF3_MODEL")
        assumeTrue("set DF3_MODEL to run", path != null && File(path).isFile)
        OnnxDf3Graph(File(path!!).readBytes(), NoiseReduction.ATTEN_LIM_DB).use { graph ->
            val d = Df3Denoiser(graph)
            val out = (0 until 30).map { d.process(noise(it, amplitude = 0.05)) }
            val before = NearSilence.rmsDb(noise(29, amplitude = 0.05))
            val after = NearSilence.rmsDb(out.last())
            // White noise only: DF3 takes off the full 6 dB its cap allows, give or take.
            assertEquals(-6f, after - before, 1.5f)
        }
    }

    private companion object {
        const val HOP = StreamingSession.MIC_HOP_SAMPLES
    }
}
