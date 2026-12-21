package app.marmalade.stt.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #201: [PartialPace] sizes live partials to a time budget from the engine's own decodes. */
class PartialPaceTest {

    private val second = MIC_SAMPLE_RATE

    @Test
    fun `before any decode the window is the fixed one and partials run`() {
        val pace = PartialPace()
        assertEquals(StreamingSession.PARTIAL_WINDOW_SAMPLES, pace.windowSamples(1_000))
        assertFalse(pace.tooSlow(1_000))
        assertEquals(0L, pace.msPerSecond)
    }

    @Test
    fun `short decodes don't set the pace`() {
        val pace = PartialPace()
        pace.record(decodeMs = 5_000, samples = PartialPace.MIN_MEASURED_SAMPLES - 1)
        assertEquals(StreamingSession.PARTIAL_WINDOW_SAMPLES, pace.windowSamples(1_000))
    }

    @Test
    fun `the window is the audio decoded in the budget, between the shortest and the fixed window`() {
        val pace = PartialPace()
        pace.record(decodeMs = 400, samples = 2 * second) // 200 ms per second
        assertEquals(5 * second, pace.windowSamples(1_000))
        assertEquals(200L, pace.msPerSecond)
        pace.record(decodeMs = 100, samples = 2 * second) // fast: capped at the fixed window
        assertEquals(StreamingSession.PARTIAL_WINDOW_SAMPLES, pace.windowSamples(1_000))
        pace.record(decodeMs = 1_000, samples = 2 * second) // slow: never shorter than the shortest
        assertEquals(PartialPace.MIN_WINDOW_SAMPLES, pace.windowSamples(1_000))
    }

    @Test
    fun `partials pause after two decodes too slow for the shortest window, and resume after a fast one`() {
        val pace = PartialPace()
        pace.record(decodeMs = 1_000, samples = 2 * second) // 4 s would take 2 s
        assertFalse("one slow decode could be noise", pace.tooSlow(1_000))
        pace.record(decodeMs = 1_000, samples = 2 * second)
        assertTrue(pace.tooSlow(1_000))
        assertFalse("a bigger budget affords it", pace.tooSlow(2_000))
        pace.record(decodeMs = 400, samples = 4 * second) // a fast Final
        assertFalse(pace.tooSlow(1_000))
    }
}
