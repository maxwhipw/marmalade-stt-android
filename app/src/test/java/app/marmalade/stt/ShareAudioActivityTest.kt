package app.marmalade.stt

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A shared audio file goes to MainActivity in the app's own task, with the
 * flags Android always delivers on and the read grant (#219). Android's task
 * matching itself was checked on an emulator: see the #219 report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareAudioActivityTest {

    private val audio = Uri.parse("content://media/external/audio/media/18")

    private fun share(type: String? = "audio/mp4", stream: Uri? = audio): Intent =
        Intent(Intent.ACTION_SEND).apply {
            setType(type)
            if (stream != null) putExtra(Intent.EXTRA_STREAM, stream)
        }

    /** Runs the activity on [intent]: what it started (or null), and whether it finished. */
    private fun launch(intent: Intent): Pair<Intent?, Boolean> {
        val controller = Robolectric.buildActivity(ShareAudioActivity::class.java, intent).create()
        val activity = controller.get()
        return shadowOf(activity).nextStartedActivity to activity.isFinishing
    }

    @Test
    fun `a shared audio file is handed to MainActivity in the app's task with the read grant, and it finishes`() {
        val (started, finished) = launch(share())
        assertTrue(finished)
        val forwarded = requireNotNull(started)
        val main = ComponentName(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        // The launcher's own intent, so a task it starts is the one the launcher's icon brings back.
        assertTrue(forwarded.filterEquals(Intent.makeMainActivity(main)))
        assertEquals(audio, forwarded.clipData?.getItemAt(0)?.uri)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION
        assertEquals(flags, forwarded.flags and flags)
        assertEquals(audio, MainActivity.transcribeUri(forwarded))
    }

    @Test
    fun `the same file shared twice is handed on twice`() {
        // Android matched the second identical share to the first's task and delivered nothing (#219).
        repeat(2) { assertEquals(audio, launch(share()).first?.let(MainActivity::transcribeUri)) }
    }

    @Test
    fun `anything but a shared audio file starts nothing and finishes`() {
        val notAudio = listOf(
            share(type = "video/mp4"),
            share(type = null),
            share(stream = null),
            share(stream = Uri.parse("file:///data/data/app.marmalade.stt/files/x.wav")),
            Intent(Intent.ACTION_VIEW).setDataAndType(audio, "audio/mp4"),
        )
        for (intent in notAudio) {
            val (started, finished) = launch(intent)
            assertNull("$intent", started)
            assertTrue("$intent", finished)
        }
    }

    @Test
    fun `a share whose grant can't be passed on is still handed on, without it`() {
        // Our UID doesn't hold the URI (the sender granted nothing): Android refuses the grant flag.
        val started = mutableListOf<Intent>()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun startActivity(intent: Intent) {
                if (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) throw SecurityException("no grant")
                started += intent
            }
        }
        ShareAudioActivity.forward(context, audio)
        assertEquals(1, started.size)
        assertEquals(audio, MainActivity.transcribeUri(started.single()))
    }

    @Test
    fun `MainActivity takes only the hand-off, not from Recents, and only content`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val handOff = MainActivity.transcribeIntent(context, audio)
        assertEquals(audio, MainActivity.transcribeUri(handOff))
        assertNull(MainActivity.transcribeUri(Intent(handOff).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNull(MainActivity.transcribeUri(MainActivity.transcribeIntent(context, Uri.parse("file:///sdcard/a.m4a"))))
        // A share sent to MainActivity by name, as before #219, is no longer taken there.
        val sendByName = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("audio/mp4")
        assertNull(MainActivity.transcribeUri(sendByName.putExtra(Intent.EXTRA_STREAM, audio)))
        assertNull(MainActivity.transcribeUri(Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))))
    }
}
