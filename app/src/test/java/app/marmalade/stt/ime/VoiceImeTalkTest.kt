package app.marmalade.stt.ime

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import app.marmalade.stt.R
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.HeadsetKey
import app.marmalade.stt.ui.components.Talk
import app.marmalade.stt.ui.components.talkLine
import app.marmalade.stt.ui.screen.DictationNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The voice keyboard's talk line under the mic (#228): the status and what a
 * touch does, in Tap to stop and in an auto end of speech (Smart Turn, the
 * keyboard's default), and for push to talk and the lock.
 */
class VoiceImeTalkTest {

    private fun running(end: EndOfDictation): VoiceImeState =
        VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), end)

    @Test
    fun `paused, it says a tap talks and a hold works too`() {
        assertEquals(Talk(R.string.ime_talk_paused, R.string.ime_hint_tap_or_hold), VoiceImeState().talk())
    }

    @Test
    fun `listening in Tap to stop, a tap stops`() {
        val s = running(EndOfDictation.TAP_STOP)
        assertEquals(Talk(R.string.ime_status_listening, R.string.ime_hint_tap_stop), s.talk())
        assertEquals(
            Talk(R.string.ime_status_hearing, R.string.ime_hint_tap_stop),
            s.copy(phase = VoiceImePhase.HEARING, partial = "hello").talk(),
        )
    }

    @Test
    fun `listening in Smart Turn and the other auto modes, it stops on its own`() {
        for (end in listOf(EndOfDictation.SMART_TURN, EndOfDictation.PAUSE, EndOfDictation.END_WORD)) {
            assertEquals(end.name, Talk(R.string.ime_status_listening, R.string.ime_hint_auto_stop), running(end).talk())
        }
    }

    @Test
    fun `until a session has read the end of speech, no stop hint rather than a wrong one`() {
        val unread = VoiceIme.started(VoiceImeState(), modelLoaded = true)
        assertEquals(Talk(R.string.ime_status_listening), unread.talk())
        // Read once, it is kept for the next session (#228: the first session's hint can't flash).
        val next = VoiceIme.started(VoiceIme.ended(running(EndOfDictation.SMART_TURN)).first, modelLoaded = true)
        assertEquals(Talk(R.string.ime_status_listening, R.string.ime_hint_auto_stop), next.talk())
    }

    @Test
    fun `a headset that went mid-session is named in the hint's place while listening (#246)`() {
        val s = running(EndOfDictation.SMART_TURN).copy(headset = HeadsetKey.HIDDEN, micFellBack = true)
        assertEquals(Talk(R.string.ime_status_listening, R.string.ime_switched_to_phone_mic), s.talk())
        assertEquals(
            Talk(R.string.ime_status_hearing, R.string.ime_switched_to_phone_mic),
            s.copy(phase = VoiceImePhase.HEARING, partial = "hello").talk(),
        )
        // Push to talk and the lock say it too: leading the line for its first seconds, then beside their own.
        val held = VoiceIme.holding(s)
        val locked = VoiceIme.locking(s)
        assertEquals(Talk(R.string.ime_switched_to_phone_mic), held.talk(switchFresh = true))
        assertEquals(Talk(R.string.ime_held_state, R.string.ime_switched_to_phone_mic), held.talk())
        assertEquals(Talk(R.string.ime_switched_to_phone_mic), locked.talk(switchFresh = true))
        assertEquals(Talk(R.string.lock_status, R.string.ime_switched_to_phone_mic), locked.talk())
        // Without a fallback their lines are as before, fresh or not.
        val plain = s.copy(micFellBack = false)
        assertEquals(Talk(R.string.ime_held_state), VoiceIme.holding(plain).talk(switchFresh = true))
        assertEquals(Talk(R.string.lock_status), VoiceIme.locking(plain).talk())
        // The panel's transitions keep the key's state: only HeadsetMic changes it.
        val on = s.copy(headset = HeadsetKey.ON)
        assertEquals(HeadsetKey.ON, VoiceIme.ended(on).first.headset)
        assertEquals(HeadsetKey.ON, VoiceIme.cancelled(on).headset)
        assertEquals(true, VoiceIme.cancelled(on).micFellBack)
    }

    @Test
    fun `held and locked lines say how they end, with no second hint`() {
        assertEquals(Talk(R.string.ime_held_state), VoiceIme.holding(running(EndOfDictation.TAP_STOP)).talk())
        assertEquals(Talk(R.string.lock_status), VoiceIme.locking(running(EndOfDictation.SMART_TURN)).talk())
    }

    @Test
    fun `loading and finishing have no hint`() {
        assertEquals(Talk(R.string.ime_status_loading), VoiceIme.started(VoiceImeState(), modelLoaded = false).talk())
        assertEquals(Talk(R.string.ime_status_finishing), VoiceIme.stopping(running(EndOfDictation.TAP_STOP), exitAfter = false).talk())
    }

    @Test
    fun `a notice from the last session shows while paused, in the quiet ink`() {
        assertEquals(
            Talk(R.string.dictate_no_speech, strong = false),
            VoiceImeState(notice = DictationNotice.NO_SPEECH).talk(),
        )
    }

    @Test
    fun `nothing while a blocker shows its own message`() {
        assertNull(VoiceImeState(blocker = VoiceImeBlocker.NO_MODEL).talk())
    }

    @Test
    fun `the hint shows only when the whole line fits on one line`() {
        val strong = SpanStyle(fontWeight = FontWeight.SemiBold)
        assertEquals("Listening  ·  Tap to stop", talkLine("Listening", "Tap to stop", strong) { true }.text)
        assertEquals("Listening", talkLine("Listening", "Tap to stop", strong) { false }.text)
        var measured: String? = null
        talkLine("Paused", "Tap to talk, or hold", null) { measured = it.text; true }
        assertEquals("it measures the whole line", "Paused  ·  Tap to talk, or hold", measured)
        assertEquals("Listening", talkLine("Listening", null, strong) { error("nothing to measure") }.text)
        val line = talkLine("Listening", "Tap to stop", strong) { true }
        assertEquals("only the word is strong", listOf(0 until 9), line.spanStyles.filter { it.item == strong }.map { it.start until it.end })
    }
}
