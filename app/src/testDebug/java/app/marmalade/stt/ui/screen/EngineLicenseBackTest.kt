package app.marmalade.stt.ui.screen

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.marmalade.stt.R
import app.marmalade.stt.data.PhoneLanguages
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.AndroidDocumentStore
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.GrantHolds
import app.marmalade.stt.install.ModelDownloads
import app.marmalade.stt.install.ModelFileTransfers
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SpeedCalibrator
import app.marmalade.stt.ui.Routes
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.setThemedContent
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Engines → Show more → License, then Back (#278): the real Engines screen and view model under
 * a NavHost wired as AppRoot wires it. The info dialog is its own window; shown over the
 * license while a predictive Back gesture previewed Engines, it took the gesture and Back never
 * left the license. Back (gesture or key) returns to the dialog, and its Close leaves it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class EngineLicenseBackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val viewModels = ViewModelStore()
    private lateinit var nav: NavHostController

    @After
    fun clear() = viewModels.clear()

    private fun string(id: Int) = rule.activity.getString(id)

    private fun viewModel(): EnginesViewModel {
        val settings = SpeechSettings(stores.open(File(tmp.root, "s.preferences_pb")))
        val filesDir = tmp.newFolder("files")
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
        val downloads = ModelDownloads(installer) {}
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 8L shl 30
            override fun probeMs() = 300L
        }
        val documents = AndroidDocumentStore(rule.activity)
        return EnginesViewModel(
            installer,
            downloads,
            settings,
            SpeedCalibrator(hardware, settings, installer),
            ModelFileTransfers(documents, installer, downloads, GrantHolds(documents, tmp.newFile())),
            UserLanguageStore(PhoneLanguages.DEFAULT_LOCALE, settings),
        ).also { viewModels.put("engines", it) }
    }

    /** AppRoot's Engines and license destinations, nothing else. */
    private fun show() {
        val vm = viewModel()
        rule.setThemedContent {
            val navController = rememberNavController().also { nav = it }
            NavHost(navController, startDestination = Routes.Engines) {
                composable(Routes.Engines) { entry ->
                    val current by navController.currentBackStackEntryAsState()
                    EnginesScreen(
                        isCurrent = current?.id == entry.id,
                        onOpenLicense = { key -> navController.navigate(Routes.licenseText(key)) },
                        onChangeLanguages = {},
                        viewModel = vm,
                    )
                }
                composable(
                    route = "${Routes.LicenseText}/{key}",
                    arguments = listOf(navArgument("key") { type = NavType.StringType }),
                ) { entry ->
                    LicenseTextScreen(componentKey = entry.arguments!!.getString("key")!!, onBack = { navController.popBackStack() })
                }
            }
        }
    }

    private val route get() = nav.currentDestination?.route

    private fun dialogs() = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size

    private fun showMoreButtons() =
        rule.onAllNodes(hasContentDescription(string(R.string.engine_show_more), substring = true))

    /** Show more on the first engine, then its License row: the license is on top. */
    private fun openLicense() {
        show()
        rule.waitUntil(10_000) { showMoreButtons().fetchSemanticsNodes().isNotEmpty() }
        showMoreButtons().onFirst().performClick()
        rule.waitForIdle()
        assertEquals(1, dialogs())
        rule.onNode(hasText(string(R.string.engine_detail_license))).performClick()
        rule.waitForIdle()
        assertTrue(route, route!!.startsWith(Routes.LicenseText))
        assertEquals("the dialog closes while the license is on top", 0, dialogs())
    }

    @Test
    fun theBackGestureFromTheLicenseReturnsToTheDialog() {
        openLicense()

        // The gesture's preview composes Engines under the license.
        rule.runOnUiThread {
            rule.activity.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 1000f, 0f, BackEventCompat.EDGE_LEFT))
            rule.activity.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(300f, 1000f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        rule.waitForIdle()
        assertTrue("Engines is composed under the preview", showMoreButtons().fetchSemanticsNodes().isNotEmpty())
        assertEquals("no dialog window takes the gesture", 0, dialogs())

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(Routes.Engines, route)
        assertEquals("the dialog is back", 1, dialogs())

        rule.onNode(hasText(string(R.string.engine_dialog_close))).performClick()
        rule.waitForIdle()
        assertEquals(0, dialogs())
        assertEquals(Routes.Engines, route)
    }

    @Test
    fun theBackKeyFromTheLicenseReturnsToTheDialog() {
        openLicense()

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(Routes.Engines, route)
        assertEquals(1, dialogs())
    }
}
