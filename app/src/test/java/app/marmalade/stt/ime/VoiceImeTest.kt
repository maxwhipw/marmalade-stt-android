package app.marmalade.stt.ime

import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.ui.screen.DictationNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceImeTest {

    private fun VoiceImeState.feed(vararg events: SttEvent): VoiceImeState =
        events.fold(this) { state, event -> VoiceIme.reduce(state, event) }

    private fun listening(): VoiceImeState =
        VoiceIme.started(VoiceImeState(), modelLoaded = true).feed(SttEvent.Ready)

    @Test
    fun `a session loads, hears speech, shows the partial and drops it on the final`() {
        var s = VoiceIme.started(VoiceImeState(), modelLoaded = false)
        assertEquals(VoiceImePhase.LOADING, s.phase)
        s = s.feed(SttEvent.Ready)
        assertEquals(VoiceImePhase.LISTENING, s.phase)
        s = s.feed(SttEvent.SpeechStarted, SttEvent.Partial("hello wor"))
        assertEquals(VoiceImePhase.HEARING, s.phase)
        assertEquals("hello wor", s.partial)

        s = s.feed(SttEvent.Final("hello world.", nearSilent = false))
        assertEquals("", s.partial)
        assertEquals(VoiceImePhase.LISTENING, s.phase)
    }

    @Test
    fun `the mic opening ends Loading model, and Ready after it changes nothing (#78)`() {
        var s = VoiceIme.started(VoiceImeState(), modelLoaded = false)
        s = s.feed(SttEvent.Listening)
        assertEquals(VoiceImePhase.LISTENING, s.phase)
        s = s.feed(SttEvent.Level(-20f))
        assertTrue("the meter moves while the model loads", s.level > 0f)
        assertEquals(VoiceImePhase.LISTENING, s.feed(SttEvent.Ready).phase)

        // Pause tapped while the model loads: Ready doesn't undo "Finishing".
        s = VoiceIme.stopping(s, exitAfter = false).feed(SttEvent.Ready)
        assertEquals(VoiceImePhase.FINISHING, s.phase)
    }

    @Test
    fun `an empty partial clears the shown one`() {
        // VoiceInputService cleans partials first; a loop or noise caption can leave "".
        val s = listening().feed(SttEvent.SpeechStarted, SttEvent.Partial("hello"), SttEvent.Partial(""))
        assertEquals("", s.partial)
        assertEquals(VoiceImePhase.HEARING, s.phase)
    }

    @Test
    fun `a loaded model skips the loading phase`() {
        assertEquals(VoiceImePhase.LISTENING, VoiceIme.started(VoiceImeState(), modelLoaded = true).phase)
    }

    @Test
    fun `the level maps dBFS onto the meter`() {
        assertEquals(0.5f, listening().feed(SttEvent.Level(-30f)).level, 1e-6f)
    }

    @Test
    fun `Done while listening finishes, then switches back`() {
        var s = VoiceIme.stopping(listening().feed(SttEvent.SpeechStarted), exitAfter = true)
        assertEquals(VoiceImePhase.FINISHING, s.phase)
        assertTrue(s.exitWhenDone)
        // A late SpeechStarted doesn't undo finishing.
        s = s.feed(SttEvent.SpeechStarted, SttEvent.Final("hi", false))
        assertEquals(VoiceImePhase.FINISHING, s.phase)

        val (ended, switchBack) = VoiceIme.ended(s)
        assertTrue(switchBack)
        assertEquals(VoiceImePhase.IDLE, ended.phase)
        assertFalse(ended.exitWhenDone)
    }

    @Test
    fun `the system Back during a session finishes as Done, idle it is the system's (#271)`() {
        val hearing = listening().feed(SttEvent.SpeechStarted, SttEvent.Partial("hello"))
        for (s in listOf(VoiceIme.started(VoiceImeState(), modelLoaded = false), listening(), hearing)) {
            assertTrue(s.phase.name, VoiceIme.backFinishes(s))
        }
        // The service then stops as Done does: the Final lands and the keyboard switches back.
        val (_, switchBack) = VoiceIme.ended(VoiceIme.stopping(hearing, exitAfter = true).feed(SttEvent.Final("hello", false)))
        assertTrue(switchBack)
        // Paused by a tap and still finishing, Back still switches back once the Final is in.
        val pausing = VoiceIme.stopping(hearing, exitAfter = false)
        assertTrue(VoiceIme.backFinishes(pausing))
        assertTrue(VoiceIme.ended(VoiceIme.stopping(pausing, exitAfter = true)).second)
        // Idle (paused, ended, blocked): today's Back, the panel hides.
        assertFalse(VoiceIme.backFinishes(VoiceImeState()))
        assertFalse(VoiceIme.backFinishes(VoiceIme.ended(hearing).first))
        assertFalse(VoiceIme.backFinishes(VoiceIme.blocked(VoiceImeState(), VoiceImeBlocker.NO_MODEL)))
    }

    @Test
    fun `Done after pause still switches back`() {
        var s = VoiceIme.stopping(listening(), exitAfter = false)
        s = VoiceIme.stopping(s, exitAfter = true)
        assertTrue(VoiceIme.ended(s).second)
    }

    @Test
    fun `too far behind finishes like Pause, no Final ends listening, and the too-slow notice shows when idle`() {
        val auto = VoiceIme.configured(listening(), EndOfDictation.PAUSE).feed(SttEvent.SpeechStarted)
        val s = auto.feed(SttEvent.TooFarBehind)
        assertEquals(VoiceImePhase.FINISHING, s.phase)
        val final = SttEvent.Final("the rest.", nearSilent = false)
        assertFalse(VoiceIme.autoEnds(s.feed(final), final, addedWords = true))
        val (ended, switchBack) = VoiceIme.ended(s.feed(final))
        assertFalse(switchBack)
        assertEquals(DictationNotice.TOO_SLOW, ended.notice)
        // TooSlow alone still leaves the panel as it was (#30).
        assertEquals(auto, auto.feed(SttEvent.TooSlow))
        // Nothing transcribed before the cap: still the too-slow message, not "no speech".
        assertEquals(DictationNotice.TOO_SLOW, VoiceIme.ended(s.feed(SttEvent.NoSpeech)).first.notice)
    }

    @Test
    fun `pause stays on the panel`() {
        val s = VoiceIme.stopping(listening(), exitAfter = false)
        assertEquals(VoiceImePhase.FINISHING, s.phase)
        val (ended, switchBack) = VoiceIme.ended(s.feed(SttEvent.NoSpeech))
        assertFalse(switchBack)
        assertEquals(VoiceImePhase.IDLE, ended.phase)
        assertEquals(DictationNotice.NO_SPEECH, ended.notice)
    }

    @Test
    fun `stopping while idle changes nothing`() {
        val idle = VoiceImeState()
        assertEquals(idle, VoiceIme.stopping(idle, exitAfter = true))
    }

    @Test
    fun `an error shows a notice and never switches back, even after Done`() {
        var s = VoiceIme.stopping(listening().feed(SttEvent.Partial("hel")), exitAfter = true)
        s = s.feed(SttEvent.Error(SttErrorKind.MIC, "mic gone"))
        assertEquals(VoiceImePhase.IDLE, s.phase)
        assertEquals("", s.partial)
        assertEquals(DictationNotice.MIC_ERROR, s.notice)

        val (ended, switchBack) = VoiceIme.ended(s)
        assertFalse(switchBack)
        assertEquals(DictationNotice.MIC_ERROR, ended.notice)
    }

    /** #284: the words come first, and in Pause or End word they end listening; the error still keeps the panel up. */
    @Test
    fun `a lost mic's Final in an auto mode doesn't switch back before the error can be read (284)`() {
        val final = SttEvent.Final("what I said", nearSilent = false)
        val auto = VoiceIme.configured(listening(), EndOfDictation.PAUSE).feed(final)
        assertTrue(VoiceIme.autoEnds(auto, final, addedWords = true))

        val s = VoiceIme.autoEnded(auto).feed(SttEvent.Error(SttErrorKind.MIC, "unplugged"))
        val (ended, switchBack) = VoiceIme.ended(s)
        assertFalse(switchBack)
        assertEquals(DictationNotice.MIC_ERROR, ended.notice)
    }

    @Test
    fun `error kinds map to notices`() {
        assertEquals(DictationNotice.MODEL_ERROR, listening().feed(SttEvent.Error(SttErrorKind.MODEL, "")).notice)
        assertEquals(DictationNotice.MODEL_ERROR, listening().feed(SttEvent.Error(SttErrorKind.MODEL_LOAD, "")).notice)
        assertEquals(
            DictationNotice.RECOGNITION_ERROR,
            listening().feed(SttEvent.Error(SttErrorKind.RECOGNITION, "")).notice,
        )
        assertEquals(DictationNotice.BUSY, listening().feed(SttEvent.Error(SttErrorKind.BUSY, "")).notice)
    }

    @Test
    fun `starting again clears the last notice`() {
        val failed = listening().feed(SttEvent.Error(SttErrorKind.BUSY, "busy"))
        assertNull(VoiceIme.started(failed, modelLoaded = true).notice)
    }

    @Test
    fun `cancel drops the partial and the pending switch back`() {
        val s = VoiceIme.cancelled(
            VoiceIme.stopping(listening().feed(SttEvent.Partial("hello"), SttEvent.Level(-10f)), exitAfter = true),
        )
        assertEquals(VoiceImePhase.IDLE, s.phase)
        assertEquals("", s.partial)
        assertEquals(0f, s.level)
        assertFalse(VoiceIme.ended(s).second)
    }

    @Test
    fun `a blocker is set and cleared`() {
        val blocked = VoiceIme.blocked(VoiceImeState(), VoiceImeBlocker.NO_MIC_PERMISSION)
        assertEquals(VoiceImeBlocker.NO_MIC_PERMISSION, blocked.blocker)
        assertNull(VoiceIme.blocked(blocked, null).blocker)
    }

    // ---- End of speech and the lock (#43) --------------------------------------

    private val autoModes = listOf(EndOfDictation.SMART_TURN, EndOfDictation.PAUSE, EndOfDictation.END_WORD)

    private fun listening(end: EndOfDictation, locked: Boolean = false): VoiceImeState =
        VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true, locked = locked), end).feed(SttEvent.Ready)

    private val final = SttEvent.Final("send the report.", nearSilent = false)

    @Test
    fun `Pause and End word - the first committed Final acts like Done, and the session switches back when it ends`() {
        for (end in listOf(EndOfDictation.PAUSE, EndOfDictation.END_WORD)) {
            val s = listening(end).feed(SttEvent.SpeechStarted, final)
            assertTrue(end.name, s.autoStop)
            assertFalse(end.name, s.staysOnAutoEnd)
            assertTrue(end.name, VoiceIme.autoEnds(s, final, addedWords = true))
            assertTrue(end.name, VoiceIme.idlePauses(s))
            // The service's auto end, then the flow ends.
            val done = VoiceIme.autoEnded(s)
            assertEquals(VoiceImePhase.FINISHING, done.phase)
            assertTrue(done.exitWhenDone)
            assertTrue(VoiceIme.ended(done).second)
        }
    }

    @Test
    fun `Smart Turn - its end stops listening, the panel stays, and the next tap goes on (#260)`() {
        val s = listening(EndOfDictation.SMART_TURN).feed(SttEvent.SpeechStarted, final)
        assertTrue(s.autoStop)
        assertTrue(s.staysOnAutoEnd)
        assertTrue(VoiceIme.autoEnds(s, final, addedWords = true))
        assertTrue(VoiceIme.idlePauses(s))
        val stopped = VoiceIme.autoEnded(s)
        assertEquals(VoiceImePhase.FINISHING, stopped.phase)
        assertFalse(stopped.exitWhenDone)
        val (idle, switchBack) = VoiceIme.ended(stopped)
        assertFalse("the keyboard stays open", switchBack)
        assertEquals(VoiceImePhase.IDLE, idle.phase)
        assertTrue("kept for the next session", idle.staysOnAutoEnd)
        assertEquals("a tap starts listening again", MicCommand.START, VoiceIme.tapCommand(idle))
    }

    @Test
    fun `Smart Turn - Done still switches back, before or after its end`() {
        val s = listening(EndOfDictation.SMART_TURN).feed(SttEvent.SpeechStarted)
        assertTrue(VoiceIme.ended(VoiceIme.stopping(s, exitAfter = true)).second)
        // Done tapped while its end's Final is still finishing.
        val finishing = VoiceIme.autoEnded(s.feed(final))
        assertTrue(VoiceIme.ended(VoiceIme.stopping(finishing, exitAfter = true)).second)
    }

    @Test
    fun `auto modes - a Final the cleanup dropped doesn't end listening, an end word does even when empty`() {
        val s = listening(EndOfDictation.PAUSE).feed(SttEvent.SpeechStarted, final)
        assertFalse(VoiceIme.autoEnds(s, final, addedWords = false))
        val emptyEndWord = SttEvent.Final("", nearSilent = true, endWord = true)
        assertTrue(VoiceIme.autoEnds(listening(EndOfDictation.END_WORD), emptyEndWord, addedWords = false))
        assertFalse(VoiceIme.autoEnds(s, SttEvent.NoSpeech, addedWords = false))
    }

    @Test
    fun `auto modes - the Final a mic tap flushes lands, and the panel stays`() {
        val tapped = VoiceIme.stopping(listening(EndOfDictation.SMART_TURN).feed(SttEvent.SpeechStarted), exitAfter = false)
        val s = tapped.feed(final)
        assertFalse(VoiceIme.autoEnds(s, final, addedWords = true))
        assertFalse(VoiceIme.ended(s).second)
    }

    @Test
    fun `Tap to stop - no Final ends listening, the idle pause is off and the lock action doesn't lock`() {
        val s = listening(EndOfDictation.TAP_STOP).feed(SttEvent.SpeechStarted, final.copy(endWord = true))
        assertFalse(s.autoStop)
        assertFalse(VoiceIme.autoEnds(s, final, addedWords = true))
        assertFalse(VoiceIme.idlePauses(s))
        assertFalse(s.canLock) // the panel doesn't offer the lock action
        assertEquals(s, VoiceIme.locking(s))
        // Started by the lock action: Tap to stop drops the lock.
        assertFalse(listening(EndOfDictation.TAP_STOP, locked = true).locked)
        // The Final itself is still handled: the partial goes, listening goes on.
        assertEquals(VoiceImePhase.LISTENING, s.phase)
        assertEquals("", s.partial)
    }

    @Test
    fun `lock - the long-press action in an auto mode locks, Finals commit but never end listening, no idle pause`() {
        for (end in autoModes) {
            val running = listening(end).feed(SttEvent.SpeechStarted)
            assertTrue(running.canLock)
            val locked = VoiceIme.locking(running)
            assertTrue(end.name, locked.locked)
            assertFalse(locked.canLock)
            val after = locked.feed(final)
            assertEquals(VoiceImePhase.LISTENING, after.phase)
            assertTrue(after.locked)
            assertFalse(end.name, VoiceIme.autoEnds(after, final, addedWords = true))
            assertFalse(end.name, VoiceIme.autoEnds(after, final.copy(endWord = true), addedWords = true))
            assertFalse(end.name, VoiceIme.idlePauses(after))
        }
    }

    @Test
    fun `lock - a tap unlocks and stops, the Final lands and the panel stays`() {
        val locked = VoiceIme.locking(listening(EndOfDictation.SMART_TURN).feed(SttEvent.SpeechStarted))
        val tapped = VoiceIme.stopping(locked, exitAfter = false)
        assertFalse(tapped.locked)
        assertEquals(VoiceImePhase.FINISHING, tapped.phase)
        val s = tapped.feed(final)
        assertFalse(VoiceIme.autoEnds(s, final, addedWords = true))
        val (idle, switchBack) = VoiceIme.ended(s)
        assertFalse(switchBack)
        assertFalse(idle.locked)
        assertEquals(VoiceImePhase.IDLE, idle.phase)
    }

    @Test
    fun `lock - the long-press action while idle starts listening locked, and Done, cancel and errors drop the lock`() {
        val idle = VoiceImeState()
        assertTrue(idle.canLock)
        assertFalse(VoiceImeState(blocker = VoiceImeBlocker.NO_MODEL).canLock)
        // Locking needs a session: the service starts one instead.
        assertEquals(idle, VoiceIme.locking(idle))
        val s = listening(EndOfDictation.PAUSE, locked = true)
        assertTrue(s.locked)
        // Done still switches back.
        val done = VoiceIme.stopping(s, exitAfter = true)
        assertFalse(done.locked)
        assertTrue(VoiceIme.ended(done).second)
        assertFalse(VoiceIme.cancelled(s).locked)
        assertFalse(s.feed(SttEvent.Error(SttErrorKind.MIC, "gone")).locked)
        // Nothing to lock while finishing.
        assertFalse(VoiceIme.stopping(listening(EndOfDictation.PAUSE), exitAfter = false).canLock)
    }

    // Push to talk (#132): a finger holds the mic past the threshold.

    @Test
    fun `hold - in every end of speech, Finals commit but none ends listening and the idle pause is off`() {
        for (end in autoModes + EndOfDictation.TAP_STOP) {
            val held = VoiceIme.holding(listening(end).feed(SttEvent.SpeechStarted))
            assertTrue(end.name, held.held)
            assertFalse(end.name, held.canLock)
            val after = held.feed(final)
            assertEquals(end.name, VoiceImePhase.LISTENING, after.phase)
            assertTrue(end.name, after.held)
            assertFalse(end.name, VoiceIme.autoEnds(after, final, addedWords = true))
            assertFalse(end.name, VoiceIme.idlePauses(after))
        }
    }

    @Test
    fun `hold - an end word still ends the take early, as Done (End word mode only)`() {
        val endWord = final.copy(endWord = true)
        val held = VoiceIme.holding(listening(EndOfDictation.END_WORD).feed(SttEvent.SpeechStarted)).feed(endWord)
        assertTrue(VoiceIme.autoEnds(held, endWord, addedWords = true))
        assertTrue(VoiceIme.autoEnds(held, endWord, addedWords = false))
        // Done's stop drops the hold, so the finger's later release stops nothing.
        val done = VoiceIme.stopping(held, exitAfter = true)
        assertFalse(done.held)
        assertFalse(VoiceIme.released(done).second)
        assertTrue(VoiceIme.ended(done).second)
        // Tap to stop has no end word: the engine never flags one, and nothing ends listening there.
        val tapStop = VoiceIme.holding(listening(EndOfDictation.TAP_STOP).feed(SttEvent.SpeechStarted))
        assertFalse(VoiceIme.autoEnds(tapStop, endWord, addedWords = true))
    }

    @Test
    fun `hold - letting go stops as a mic tap does, the Final lands and the panel stays`() {
        val held = VoiceIme.holding(listening(EndOfDictation.SMART_TURN).feed(SttEvent.SpeechStarted))
        val (released, stop) = VoiceIme.released(held)
        assertTrue(stop)
        assertFalse(released.held)
        // The service then calls stop(exitAfter = false), as the mic tap.
        val finishing = VoiceIme.stopping(released, exitAfter = false).feed(final)
        assertFalse(VoiceIme.autoEnds(finishing, final, addedWords = true))
        val (idle, switchBack) = VoiceIme.ended(finishing)
        assertFalse(switchBack)
        assertEquals(VoiceImePhase.IDLE, idle.phase)
    }

    @Test
    fun `hold - it survives the session reading Tap to stop, and needs a running session`() {
        // A hold from idle: the touch-down started the session, the threshold comes before the settings read.
        val started = VoiceIme.started(VoiceImeState(), modelLoaded = false)
        val held = VoiceIme.configured(VoiceIme.holding(started), EndOfDictation.TAP_STOP)
        assertTrue(held.held)
        assertTrue(VoiceIme.released(held).second)
        // No session, or one already finishing: nothing to hold, and the release stops nothing.
        assertFalse(VoiceIme.holding(VoiceImeState()).held)
        val finishing = VoiceIme.stopping(listening(EndOfDictation.PAUSE), exitAfter = false)
        assertFalse(VoiceIme.holding(finishing).held)
        assertFalse(VoiceIme.released(finishing).second)
    }

    @Test
    fun `hold - cancel, errors, the cap and the session's end drop it`() {
        val held = VoiceIme.holding(listening(EndOfDictation.PAUSE).feed(SttEvent.SpeechStarted))
        assertFalse(VoiceIme.cancelled(held).held)
        assertFalse(held.feed(SttEvent.Error(SttErrorKind.MIC, "gone")).held)
        assertFalse(held.feed(SttEvent.TooFarBehind).held)
        assertFalse(VoiceIme.ended(held).first.held)
        // A new session starts unheld.
        assertFalse(VoiceIme.started(held, modelLoaded = true).held)
    }

    @Test
    fun `mic commands - a touch-down starts an idle session, the tap stops a running one`() {
        val idle = VoiceImeState()
        assertEquals(MicCommand.START, VoiceIme.downCommand(idle))
        assertEquals(MicCommand.START, VoiceIme.tapCommand(idle))
        val blocked = VoiceImeState(blocker = VoiceImeBlocker.NO_MIC_PERMISSION)
        assertEquals(MicCommand.NOTHING, VoiceIme.downCommand(blocked))
        assertEquals(MicCommand.NOTHING, VoiceIme.tapCommand(blocked))
        val running = listening(EndOfDictation.SMART_TURN)
        assertEquals(MicCommand.NOTHING, VoiceIme.downCommand(running))
        assertEquals(MicCommand.STOP, VoiceIme.tapCommand(running))
        val finishing = VoiceIme.stopping(running, exitAfter = false)
        assertEquals(MicCommand.NOTHING, VoiceIme.downCommand(finishing))
        assertEquals(MicCommand.NOTHING, VoiceIme.tapCommand(finishing))
    }

    @Test
    fun `the hold threshold is half a second, or the phone's longer touch-and-hold delay`() {
        assertEquals(500L, holdThresholdMs(400L)) // Short, the default
        assertEquals(1000L, holdThresholdMs(1000L)) // Medium
        assertEquals(1500L, holdThresholdMs(1500L)) // Long
    }
}
