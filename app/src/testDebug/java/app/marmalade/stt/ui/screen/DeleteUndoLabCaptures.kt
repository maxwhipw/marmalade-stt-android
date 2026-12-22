package app.marmalade.stt.ui.screen

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.marmalade.stt.R
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextProcConfig
import app.marmalade.stt.ui.ComposeActivityRule
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import java.io.File
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The pictures in `docs/design/delete-undo-lab.html` (#314): deleting a snippet as it is now (c),
 * with an Undo snackbar (a) and with a confirm dialog (b). Not a test: it is skipped unless
 * `DELETE_UNDO_LAB_DIR` names the directory to write the PNGs to.
 *
 * Max picked a, so everything but b is the real [SnippetsScreen]; [ConfirmDelete] is a prototype
 * for the lab, made of the app's components.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeleteUndoLabCaptures {
    /** Not a Compose test rule: under its clock the edit dialog asks for focus before its window is attached. */
    @get:Rule val activities = ComposeActivityRule()
    private val activity by lazy { activities.start() }
    private var confirming by mutableStateOf(false)

    @Test
    fun light() = captureReal(dark = false)

    @Test
    fun dark() = captureReal(dark = true)

    private fun captureReal(dark: Boolean) {
        val settings = FakeSettings()
        val viewModel = CleanupListsViewModel(settings)
        activity.setContent {
            Page(dark) {
                SnippetsScreen(onBack = {}, viewModel = viewModel)
                if (confirming) ConfirmDelete()
            }
        }
        settle()
        click(DELETED.trigger)
        save("edit", dark)

        confirming = true
        save("b-confirm", dark)
        confirming = false
        settle()

        click(string(R.string.cleanup_delete))
        assertEquals(SNIPPETS - DELETED, settings.config.value.snippets)
        save("a-undo", dark)
        // The list once the bar has gone, as it was before #314.
        composeRoots(windows().last().first).single().semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .single { SemanticsActions.Dismiss in it.config }.config[SemanticsActions.Dismiss].action?.invoke()
        save("list", dark)
    }

    /** Long enough for every animation, shorter than the snackbar stays. */
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    /** Clicks the control labelled [text] in the top window. */
    private fun click(text: String) {
        val root = composeRoots(windows().last().first).single()
        val node = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single { node ->
            SemanticsActions.OnClick in node.config &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
        }
        node.config[SemanticsActions.OnClick].action?.invoke()
        settle()
    }

    private fun composeRoots(view: View): List<RootForTest> = when (view) {
        is RootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
        else -> emptyList()
    }

    /** Every window on screen, bottom one first, each dimming what is below it by its own amount. */
    private fun save(name: String, dark: Boolean) {
        settle()
        val windows = windows()
        val page = windows.first().first
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for ((view, params) in windows) {
            if (params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                canvas.drawColor(Color.argb((params.dimAmount * 255).toInt(), 0, 0, 0))
            }
            if (view !== page) layOutAsDialog(view, page)
            canvas.save()
            // Dialogs are centred windows; the page fills the screen.
            canvas.translate((page.width - view.width) / 2f, (page.height - view.height) / 2f)
            view.draw(canvas)
            canvas.restore()
        }
        val file = File(requireNotNull(dir), "$name-${if (dark) "dark" else "light"}.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Android tries a dialog at 320 dp (`config_prefDialogWidth`) first; Robolectric gives it the whole screen's width. */
    private fun layOutAsDialog(view: View, page: View) {
        val width = (320 * page.resources.displayMetrics.density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(page.height, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<Pair<View, WindowManager.LayoutParams>> {
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }.get(global)
        return (field("mViews") as List<View>).zip(field("mParams") as List<WindowManager.LayoutParams>)
    }

    private class FakeSettings : TextProcSettings {
        override val config = MutableStateFlow(TextProcConfig(snippets = SNIPPETS))
        override suspend fun setSnippets(snippets: List<Snippet>) {
            config.value = config.value.copy(snippets = snippets)
        }

        override suspend fun setRemoveFillers(on: Boolean) = Unit
        override suspend fun setSpokenCommands(on: Boolean) = Unit
        override suspend fun setSpokenPunctuation(on: Boolean) = Unit
        override suspend fun setNumbersAsDigits(on: Boolean) = Unit
        override suspend fun setCapitalizeSentences(on: Boolean) = Unit
        override suspend fun setRemoveTrailingPeriod(on: Boolean) = Unit
        override suspend fun setReplacements(rules: List<Replacement>) = Unit
    }

    companion object {
        private val dir = System.getenv("DELETE_UNDO_LAB_DIR")?.let(::File)

        private val DELETED = Snippet("my address", "12 Orchard Lane\nSpringfield")
        private val SNIPPETS = listOf(
            Snippet("my email", "alex@example.com"),
            DELETED,
            Snippet("meeting link", "https://meet.example.com/weekly"),
            Snippet("sign off", "Kind regards,\nAlex"),
        )

        @JvmStatic
        @BeforeClass
        fun onlyForTheLab() = assumeTrue("DELETE_UNDO_LAB_DIR not set", dir != null && dir.isDirectory)
    }
}

@Composable
private fun Page(dark: Boolean, content: @Composable () -> Unit) {
    MarmaladeSttTheme(darkTheme = dark) { Surface(content = content) }
}

/** Option b: the question, styled like [RemoveConfirmDialog]. */
@Composable
private fun ConfirmDelete() {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Delete this snippet?", Modifier.semantics { heading() }) },
        confirmButton = {
            Button(
                onClick = {},
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text(stringResource(R.string.cleanup_delete)) }
        },
        dismissButton = { EngineTextButton(label = stringResource(R.string.cleanup_cancel), onClick = {}) },
    )
}
