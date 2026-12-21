package app.marmalade.stt.speech

import app.marmalade.stt.speech.UtteranceCap.MAX_DECODE_SAMPLES
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An audio file is a session over a non-live capture with no platform AGC
 * (#137, [FileAudio]): it must cut the file into the utterances the benchmarks'
 * whole-take splitter ([vadUtterances], [TakeTranscriber]) cuts from the same
 * audio, and decode nothing else (no partials).
 */
class FileSessionTest {

    /** Loud speech with pauses, and one stretch past the decode cap (#48). */
    private val script: List<FloatArray> =
        List(30) { loudHop } + List(15) { quietHop } + List(300) { if (it == 278) quietHop else loudHop } +
            List(15) { quietHop } + List(20) { squareHop(0.05f) } + List(8) { quietHop }

    /**
     * Silero-like on loudness: speech while a window is loud, a segment from
     * its first loud window to [MIN_SILENCE_WINDOWS] quiet ones after its
     * last. The one quiet hop inside the long stretch is too short to end it
     * (Silero's own cap is no hard cut), so the session's cap cuts it.
     */
    private class LevelVad : SpeechVad {
        private var accepted = 0
        private var inSegment = false
        private var start = 0
        private var quiet = 0
        private val collected = mutableListOf<FloatArray>()
        private val segments = ArrayDeque<VadSegment>()

        override fun acceptWaveform(samples: FloatArray) {
            val loud = NearSilence.rmsDb(samples) > -30f
            if (loud && !inSegment) {
                inSegment = true
                start = accepted
                collected.clear()
            }
            if (inSegment) {
                collected += samples.copyOf()
                quiet = if (loud) 0 else quiet + 1
                if (quiet >= MIN_SILENCE_WINDOWS) complete()
            }
            accepted += samples.size
        }

        private fun complete() {
            if (!inSegment) return
            segments.addLast(VadSegment(start, collected.reduce { a, b -> a + b }))
            inSegment = false
            quiet = 0
        }

        override fun isSpeechDetected() = inSegment
        override fun empty() = segments.isEmpty()
        override fun front() = segments.first()
        override fun pop() {
            segments.removeFirst()
        }

        override fun flush() = complete()
        override fun resetModel() = Unit
        override fun reset() = Unit
        override fun release() = Unit

        companion object {
            const val MIN_SILENCE_WINDOWS = 20 // 0.64 s
        }
    }

    private fun vad(): SpeechVad = LevelVad()

    @Test
    fun `a file's session cuts the utterances the whole-take splitter cuts, and decodes only those`() = runTest(timeout = TEST_TIMEOUT) {
        val transcriber = FakeTranscriber { "words" }
        val file = FakeMic(script, endAfterScript = true, hasPlatformAgc = false, live = false)
        // A clock past the partial interval at every check: partials would run if they were on.
        val session = StreamingSession(
            transcriber, vad(), SessionOptions(end = EndOfDictation.PAUSE, partials = false),
            openMic = { _, _ -> file }, nowMs = fastClock(),
        )
        val finals = session.run().toList().filterIsInstance<SttEvent.Final>()

        // The same audio as the session hears it: high-passed, then SoftAgc (no platform AGC), and before the gain.
        val preprocessor = HopPreprocessor(hasPlatformAgc = false)
        val hops = script.map { preprocessor.process(it.copyOf()) }
        val take = hops.map { it.audio }.reduce { a, b -> a + b }
        val preGain = hops.map { it.preGain }.reduce { a, b -> a + b }
        val expected = vadUtterances(
            vad(), take, StreamingSession.PREROLL_SAMPLES, maxDecodeSamples = MAX_DECODE_SAMPLES, preGain = preGain,
        )

        assertEquals("one decode per utterance, no partials", expected.size, transcriber.calls.size)
        assertEquals(expected.size, finals.size)
        expected.zip(transcriber.calls).forEachIndexed { i, (want, got) -> assertArrayEquals("utterance $i", want, got, 0f) }
    }

    @Test
    fun `with partials on, the same session decodes partials too`() = runTest(timeout = TEST_TIMEOUT) {
        val transcriber = FakeTranscriber { "words" }
        val file = FakeMic(script, endAfterScript = true, hasPlatformAgc = false, live = false)
        val session = StreamingSession(transcriber, vad(), SessionOptions(end = EndOfDictation.PAUSE), openMic = { _, _ -> file }, nowMs = fastClock())
        val finals = session.run().toList().filterIsInstance<SttEvent.Final>()

        assertTrue("${transcriber.calls.size} decodes for ${finals.size} Finals", transcriber.calls.size > finals.size)
    }
}
