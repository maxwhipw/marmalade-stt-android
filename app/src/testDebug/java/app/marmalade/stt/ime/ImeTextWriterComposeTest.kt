package app.marmalade.stt.ime

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [ImeTextWriter] against a real Compose `BasicTextField` and its input
 * connection, shaped like the chat boxes of GitHub #22 (Gemini): the field
 * resets whenever its value turns blank (#226). A Final that empties the
 * composing region before committing, outside one batch edit, shows the
 * field a blank in between, and the field throws the dictation away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImeTextWriterComposeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val pipeline = TextPipeline(TextProcConfig())

    /** Every value the field published, and whether it reset on a blank. */
    private val published = mutableListOf<String>()
    private var resets = 0
    private var value by mutableStateOf(TextFieldValue(""))

    private fun resettingField(initial: String) {
        value = TextFieldValue(initial, TextRange(initial.length))
        rule.setContent {
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    published += next.text
                    if (next.text.isBlank() && value.text.isNotBlank()) {
                        resets++
                        value = TextFieldValue("")
                    } else {
                        value = next
                    }
                },
                modifier = Modifier.testTag("field"),
            )
        }
        rule.onNodeWithTag("field").performClick()
        rule.waitForIdle()
    }

    /** The focused field's connection, as an input method gets it. */
    private fun connection(): EditorConnection {
        val root = requireNotNull(rule.activity.window.decorView.composeRoot()) { "no Compose root" }
        val ic = requireNotNull(root.onCreateInputConnection(EditorInfo())) { "the field opened no input connection" }
        return ic.asEditorConnection()
    }

    private fun View.composeRoot(): View? = when {
        this is ViewRootForTest -> this
        this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).composeRoot() }
        else -> null
    }

    /**
     * Dictates [earlier] (a Final of the same session), [partials], then [final], into a resetting
     * field that starts as [initial], each call on its own main-thread turn as an input method's calls
     * arrive; the field must end as [expected] without ever publishing a blank.
     */
    private fun dictate(initial: String, partials: List<String>, final: String, expected: String, earlier: String? = null) {
        resettingField(initial)
        val ic = connection()
        val writer = ImeTextWriter { ic }
        if (earlier != null) rule.runOnIdle { writer.commitFinal(earlier, nearSilent = false, pipeline = pipeline) }
        for (partial in partials) rule.runOnIdle { writer.showPartial(partial, pipeline) }
        rule.runOnIdle { writer.commitFinal(final, nearSilent = false, pipeline = pipeline) }
        rule.waitForIdle()

        assertEquals(expected, value.text)
        assertEquals("resets", 0, resets)
        assertFalse("a blank was published: $published", published.any { it.isBlank() })
    }

    /** Dictates "hello", then its Final. */
    private fun dictateInto(initial: String) {
        val expected = initial + (if (initial.isNotEmpty() && !initial.last().isWhitespace()) " " else "") + "Hello."
        dictate(initial, listOf("hello"), "Hello.", expected)
    }

    @Test
    fun `a Final reaches an empty field that resets on a blank`() = dictateInto("")

    @Test
    fun `a Final reaches a field that starts with a space`() = dictateInto(" ")

    @Test
    fun `a Final reaches a field that starts with a letter`() = dictateInto("a")

    @Test
    fun `a Final reaches a field that starts with a full stop`() = dictateInto(".")

    @Test
    fun `partials that clean up to nothing leave the last one showing, never a blank`() =
        dictate("", listOf("hello", "um", "hello scratch that", "hello again"), "Hello again.", "Hello again.")

    @Test
    fun `scratch that deletes the sentence before it, not the words it reads back`() =
        dictate("", listOf("scratch that"), "Scratch that.", "One.", earlier = "One. Two.")

    @Test
    fun `scratch that takes the session's text back to the typed text (#164)`() =
        dictate("Typed text", listOf("scratch that"), "Scratch that.", "Typed text", earlier = "and dictated")

    @Test
    fun `scratch that leaves typed text alone (#164)`() =
        dictate("Hello there how are you", listOf("scratch that"), "Scratch that.", "Hello there how are you")

    @Test
    fun `a selection survives a cancelled partial, and the next Final replaces it (#282)`() {
        resettingField("Keep this part.")
        rule.runOnIdle { value = value.copy(selection = TextRange(5, 9)) }
        rule.waitForIdle()
        val ic = connection()
        val writer = ImeTextWriter { ic }
        rule.runOnIdle { writer.showPartial("unfinished", pipeline) }
        rule.runOnIdle { writer.clearPartial() }
        rule.waitForIdle()
        assertEquals("Keep this part." to TextRange(5, 9), value.text to value.selection)

        rule.runOnIdle { writer.showPartial("that", pipeline) }
        rule.runOnIdle { writer.commitFinal("that", nearSilent = false, pipeline = pipeline) }
        rule.waitForIdle()
        assertEquals("Keep that part.", value.text)
    }
}
