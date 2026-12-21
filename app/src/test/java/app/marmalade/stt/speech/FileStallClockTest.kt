package app.marmalade.stt.speech

import android.app.Application
import android.os.SystemClock
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPausedSystemClock
import org.robolectric.shadows.ShadowSystemClock

/**
 * [FileReadChecks.Stall]'s own clock (#218): a phone that sleeps mid-run
 * (no wake lock: a refused foreground start, or past its ceiling) isn't a
 * stalled decoder. Robolectric's clock can sleep: its deep sleep moves
 * elapsedRealtime and not uptime, as a phone's does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FileStallClockTest {

    @Test
    fun `an hour asleep is not a stall, awake time still is`() {
        val stall = FileReadChecks.Stall()
        val before = SystemClock.elapsedRealtime()
        deepSleep(HOUR_MS)
        assertTrue("the wall clock moved an hour", SystemClock.elapsedRealtime() - before >= HOUR_MS)
        assertFalse("an hour asleep", stall.stalled(inputDone = true))
        assertFalse(stall.stalled(inputDone = false))

        ShadowSystemClock.advanceBy(Duration.ofMillis(FileReadChecks.STALL_AFTER_INPUT_MS + 1))
        assertTrue("10 s awake without output after the end of the input", stall.stalled(inputDone = true))
    }

    /** ShadowPausedSystemClock.deepSleep is protected: only elapsedRealtime moves, as in a phone's suspend. */
    private fun deepSleep(ms: Long) {
        ShadowPausedSystemClock::class.java.getDeclaredMethod("deepSleep", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, ms)
    }

    private companion object {
        const val HOUR_MS = 60L * 60 * 1000
    }
}
