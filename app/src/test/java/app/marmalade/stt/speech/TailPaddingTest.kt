package app.marmalade.stt.speech

import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * NeMo decodes get silence after the last word: Parakeet's int8 export drifted
 * into English without it (#25), and streaming engines dropped utterance ends.
 * GigaAM keeps only 0.2 s of a pause after the last word before it (#208).
 */
class TailPaddingTest {

    @Test
    fun appendsZerosAfterTheSamples() {
        val padded = withTailPadding(floatArrayOf(0.5f, -0.25f), 3)
        assertArrayEquals(floatArrayOf(0.5f, -0.25f, 0f, 0f, 0f), padded, 0f)
    }

    @Test
    fun noPaddingReturnsTheSameArray() {
        val samples = floatArrayOf(0.1f)
        assertSame(samples, withTailPadding(samples, 0))
    }

    @Test
    fun nemoPaddingIsAFewTenthsOfASecond() {
        assertEquals(0.3f, NEMO_TAIL_PADDING_SAMPLES.toFloat() / MIC_SAMPLE_RATE, 1e-6f)
    }

    @Test
    fun `a streaming engine gets its chunk plus 0_2 s of zeros before each utterance ends`() {
        assertEquals(21_120, streamingTailPaddingSamples(1120))
        assertEquals(0, streamingTailPaddingSamples(null))
        // More than the window sherpa-onnx waits for (121 frames of 10 ms for 1120 ms).
        assertTrue(streamingTailPaddingSamples(1120) > 121 * MIC_SAMPLE_RATE / 100)
        // Every streaming catalog engine has a chunk size, so every one is padded.
        for (engine in SttEngineCatalog.engines.filter { it.family.streaming }) {
            assertTrue(engine.id, streamingTailPaddingSamples(engine.chunkMs) > 0)
        }
    }

    /** A 1 s "word" (a -12 dBFS tone) followed by [tailSeconds] of the -70 dBFS mic floor, as a stop() Final ends. */
    private fun wordThenPause(tailSeconds: Double): FloatArray {
        val word = FloatArray(MIC_SAMPLE_RATE) { (0.35 * kotlin.math.sin(2 * Math.PI * 220 * it / MIC_SAMPLE_RATE)).toFloat() }
        val rng = java.util.Random(14)
        val floor = FloatArray((tailSeconds * MIC_SAMPLE_RATE).toInt()) { (rng.nextGaussian() * 3.16e-4).toFloat() }
        return word + floor
    }

    @get:Rule
    val dir = TemporaryFolder()

    /** What [SherpaOfflineTranscriber.load] feeds [id]'s decodes of [input]: its [OfflineLoadPlan]'s tail settings. */
    private fun fed(id: String, input: FloatArray): FloatArray {
        val engine = SttEngineCatalog.byId(id)!!
        val modelDir = dir.newFolder(id)
        engine.files.forEach { File(modelDir, it.name).createNewFile() }
        val plan = OfflineLoadPlan.of(engine, modelDir, "", 1, OrtTuning.DEFAULT)
        return offlineDecodeInput(input, plan.tailPadding, plan.trailingQuietKeep)
    }

    /**
     * #208: GigaAM wrote nothing for short utterances with a pause after the last word (VoxPopuli greetings
     * stopped within the VAD's 1.2 s), so its decodes keep 0.2 s of that pause and then get the NeMo padding.
     * Before #208 every engine decoded the whole pause. Through [OfflineLoadPlan.of], which `load` builds
     * the transcriber from.
     */
    @Test
    fun `GigaAM decodes keep 0_2 s of the pause after the last word, other engines all of it`() {
        val input = wordThenPause(1.0)
        for (id in listOf(SttEngineCatalog.GIGAAM_V4, SttEngineCatalog.GIGAAM_MULTILINGUAL)) {
            assertEquals(id, MIC_SAMPLE_RATE + TRAILING_QUIET_KEEP_SAMPLES + NEMO_TAIL_PADDING_SAMPLES, fed(id, input).size)
        }
        assertEquals(input.size + NEMO_TAIL_PADDING_SAMPLES, fed(SttEngineCatalog.PARAKEET_ULTRA, input).size)
        assertEquals(input.size, fed(SttEngineCatalog.WHISPER_TURBO, input).size)
        assertEquals(0.2f, TRAILING_QUIET_KEEP_SAMPLES.toFloat() / MIC_SAMPLE_RATE, 1e-6f)
    }

    @Test
    fun `the trim cuts only quiet 30 dB under the loudest frame, after the last loud one`() {
        // A pause shorter than the keep is left alone (the same array).
        val short = wordThenPause(0.1)
        assertSame(short, NearSilence.trimTrailingQuiet(short, TRAILING_QUIET_KEEP_SAMPLES))
        // A quiet word 20 dB down still counts as speech: only the floor after it goes.
        val quietWord = FloatArray(8_000) { (0.035 * kotlin.math.sin(2 * Math.PI * 300 * it / MIC_SAMPLE_RATE)).toFloat() }
        val x = wordThenPause(0.0) + quietWord + FloatArray(16_000)
        assertEquals(MIC_SAMPLE_RATE + 8_000 + 3_200, NearSilence.trimTrailingQuiet(x, 3_200).size)
        // Empty and sub-frame input pass through.
        val tiny = FloatArray(100)
        assertSame(tiny, NearSilence.trimTrailingQuiet(tiny, 3_200))
        assertEquals(0, NearSilence.trimTrailingQuiet(FloatArray(0), 3_200).size)
    }
}
