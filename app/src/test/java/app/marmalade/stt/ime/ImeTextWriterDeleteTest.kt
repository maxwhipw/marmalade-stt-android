package app.marmalade.stt.ime

import android.app.Application
import android.text.InputType
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The voice keyboard's delete key in the editor ([ImeTextWriter.deleteWord],
 * #168, #228). Under Robolectric for real [android.view.KeyEvent]s: the fake
 * logs each Delete key press by its key and action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImeTextWriterDeleteTest {
    private val pipeline = TextPipeline(TextProcConfig())

    private fun writerFor(editor: FakeEditor?) = ImeTextWriter { editor }

    @Test
    fun `delete removes the word before the cursor and the space before it`() {
        val editor = FakeEditor("Hello there world")
        val writer = writerFor(editor)
        writer.deleteWord()
        assertEquals("Hello there", editor.text)
        // Any composing region another keyboard left is finished first: deleteSurroundingText skips a live one.
        assertEquals(listOf("finishComposingText", "deleteSurroundingText(6)"), editor.calls)
        writer.deleteWord()
        writer.deleteWord()
        assertEquals("", editor.text)
    }

    @Test
    fun `delete leaves the text after the cursor alone`() {
        val editor = FakeEditor("one two three").apply { cursor = 7 }
        writerFor(editor).deleteWord()
        assertEquals("one three", editor.text)
    }

    @Test
    fun `delete finishes a composing region another keyboard left before deleting`() {
        val editor = FakeEditor("Hello there").apply { composing = 6 until 11 }
        writerFor(editor).deleteWord()
        assertEquals("Hello", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `delete with a selection deletes just the selection`() {
        val editor = FakeEditor("keep this part").apply { selection = 5..8 }
        editor.cursor = 9
        writerFor(editor).deleteWord()
        assertEquals("keep  part", editor.text)
        assertEquals(listOf("finishComposingText", "commitText()"), editor.calls)
    }

    @Test
    fun `an editor that won't hand the selection over still loses just the selection, by its reported bounds`() {
        val editor = FakeEditor("keep this part").apply { selection = 5..8; hidesSelection = true; cursor = 9 }
        val writer = writerFor(editor)
        writer.inputStarted(InputType.TYPE_CLASS_TEXT, 5, 9)
        writer.deleteWord()
        assertEquals("keep  part", editor.text)
        assertEquals(listOf("finishComposingText", "setSelection(9, 9)", "deleteSurroundingText(4)"), editor.calls)
        assertEquals("one batch edit", 0, editor.batchDepth)
    }

    @Test
    fun `delete does nothing while a partial is composing`() {
        val editor = FakeEditor("Hello")
        val writer = writerFor(editor)
        writer.showPartial("there", pipeline)
        editor.calls.clear()
        writer.deleteWord()
        assertEquals(emptyList<String>(), editor.calls)
        assertEquals("Hello there", editor.text)
        writer.commitFinal("there", nearSilent = false, pipeline = pipeline)
        writer.deleteWord()
        assertEquals("once the Final is in, it deletes again", "Hello", editor.text)
    }

    @Test
    fun `a TYPE_NULL editor gets one Delete key press, its text never read`() {
        // A terminal: its text reads as null, and asking would be pointless anyway.
        val terminal = FakeEditor("abc").apply { nullTextBefore = true }
        val writer = writerFor(terminal).apply { inputStarted(InputType.TYPE_NULL, -1, -1) }
        writer.deleteWord()
        writer.deleteWord()
        assertEquals("one key per press, even after a press", List(2) { listOf("key(DEL down)", "key(DEL up)") }.flatten(), terminal.calls)
    }

    @Test
    fun `an editor that has never answered a read gets one Delete key press`() {
        val unreadable = FakeEditor("abc").apply { nullTextBefore = true }
        writerFor(unreadable).deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), unreadable.calls)
    }

    @Test
    fun `an editor that reads as empty gets one Delete key press, which also works at a field's start`() {
        val view = FakeEditor("")
        writerFor(view).deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), view.calls)
    }

    @Test
    fun `a read that times out after the field has answered deletes nothing, so a hold can't eat a word letter by letter`() {
        val editor = FakeEditor("one two three")
        val writer = writerFor(editor)
        writer.deleteWord()
        assertEquals("one two", editor.text)
        editor.calls.clear()
        editor.nullTextBefore = true
        writer.selectionChanged(7, 7, -1, -1)
        writer.deleteWord()
        assertEquals(emptyList<String>(), editor.calls)
        assertEquals("one two", editor.text)
        // A new input session hasn't answered yet: the key again.
        writer.inputStarted(InputType.TYPE_CLASS_TEXT, 7, 7)
        writer.deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), editor.calls)
    }

    @Test
    fun `a line break goes as a Delete key press, for rich editors to join the lines themselves`() {
        val editor = FakeEditor("one\n")
        writerFor(editor).deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), editor.calls)
        assertEquals("one", editor.text)
        val crlf = FakeEditor("one\r\n")
        writerFor(crlf).deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), crlf.calls)
        val word = FakeEditor("one\ntwo")
        writerFor(word).deleteWord()
        assertEquals("the word after the break goes as text", "one\n", word.text)
    }

    @Test
    fun `a password field loses one character a press, not the password`() {
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) {
            val editor = FakeEditor("hunter2 secret")
            writerFor(editor).apply { inputStarted(type, 14, 14) }.deleteWord()
            assertEquals("type $type", "hunter2 secre", editor.text)
            assertEquals(listOf("key(DEL down)", "key(DEL up)"), editor.calls)
        }
        val email = FakeEditor("me at home")
        writerFor(email).apply { inputStarted(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 10, 10) }.deleteWord()
        assertEquals("not a password: a word", "me at", email.text)
        // Ordinary fields use VISIBLE_PASSWORD to turn autocorrect off: words, as in any field.
        val noAutocorrect = FakeEditor("hunter2 secret")
        writerFor(noAutocorrect).apply { inputStarted(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 14, 14) }.deleteWord()
        assertEquals("hunter2", noAutocorrect.text)
    }

    @Test
    fun `a second press after a selection delete, before the editor reports, deletes a word, not the old range again`() {
        for (hides in listOf(false, true)) {
            val editor = FakeEditor("hello big world").apply { selection = 6..8; cursor = 9; hidesSelection = hides }
            val writer = writerFor(editor)
            writer.inputStarted(InputType.TYPE_CLASS_TEXT, 6, 9)
            writer.deleteWord()
            assertEquals("hides=$hides", "hello  world", editor.text)
            // No onUpdateSelection yet: the 6..9 bounds are stale, and would take "  w" and "o" → "hello rld".
            writer.deleteWord()
            assertEquals("hides=$hides", " world", editor.text)
        }
    }

    @Test
    fun `a Final over a selection leaves no stale bounds for the next press`() {
        val editor = FakeEditor("hello big world").apply { selection = 6..8; cursor = 9; hidesSelection = true }
        val writer = writerFor(editor)
        writer.inputStarted(InputType.TYPE_CLASS_TEXT, 6, 9)
        writer.commitFinal("small", nearSilent = false, pipeline = pipeline)
        val afterFinal = editor.text
        val cursor = editor.cursor
        editor.calls.clear()
        writer.deleteWord()
        assertFalse("no delete by the old bounds", editor.calls.any { it.startsWith("setSelection") })
        val before = afterFinal.substring(0, cursor)
        assertEquals(before.dropLast(WordDelete.length(before)) + afterFinal.substring(cursor), editor.text)
    }

    @Test
    fun `a selection report from before input started, or after it finished, can't seed the bounds`() {
        val early = FakeEditor("one two three").apply { hidesSelection = true }
        val writer = writerFor(early)
        writer.selectionChanged(0, 7, -1, -1) // the previous field's, arriving late
        writer.inputStarted(InputType.TYPE_CLASS_TEXT, 13, 13)
        writer.deleteWord()
        assertEquals("one two", early.text)
        writer.inputFinished()
        writer.selectionChanged(0, 3, -1, -1)
        writer.deleteWord()
        assertFalse(early.calls.any { it.startsWith("setSelection") })
        assertEquals("one", early.text)
    }

    @Test
    fun `a TYPE_NULL editor gets the Delete key even with reported selection bounds`() {
        val terminal = FakeEditor("abc").apply { nullTextBefore = true; hidesSelection = true }
        val writer = writerFor(terminal).apply { inputStarted(InputType.TYPE_NULL, 0, 2) }
        writer.deleteWord()
        assertEquals(listOf("key(DEL down)", "key(DEL up)"), terminal.calls)
    }

    @Test
    fun `delete with no editor is a no-op`() {
        writerFor(null).deleteWord()
    }

    @Test
    fun `with nothing dictated, the delete key doesn't keep the field's text (#164)`() {
        val editor = FakeEditor("typed words")
        val writer = writerFor(editor)
        writer.deleteWord()
        assertEquals("typed", editor.text)
        val kept = ImeTextWriter::class.java.getDeclaredField("wrote").apply { isAccessible = true }
        assertEquals(null, kept.get(writer))
    }
}
