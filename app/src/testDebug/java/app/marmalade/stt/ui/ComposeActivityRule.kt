package app.marmalade.stt.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * An activity for a Compose screen that a test runs without the Compose test rule, destroyed after
 * the test (#301).
 *
 * Left alive, its composition goes on in the tests that follow in the same JVM: a snackbar's
 * timeout runs in real time and then posts to the main looper from its own thread. Robolectric
 * empties that looper's queue between tests without running it. If the post was in it, Compose's
 * dispatcher (`AndroidUiDispatcher.Main`, one per process) waits for it forever and posts nothing
 * more, and the next Compose test fails with "Compose did not get idle after … attempts".
 */
class ComposeActivityRule : ExternalResource() {
    private var controller: ActivityController<ComponentActivity>? = null

    /** A new resumed activity; the previous one is destroyed first. */
    fun start(): ComponentActivity {
        destroy()
        return Robolectric.buildActivity(ComponentActivity::class.java).also { controller = it }.setup().get()
    }

    override fun after() = destroy()

    private fun destroy() {
        val started = controller ?: return
        controller = null
        started.pause().stop().destroy()
        // The composition's cancelled coroutines finish on the main looper.
        shadowOf(Looper.getMainLooper()).idle()
    }
}
