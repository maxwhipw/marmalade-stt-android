package app.marmalade.stt.ime

import android.text.InputType
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.FinishedUtterances
import app.marmalade.stt.speech.Quiet
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [KeyboardText], the voice keyboard's text wiring, against [FakeEditor]: a
 * messenger's Send (the app takes the box's text and clears it, which
 * restarts input) during a session, a web page's Send that clears its box by
 * script with no restart (#258), and the hand-back after Done (#161).
 */
class KeyboardTextTest {

    private val pipeline = TextPipeline(TextProcConfig())

    private class Keyboard(val editor: FakeEditor = FakeEditor()) {
        // Input started on the field: the writer heeds the editor's selection reports (#258) only then.
        val writer = ImeTextWriter { editor }.apply { inputStarted(InputType.TYPE_CLASS_TEXT, editor.cursor, editor.cursor) }
        val text = KeyboardText(writer)

        init {
            text.started()
        }

        /** The messenger's Send: returns what the app sent. */
        fun send(): String = editor.sendAndClear().also { text.inputRestarted(editor.cursor) }

        /**
         * A web page's Send in Chrome (#258): the editor has reported the partial composing, then the
         * page clears the box by script and keeps focus. No restart: only a report of no composing
         * region, the cursor at 0. Returns what the page sent.
         */
        fun scriptSend(): String {
            editor.report(writer)
            return editor.sendAndClear().also { editor.report(writer) }
        }
    }

    /** A Tap stop session's events, as OnlineSession builds them on [FinishedUtterances]. */
    private class TapStop(isPhantom: (String) -> Boolean = { false }) {
        private val finished = FinishedUtterances(EndOfDictation.TAP_STOP, emptyList(), isPhantom = { t, _ -> isPhantom(t) })

        fun hearing(utterance: String) = SttEvent.Partial((finished.kept + utterance).joinToString(" "), utterance = utterance)

        fun ended(text: String): List<SttEvent> = finished.finished(text, Quiet.SPEECH)

        fun stopped(text: String): List<SttEvent> = finished.finished(text, Quiet.SPEECH, atStop = true) + finished.ended()
    }

    private fun Keyboard.feed(vararg events: SttEvent) = events.forEach { text.onEvent(it, pipeline) }

    private fun Keyboard.feed(events: List<SttEvent>) = feed(*events.toTypedArray())

    @Test
    fun `Pause - Send mid-dictation, and the session doesn't write the sent words again`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Partial("Hello, how are you?"))
        assertEquals("Hello, how are you?", kb.send())
        kb.feed(SttEvent.Partial("Hello, how are you? I'm fine."))
        assertEquals("I'm fine.", kb.editor.text)
        kb.feed(SttEvent.Final("Hello, how are you? I'm fine.", nearSilent = false))
        assertEquals("I'm fine.", kb.editor.text)
        assertNull(kb.editor.composing)
        // The next utterance is written whole.
        kb.feed(SttEvent.Partial("See you"))
        assertEquals("I'm fine. See you", kb.editor.text)
    }

    @Test
    fun `Tap stop - Send while listening, then Done - the box stays empty`() {
        val kb = Keyboard()
        val s = TapStop()
        kb.feed(s.hearing("Hello, how are you? I'm fine, thanks."))
        kb.feed(s.ended("Hello, how are you? I'm fine, thanks."))
        assertEquals("Hello, how are you? I'm fine, thanks.", kb.send())
        kb.editor.calls.clear()
        val (_, added) = kb.text.onEvent(s.stopped("").single(), pipeline)
        assertEquals("", kb.editor.text)
        assertEquals(emptyList<String>(), kb.editor.calls)
        assertTrue("the turn the app took ends as if words were added", added)
    }

    @Test
    fun `Tap stop - a phantom on screen at the Send and dropped later takes no real words (#158)`() {
        val kb = Keyboard()
        val s = TapStop(isPhantom = { it == "Thank you." })
        kb.feed(s.hearing("Hello there"))
        kb.feed(s.ended("Hello there"))
        kb.feed(s.hearing("Thank you."))
        assertEquals("Hello there Thank you.", kb.send())
        kb.feed(s.ended("Thank you.")) // dropped
        kb.feed(s.hearing("See you"))
        assertEquals("See you", kb.editor.text)
        kb.feed(s.stopped("See you"))
        assertEquals("See you", kb.editor.text)
    }

    @Test
    fun `Tap stop - a merged revision of the utterance in progress loses no word`() {
        val kb = Keyboard()
        val s = TapStop()
        kb.feed(s.hearing("I want to"))
        assertEquals("I want to", kb.send())
        kb.feed(s.hearing("I wanna go home"))
        assertEquals("Go home", kb.editor.text)
        kb.feed(s.stopped("I wanna go home."))
        assertEquals("Go home.", kb.editor.text)
    }

    @Test
    fun `the taken words come off the raw text, before the cleanup changes its words`() {
        val kb = Keyboard()
        val punct = TextPipeline(TextProcConfig(spokenPunctuation = true))
        // Partials are shown raw ("comma" stays a word); only the Final's cleanup makes it a mark.
        kb.text.onEvent(SttEvent.Partial("hello comma world"), punct)
        kb.send()
        kb.text.onEvent(SttEvent.Final("hello comma world how are you", nearSilent = false), punct)
        assertEquals("How are you", kb.editor.text)
    }

    @Test
    fun `a Final the app took whole ends listening in an auto mode`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Partial("Hello there"))
        kb.send()
        val final = SttEvent.Final("Hello there.", nearSilent = false)
        val (shown, added) = kb.text.onEvent(final, pipeline)
        assertEquals(SttEvent.Final("", nearSilent = false), shown)
        assertEquals("", kb.editor.text)
        assertTrue(added)
        val state = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.PAUSE)
            .let { VoiceIme.reduce(it, SttEvent.Ready) }
        assertTrue(VoiceIme.autoEnds(state, final, added))
        // Without a Send the same empty Final adds nothing.
        assertFalse(Keyboard().text.onEvent(SttEvent.Final("", nearSilent = false), pipeline).second)
    }

    @Test
    fun `a new session forgets what the last one had taken`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Partial("Hello there"))
        kb.send()
        kb.text.started()
        kb.feed(SttEvent.Partial("Hello there again"))
        assertEquals("Hello there again", kb.editor.text)
    }

    @Test
    fun `a restart that leaves the text in the box takes nothing`() {
        val kb = Keyboard(FakeEditor("Hi."))
        kb.feed(SttEvent.Partial("how are you"))
        kb.text.inputRestarted(kb.editor.cursor) // the partial still composing
        kb.feed(SttEvent.Partial("how are you doing"))
        assertEquals("Hi. How are you doing", kb.editor.text)
    }

    @Test
    fun `Tap stop - a web box cleared by script on Send gets none of the sent words back (#258)`() {
        val kb = Keyboard()
        val s = TapStop()
        kb.feed(s.hearing("Hello, how are you?"))
        kb.feed(s.ended("Hello, how are you?"))
        kb.feed(s.hearing("I'm fine"))
        assertEquals("Hello, how are you? I'm fine", kb.scriptSend())
        kb.feed(s.hearing("I'm fine, thanks. See you"))
        assertEquals("Thanks. See you", kb.editor.text)
        val (_, added) = kb.text.onEvent(s.stopped("I'm fine, thanks. See you.").single(), pipeline)
        assertEquals("Thanks. See you.", kb.editor.text)
        assertTrue(added)
    }

    @Test
    fun `a web box cleared by script, then Done - the box stays empty (#258)`() {
        val kb = Keyboard()
        val s = TapStop()
        kb.feed(s.hearing("Hello there"))
        kb.scriptSend()
        kb.feed(s.stopped("Hello there."))
        assertEquals("", kb.editor.text)
    }

    @Test
    fun `a script that empties only the partial, leaving text in the box, takes nothing (#258)`() {
        val kb = Keyboard(FakeEditor("Hi. "))
        kb.feed(SttEvent.Partial("how are you"))
        kb.editor.report(kb.writer)
        kb.editor.replaceAll("Hi. ") // the page drops the partial's words, the user's stay
        kb.editor.report(kb.writer)
        kb.feed(SttEvent.Partial("how are you doing"))
        assertEquals("Hi. How are you doing", kb.editor.text)
    }

    @Test
    fun `an emptied box with no composing report since the partial takes nothing (#258)`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Partial("Hello there"))
        // The "none" came before the editor reported this partial composing: stale, as in #238.
        kb.editor.sendAndClear()
        kb.editor.report(kb.writer)
        kb.feed(SttEvent.Partial("Hello there again"))
        assertEquals("Hello there again", kb.editor.text)
    }

    @Test
    fun `an emptied box that can't be read takes nothing (#258)`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Partial("Hello there"))
        kb.scriptSend()
        kb.editor.nullTextAfter = true
        assertFalse(kb.writer.fieldCleared())
        kb.editor.nullTextAfter = false
        assertTrue(kb.writer.fieldCleared())
        assertFalse("only once", kb.writer.fieldCleared())
    }

    @Test
    fun `Level events after a none in a box that holds text read nothing, the next partial still takes (#258)`() {
        val kb = Keyboard(FakeEditor("Hi. "))
        kb.feed(SttEvent.Partial("how are you"))
        kb.editor.report(kb.writer)
        kb.editor.replaceAll("Hi. How are you") // a page rewrite drops the composition, the text stays
        kb.editor.report(kb.writer)
        kb.editor.log.clear()
        repeat(20) { kb.feed(SttEvent.Level(-40f)) }
        assertEquals("no reads on Level events", emptyList<String>(), kb.editor.log)
        // Then the page's Send clears the box by script: the next partial still counts it as taken.
        kb.editor.sendAndClear()
        kb.editor.report(kb.writer)
        kb.feed(SttEvent.Partial("how are you doing"))
        assertEquals("Doing", kb.editor.text)
    }

    @Test
    fun `handBack switches only after a read behind the last edit (#161)`() {
        val kb = Keyboard()
        kb.feed(SttEvent.Final("hello there", nearSilent = false))
        val switched = kb.text.handBack { kb.editor.log += "switch"; true }
        assertTrue(switched)
        val log = kb.editor.log
        assertEquals("switch", log.last())
        assertEquals("read", log[log.size - 2])
        assertTrue(log.indexOf("commitText(Hello there)") < log.size - 2)
        assertFalse(kb.text.handBack { false })
    }

    // ---- "Scratch that" after the mic is tapped again (#164) ---------------

    private fun final(text: String) = SttEvent.Final(text, nearSilent = false)

    private val scratch = arrayOf(SttEvent.Partial("scratch that"), final("Scratch that."))

    /** Stop, and the mic tapped again. */
    private fun Keyboard.nextSession() {
        writer.endSession()
        text.started()
    }

    @Test
    fun `dictate, stop, tap, scratch that takes the last sentence, and only dictated ones (164)`() {
        val kb = Keyboard(FakeEditor("Typed text"))
        kb.writer.editorField = HeldStops.Field("app.chat", 1)
        kb.feed(final("One here."), final("Two here."))
        kb.nextSession()
        kb.feed(*scratch)
        assertEquals("Typed text One here.", kb.editor.text)
        kb.nextSession()
        repeat(2) {
            kb.feed(*scratch)
            assertEquals("Typed text", kb.editor.text)
        }
    }

    @Test
    fun `typing between two sessions protects everything before it (164)`() {
        val kb = Keyboard()
        kb.writer.editorField = HeldStops.Field("app.chat", 1)
        kb.feed(final("One here."))
        kb.nextSession()
        kb.editor.replaceAll(kb.editor.text + " Typed.")
        kb.feed(*scratch)
        assertEquals("One here. Typed.", kb.editor.text)
        kb.feed(final("Two here."))
        kb.nextSession()
        repeat(2) { kb.feed(*scratch) }
        assertEquals("One here. Typed.", kb.editor.text)
    }

    @Test
    fun `with Remove trailing period on, scratch that in the next session takes one sentence too (164)`() {
        val noStop = TextPipeline(TextProcConfig(removeTrailingPeriod = true))
        val kb = Keyboard()
        kb.writer.editorField = HeldStops.Field("app.chat", 1)
        for (said in listOf("One here.", "Two here.")) {
            kb.text.onEvent(final(said), noStop)
            kb.nextSession()
        }
        assertEquals("One here. Two here", kb.editor.text)
        scratch.forEach { kb.text.onEvent(it, noStop) }
        assertEquals("One here", kb.editor.text)
    }
}
