package app.marmalade.stt

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.transcribe.FileTranscriptionService
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Every in-app "open the app" (the notifications, the keyboard, the speak-now
 * sheet) starts MainActivity with the launcher's own intent (#220). Android
 * brings a task back only for an intent equal to its root intent, so with any
 * other one the launcher's icon, or the path itself, stacked a new, empty
 * Dictate on the task (seen on an API 35 emulator: the #220 report).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OpenAppIntentTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * The intent a launcher's icon sends (Launcher3's, from dumpsys: `act=MAIN cat=[LAUNCHER] cmp=…`),
     * for the manifest's launcher activity. Not getLaunchIntentForPackage: that one sets the package too.
     */
    private fun launcherIntent(): Intent {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        val activity = context.packageManager.queryIntentActivities(query, 0).single().activityInfo
        return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(activity.packageName, activity.name)
    }

    @Test
    fun `the open-app intent is the launcher's own, in a new task`() {
        val open = MainActivity.openIntent(context)
        assertTrue(open.filterEquals(launcherIntent()))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, open.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun `the file transcription's done notification opens the app with the launcher's intent`() {
        FileTranscriptionService.notifyDone(context, stopped = false)
        val notification = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        val tap = shadowOf(notification.contentIntent)
        assertTrue(tap.isActivityIntent)
        assertTrue(tap.savedIntent.filterEquals(launcherIntent()))
        // #222: on the Dictate tab, even for an activity left on another one (onNewIntent needs CLEAR_TOP | SINGLE_TOP).
        assertTrue(tap.savedIntent.getBooleanExtra(MainActivity.EXTRA_OPEN_DICTATE, false))
        val delivered = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(delivered, tap.savedIntent.flags and delivered)
    }

    @Test
    fun `nothing else in the app builds its own intent for MainActivity`() {
        // The guard for the paths a unit test can't reach (the keyboard's and the sheet's buttons,
        // the download notification): each one goes through MainActivity.openIntent or transcribeIntent.
        val sources = listOf("src/main/java", "src/debug/java")
            .flatMap { File(it).walkTopDown().filter { f -> f.extension == "kt" && f.name != "MainActivity.kt" }.toList() }
        assertTrue("no sources found from ${File(".").absolutePath}", sources.size > 100)
        val others = sources.filter { it.readText().contains("MainActivity::class") }
        assertTrue("$others", others.isEmpty())
    }
}
