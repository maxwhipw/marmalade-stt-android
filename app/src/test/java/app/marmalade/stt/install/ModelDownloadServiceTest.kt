package app.marmalade.stt.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [goForegroundOrPause]: what [ModelDownloadService] does when Android refuses the foreground (#74 review). */
class ModelDownloadServiceTest {

    private val calls = mutableListOf<String>()

    @Test
    fun goingForegroundLeavesTheDownloadsRunning() {
        val foreground = goForegroundOrPause(goForeground = { calls += "foreground" }, pause = { calls += "pause" }, stop = { calls += "stop" })

        assertTrue(foreground)
        assertEquals(listOf("foreground"), calls)
    }

    @Test
    fun aRefusedForegroundPausesTheDownloadsThenStops() {
        // ForegroundServiceStartNotAllowedException is an IllegalStateException.
        val foreground = goForegroundOrPause(
            goForeground = { throw IllegalStateException("startForegroundService() not allowed") },
            pause = { calls += "pause" },
            stop = { calls += "stop" },
        )

        assertFalse(foreground)
        assertEquals(listOf("pause", "stop"), calls)
    }

    @Test
    fun theNotificationThrottleHoldsBackProgressButNeverAChangeOfTrouble() {
        val throttle = NotifyThrottle(intervalMs = 1_000)
        fun progress(bytes: Long, trouble: DownloadTrouble? = null) = InstallState.Downloading(bytes, 1_000_000, "enc.onnx", trouble)
        val cantReach = DownloadTrouble.Unreachable(null)

        assertTrue(throttle.shouldPost(progress(0), nowMs = 10_000))
        assertFalse("progress within the second", throttle.shouldPost(progress(10_000), nowMs = 10_200))
        // #233: "can't reach" 400 ms after a progress update still posts.
        assertTrue(throttle.shouldPost(progress(10_000, cantReach), nowMs = 10_400))
        assertFalse("the same trouble again", throttle.shouldPost(progress(10_000, cantReach), nowMs = 10_600))
        assertTrue("cleared: posts at once", throttle.shouldPost(progress(20_000), nowMs = 10_700))
        assertTrue("a second on", throttle.shouldPost(progress(30_000), nowMs = 11_700))
        assertTrue("not a download any more", throttle.shouldPost(InstallState.Paused(30_000, 1_000_000), nowMs = 11_800))
    }
}
