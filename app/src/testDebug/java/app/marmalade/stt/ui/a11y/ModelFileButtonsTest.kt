package app.marmalade.stt.ui.a11y

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.install.ImportFailure
import app.marmalade.stt.install.ImportRefusal
import app.marmalade.stt.install.ImportReport
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.RefusedPick
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.Transfer
import app.marmalade.stt.install.TransferOutcome
import app.marmalade.stt.ui.screen.EngineDetails
import app.marmalade.stt.ui.screen.ModelFileActions
import app.marmalade.stt.ui.screen.TransferOutcomeDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Import, export and the download links in the engine details, and the outcome dialog (#211). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class ModelFileButtonsTest {
    @get:Rule
    val rule = createComposeRule()

    private val engine = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
    private var cancelled = 0
    private fun actions(busy: Transfer? = null) =
        ModelFileActions(busy, onImportFiles = {}, onImportFolder = {}, onExport = {}, onCancel = { cancelled++ })

    private fun showDetails(state: InstallState, fileActions: ModelFileActions?, update: InstallState? = null) = rule.setThemedContent {
        EngineDetails(
            engine = engine, state = state, prefs = null, checking = false, snackbarHostState = SnackbarHostState(),
            onAction = {}, onChooseLanguage = {}, onOpenLicense = {}, onDismiss = {}, update = update, fileActions = fileActions,
        )
    }

    private fun button(label: Int) = rule.onNode(hasText(string(label)) and hasClickAction())
    private fun assertNoButton(label: Int) = rule.onNode(hasText(string(label))).assertDoesNotExist()

    @Test
    fun `before install the details offer import and the links, not export`() {
        showDetails(InstallState.NotInstalled, actions())
        button(R.string.model_import_files).assertIsEnabled()
        button(R.string.model_import_folder).assertIsEnabled()
        button(R.string.model_copy_links).assertIsEnabled()
        assertNoButton(R.string.model_export)
    }

    @Test
    fun `once installed they offer export and the links`() {
        showDetails(InstallState.Installed, actions())
        button(R.string.model_export).assertIsEnabled()
        button(R.string.model_copy_links).assertIsEnabled()
        assertNoButton(R.string.model_import_files)
    }

    @Test
    fun `an offered update can be imported too`() {
        showDetails(InstallState.Installed, actions(), update = InstallState.NotInstalled)
        button(R.string.model_import_files).assertIsEnabled()
        button(R.string.model_export).assertIsEnabled()
    }

    @Test
    fun `without file actions none of it shows`() {
        showDetails(InstallState.NotInstalled, fileActions = null)
        assertNoButton(R.string.model_import_files)
        assertNoButton(R.string.model_copy_links)
        rule.onNode(hasText(string(R.string.model_files_label))).assertDoesNotExist()
    }

    @Test
    fun `a running import shows on its button, holds the others and can be cancelled`() {
        showDetails(InstallState.NotInstalled, actions(busy = Transfer.IMPORT))
        button(R.string.model_importing).assertIsNotEnabled()
        button(R.string.model_import_folder).assertIsNotEnabled()
        button(R.string.model_copy_links).assertIsEnabled()
        button(R.string.engine_action_cancel).assertIsEnabled().performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun `no cancel while nothing runs`() {
        showDetails(InstallState.NotInstalled, actions())
        assertNoButton(R.string.engine_action_cancel)
    }

    @Test
    fun `a huge folder's refusals are cut short with a count`() {
        val refused = List(25) { RefusedPick("junk-$it.bin", ImportRefusal.NOT_THIS_ENGINE) }
        val report = ImportReport(installed = false, imported = emptyList(), refused = refused, missing = 4)
        rule.setThemedContent { TransferOutcomeDialog(TransferOutcome.Imported(engine.id, report), onDismiss = {}) }

        rule.onNode(hasText("junk-9.bin", substring = true)).assertExists()
        rule.onNode(hasText("junk-10.bin", substring = true)).assertDoesNotExist()
        val more = ApplicationProvider.getApplicationContext<Application>().resources.getQuantityString(R.plurals.model_import_refused_more, 15, 15)
        rule.onNode(hasText(more)).assertExists()
    }

    @Test
    fun `a folder the provider won't list says so`() {
        rule.setThemedContent { TransferOutcomeDialog(TransferOutcome.ImportFailed(engine.id, ImportFailure.FOLDER_UNREADABLE), onDismiss = {}) }
        rule.onNode(hasText(string(R.string.model_import_folder_unreadable))).assertExists()
    }

    @Test
    fun `copy download links puts the catalog urls on the clipboard`() {
        showDetails(InstallState.NotInstalled, actions())
        button(R.string.model_copy_links).performClick()
        val clipboard = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java)
        assertEquals(engine.files.joinToString("\n") { it.url }, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun `the outcome of a partial import says what is missing and why each refused file was`() {
        val report = ImportReport(
            installed = false,
            imported = listOf("x"),
            refused = listOf(RefusedPick("photo.jpg", ImportRefusal.NOT_THIS_ENGINE), RefusedPick("tokens.txt", ImportRefusal.DAMAGED)),
            missing = 2,
        )
        rule.setThemedContent { TransferOutcomeDialog(TransferOutcome.Imported(engine.id, report), onDismiss = {}) }

        rule.onNode(hasText(string(R.string.model_import_title)) and isHeading()).assertExists()
        val missing = ApplicationProvider.getApplicationContext<Application>().resources
            .getQuantityString(R.plurals.model_import_missing, 2, 2, engine.displayName)
        rule.onNode(hasText(missing)).assertExists()
        rule.onNode(hasText(string(R.string.model_import_refused_line, "photo.jpg", string(R.string.model_refused_not_this_engine)))).assertExists()
        rule.onNode(hasText(string(R.string.model_import_refused_line, "tokens.txt", string(R.string.model_refused_damaged)))).assertExists()
    }

    @Test
    fun `a finished export names its folder`() {
        rule.setThemedContent { TransferOutcomeDialog(TransferOutcome.Exported(engine.id, "Marmalade STT - X (1)"), onDismiss = {}) }
        rule.onNode(hasText(string(R.string.model_export_done, "Marmalade STT - X (1)"))).assertExists()
    }
}
