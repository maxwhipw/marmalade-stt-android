package app.marmalade.stt.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** [feed]: the model resets when the main VAD's speech ends, in lockstep with the early VAD (#239). */
class SpeechVadFeedTest {
    private val w = StreamingSession.VAD_WINDOW_SIZE

    private fun feedAll(main: SpeechVad, early: SpeechVad?, windows: Int) =
        repeat(windows) { main.feed(FloatArray(w), early) }

    @Test
    fun `both models reset at the window where speech ends on the main VAD`() {
        val main = FakeVad(speechFromSample = 2 * w, speechUntilSample = 6 * w)
        val early = FakeVad(speechFromSample = 2 * w, speechUntilSample = 4 * w)
        feedAll(main, early, windows = 10)
        assertEquals(listOf(6 * w), main.modelResets)
        assertEquals(listOf(6 * w), early.modelResets)
    }

    @Test
    fun `an early VAD still in a segment of its own is not reset`() {
        // Past the max speech length each detector splits by its own buffer: the main one can close
        // while the early one is mid-segment.
        val main = FakeVad(speechFromSample = 2 * w, speechUntilSample = 6 * w)
        val early = FakeVad(speechFromSample = 5 * w, speechUntilSample = 9 * w)
        feedAll(main, early, windows = 12)
        assertEquals(listOf(6 * w), main.modelResets)
        assertEquals(emptyList<Int>(), early.modelResets)
    }

    @Test
    fun `no reset while speech continues or before any speech`() {
        val main = FakeVad(speechFromSample = 3 * w)
        feedAll(main, null, windows = 10)
        assertEquals(emptyList<Int>(), main.modelResets)
    }
}
