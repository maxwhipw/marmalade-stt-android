package app.marmalade.stt.transcribe

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [FileServiceControl]: the file service's foreground, wake-lock and stop
 * decisions (#137), with its watcher on a real run flow (#218). The scope is
 * unconfined, so the watcher sees each run as it is set, as the service's
 * Main.immediate one does for updates made on the main thread.
 */
class FileServiceControlTest {

    private val calls = mutableListOf<String>()
    private var refuse = false
    private val runs = MutableStateFlow<FileRun?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val control = FileServiceControl(
        runs,
        scope,
        object : FileServiceControl.Platform {
            override fun goForeground(run: FileRun?): Boolean {
                calls += "foreground"
                return !refuse
            }

            override fun holdWakeLock() {
                calls += "lock"
            }

            override fun releaseWakeLock() {
                calls += "unlock"
            }

            override fun leaveForeground() {
                calls += "leave"
            }

            override fun stop(startId: Int): Boolean {
                calls += "stop $startId"
                return true
            }

            override fun show(run: FileRun) {
                calls += "show ${run.decodedMs}"
            }
        },
    )

    private val running = FileRun(id = 1, name = "a.m4a", running = true)
    private val ended = running.copy(running = false)

    @After
    fun cancelScope() = scope.cancel()

    @Test
    fun `a start with a run going goes foreground and holds the lock, until the run ends`() {
        runs.value = running
        control.onStart(1)
        runs.value = running.copy(decodedMs = 500)
        assertEquals(listOf("foreground", "lock", "show 0", "show 500"), calls)
        calls.clear()

        runs.value = ended
        assertEquals(listOf("unlock", "leave", "stop 1"), calls)
    }

    @Test
    fun `a start that comes after its run ended still goes foreground, then leaves at once without the lock`() {
        // Run B failed fast (busy) before the service's start for it arrived.
        runs.value = ended
        control.onStart(2)
        assertEquals(listOf("foreground", "unlock", "leave", "stop 2"), calls)
        calls.clear()

        runs.value = null // forgotten already
        control.onStart(3)
        assertEquals(listOf("foreground", "unlock", "leave", "stop 3"), calls)
    }

    @Test
    fun `a refused foreground start holds no lock, stops, and its run's progress shows nothing`() {
        refuse = true
        runs.value = running
        control.onStart(1)
        assertEquals(listOf("foreground", "unlock", "leave", "stop 1"), calls)
        calls.clear()

        // The run goes on without the service: no ongoing notification may come back.
        runs.value = running.copy(decodedMs = 500)
        runs.value = running.copy(decodedMs = 1_000)
        runs.value = ended
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `after the time limit a progress update shows nothing`() {
        runs.value = running
        control.onStart(4)
        calls.clear()
        control.onTimeout()
        assertEquals(listOf("unlock", "leave", "stop 4"), calls)
        calls.clear()

        // The run's own end comes a little later; an update can land before the service is destroyed.
        runs.value = running.copy(decodedMs = 2_000)
        runs.value = ended
        control.onDestroy()
        assertEquals(listOf("unlock"), calls)
    }

    @Test
    fun `a stop asks with the latest start, so a newer start keeps the service`() {
        runs.value = running
        control.onStart(5)
        control.onCancelStart(6) // the notification's Cancel, while the run is served: its end stops the service
        calls.clear()
        runs.value = ended
        assertEquals(listOf("unlock", "leave", "stop 6"), calls)
    }

    @Test
    fun `a Cancel start with no run served stops at once`() {
        control.onCancelStart(7)
        assertEquals(listOf("stop 7"), calls)
    }

    @Test
    fun `a new start after a refused one serves its run`() {
        refuse = true
        runs.value = running
        control.onStart(1)
        refuse = false
        val next = FileRun(id = 2, name = null, running = true)
        runs.value = next
        calls.clear()
        control.onStart(2)
        runs.value = next.copy(decodedMs = 100)
        assertEquals(listOf("foreground", "lock", "show 0", "show 100"), calls)
    }
}
