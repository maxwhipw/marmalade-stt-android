package app.marmalade.stt.recognizer

import app.marmalade.stt.R
import app.marmalade.stt.speech.ListenTimeouts
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import app.marmalade.stt.ui.components.Talk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The speak-now sheet's state through one listen (#242), as RecognizeSpeechActivity wires it. */
@OptIn(ExperimentalCoroutinesApi::class)
class SheetListenTest {

    private val events = Channel<SttEvent>(Channel.UNLIMITED)
    private var stops = 0
    private var sheet = SpeechSheet.started(modelLoaded = true)
    private val levels = mutableListOf<Float>()
    private val sheetListen = SheetListen(update = { sheet = it(sheet) }, level = { levels += it })

    private fun send(vararg e: SttEvent) = e.forEach { events.trySend(it) }

    private fun TestScope.start(locked: Boolean = false, request: RecognitionRequest = RecognitionRequest()) = async {
        // The session the activity runs: built by the sheet, for the request as the sheet reads it.
        val session = sheetListen.session(
            request.forSheet(),
            listen = { events.receiveAsFlow() },
            stop = {
                stops++
                events.close()
            },
            pipeline = { TextPipeline(TextProcConfig()) },
        )
        sheetListen.run(session, locked)
    }

    @Test
    fun `the default flow shows the words, then Finishing once the session stops the engine`() = runTest {
        val outcome = start()
        send(SttEvent.Ready, SttEvent.SpeechStarted, SttEvent.Partial("hello"))
        runCurrent()
        assertEquals(SheetPhase.HEARING, sheet.phase)
        assertEquals("hello", sheet.partial)
        // The first utterance ends the request: not "Listening · Stops when you're done" with a lockable mic.
        send(SttEvent.Final("hello world.", nearSilent = false))
        runCurrent()
        assertEquals(1, stops)
        assertEquals(SheetPhase.FINISHING, sheet.phase)
        assertEquals(Talk(R.string.ime_status_finishing), sheet.talk())
        assertEquals(false, sheet.canLock)
        assertEquals("Hello world.", sheet.settled)
        assertEquals("", sheet.partial)
        assertEquals(OneShotOutcome.Text("Hello world."), outcome.await())
    }

    @Test
    fun `locked, every finished utterance stays on the sheet while it goes on listening`() = runTest {
        sheet = SpeechSheet.locking(sheet) // pressed and held before the session existed
        val outcome = start(locked = true)
        send(
            SttEvent.Ready,
            SttEvent.SpeechStarted,
            SttEvent.Final("thanks for having us.", nearSilent = false),
            SttEvent.SpeechStarted,
            SttEvent.Partial("the kids"),
        )
        runCurrent()
        assertEquals(0, stops)
        assertTrue(sheet.locked)
        assertEquals("Thanks for having us.", sheet.settled)
        assertEquals("the kids", sheet.partial)
        send(SttEvent.Final("the kids loved it.", nearSilent = false))
        runCurrent()
        assertEquals("Thanks for having us. The kids loved it.", sheet.settled)
        assertEquals(SheetPhase.LISTENING, sheet.phase)
        assertEquals(Talk(R.string.lock_status), sheet.talk())
        events.close() // the tap: the caller stops the engine
        assertEquals(OneShotOutcome.Text("Thanks for having us. The kids loved it."), outcome.await())
    }

    @Test
    fun `a held popup stops at the mic length cap, shows Finishing and returns what it heard`() = runTest {
        sheet = SpeechSheet.locking(sheet) // pressed and held: nothing ends it on its own
        // Even a caller's minimum length doesn't hold it past the cap (#257).
        val outcome = start(locked = true, request = RecognitionRequest(minimumLengthMs = RecognitionRequest.MAX_MINIMUM_LENGTH_MS))
        send(SttEvent.Ready, SttEvent.SpeechStarted, SttEvent.Final("still talking.", nearSilent = false), SttEvent.SpeechStarted)
        runCurrent()
        advanceTimeBy(RecognitionRequest.MAX_MIC_LENGTH_MS - 1)
        runCurrent()
        assertEquals(0, stops)
        assertEquals(SheetPhase.HEARING, sheet.phase)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, stops)
        assertEquals(SheetPhase.FINISHING, sheet.phase)
        assertEquals(OneShotOutcome.Text("Still talking."), outcome.await())
    }

    @Test
    fun `a no-speech timeout shows Finishing while the engine flushes`() = runTest {
        val outcome = start()
        send(SttEvent.Ready)
        runCurrent()
        assertEquals(SheetPhase.LISTENING, sheet.phase)
        advanceTimeBy(ListenTimeouts.NO_SPEECH_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals(1, stops)
        assertEquals(SheetPhase.FINISHING, sheet.phase)
        assertEquals(OneShotOutcome.NoMatch(heardSpeech = false), outcome.await())
    }

    @Test
    fun `the mic level goes to the halo, and back to nothing at the end`() = runTest {
        val outcome = start()
        send(SttEvent.Ready, SttEvent.Level(-30f), SttEvent.SpeechStarted, SttEvent.Final("hi.", nearSilent = false))
        outcome.await()
        assertEquals(listOf(0.5f, 0f), levels)
        // A level isn't a state change.
        assertEquals(SheetPhase.FINISHING, sheet.phase)
    }
}
