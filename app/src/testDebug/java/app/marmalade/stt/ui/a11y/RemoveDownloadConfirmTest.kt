package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.formatBytes
import app.marmalade.stt.ui.screen.RemoveConfirmDialog
import app.marmalade.stt.ui.screen.downloadedBytes
import app.marmalade.stt.ui.screen.removeDownloadConfirms
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The confirm a retired engine's "Remove download" opens (#252), as the Engines tab builds it:
 * the remove dialog with the unfinished download's size, the retired wording and "Remove download".
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class RemoveDownloadConfirmTest {
    @get:Rule
    val rule = createComposeRule()

    private val granite = checkNotNull(SttEngineCatalog.byId("granite-speech-5-470m"))
    private val paused = InstallState.Paused(bytesOnDisk = 200_000_000L, totalBytes = granite.sizeBytes)

    @Test
    fun aRetiredEnginesUnfinishedDownloadAsksBeforeItGoes() {
        assertTrue(removeDownloadConfirms(granite, paused))
        var confirmed = 0
        var dismissed = 0
        rule.setThemedContent {
            RemoveConfirmDialog(
                engine = granite,
                onConfirm = { confirmed++ },
                onDismiss = { dismissed++ },
                sizeBytes = downloadedBytes(paused),
                body = R.string.engine_remove_download_confirm_body_retired,
                confirmLabel = R.string.engine_action_remove_download,
            )
        }

        rule.onNode(isHeading() and hasText(string(R.string.engine_remove_confirm_title, granite.displayName))).assertExists()
        val body = string(R.string.engine_remove_download_confirm_body_retired, formatBytes(200_000_000L, Locale.US))
        rule.onNode(hasText(body)).assertExists()
        assertTrue("says it can't come back: $body", body.contains("won't be able to download it again"))
        rule.onNode(hasText(string(R.string.engine_dialog_cancel)) and hasClickAction()).assertExists()
        rule.assertAccessible()

        rule.onNode(hasText(string(R.string.engine_action_remove_download)) and hasClickAction()).performClick()
        rule.waitForIdle()
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
    }
}
