package app.marmalade.stt.ui.screen

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import app.marmalade.stt.R
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextProcConfig
import app.marmalade.stt.ui.ComposeActivityRule
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Delete in the snippet and word-rule dialogs, and its Undo (#314), on the real screens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class DeleteUndoTest {
    /** Not a Compose test rule: under its clock the edit dialog asks for focus before its window is attached. */
    @get:Rule val activities = ComposeActivityRule()
    private val activity by lazy { activities.start() }
    private val settings = FakeSettings()
    private var open by mutableStateOf(true)

    private val email = Snippet("my email", "alex@example.com")
    // Saving through the editor would tidy this trigger: Undo must not.
    private val address = Snippet("My  address ", "12 Orchard Lane\n  Springfield\n")
    private val link = Snippet("meeting link", "https://meet.example.com/weekly")

    @Test
    fun `a deleted snippet is gone at once, and Undo puts it back in its place`() {
        showSnippets()
        delete(address.trigger)
        assertEquals(listOf(email, link), settings.config.value.snippets)
        assertTrue(barShown())
        // TalkBack reads the bar as it appears.
        assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite })

        click(string(R.string.dictate_undo))
        assertEquals(listOf(email, address, link), settings.config.value.snippets)
        assertTrue(shown(address.trigger))
        assertFalse(barShown())
    }

    @Test
    fun `a deleted word rule is gone at once, and Undo puts it back in its place`() {
        val teh = Replacement("teh", "the")
        val um = Replacement("basically", "")
        val gh = Replacement("git hub", "GitHub")
        settings.config.value = TextProcConfig(replacements = listOf(teh, um, gh))
        val viewModel = CleanupListsViewModel(settings)
        show { DictionaryScreen(onBack = {}, viewModel = viewModel) }

        val row = activity.getString(R.string.cleanup_dictionary_rule_deletes_description, um.from)
        delete(row)
        assertEquals(listOf(teh, gh), settings.config.value.replacements)
        assertTrue(barShown())

        click(string(R.string.dictate_undo))
        assertEquals(listOf(teh, um, gh), settings.config.value.replacements)
        assertFalse(barShown())
    }

    @Test
    fun `a second delete replaces the first one's Undo`() {
        showSnippets()
        delete(email.trigger)
        delete(link.trigger)
        click(string(R.string.dictate_undo))
        assertEquals(listOf(address, link), settings.config.value.snippets)
        // The first bar isn't waiting behind the second.
        assertFalse(barShown())
    }

    @Test
    fun `once the bar has gone the snippet stays deleted`() {
        val viewModel = showSnippets()
        delete(address.trigger)
        // Ends as its timeout does, which runs in real time (10 s) whatever Robolectric's clock says.
        nodes().single { SemanticsActions.Dismiss in it.config }.config[SemanticsActions.Dismiss].action?.invoke()
        idle(1)
        assertFalse(barShown())
        assertNull(viewModel.deleted.value)
        assertEquals(listOf(email, link), settings.config.value.snippets)
    }

    @Test
    fun `leaving the screen with the bar up keeps the delete`() {
        showSnippets()
        delete(address.trigger)
        open = false
        idle(2)
        assertEquals(listOf(email, link), settings.config.value.snippets)
        // Coming back is a new screen with its own ViewModel.
        open = true
        showSnippets()
        assertFalse(barShown())
        assertFalse(shown(address.trigger))
    }

    @Test
    fun `saving another snippet ends the Undo offer`() {
        val viewModel = showSnippets()
        delete(address.trigger)
        val newer = Snippet("my address", "1 New Street")
        viewModel.saveSnippet(null, newer)
        idle(2)
        assertFalse(barShown())
        assertEquals(listOf(email, link, newer), settings.config.value.snippets)
    }

    @Test
    fun `a delete that couldn't be saved offers no Undo`() {
        showSnippets()
        settings.failing = true
        delete(address.trigger)
        assertFalse(barShown())
        assertTrue(shown(string(R.string.settings_save_failed)))
        assertTrue(shown(address.trigger))
    }

    private fun showSnippets(): CleanupListsViewModel {
        if (settings.config.value.snippets.isEmpty()) {
            settings.config.value = TextProcConfig(snippets = listOf(email, address, link))
        }
        val viewModel = CleanupListsViewModel(settings)
        show { SnippetsScreen(onBack = {}, viewModel = viewModel) }
        return viewModel
    }

    private fun show(screen: @Composable () -> Unit) {
        activity.setContent { MarmaladeSttTheme { if (open) screen() } }
        idle(2)
    }

    /** Opens the row labelled [row] and taps Delete in its dialog. */
    private fun delete(row: String) {
        click(row)
        click(string(R.string.cleanup_delete))
    }

    private fun barShown() = shown(string(R.string.cleanup_deleted))

    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun shown(label: String) = nodes().any { label in it.labels() }

    private fun click(label: String) {
        val node = nodes().single { SemanticsActions.OnClick in it.config && label in it.labels() }
        node.config[SemanticsActions.OnClick].action?.invoke()
        idle(1)
    }

    private fun SemanticsNode.labels(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    /** What the top window shows: the open dialog, or the screen. */
    private fun nodes(): List<SemanticsNode> =
        composeRoots(windows().last()).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }

    private fun composeRoots(view: View): List<RootForTest> = when (view) {
        is RootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<View> {
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        return type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<View>
    }

    private class FakeSettings : TextProcSettings {
        override val config = MutableStateFlow(TextProcConfig())
        var failing = false

        override suspend fun setSnippets(snippets: List<Snippet>) = write { it.copy(snippets = snippets) }
        override suspend fun setReplacements(rules: List<Replacement>) = write { it.copy(replacements = rules) }

        private fun write(edit: (TextProcConfig) -> TextProcConfig) {
            if (failing) throw IOException("the phone's storage is full")
            config.value = edit(config.value)
        }

        override suspend fun setRemoveFillers(on: Boolean) = Unit
        override suspend fun setSpokenCommands(on: Boolean) = Unit
        override suspend fun setSpokenPunctuation(on: Boolean) = Unit
        override suspend fun setNumbersAsDigits(on: Boolean) = Unit
        override suspend fun setCapitalizeSentences(on: Boolean) = Unit
        override suspend fun setRemoveTrailingPeriod(on: Boolean) = Unit
    }
}
