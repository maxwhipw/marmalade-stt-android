package app.marmalade.stt.recognizer

import android.app.Activity
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.marmalade.stt.R
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.ui.components.Talk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSheetTest {

    @Test
    fun `listening phases follow the engine`() {
        var s = SpeechSheet.started(modelLoaded = false)
        assertEquals(SheetPhase.LOADING, s.phase)
        s = SpeechSheet.reduce(s, SttEvent.Ready)
        assertEquals(SheetPhase.LISTENING, s.phase)
        s = SpeechSheet.reduce(s, SttEvent.SpeechStarted)
        assertEquals(SheetPhase.HEARING, s.phase)
        s = SpeechSheet.reduce(s, SttEvent.Partial("hello"))
        assertEquals("hello", s.partial)
        s = SpeechSheet.reduce(s, SttEvent.Final("", nearSilent = true))
        assertEquals(SheetPhase.LISTENING, s.phase)
        assertEquals("", s.partial)
        assertEquals(Activity.RESULT_CANCELED, s.resultCode)
    }

    @Test
    fun `the mic opening ends Loading model, and Ready after it changes nothing (#78)`() {
        var s = SpeechSheet.reduce(SpeechSheet.started(modelLoaded = false), SttEvent.Listening)
        assertEquals(SheetPhase.LISTENING, s.phase)
        assertEquals(SheetPhase.LISTENING, SpeechSheet.reduce(s, SttEvent.Ready).phase)

        // Done pressed while the model loads: Ready doesn't undo "Finishing".
        s = SpeechSheet.reduce(SpeechSheet.stopping(s), SttEvent.Ready)
        assertEquals(SheetPhase.FINISHING, s.phase)
    }

    @Test
    fun `too far behind finishes the sheet and unlocks it`() {
        val locked = SpeechSheet.locking(SpeechSheet.reduce(SpeechSheet.started(modelLoaded = true), SttEvent.SpeechStarted))
        val s = SpeechSheet.reduce(locked, SttEvent.TooFarBehind)
        assertEquals(SheetPhase.FINISHING, s.phase)
        assertFalse(s.locked)
    }

    @Test
    fun `done keeps the sheet finishing even if speech starts again`() {
        var s = SpeechSheet.stopping(SpeechSheet.started(modelLoaded = true))
        assertEquals(SheetPhase.FINISHING, s.phase)
        s = SpeechSheet.reduce(s, SttEvent.SpeechStarted)
        assertEquals(SheetPhase.FINISHING, s.phase)
    }

    @Test
    fun `problems carry their message and result code`() {
        val noSpeech = SpeechSheet.ended(OneShotOutcome.NoMatch(heardSpeech = false))
        assertEquals(SheetProblem.NO_SPEECH, noSpeech.problem)
        assertEquals(RecognizerIntent.RESULT_NO_MATCH, noSpeech.resultCode)
        assertTrue(noSpeech.problem!!.canRetry)

        val noModel = SpeechSheet.ended(OneShotOutcome.Failed(SttErrorKind.MODEL))
        assertEquals(SheetProblem.NO_MODEL, noModel.problem)
        assertEquals(RecognizerIntent.RESULT_CLIENT_ERROR, noModel.resultCode)
        assertFalse(noModel.problem!!.canRetry)

        // #141: a model that is there but failed to load isn't "download a model"; trying again may work.
        val loadFailed = SpeechSheet.ended(OneShotOutcome.Failed(SttErrorKind.MODEL_LOAD))
        assertEquals(SheetProblem.MODEL_LOAD_ERROR, loadFailed.problem)
        assertEquals(RecognizerIntent.RESULT_CLIENT_ERROR, loadFailed.resultCode)
        assertTrue(loadFailed.problem!!.canRetry)

        val mic = SpeechSheet.ended(OneShotOutcome.Failed(SttErrorKind.MIC))
        assertEquals(RecognizerIntent.RESULT_AUDIO_ERROR, mic.resultCode)

        val denied = SpeechSheet.micDenied()
        assertEquals(SheetProblem.MIC_BLOCKED, denied.problem)
        assertEquals(RecognizerIntent.RESULT_AUDIO_ERROR, denied.resultCode)
    }

    @Test
    fun `a language no installed engine transcribes is a problem without retry (#90)`() {
        val unavailable = SpeechSheet.languageUnavailable(LanguageRoute.Unavailable(downloadable = true), "fr-FR")
        assertEquals(SheetPhase.PROBLEM, unavailable.phase)
        assertEquals(SheetProblem.LANGUAGE_UNAVAILABLE, unavailable.problem)
        assertEquals("fr-FR", unavailable.language)
        assertEquals(RecognizerIntent.RESULT_CLIENT_ERROR, unavailable.resultCode)
        assertFalse(unavailable.problem!!.canRetry)
        assertFalse(unavailable.canLock)

        val unsupported = SpeechSheet.languageUnavailable(LanguageRoute.Unavailable(downloadable = false), "xx")
        assertEquals(SheetProblem.LANGUAGE_NOT_SUPPORTED, unsupported.problem)
        assertEquals(RecognizerIntent.RESULT_CLIENT_ERROR, unsupported.resultCode)
        assertFalse(unsupported.problem!!.canRetry)
    }

    @Test
    fun `speech recognizer error codes`() {
        assertEquals(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, speechRecognizerError(OneShotOutcome.NoMatch(false), 34))
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, speechRecognizerError(OneShotOutcome.NoMatch(true), 34))
        assertEquals(SpeechRecognizer.ERROR_AUDIO, speechRecognizerError(OneShotOutcome.Failed(SttErrorKind.MIC), 34))
        assertEquals(
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            speechRecognizerError(OneShotOutcome.Failed(SttErrorKind.MODEL), 31),
        )
        assertEquals(SpeechRecognizer.ERROR_CLIENT, speechRecognizerError(OneShotOutcome.Failed(SttErrorKind.MODEL), 30))
        // #141: a load failure isn't a missing language.
        assertEquals(SpeechRecognizer.ERROR_CLIENT, speechRecognizerError(OneShotOutcome.Failed(SttErrorKind.MODEL_LOAD), 34))
        assertEquals(
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            speechRecognizerError(OneShotOutcome.Failed(SttErrorKind.BUSY), 34),
        )
        assertEquals(Activity.RESULT_OK, OneShotOutcome.Text("hi").recognizerResultCode())
    }

    // ---- The lock (#43) ----------------------------------------------------

    @Test
    fun `press and hold locks a listening sheet, and Finals leave it locked`() {
        var s = SpeechSheet.reduce(SpeechSheet.started(modelLoaded = true), SttEvent.SpeechStarted)
        assertTrue(s.canLock)
        s = SpeechSheet.locking(s)
        assertTrue(s.locked)
        assertFalse(s.canLock)
        s = SpeechSheet.reduce(s, SttEvent.Final("first one.", nearSilent = false))
        assertTrue(s.locked)
        assertEquals(SheetPhase.LISTENING, s.phase)
        // Loading can be locked too: the request is already running.
        assertTrue(SpeechSheet.locking(SpeechSheet.started(modelLoaded = false)).locked)
    }

    @Test
    fun `a tap unlocks and finishes, like Done`() {
        val locked = SpeechSheet.locking(SpeechSheet.started(modelLoaded = true))
        val s = SpeechSheet.stopping(locked)
        assertFalse(s.locked)
        assertEquals(SheetPhase.FINISHING, s.phase)
        assertFalse(s.canLock)
    }

    @Test
    fun `nothing to lock while finishing or after a problem`() {
        val finishing = SpeechSheet.stopping(SpeechSheet.started(modelLoaded = true))
        assertEquals(finishing, SpeechSheet.locking(finishing))
        val problem = SpeechSheet.ended(OneShotOutcome.NoMatch(heardSpeech = false))
        assertEquals(problem, SpeechSheet.locking(problem))
        // Unlocked, a sheet behaves as before.
        assertFalse(SpeechSheet.started(modelLoaded = true).locked)
    }

    @Test
    fun `the screen stays on from the start through finishing, and not on a problem (#248)`() {
        var s = SpeechSheet.started(modelLoaded = false)
        assertTrue(s.listening)
        s = SpeechSheet.reduce(s, SttEvent.Ready)
        assertTrue(s.listening)
        s = SpeechSheet.reduce(s, SttEvent.SpeechStarted)
        assertTrue(s.listening)
        assertTrue(SpeechSheet.stopping(s).listening)
        assertFalse(SpeechSheet.ended(OneShotOutcome.NoMatch(heardSpeech = true)).listening)
        assertFalse(SpeechSheet.ended(OneShotOutcome.Failed(SttErrorKind.MIC)).listening)
        assertFalse(SpeechSheet.micDenied().listening)
    }

    // ---- The R1 layout's state (#242) -----------------------------------

    @Test
    fun `the finished words stay in view, locked, while the next utterance is heard`() {
        var s = SpeechSheet.locking(SpeechSheet.reduce(SpeechSheet.started(modelLoaded = true), SttEvent.SpeechStarted))
        // The session's onText comes before the Final's event.
        s = SpeechSheet.joined(s, "Thanks for having us.")
        s = SpeechSheet.reduce(s, SttEvent.Final("thanks for having us.", nearSilent = false))
        assertEquals("Thanks for having us.", s.settled)
        assertEquals("", s.partial)
        s = SpeechSheet.reduce(SpeechSheet.reduce(s, SttEvent.SpeechStarted), SttEvent.Partial("the kids"))
        assertEquals("Thanks for having us.", s.settled)
        assertEquals("the kids", s.partial)
        // Done keeps them in view while it finishes; a new request starts empty.
        assertEquals("Thanks for having us.", SpeechSheet.stopping(s).settled)
        assertEquals("", SpeechSheet.started(modelLoaded = true).settled)
    }

    @Test
    fun `the talk line says the status and what a tap does now`() {
        // Other apps' requests always end on its own (#41): the hint is there from the start, so a
        // Retry's talk line changes once.
        val auto = SpeechSheet.started(modelLoaded = true)
        assertEquals(Talk(R.string.ime_status_listening, R.string.ime_hint_auto_stop), auto.talk())
        assertEquals(
            Talk(R.string.ime_status_hearing, R.string.ime_hint_auto_stop),
            SpeechSheet.reduce(auto, SttEvent.SpeechStarted).talk(),
        )
        assertEquals(Talk(R.string.ime_status_loading), SpeechSheet.started(modelLoaded = false).talk())
        assertEquals(Talk(R.string.lock_status), SpeechSheet.locking(auto).talk())
        assertEquals(Talk(R.string.ime_status_finishing), SpeechSheet.stopping(SpeechSheet.locking(auto)).talk())
        assertEquals(null, SpeechSheet.ended(OneShotOutcome.NoMatch(heardSpeech = false)).talk())
    }
}
