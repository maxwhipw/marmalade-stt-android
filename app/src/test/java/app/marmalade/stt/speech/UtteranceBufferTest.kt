package app.marmalade.stt.speech

import app.marmalade.stt.speech.StreamingSession.Companion.VAD_WINDOW_SIZE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [UtteranceBuffer]: the two ways [StreamingSession] counts a position, and the one way audio leaves. */
class UtteranceBufferTest {

    private fun ramp(from: Int, count: Int) = FloatArray(count) { (from + it).toFloat() }

    @Test
    fun `windows are taken whole, with audio after them, and counted as fed`() {
        val buffer = UtteranceBuffer()
        buffer.append(ramp(0, 2 * VAD_WINDOW_SIZE))

        assertTrue(buffer.hasWindow())
        assertArrayEquals(ramp(0, VAD_WINDOW_SIZE), buffer.takeWindow(), 0f)
        // The second window would leave nothing after it: it waits for the next hop.
        assertFalse(buffer.hasWindow())
        assertEquals(VAD_WINDOW_SIZE, buffer.offset)
        assertEquals(VAD_WINDOW_SIZE, buffer.fed)
    }

    @Test
    fun `dropFirst shifts every index and keeps stream positions`() {
        val buffer = UtteranceBuffer()
        buffer.append(ramp(0, 10 * VAD_WINDOW_SIZE))
        repeat(8) { buffer.takeWindow() }
        buffer.speechStart = 2 * VAD_WINDOW_SIZE
        buffer.onset = 6 * VAD_WINDOW_SIZE

        buffer.dropFirst(3 * VAD_WINDOW_SIZE)

        assertEquals(5 * VAD_WINDOW_SIZE, buffer.offset)
        assertEquals(8 * VAD_WINDOW_SIZE, buffer.fed) // the VAD's count never goes back
        assertEquals(3 * VAD_WINDOW_SIZE, buffer.onset)
        assertEquals(0, buffer.speechStart) // the utterance now starts at the buffer's start
        assertEquals(3 * VAD_WINDOW_SIZE, buffer.start)
        assertEquals(4 * VAD_WINDOW_SIZE, buffer.toStream(VAD_WINDOW_SIZE))
        assertEquals(VAD_WINDOW_SIZE, buffer.toIndex(4 * VAD_WINDOW_SIZE))
        // The sample at a stream position is the same before and after.
        assertEquals((4 * VAD_WINDOW_SIZE).toFloat(), buffer.copyRange(VAD_WINDOW_SIZE, VAD_WINDOW_SIZE + 1)[0])
    }
}
