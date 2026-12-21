package app.marmalade.stt.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FileReadChecks]: a read that ended early, and a decoder that stopped (#137). */
class FileReadChecksTest {

    @Test
    fun `reading that ends near the stated length is the file's end`() {
        // The last sample starts a frame before the end; a container's length can be a little off.
        assertFalse(FileReadChecks.endedEarly(lastSampleUs = 3_899_977_000, durationMs = 3_900_064))
        assertFalse("1.9 s short of an hour", FileReadChecks.endedEarly(3_898_100_000, 3_900_000))
        assertFalse("4 % short: a VBR MP3's estimate", FileReadChecks.endedEarly(96_000_000, 100_000))
        assertFalse("unknown length", FileReadChecks.endedEarly(1_000_000, null))
        assertFalse("a 1 s file, nothing read", FileReadChecks.endedEarly(-1, 1_000))
    }

    @Test
    fun `reading that stops well before it is cut short`() {
        assertTrue("half an hour of an hour", FileReadChecks.endedEarly(1_800_000_000, 3_600_000))
        assertTrue("nothing read of a minute", FileReadChecks.endedEarly(-1, 60_000))
        assertTrue("6 % short of 100 s", FileReadChecks.endedEarly(94_000_000, 100_000))
        assertFalse("but 6 % of 10 s is under the floor", FileReadChecks.endedEarly(9_400_000, 10_000))
    }

    @Test
    fun `a decoder stalls only after the time without any progress`() {
        var now = 0L
        val stall = FileReadChecks.Stall { now }
        now = FileReadChecks.STALL_AFTER_INPUT_MS
        assertFalse(stall.stalled(inputDone = true))
        now += 1
        assertTrue("no output for 10 s after the end of the input", stall.stalled(inputDone = true))
        assertFalse("before the end of the input it gets longer", stall.stalled(inputDone = false))

        stall.progressed()
        now += FileReadChecks.STALL_MS
        assertFalse(stall.stalled(inputDone = false))
        now += 1
        assertTrue(stall.stalled(inputDone = false))
    }
}
