package app.marmalade.stt.transcribe

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.TestDataStores
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The notification permission: asked once, at the first file run, on Android 13+ only, never for downloads (#232). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NotificationAskTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    /** A NotificationAsk on the settings file in [tmp], as a new process sees it: the last one's store is closed first. */
    private fun <T> withAsk(sdk: Int, granted: Boolean, body: suspend (NotificationAsk) -> T): T {
        val ask = NotificationAsk(ApplicationProvider.getApplicationContext(), stores.open(File(tmp.root, "s.preferences_pb")))
        ask.sdk = sdk
        ask.granted = { granted }
        return runBlocking { body(ask) }
    }

    @Test
    fun `Android 13 and later ask until the dialog has shown once, remembered across restarts`() {
        withAsk(sdk = 33, granted = false) { ask ->
            assertTrue(ask.shouldAsk())
            ask.asked()
            assertFalse(ask.shouldAsk())
        }
        // A new process: the same settings file.
        withAsk(sdk = 33, granted = false) { assertFalse(it.shouldAsk()) }
    }

    @Test
    fun `a process that dies before the dialog shows keeps the chance`() {
        withAsk(sdk = 33, granted = false) { assertTrue(it.shouldAsk()) }
        // Gone before any screen showed the dialog: the next run asks.
        withAsk(sdk = 33, granted = false) { assertTrue(it.shouldAsk()) }
    }

    @Test
    fun `below Android 13 there is no dialog, and the chance is kept for an upgrade`() {
        withAsk(sdk = 32, granted = false) { ask ->
            assertFalse(ask.shouldAsk())
            assertFalse(ask.shouldAsk())
        }
        withAsk(sdk = 33, granted = false) { assertTrue(it.shouldAsk()) }
    }

    @Test
    fun `already allowed at the first run, it is never asked for later, even if revoked`() {
        withAsk(sdk = 34, granted = true) { assertFalse(it.shouldAsk()) }
        withAsk(sdk = 34, granted = false) { assertFalse(it.shouldAsk()) }
    }

    /**
     * Max (2026-12-19): not for model downloads or other background work. The permission is
     * used in exactly two places: the decision and the one dialog, which the Dictate screen
     * shows when a file run asks. Nothing in install/ (downloads) touches either.
     */
    @Test
    fun `only the file run asks, never a download`() {
        val main = File("src/main/java")
        val naming = main.walk().filter { it.isFile && it.readText().contains("permission.POST_NOTIFICATIONS") }.map { it.name }.toSet()
        assertEquals(setOf("NotificationAsk.kt", "DictateScreen.kt"), naming)

        val install = File(main, "app/marmalade/stt/install")
        assertTrue(install.isDirectory)
        val asking = install.walk().filter { f ->
            f.isFile && f.readText().let { "NotificationAsk" in it || "askNotifications" in it || "RequestPermission" in it }
        }.map { it.name }.toList()
        assertEquals(emptyList<String>(), asking)

        val screen = File(main, "app/marmalade/stt/ui/screen/DictateScreen.kt").readText()
        assertEquals("the dialog is launched once, in AskNotificationsEffect", 1, Regex("launch\\(Manifest\\.permission\\.POST_NOTIFICATIONS\\)").findAll(screen).count())
    }
}
