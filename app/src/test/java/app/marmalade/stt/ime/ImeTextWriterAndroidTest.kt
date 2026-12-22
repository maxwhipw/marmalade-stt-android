package app.marmalade.stt.ime

import android.app.Application
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Exercises the Android InputConnection adapter against a framework EditText. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ImeTextWriterAndroidTest {
    private val pipeline = TextPipeline(TextProcConfig())

    private fun field(initial: String) = EditText(RuntimeEnvironment.getApplication()).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setText(initial)
        setSelection(text.length)
    }

    private fun writer(field: EditText): ImeTextWriter {
        val connection = requireNotNull(field.onCreateInputConnection(EditorInfo())).asEditorConnection()
        return ImeTextWriter { connection }
    }

    @Test
    fun `framework editor watchers see a direct replacement with no intermediate blank`() {
        for (initial in listOf("", " ", "   ", "a", ".")) {
            val field = field(initial)
            val writer = writer(field)
            writer.showPartial("hello", pipeline)
            val observed = mutableListOf<String>()
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    observed += s.toString()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })

            assertTrue(writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline))
            writer.clearPartial()

            val expected = initial + (if (initial.isNotEmpty() && !initial.last().isWhitespace()) " " else "") + "Hello."
            assertEquals(listOf(expected), observed)
            assertEquals(expected, field.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
            assertEquals(expected.length, field.selectionStart)
        }
    }

    @Test
    fun `batching alone does not hide explicit removal from framework text watchers`() {
        val field = field("")
        val connection = requireNotNull(field.onCreateInputConnection(EditorInfo()))
        connection.setComposingText("hello", 1)
        val observed = mutableListOf<String>()
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                observed += s.toString()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        connection.beginBatchEdit()
        try {
            connection.setComposingText("", 1)
            connection.finishComposingText()
            connection.commitText("Hello.", 1)
        } finally {
            connection.endBatchEdit()
        }

        assertEquals(listOf("", "Hello."), observed)
    }

    @Test
    fun `framework editor applies commands against committed context`() {
        val field = field("")
        val writer = writer(field)
        writer.commitFinal("One. Two.", nearSilent = false, pipeline = pipeline)
        writer.showPartial("scratch that", pipeline)

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline)) // commands only (#163)
        writer.clearPartial()
        assertEquals("One.", field.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
    }

    @Test
    fun `a restart on an EditText takes the committed partial back without its watchers seeing it go (#223)`() {
        val field = field("")
        var connection = requireNotNull(field.onCreateInputConnection(EditorInfo())).asEditorConnection()
        val writer = ImeTextWriter { connection }
        writer.showPartial("hello wor", pipeline)
        // The app restarts input: the old connection's close commits the partial, a new one opens.
        connection.finishComposingText()
        val info = EditorInfo()
        connection = requireNotNull(field.onCreateInputConnection(info)).asEditorConnection()
        val observed = mutableListOf<String>()
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                observed += s.toString()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        assertFalse(writer.inputRestarted(info.initialSelStart))
        assertEquals(emptyList<String>(), observed)
        assertEquals(0, BaseInputConnection.getComposingSpanStart(field.text))
        assertEquals(9, BaseInputConnection.getComposingSpanEnd(field.text))

        writer.showPartial("hello world", pipeline)
        writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello world.", field.text.toString())
        assertFalse(observed.any { it.isBlank() })
    }

    /** The field's `onUpdateSelection` as it stands, as the framework sends it after each edit. */
    private fun ImeTextWriter.report(field: EditText) = selectionChanged(
        field.selectionStart, field.selectionEnd,
        BaseInputConnection.getComposingSpanStart(field.text), BaseInputConnection.getComposingSpanEnd(field.text),
    )

    @Test
    fun `an EditText that finished composing the partial itself gets it replaced, not doubled (#238)`() {
        val field = field("Hi.")
        val connection = requireNotNull(field.onCreateInputConnection(EditorInfo())).asEditorConnection()
        val writer = ImeTextWriter { connection }.apply { inputStarted(InputType.TYPE_CLASS_TEXT, 3, 3) }
        writer.showPartial("how are you", pipeline)
        writer.report(field)
        connection.finishComposingText() // the editor's own, as Chrome's when a page rewrites the text
        writer.report(field)
        writer.showPartial("how are you doing", pipeline)
        assertEquals("Hi. How are you doing", field.text.toString())
        writer.commitFinal("How are you doing?", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. How are you doing?", field.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
    }

    @Test
    fun `a restart with a selection takes the committed partial back and keeps the selected text (#238)`() {
        for ((select, label) in listOf(0 to 4 to "a word before it", 0 to 20 to "everything")) {
            val field = field("Keep this.")
            var connection = requireNotNull(field.onCreateInputConnection(EditorInfo())).asEditorConnection()
            val writer = ImeTextWriter { connection }.apply { inputStarted(InputType.TYPE_CLASS_TEXT, 10, 10) }
            writer.showPartial("hello wor", pipeline)
            writer.report(field)
            // The app restarts input with a selection: the old connection's close commits the partial.
            connection.finishComposingText()
            field.setSelection(select.first, select.second)
            val info = EditorInfo()
            connection = requireNotNull(field.onCreateInputConnection(info)).asEditorConnection()
            writer.inputStarted(InputType.TYPE_CLASS_TEXT, info.initialSelStart, info.initialSelEnd)

            assertFalse(label, writer.inputRestarted(info.initialSelStart, info.initialSelEnd))
            assertEquals(label, "Keep this. Hello wor", field.text.toString())
            writer.showPartial("hello world", pipeline)
            writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
            assertEquals(label, "Keep this. Hello world.", field.text.toString())
        }
    }

    @Test
    fun `framework editor cancellation removes only the partial`() {
        val field = field("Keep this.")
        val writer = writer(field)
        writer.showPartial("unfinished", pipeline)
        writer.clearPartial()

        assertEquals("Keep this.", field.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
    }

    @Test
    fun `framework editor cancellation leaves a selected paragraph as it was, styling and all (#282)`() {
        val field = field("Keep this part.")
        val bold = StyleSpan(Typeface.BOLD)
        field.text.setSpan(bold, 5, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        field.setSelection(5, 9)
        val writer = writer(field).apply { inputStarted(InputType.TYPE_CLASS_TEXT, 5, 9) }
        writer.showPartial("unfinished", pipeline)
        writer.clearPartial()

        assertEquals("Keep this part.", field.text.toString())
        assertEquals(5 to 9, field.selectionStart to field.selectionEnd)
        assertEquals(5 to 9, field.text.getSpanStart(bold) to field.text.getSpanEnd(bold))

        writer.showPartial("that", pipeline)
        writer.commitFinal("that", nearSilent = false, pipeline = pipeline)
        assertEquals("Keep that part.", field.text.toString())
    }

    @Test
    fun `framework editor replaces a selection whose Final also deletes the space before it (#282)`() {
        val field = field("Hello world again")
        field.setSelection(6, 11)
        val writer = writer(field).apply { inputStarted(InputType.TYPE_CLASS_TEXT, 6, 11) }
        val spokenMarks = TextPipeline(TextProcConfig(spokenPunctuation = true))
        writer.showPartial("comma", spokenMarks)
        writer.commitFinal("comma", nearSilent = false, pipeline = spokenMarks)
        assertEquals("Hello, again", field.text.toString())
    }
}
