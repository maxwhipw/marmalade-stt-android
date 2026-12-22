package app.marmalade.stt.speech

import app.marmalade.stt.textproc.Phantoms
import app.marmalade.stt.textproc.Recognizer
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import app.marmalade.stt.ui.screen.Dictation
import app.marmalade.stt.ui.screen.DictationState
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #158: real speech, then a noise-only utterance the engine writes a phantom
 * for ("Thank you." for digital silence, Whisper's stock reply). Pause drops
 * the phantom: it is a Final of its own, judged silent. Tap stop and End word
 * join the two before the cleanup sees them; the joined Final is as loud as
 * its speech, so the phantom must go before the join, each utterance judged
 * at its own level.
 *
 * Both sessions, with fakes, given the pipeline's check as the keyboard and
 * the recognizers give it ([SessionOptions.isPhantom]); the Finals are
 * committed as the Dictate screen commits them ([Dictation.commitFinal]).
 * Then [FinishedUtterances]' rules on their own.
 */
class JoinedPhantomTest {

    private val pipeline = TextPipeline(TextProcConfig(recognizer = Recognizer.WHISPER))
    private val check = { text: String, quiet: Quiet -> pipeline.isPhantom(text, quiet.nearSilent, quiet.silent) }

    // Speech for hops 0-1 (loud), noise for hops 2-3 (digital-silence level): two VAD segments.
    private val script = List(2) { loudHop } + List(4) { quietHop }
    private fun vad() = FakeVad(speechFromSample = 1, speechUntilSample = 4 * HOP, segmentsAt = listOf(2 * HOP, 4 * HOP))
    private val texts = listOf("Hello there.", "Thank you.")

    private fun List<SttEvent>.transcript() =
        filterIsInstance<SttEvent.Final>().fold(DictationState()) { s, final -> Dictation.commitFinal(pipeline, s, final) }.transcript

    private suspend fun offline(end: EndOfDictation): List<SttEvent> {
        lateinit var s: StreamingSession
        val mic = FakeMic(script, afterScript = { s.stop() })
        s = StreamingSession(FakeTranscriber(texts), vad(), SessionOptions(end = end, isPhantom = check), openMic = { _, _ -> mic }, nowMs = slowClock())
        return s.run().toList()
    }

    /** Each utterance's stream writes the next of [texts], whatever it was fed. */
    private inner class FakeRecognizer : StreamingRecognizer {
        private var streams = 0

        override fun createStream(): RecognizerStream = object : RecognizerStream {
            private val text = texts[minOf(streams++, texts.lastIndex)]
            override fun acceptWaveform(samples: FloatArray) {}
            override fun decode() {}
            override fun text() = text
            override fun inputFinished() {}
            override fun release() {}
        }

        override fun release() {}
    }

    private suspend fun online(end: EndOfDictation): List<SttEvent> {
        lateinit var s: OnlineSession
        val mic = FakeMic(script, afterScript = { s.stop() })
        s = OnlineSession(FakeRecognizer(), vad(), SessionOptions(end = end, isPhantom = check), openMic = { _, _ -> mic })
        return s.run().toList()
    }

    /** The text written by each session, offline then streaming. */
    private suspend fun assertBoth(end: EndOfDictation) = assertEquals(
        listOf("Hello there.", "Hello there."),
        listOf(offline(end).transcript(), online(end).transcript()),
    )

    @Test
    fun `Pause drops the phantom, the control`() = runTest(timeout = TEST_TIMEOUT) {
        assertBoth(EndOfDictation.PAUSE)
    }

    @Test
    fun `Tap stop drops the phantom after speech`() = runTest(timeout = TEST_TIMEOUT) {
        assertBoth(EndOfDictation.TAP_STOP)
    }

    @Test
    fun `End word drops the phantom after speech`() = runTest(timeout = TEST_TIMEOUT) {
        assertBoth(EndOfDictation.END_WORD)
    }

    // ── FinishedUtterances ─────────────────────────────────────────────────

    private fun texts(end: EndOfDictation) = FinishedUtterances(end, EndWords.DEFAULT, isPhantom = check)

    @Test
    fun `a dropped phantom re-sends the kept partial, so it doesn't stay on screen`() {
        val t = texts(EndOfDictation.TAP_STOP)
        assertEquals(listOf(SttEvent.Partial("")), t.finished("Thank you.", Quiet.SILENT))
        assertEquals(listOf(SttEvent.Partial("Hello there.", utterance = "")), t.finished("Hello there.", Quiet.SPEECH))
        assertEquals(listOf(SttEvent.Partial("Hello there.", utterance = "")), t.finished("Thank you.", Quiet.SILENT))
        assertEquals(emptyList<SttEvent>(), t.finished("Thank you.", Quiet.SILENT, atStop = true))
        assertEquals(listOf(SttEvent.Final("Hello there.", Quiet.SPEECH)), t.ended())
    }

    @Test
    fun `said aloud, the phrase is kept`() {
        val t = texts(EndOfDictation.TAP_STOP)
        t.finished("Hello there.", Quiet.SPEECH)
        t.finished("Thank you.", Quiet.SPEECH)
        assertEquals(listOf(SttEvent.Final("Hello there. Thank you.", Quiet.SPEECH)), t.ended())
    }

    @Test
    fun `nothing but phantoms is no speech, as nothing at all is`() {
        val t = texts(EndOfDictation.TAP_STOP)
        t.finished("Thank you.", Quiet.SILENT)
        t.finished("Thanks for watching!", Quiet(nearSilent = true))
        assertEquals(listOf(SttEvent.NoSpeech), t.ended())
    }

    @Test
    fun `End word - a phantom before the word is dropped, the kept speech still ends`() {
        val t = texts(EndOfDictation.END_WORD)
        t.finished("Hello there.", Quiet.SPEECH)
        assertEquals(
            listOf(SttEvent.Final("Hello there.", Quiet.SPEECH, endWord = true)),
            t.finished("Thank you. Over.", Quiet.SILENT),
        )
        assertEquals(emptyList<SttEvent>(), t.ended())
    }

    @Test
    fun `End word - said aloud before the word, the phrase stays`() {
        assertEquals(
            listOf(SttEvent.Final("Thank you.", Quiet.SPEECH, endWord = true)),
            texts(EndOfDictation.END_WORD).finished("Thank you. Over.", Quiet.SPEECH),
        )
    }

    @Test
    fun `End word - an utterance cut at the cap is judged whole at its end`() {
        val t = texts(EndOfDictation.END_WORD)
        t.finished("Hello there.", Quiet.SPEECH)
        assertEquals(listOf(SttEvent.Partial("Hello there. Thank you.", utterance = "")), t.cut("Thank you.", Quiet.SILENT))
        assertEquals(listOf(SttEvent.Partial("Hello there.", utterance = "")), t.finished("", Quiet.SILENT))
        assertEquals(listOf(SttEvent.Final("Hello there.", Quiet.SPEECH)), t.ended())
    }

    @Test
    fun `a held pre-speech phrase sent at the end is judged too`() {
        // Whisper's distinctive phrases are held when they come first (#57) and sent if nothing
        // follows: then near-silent it is noise, said aloud a reply.
        fun tap() = FinishedUtterances(
            EndOfDictation.TAP_STOP, EndWords.DEFAULT,
            isPreSpeechPhantom = { Phantoms.isPreSpeechPhantom(it, Recognizer.WHISPER) }, isPhantom = check,
        )
        val noise = tap()
        assertEquals(emptyList<SttEvent>(), noise.finished("Thanks for watching!", Quiet(nearSilent = true)))
        assertEquals(listOf(SttEvent.NoSpeech), noise.ended())
        val reply = tap()
        reply.finished("Thanks for watching!", Quiet.SPEECH)
        assertEquals(listOf(SttEvent.Final("Thanks for watching!", Quiet.SPEECH)), reply.ended())
    }

    @Test
    fun `Pause and Smart Turn send every text, for the surface's cleanup to judge`() {
        for (end in listOf(EndOfDictation.PAUSE, EndOfDictation.SMART_TURN)) {
            assertEquals(listOf(SttEvent.Final("Thank you.", Quiet.SILENT)), texts(end).finished("Thank you.", Quiet.SILENT))
        }
    }
}
