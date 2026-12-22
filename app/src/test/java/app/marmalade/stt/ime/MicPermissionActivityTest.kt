package app.marmalade.stt.ime

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * When the microphone prompt counts as blocked ([app.marmalade.stt.system.MicPrompt], #301), seen
 * from the keyboard's activity, which then opens the app's settings page. Android gives no
 * rationale both for a prompt it won't show again and for a first one closed unanswered.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MicPermissionActivityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** The keyboard asks once; [rationale] is what Android says after the refusal. Returns whether it was told it is blocked, on the way to the settings page. */
    private fun ask(granted: Boolean = false, rationale: Boolean = false): Boolean {
        ShadowToast.reset()
        val activity = Robolectric.buildActivity(MicPermissionActivity::class.java).setup().get()
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission) { "no prompt" }
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), request.requestedPermissions.toList())
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, rationale)
        val result = if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(result))
        assertTrue(activity.isFinishing)
        return ShadowToast.getTextOfLatestToast() == app.getString(R.string.ime_mic_blocked)
    }

    @Test
    fun `closing the first prompt unanswered is not a block`() {
        assertEquals(false, ask())
        assertEquals("a second refusal in a row, still without the rationale", true, ask())
    }

    @Test
    fun `Don't allow twice is, and stays one after the app restarts`() {
        assertEquals(false, ask(rationale = true))
        assertEquals(true, ask(rationale = false))
        assertEquals("kept on disk", true, ask(rationale = false))
    }

    @Test
    fun `closing the prompt after one Don't allow is not`() {
        assertEquals(false, ask(rationale = true))
        assertEquals(false, ask(rationale = true))
    }

    @Test
    fun `allowing it starts over`() {
        assertEquals(false, ask())
        assertEquals(false, ask(granted = true))
        assertEquals("taken away again in settings", false, ask())
    }

    @Test
    fun `allowing it in Android's settings starts over too`() {
        assertEquals(false, ask())
        assertEquals(true, ask())
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(Robolectric.buildActivity(MicPermissionActivity::class.java).setup().get().isFinishing)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals("turned off again later", false, ask())
    }
}
