package app.marmalade.stt.ui.screen

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import app.marmalade.stt.R
import app.marmalade.stt.data.DataStoreTextProcSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.ui.ComposeActivityRule
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Everything in the snippet, rule and import dialogs can be reached at its full
 * size when the screen is short and the text large (#301): a phone in landscape
 * at 200 %. Without scrolling, the last field is squeezed to what is left.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w740dp-h360dp-land-xxhdpi", fontScale = 2f)
class CleanupDialogsFitTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val stores = TestDataStores()

    /** Not a Compose test rule: a text field in a dialog never lets it go idle. */
    @get:Rule val activities = ComposeActivityRule()

    private val viewModel by lazy {
        val store = stores.open(File(tmp.root, "s.preferences_pb"))
        CleanupListsViewModel(DataStoreTextProcSettings(store, SpeechSettings(store)))
    }

    @Test
    fun `the snippet's text can be reached`() =
        assertReachable(R.string.cleanup_snippets_add, SemanticsActions.SetText) { SnippetsScreen(onBack = {}, viewModel = viewModel) }

    @Test
    fun `the rule's replacement can be reached`() =
        assertReachable(R.string.cleanup_dictionary_add, SemanticsActions.SetText) { DictionaryScreen(onBack = {}, viewModel = viewModel) }

    @Test
    fun `the import's count can be reached`() =
        assertReachable(R.string.cleanup_import, SemanticsProperties.LiveRegion) { DictionaryScreen(onBack = {}, viewModel = viewModel) }

    /** In the dialog that [screen]'s button [label] opens, the last node with [key] shows as tall as on a tall screen. */
    private fun assertReachable(label: Int, key: SemanticsPropertyKey<*>, screen: @Composable () -> Unit) {
        val short = shownHeight(label, key, screen)
        RuntimeEnvironment.setQualifiers("+h1600dp-port")
        assertEquals(shownHeight(label, key, screen), short, 1f)
    }

    private fun shownHeight(label: Int, key: SemanticsPropertyKey<*>, screen: @Composable () -> Unit): Float {
        val activity = activities.start()
        activity.setContent { MarmaladeSttTheme { screen() } }
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (viewModel.config.value == null && System.nanoTime() < deadline) settle()
        settle()
        val text = activity.getString(label)
        // Dictionary's Import button is below the help text, past a short screen's end.
        nodes().forEach { it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action?.invoke(1) }
        settle()
        nodes().single { node ->
            SemanticsActions.OnClick in node.config &&
                (
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } ||
                        text in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    )
        }.config[SemanticsActions.OnClick].action?.invoke()
        settle()
        assertEquals("the screen and its dialog", 2, windows().size)

        nodes().forEach { it.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, 10_000f) }
        settle()
        // Robolectric doesn't lay a dialog's window out again by itself; drawing does.
        val dialog = windows().last()
        dialog.draw(Canvas(Bitmap.createBitmap(dialog.width, dialog.height, Bitmap.Config.ARGB_8888)))
        return nodes().last { key in it.config }.boundsInRoot.height
    }

    /** What TalkBack sees in the top window. */
    private fun nodes() = composeRoots(windows().last()).single().semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun composeRoots(view: View): List<RootForTest> = when (view) {
        is RootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
        else -> emptyList()
    }

    /** Every window, bottom one first; a dialog has its own. */
    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<View> {
        val type = Class.forName("android.view.WindowManagerGlobal")
        return type.getDeclaredField("mViews").apply { isAccessible = true }.get(type.getMethod("getInstance").invoke(null)) as List<View>
    }
}
