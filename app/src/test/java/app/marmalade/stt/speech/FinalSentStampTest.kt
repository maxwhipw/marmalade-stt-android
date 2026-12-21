package app.marmalade.stt.speech

import android.app.Application
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Every Final is stamped `final sent t=` under [StreamingSession.TIMING_TAG],
 * whichever session sent it: the timing kit (`tools/speed-audit/summarize.py`)
 * pairs it with the surfaces' `delivered` stamps, and a session without it
 * records nothing (A4, #144).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FinalSentStampTest {

    @Before
    fun clearLogs() = ShadowLog.clear()

    private fun stamps() = ShadowLog.getLogsForTag(StreamingSession.TIMING_TAG).count { it.msg.startsWith("final sent t=") }

    /** Two utterances, each closed by a VAD segment: two Finals in Pause mode. */
    private val twoUtterances = FakeVad(speechFromSample = 1, segmentsAt = listOf(2 * HOP, 5 * HOP))

    @Test
    fun `every StreamingSession Final is stamped`() = runTest(timeout = TEST_TIMEOUT) {
        lateinit var s: StreamingSession
        val mic = FakeMic(List(6) { loudHop }, afterScript = { s.stop() })
        s = StreamingSession(FakeTranscriber { "hello" }, twoUtterances, SessionOptions(), openMic = { _, _ -> mic }, nowMs = { 0L })

        val finals = s.run().toList().filterIsInstance<SttEvent.Final>()

        assertEquals(2, finals.size)
        assertEquals(finals.size, stamps())
    }

    @Test
    fun `every OnlineSession Final is stamped`() = runTest(timeout = TEST_TIMEOUT) {
        lateinit var s: OnlineSession
        val mic = FakeMic(List(6) { loudHop }, afterScript = { s.stop() })
        s = OnlineSession(HelloRecognizer, twoUtterances, SessionOptions()) { _, _ -> mic }

        val finals = s.run().toList().filterIsInstance<SttEvent.Final>()

        assertEquals(2, finals.size)
        assertEquals(finals.size, stamps())
    }

    /** Every stream says "hello". */
    private object HelloRecognizer : StreamingRecognizer {
        override fun createStream(): RecognizerStream = object : RecognizerStream {
            override fun acceptWaveform(samples: FloatArray) = Unit
            override fun decode() = Unit
            override fun text() = "hello"
            override fun inputFinished() = Unit
            override fun release() = Unit
        }

        override fun release() = Unit
    }
}
