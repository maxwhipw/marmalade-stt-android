package app.marmalade.stt.ime

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.SttEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Max (2026-12-19, #235): on the voice keyboard a tap uses Smart Turn by default, so it stops
 * on its own at the end of speech; tapping again always stops it; holding stays push to talk.
 */
class KeyboardTapEndTest {

    private fun VoiceImeState.feed(vararg events: SttEvent): VoiceImeState =
        events.fold(this) { state, event -> VoiceIme.reduce(state, event) }

    /** A tap started a session with the keyboard's end of speech, as the service configures it. */
    private fun tapped(end: EndOfDictation, modelLoaded: Boolean = true): VoiceImeState =
        VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = modelLoaded), end)

    private val final = SttEvent.Final("send the report.", nearSilent = false)

    @Test
    fun `a tap with the default settings stops on its own at the end of speech`() {
        val end = SpeechPrefs().endFor(ListenSurface.KEYBOARD)
        assertEquals(EndOfDictation.SMART_TURN, end)
        val talking = tapped(end).feed(SttEvent.Ready, SttEvent.SpeechStarted)
        assertTrue(talking.autoStop)
        assertTrue("Smart Turn's end types the words and stops", VoiceIme.autoEnds(talking, final, addedWords = true))
        // Max (2026-12-20, #260): and the keyboard stays open, in case it cut the user off early.
        assertFalse(VoiceIme.ended(VoiceIme.autoEnded(talking.feed(final))).second)
    }

    @Test
    fun `a second tap stops it at once in every keyboard mode, loading, listening or mid-speech`() {
        for (end in SpeechPrefs.KEYBOARD_ENDS) {
            for (state in listOf(
                tapped(end, modelLoaded = false),
                tapped(end).feed(SttEvent.Ready),
                tapped(end).feed(SttEvent.Ready, SttEvent.SpeechStarted),
                VoiceIme.locking(tapped(end).feed(SttEvent.Ready)),
            )) {
                assertEquals("$end ${state.phase}", MicCommand.STOP, VoiceIme.tapCommand(state))
                val stopping = VoiceIme.stopping(state, exitAfter = false)
                assertEquals("$end", VoiceImePhase.FINISHING, stopping.phase)
                assertFalse("the stop drops a lock", stopping.locked)
            }
        }
    }

    @Test
    fun `holding is still push to talk with Smart Turn - no end while held, the release stops`() {
        val held = VoiceIme.holding(tapped(EndOfDictation.SMART_TURN).feed(SttEvent.Ready, SttEvent.SpeechStarted))
        assertTrue(held.held)
        assertFalse("a pause mid-hold doesn't end it", VoiceIme.autoEnds(held, final, addedWords = true))
        val (released, stopNow) = VoiceIme.released(held)
        assertTrue(stopNow)
        assertFalse(released.held)
    }

    @Test
    fun `Tap to stop is still there for whoever wants only a tap`() {
        assertTrue(EndOfDictation.TAP_STOP in SpeechPrefs.KEYBOARD_ENDS)
        val talking = tapped(EndOfDictation.TAP_STOP).feed(SttEvent.Ready, SttEvent.SpeechStarted)
        assertFalse(talking.autoStop)
        assertFalse("only the tap ends it", VoiceIme.autoEnds(talking, final, addedWords = true))
        assertEquals(MicCommand.STOP, VoiceIme.tapCommand(talking))
    }
}
