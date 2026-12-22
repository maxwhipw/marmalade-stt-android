package app.marmalade.stt.ui.screen

import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.PhantomFilter
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Dictate screen's reducer against real `:textproc` (the default
 * config the screen uses), so these also pin the textproc integration:
 * `before` is the transcript, and the edit is applied to it.
 */
class DictationTest {

    private val dictation = Dictation()

    private fun DictationState.feed(vararg events: SttEvent): DictationState =
        events.fold(this) { state, event -> dictation.reduce(state, event) }

    private fun listening(transcript: String = ""): DictationState =
        dictation.started(DictationState(transcript = transcript), modelLoaded = true).feed(SttEvent.Ready)

    @Test
    fun `an audio file's Finals are cleaned and appended as dictated ones, without moving the phase`() {
        var s = DictationState(transcript = "Earlier text.")
        s = dictation.fileFinal(s, SttEvent.Final("from the file", nearSilent = false))
        s = dictation.fileFinal(s, SttEvent.Final("and more.", nearSilent = false))
        assertEquals("Earlier text. From the file and more.", s.transcript)
        assertEquals(DictationPhase.IDLE, s.phase)
    }

    @Test
    fun `remove trailing period - only the transcript's end loses its stop, across sessions, and files keep theirs`() {
        // #249: Dictate commits a Final at each pause; the stop goes back when the next one joins on.
        val noStop = Dictation(TextPipeline(TextProcConfig(removeTrailingPeriod = true)))
        fun DictationState.say(text: String) = noStop.reduce(this, SttEvent.Final(text, nearSilent = false))
        var s = noStop.started(DictationState(), modelLoaded = true).say("Hello.")
        assertEquals("Hello", s.transcript)
        s = s.say("I'll be there soon.")
        assertEquals("Hello. I'll be there soon", s.transcript)
        // Stop, then a new session, then an audio file: the same transcript.
        s = noStop.started(noStop.ended(s), modelLoaded = true).say("Bye.")
        assertEquals("Hello. I'll be there soon. Bye", s.transcript)
        // An audio file's text keeps its stop: a saved transcript isn't a chat message.
        s = noStop.fileFinal(s, SttEvent.Final("From the file.", nearSilent = false))
        assertEquals("Hello. I'll be there soon. Bye. From the file.", s.transcript)
        // Clear, then new text: nothing to put back.
        s = noStop.cleared(s).say("New.")
        assertEquals("New", s.transcript)
    }

    @Test
    fun `remove trailing period - beside a partial, the transcript shows the stop going back`() {
        val noStop = Dictation(TextPipeline(TextProcConfig(removeTrailingPeriod = true)))
        val s = noStop.reduce(noStop.started(DictationState(), modelLoaded = true), SttEvent.Final("Hello.", nearSilent = false))
        assertEquals("Hello", s.shownTranscript)
        assertEquals("Hello.", noStop.reduce(s, SttEvent.Partial("i'll be")).shownTranscript)
    }

    @Test
    fun `a partial shows beside the transcript and a final replaces it`() {
        var s = listening().feed(SttEvent.SpeechStarted, SttEvent.Partial("hello wor"), SttEvent.Partial("hello world"))
        assertEquals(DictationPhase.HEARING, s.phase)
        assertEquals("", s.transcript)
        assertEquals("hello world", s.partial)

        s = s.feed(SttEvent.Final("hello world.", nearSilent = false))
        assertEquals("Hello world.", s.transcript) // textproc capitalises the start
        assertEquals("", s.partial)
        assertEquals(DictationPhase.LISTENING, s.phase)

        s = s.feed(SttEvent.SpeechStarted, SttEvent.Partial("how are you"), SttEvent.Final("How are you?", false))
        assertEquals("Hello world. How are you?", s.transcript)
    }

    @Test
    fun `catching up shows while behind, too slow leaves a notice and the session running`() {
        var s = listening().feed(SttEvent.SpeechStarted, SttEvent.CatchingUp(true))
        assertEquals(true, s.catchingUp)
        s = s.feed(SttEvent.TooSlow)
        assertEquals(DictationNotice.TOO_SLOW, s.notice)
        assertEquals(DictationPhase.HEARING, s.phase)
        assertEquals(false, s.feed(SttEvent.CatchingUp(false)).catchingUp)
        assertEquals(false, dictation.ended(s).catchingUp)
    }

    @Test
    fun `too far behind finishes the session with the too-slow notice, and its Finals still land`() {
        var s = listening().feed(SttEvent.SpeechStarted, SttEvent.CatchingUp(true), SttEvent.TooFarBehind)
        assertEquals(DictationNotice.TOO_SLOW, s.notice)
        assertEquals(DictationPhase.FINISHING, s.phase)
        s = s.feed(SttEvent.SpeechStarted, SttEvent.Final("caught up.", nearSilent = false))
        assertEquals(DictationPhase.FINISHING, s.phase)
        assertEquals("Caught up.", s.transcript)
        // A NoSpeech before the snackbar showed keeps the too-slow notice; once shown, NoSpeech is its own.
        assertEquals(DictationNotice.TOO_SLOW, s.feed(SttEvent.NoSpeech).notice)
        assertEquals(DictationNotice.NO_SPEECH, dictation.noticeShown(s).feed(SttEvent.NoSpeech).notice)
    }

    @Test
    fun `a silent Thank you is dropped, a soft or spoken one is kept`() {
        val s = listening("Hello.")
            .feed(SttEvent.Partial("Thank you"), SttEvent.Final("Thank you.", nearSilent = true, silent = true))
        assertEquals("Hello.", s.transcript)
        assertEquals("", s.partial)

        // Near-silent is not enough for an ordinary phrase a user may say quietly (#57).
        assertEquals("Hello. Thank you.", s.feed(SttEvent.Final("Thank you.", nearSilent = true)).transcript)
        assertEquals("Hello. Thank you.", s.feed(SttEvent.Final("Thank you.", nearSilent = false)).transcript)
    }

    @Test
    fun `spoken commands edit the transcript`() {
        var s = listening("First line.").feed(SttEvent.Final("New line.", false))
        assertEquals("First line.\n", s.transcript)
        s = s.feed(SttEvent.Final("second line", false))
        assertEquals("First line.\nSecond line", s.transcript)

        // "Scratch that" reaches back into the session's earlier utterances.
        val scratched = listening().feed(SttEvent.Final("One. Two.", false), SttEvent.Final("Scratch that.", false))
        assertEquals("One.", scratched.transcript)
    }

    @Test
    fun `dictate, stop, start again, scratch that takes the last sentence (#164)`() {
        for (removesPeriod in listOf(false, true)) {
            val dictation = Dictation(TextPipeline(TextProcConfig(removeTrailingPeriod = removesPeriod)))
            fun DictationState.session(vararg said: String) =
                dictation.ended(said.fold(dictation.started(this, modelLoaded = true)) { s, t -> dictation.reduce(s, SttEvent.Final(t, false)) })
            val stop = if (removesPeriod) "" else "."
            val two = DictationState().session("One here.").session("Two here.")
            assertEquals("One here. Two here$stop", two.transcript)
            assertEquals("One here$stop", two.session("Scratch that.").transcript)
            assertEquals("", two.session("Scratch that.").session("Scratch that.").transcript)
        }
    }

    @Test
    fun `after Clear the session starts over, and text brought back by Undo is out of scratch that's reach (#164)`() {
        val cleared = dictation.cleared(listening("Old text").feed(SttEvent.Final("new words", false)))
        assertEquals("Fresh", cleared.feed(SttEvent.Final("fresh new line scratch that", false)).transcript)
        assertEquals("", cleared.feed(SttEvent.Final("fresh", false), SttEvent.Final("scratch that", false)).transcript)

        val restored = dictation.restored(cleared, "Old text new words")
        assertEquals("Old text new words", restored.feed(SttEvent.Final("Scratch that.", false)).transcript)
    }

    @Test
    fun `scratch that heard in an audio file leaves the text from before the file alone (#164)`() {
        fun DictationState.hears(text: String) = dictation.fileFinal(this, SttEvent.Final(text, nearSilent = false))
        val before = dictation.ended(listening().feed(SttEvent.Final("dictated text", false)))
        val started = dictation.fileStarted(before, newRun = true)
        assertEquals("Dictated text", started.hears("scratch that").transcript)
        // The run goes on: its own text still counts.
        val going = dictation.fileStarted(started.hears("from the file"), newRun = false)
        assertEquals("Dictated text from the file", going.transcript)
        assertEquals("Dictated text", going.hears("scratch that").transcript)
        // Nor does dictation after it reach into the file's text.
        val ended = dictation.fileEnded(going, FileDone("a.wav", stopped = false), hadText = true)
        val dictating = dictation.started(ended, modelLoaded = true).feed(SttEvent.Final("scratch that", false))
        assertEquals("Dictated text from the file", dictating.transcript)
    }

    @Test
    fun `a partial that carries finished utterances is shown until the one final`() {
        var s = listening("Earlier text.").feed(
            SttEvent.SpeechStarted,
            SttEvent.Partial("Hello there"),
            // As Tap stop's do: the finished utterance stays in the partial, with its punctuation.
            SttEvent.Partial("Hello there. How are"),
        )
        assertEquals("Earlier text.", s.transcript)
        assertEquals("Hello there. How are", s.partial)

        s = dictation.stopping(s)
        assertEquals(DictationPhase.FINISHING, s.phase)
        s = s.feed(SttEvent.Final("Hello there. How are you?", false))
        assertEquals("Earlier text. Hello there. How are you?", s.transcript)
        assertEquals("", s.partial)
        assertEquals(DictationPhase.FINISHING, s.phase) // until the flow ends

        assertEquals(DictationPhase.IDLE, dictation.ended(s).phase)
    }

    @Test
    fun `phases follow the session`() {
        var s = dictation.started(DictationState(), modelLoaded = false)
        assertEquals(DictationPhase.LOADING, s.phase)
        s = s.feed(SttEvent.Ready)
        assertEquals(DictationPhase.LISTENING, s.phase)

        // #78: the mic opens before the model has loaded; Ready after it changes nothing.
        s = dictation.started(DictationState(), modelLoaded = false).feed(SttEvent.Listening)
        assertEquals(DictationPhase.LISTENING, s.phase)
        s = s.feed(SttEvent.Level(-20f))
        assertEquals("the meter moves while the model loads", 2f / 3f, s.level, 0.001f)
        assertEquals(DictationPhase.LISTENING, s.feed(SttEvent.Ready).phase)

        // Stop pressed while loading: Ready and speech onset don't undo "Finishing".
        s = dictation.stopping(dictation.started(DictationState(), modelLoaded = false))
        s = s.feed(SttEvent.Ready, SttEvent.SpeechStarted)
        assertEquals(DictationPhase.FINISHING, s.phase)

        // Stopping while idle changes nothing.
        assertEquals(DictationState(), dictation.stopping(DictationState()))
    }

    @Test
    fun `a looping or noise-only partial is cleaned before it is shown`() {
        var s = listening("Hi.").feed(SttEvent.SpeechStarted, SttEvent.Partial("so it was " + "E ".repeat(12)))
        assertEquals("so it was", s.partial)
        // Nothing left: the stale partial goes too.
        s = s.feed(SttEvent.Partial("(buzzing)"))
        assertEquals("", s.partial)

        val off = Dictation(TextPipeline(TextProcConfig(phantomFilter = PhantomFilter.OFF)))
        assertEquals("E E E E E E E", off.reduce(DictationState(), SttEvent.Partial("E E E E E E E ")).partial)
    }

    @Test
    fun `a session that ends without a final drops the partial but keeps the transcript`() {
        val s = listening("Kept.").feed(SttEvent.Partial("never finished"), SttEvent.Level(-20f))
        val ended = dictation.ended(s)
        assertEquals("Kept.", ended.transcript)
        assertEquals("", ended.partial)
        assertEquals(0f, ended.level, 0f)
        assertEquals(DictationPhase.IDLE, ended.phase)
    }

    @Test
    fun `no speech raises a notice and keeps the transcript`() {
        val s = listening("Kept.").feed(SttEvent.NoSpeech)
        assertEquals(DictationNotice.NO_SPEECH, s.notice)
        assertEquals("Kept.", s.transcript)
        assertNull(dictation.noticeShown(s).notice)
    }

    @Test
    fun `errors map to a notice per kind and return to idle`() {
        val expected = mapOf(
            SttErrorKind.MIC to DictationNotice.MIC_ERROR,
            SttErrorKind.MODEL to DictationNotice.MODEL_ERROR,
            SttErrorKind.MODEL_LOAD to DictationNotice.MODEL_ERROR,
            SttErrorKind.RECOGNITION to DictationNotice.RECOGNITION_ERROR,
            SttErrorKind.BUSY to DictationNotice.BUSY,
        )
        for ((kind, notice) in expected) {
            val s = listening("Kept.").feed(SttEvent.Partial("half"), SttEvent.Error(kind, "boom"))
            assertEquals(notice, s.notice)
            assertEquals(DictationPhase.IDLE, s.phase)
            assertEquals("", s.partial)
            assertEquals("Kept.", s.transcript)
        }
    }

    @Test
    fun `starting a session clears the last notice and partial`() {
        val s = dictation.started(DictationState(partial = "stale", notice = DictationNotice.NO_SPEECH), true)
        assertNull(s.notice)
        assertEquals("", s.partial)
    }

    @Test
    fun `clear empties the transcript and the partial`() {
        val s = dictation.cleared(listening("Some text.").feed(SttEvent.Partial("more")))
        assertEquals("", s.transcript)
        assertEquals("", s.partial)
        assertEquals(DictationPhase.LISTENING, s.phase)
    }

    @Test
    fun `undo after clear brings the transcript back, not over new text`() {
        val cleared = dictation.cleared(listening("Some text."))
        assertEquals("Some text.", dictation.restored(cleared, "Some text.").transcript)
        val newer = cleared.feed(SttEvent.Final("New.", nearSilent = false))
        assertEquals("New.", dictation.restored(newer, "Some text.").transcript)
    }

    @Test
    fun `level is clamped to the meter's -60 to 0 dBFS scale`() {
        fun level(db: Float) = listening().feed(SttEvent.Level(db)).level
        assertEquals(0f, level(-100f), 0f) // NearSilence.FLOOR_DB
        assertEquals(0f, level(-60f), 0f)
        assertEquals(0.5f, level(-30f), 1e-6f)
        assertEquals(1f, level(0f), 0f)
        assertEquals(1f, level(6f), 0f)
        assertEquals(0f, level(Float.NaN), 0f)
        assertEquals(0f, level(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `the partial is separated from the transcript only when needed`() {
        assertEquals("", Dictation.partialSeparator(""))
        assertEquals(" ", Dictation.partialSeparator("Hello."))
        assertEquals("", Dictation.partialSeparator("Line one.\n"))
    }

    @Test
    fun `Dictate never stops on its own - each pause's Final adds text and listening goes on`() {
        // The Dictate screen always runs Pause (#43, SpeechPrefs.endFor(DICTATE)); only the mic tap stops it.
        var s = listening().feed(
            SttEvent.SpeechStarted,
            SttEvent.Partial("the man walked over the bridge"),
            SttEvent.Final("the man walked over the bridge.", nearSilent = false),
        )
        assertEquals("The man walked over the bridge.", s.transcript)
        assertEquals(DictationPhase.LISTENING, s.phase)
        s = s.feed(SttEvent.SpeechStarted, SttEvent.Final("then he sat down.", nearSilent = false))
        assertEquals("The man walked over the bridge. Then he sat down.", s.transcript)
        assertEquals(DictationPhase.LISTENING, s.phase)
        // Even an end word would only finalise the text before it.
        s = s.feed(SttEvent.SpeechStarted, SttEvent.Final("", nearSilent = true, endWord = true))
        assertEquals(DictationPhase.LISTENING, s.phase)
    }

    // --- The done card (#222) -------------------------------------------------

    private val done = FileDone("interview.m4a", stopped = false)

    @Test
    fun `a file run that left text ends with its done card`() {
        val s = dictation.fileFinal(DictationState(), SttEvent.Final("Hello there.", nearSilent = false))
        assertEquals(done, dictation.fileEnded(s, done, hadText = true).done)
    }

    @Test
    fun `a file run that left no text gets no done card`() {
        assertNull("no Finals", dictation.fileEnded(DictationState(transcript = "Earlier."), done, hadText = false).done)
        assertNull("Finals the cleanup dropped, in an empty box", dictation.fileEnded(DictationState(), done, hadText = true).done)
    }

    @Test
    fun `dictated text never brings a done card`() {
        val s = listening().feed(SttEvent.SpeechStarted, SttEvent.Final("Dictated.", nearSilent = false))
        assertEquals("Dictated.", s.transcript)
        assertNull(s.done)
    }

    @Test
    fun `dictation, a new file, clear and the close button take the done card away`() {
        val shown = DictationState(transcript = "Text.", done = done)
        assertNull("dictation", dictation.started(shown, modelLoaded = true).done)
        assertNull("a new file", dictation.fileStarted(shown, newRun = true).done)
        assertNull("clear", dictation.cleared(shown).done)
        assertNull("its close button", dictation.doneDismissed(shown).done)
        assertEquals("Text.", dictation.doneDismissed(shown).transcript)
    }

    @Test
    fun `undo after clear brings the done card back with its text`() {
        val cleared = dictation.cleared(DictationState(transcript = "Text.", done = done))
        val back = dictation.restored(cleared, "Text.", done)
        assertEquals("Text.", back.transcript)
        assertEquals(done, back.done)

        val dictating = dictation.started(cleared, modelLoaded = true)
        assertNull("not while dictating", dictation.restored(dictating, "Text.", done).done)
        val fileRunning = cleared.copy(file = FileProgress("b.m4a", 0.1f))
        assertNull("not while a file runs", dictation.restored(fileRunning, "Text.", done).done)
    }
}
