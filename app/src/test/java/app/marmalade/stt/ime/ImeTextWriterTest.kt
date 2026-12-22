package app.marmalade.stt.ime

import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ImeTextWriter] against a fake editor that behaves like a text field: a
 * buffer, a cursor at the end of what was written, and a composing region.
 * Runs the real default `:textproc` pipeline.
 */
class ImeTextWriterTest {

    /** Models an editor that defers edits until the outermost batch ends. */
    private class DeferredEditor(private val delegate: FakeEditor) : EditorConnection by delegate {
        private var batchDepth = 0
        private val pending = mutableListOf<() -> Unit>()
        val publishedTexts = mutableListOf<String>()
        var active = true
            private set

        private fun publish() {
            publishedTexts += delegate.text
        }

        private fun edit(operation: () -> Unit): Boolean {
            if (!active) return false
            if (batchDepth > 0) {
                pending += operation
            } else {
                operation()
                publish()
            }
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
            edit { delegate.setComposingText(text, newCursorPosition) }
        override fun setComposingRegion(start: Int, end: Int) = edit { delegate.setComposingRegion(start, end) }
        override fun finishComposingText() = edit { delegate.finishComposingText() }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            edit { delegate.deleteSurroundingText(beforeLength, afterLength) }
        override fun commitText(text: CharSequence, newCursorPosition: Int) =
            edit { delegate.commitText(text, newCursorPosition) }

        override fun beginBatchEdit(): Boolean {
            if (!active) return false
            batchDepth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            batchDepth--
            if (batchDepth == 0 && pending.isNotEmpty()) {
                pending.forEach { it() }
                pending.clear()
                publish()
            }
            return batchDepth > 0
        }

        fun closeConnection() {
            pending.clear()
            active = false
        }
    }

    private val pipeline = TextPipeline(TextProcConfig())

    private fun writerFor(editor: FakeEditor?) = ImeTextWriter { editor }

    /** The user dictates [text]: what "scratch that" may take (#164). */
    private fun ImeTextWriter.says(text: String) = apply { commitFinal(text, nearSilent = false, pipeline = pipeline) }

    @Test
    fun `a partial is composed after a separating space`() {
        val editor = FakeEditor("Hello.")
        val writer = writerFor(editor)
        writer.showPartial("how are", pipeline)
        writer.showPartial("how are you", pipeline)
        assertEquals("Hello. How are you", editor.text)
        assertEquals(" How are you", editor.composingText)
    }

    @Test
    fun `no separator after whitespace or in an empty field`() {
        val spaced = FakeEditor("Hello. ")
        writerFor(spaced).showPartial("hi", pipeline)
        assertEquals("Hello. Hi", spaced.text)

        val empty = FakeEditor()
        writerFor(empty).showPartial("hi", pipeline)
        assertEquals("Hi", empty.text)
    }

    @Test
    fun `a final replaces the partial with the pipeline's text`() {
        val editor = FakeEditor("Hello.")
        val writer = writerFor(editor)
        writer.showPartial("how are you", pipeline)
        writer.commitFinal("how are you?", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello. How are you?", editor.text)
        assertNull(editor.composing)
        assertEquals(editor.text.length, editor.cursor)
        assertEquals(0, editor.batchDepth)

        // The next utterance composes and commits after it.
        writer.showPartial("fine", pipeline)
        assertEquals("Hello. How are you? Fine", editor.text)
        writer.commitFinal("Fine.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello. How are you? Fine.", editor.text)
    }

    @Test
    fun `scratch that deletes the previous sentence`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch that", pipeline)
        writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline)
        assertEquals("One.", editor.text)
        // The partial (" scratch that") and " Two." go in one deletion.
        assertTrue("deleteSurroundingText(18)" in editor.calls)
    }

    @Test
    fun `scratch that works when the text before the partial was unreadable at its start`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        editor.nullTextBefore = true
        writer.showPartial("scratch that", pipeline)
        editor.nullTextBefore = false
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", editor.text)
    }

    @Test
    fun `a Final of commands only is applied but adds no words, so Auto-stop keeps listening (#163)`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", editor.text)
        assertFalse(writer.commitFinal("New line.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.\n", editor.text)
        val punct = TextPipeline(TextProcConfig(spokenPunctuation = true))
        assertFalse(writer.commitFinal("comma", nearSilent = false, pipeline = punct))
        assertEquals("One.\n,", editor.text)
        assertTrue(writer.commitFinal("hello new line", nearSilent = false, pipeline = pipeline))
        assertEquals("One.\n, hello\n", editor.text)
        // Commands off: "new line" is ordinary text, and ends the session.
        val off = TextPipeline(TextProcConfig(spokenCommands = false))
        assertTrue(writer.commitFinal("new line", nearSilent = false, pipeline = off))
    }

    @Test
    fun `scratch that uses committed context when the editor truncates partials`() {
        val editor = FakeEditor(maxLength = 13)
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch", pipeline)
        writer.showPartial("scratch that", pipeline)
        assertEquals("One. Two. scr", editor.text)

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", editor.text)
        assertNull(editor.composing)
        assertEquals(0, editor.batchDepth)
    }

    @Test
    fun `deferred editor applies the final before simulated connection teardown`() {
        for (initial in listOf("", "   ", "a", ".")) {
            val buffer = FakeEditor(initial)
            val editor = DeferredEditor(buffer)
            val writer = ImeTextWriter { editor }
            writer.showPartial("hello", pipeline)
            val partial = buffer.text

            assertTrue(writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline))
            writer.clearPartial() // Session cleanup before switching keyboards.
            assertTrue(editor.active)
            editor.closeConnection()

            val expected = initial + (if (initial.isNotEmpty() && !initial.last().isWhitespace()) " " else "") + "Hello."
            assertEquals(expected, buffer.text)
            assertEquals(listOf(partial, expected), editor.publishedTexts)
            assertNull(buffer.composing)
        }
    }

    @Test
    fun `deferred editor applies scratch that with deferred composing removal`() {
        val buffer = FakeEditor()
        val editor = DeferredEditor(buffer)
        val writer = ImeTextWriter { editor }.says("One. Two.")
        writer.showPartial("scratch that", pipeline)

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", buffer.text)
        // The partial and the sentence before it go in one edit; never a blank.
        assertEquals(listOf("One. Two.", "One. Two. scratch that", "One."), editor.publishedTexts)
        assertNull(buffer.composing)
    }

    @Test
    fun `scratch that finds the partial when the field finished composing under it (#226 B2)`() {
        // Chrome finishes composition on a tap: the partial is now ordinary text, still the text's end.
        val editor = FakeEditor("Hi.")
        val writer = writerFor(editor)
        writer.showPartial("how are you", pipeline)
        editor.closeConnection()
        assertEquals("Hi. How are you", editor.text)

        assertFalse(writer.commitFinal("How are you? Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("Hi.", editor.text)
    }

    @Test
    fun `a revised Final of only scratch that removes the committed partial and the sentence before it`() {
        // As above, but the engine revised the utterance to "Scratch that." alone: the partial is still ours, so
        // it goes, and the command scratches the sentence before it.
        val editor = FakeEditor()
        val writer = writerFor(editor).says("Hi.")
        writer.showPartial("how are you", pipeline)
        editor.closeConnection()

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("", editor.text)
    }

    @Test
    fun `scratch that leaves text the app rewrote before the partial alone (#164)`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch that", pipeline)
        editor.replaceBeforeComposing("One. Three, four.")
        assertEquals("One. Three, four. scratch that", editor.text)

        // It may be the user's: the text no longer reads as the session left it.
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One. Three, four.", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `scratch that after the app trimmed the text before the partial deletes what is left`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch that", pipeline)
        editor.replaceBeforeComposing("One.")

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("", editor.text)
    }

    private val userPipeline = TextPipeline(
        TextProcConfig(
            replacements = listOf(Replacement("red car", "blue truck")),
            snippets = listOf(Snippet("my address", "221B Baker Street")),
        ),
    )

    /**
     * Switching to another keyboard: the editor finishes the composing region itself (committing
     * it as it stands) and this keyboard's connection is gone before it can act (#223, GitHub #16).
     */
    private fun switchKeyboardsAfter(initial: String, partial: String): FakeEditor {
        val editor = FakeEditor(initial)
        var connected: FakeEditor? = editor
        val writer = ImeTextWriter { connected }
        writer.showPartial(partial, userPipeline)
        editor.finishComposingText()
        connected = null
        writer.clearPartial() // the service's abort, too late
        return editor
    }

    @Test
    fun `a keyboard switch commits the partial with replacements and snippets applied`() {
        val editor = switchKeyboardsAfter("", "I drove the red car to my address")
        assertEquals("I drove the blue truck to 221B Baker Street", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `a keyboard switch commits numbers as digits and no fillers`() {
        assertEquals("Hello. It's 25% off", switchKeyboardsAfter("Hello.", "um it's twenty five percent off").text)
    }

    @Test
    fun `a cleaned partial joins the text before it with spacing and a capital`() {
        val editor = FakeEditor("Hello.")
        val writer = writerFor(editor)
        writer.showPartial("red car", userPipeline)
        assertEquals(" Blue truck", editor.composingText)
    }

    @Test
    fun `the final writes what the partial showed`() {
        val editor = FakeEditor("Hi.")
        val writer = writerFor(editor)
        writer.showPartial("I drove the red car to my address", userPipeline)
        val shown = editor.text
        editor.calls.clear()
        assertTrue(writer.commitFinal("I drove the red car to my address", nearSilent = false, pipeline = userPipeline))
        assertEquals(shown, editor.text)
        assertEquals("Hi. I drove the blue truck to 221B Baker Street", editor.text)
        assertEquals(listOf("commitText( I drove the blue truck to 221B Baker Street)"), editor.calls)
    }

    @Test
    fun `a partial that would delete earlier text shows as heard`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch that", userPipeline)
        assertEquals(" scratch that", editor.composingText)
        writer.commitFinal("Scratch that.", nearSilent = false, pipeline = userPipeline)
        assertEquals("One.", editor.text)
    }

    @Test
    fun `a spoken mark that replaces a full stop shows cleaned, and the Final tidies it`() {
        val punct = TextPipeline(TextProcConfig(spokenPunctuation = true))
        val editor = FakeEditor("Hello.")
        var connected: FakeEditor? = editor
        val writer = ImeTextWriter { connected }
        writer.showPartial("question mark", punct)
        assertEquals("?", editor.composingText) // not " question mark", which a switch would commit
        writer.commitFinal("question mark", nearSilent = false, pipeline = punct)
        assertEquals("Hello?", editor.text)

        // A keyboard switch before the Final keeps the mark, not the words.
        val switched = FakeEditor("Hello ")
        connected = switched
        val w2 = ImeTextWriter { connected }
        w2.showPartial("comma", punct)
        switched.finishComposingText()
        connected = null
        assertEquals("Hello ,", switched.text)
    }

    @Test
    fun `a partial of only fillers shows nothing`() {
        assertEquals("Hi.", switchKeyboardsAfter("Hi.", "um").text)
    }

    @Test
    fun `a dropped phantom leaves the editor as it was`() {
        val editor = FakeEditor("Hello.")
        val writer = writerFor(editor)
        writer.showPartial("Thank you", pipeline)
        editor.calls.clear()
        writer.commitFinal("Thank you.", nearSilent = true, pipeline = pipeline, silent = true)
        assertEquals("Hello.", editor.text)
        // The partial is still the text's end: finish composing and delete it, in one batch.
        assertEquals(listOf("finishComposingText", "deleteSurroundingText(10)"), editor.calls)
    }

    @Test
    fun `without composing support partials stay out of the editor`() {
        val editor = FakeEditor("Hi.")
        val writer = writerFor(editor).apply { usesComposing = false }
        writer.showPartial("there", pipeline)
        assertEquals("Hi.", editor.text)
        writer.clearPartial()
        assertFalse(editor.calls.any { it.startsWith("setComposingText") || it == "finishComposingText" })

        writer.commitFinal("there", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. There", editor.text)
        assertFalse(editor.calls.any { it.startsWith("setComposingText") })
    }

    @Test
    fun `clearPartial removes the partial and never commits it`() {
        val editor = FakeEditor("Hi")
        val writer = writerFor(editor)
        writer.showPartial("half a sen", pipeline)
        writer.clearPartial()
        assertEquals("Hi", editor.text)
        assertNull(editor.composing)
        assertEquals(2, editor.cursor)

        // Nothing left to clear: no further editor calls.
        editor.calls.clear()
        writer.clearPartial()
        assertEquals(emptyList<String>(), editor.calls)
    }

    @Test
    fun `a partial that cleans up to nothing leaves the last one showing until the Final (#226)`() {
        val buffer = FakeEditor("Hi.")
        val editor = DeferredEditor(buffer)
        val writer = ImeTextWriter { editor }
        writer.showPartial("there", pipeline)
        assertEquals("Hi. There", buffer.text)
        for (blank in listOf("um", "there scratch that")) {
            writer.showPartial(blank, pipeline)
            assertEquals(blank, "Hi. There", buffer.text)
            assertEquals(blank, " There", buffer.composingText)
        }
        writer.showPartial("there you go", pipeline)
        assertEquals("Hi. There you go", buffer.text)

        // A Final that cleans up to nothing takes the partial out, in one edit.
        assertFalse(writer.commitFinal("There you go. Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("Hi.", buffer.text)
        assertNull(buffer.composing)
        assertEquals(listOf("Hi. There", "Hi. There you go", "Hi."), editor.publishedTexts)
    }

    @Test
    fun `a line break at the partial's end waits for the text after it`() {
        val editor = FakeEditor("Hi.")
        val writer = writerFor(editor)
        writer.showPartial("hello new line", pipeline)
        assertEquals(" Hello", editor.composingText)
        writer.showPartial("hello new line new paragraph", pipeline)
        assertEquals(" Hello", editor.composingText)
        writer.showPartial("hello new line there", pipeline)
        assertEquals(" Hello\nThere", editor.composingText)
        writer.commitFinal("Hello new line there.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. Hello\nThere.", editor.text)

        writer.showPartial("new line", pipeline)
        assertNull(editor.composing) // a partial of only a line break composes nothing
        writer.commitFinal("New line.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. Hello\nThere.\n", editor.text)
    }

    @Test
    fun `an empty partial takes the shown one out (a dropped phantom)`() {
        val editor = FakeEditor("Hi")
        val writer = writerFor(editor)
        writer.showPartial("thank you", pipeline)
        writer.showPartial("", pipeline)
        assertEquals("Hi", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `unreadable text before the cursor counts as empty`() {
        val editor = FakeEditor().apply { nullTextBefore = true }
        val writer = writerFor(editor)
        writer.showPartial("hello", pipeline)
        assertEquals("Hello", editor.composingText)
        writer.commitFinal("hello there", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello there", editor.text)
    }

    @Test
    fun `a restart that leaves the field empty is a take, and the next partial composes afresh (#161)`() {
        val editor = FakeEditor()
        val writer = writerFor(editor)
        writer.showPartial("Hello, how are you?", pipeline)
        editor.sendAndClear()
        assertTrue(writer.inputRestarted())
        writer.showPartial("I'm fine.", pipeline)
        assertEquals("I'm fine.", editor.text)
        assertEquals("I'm fine.", editor.composingText)
        // Taken once: a second restart with nothing composing isn't another.
        writer.clearPartial()
        assertFalse(writer.inputRestarted())
    }

    @Test
    fun `an empty field after a filler-only partial is not a take`() {
        val editor = FakeEditor()
        val writer = writerFor(editor)
        writer.showPartial("um", pipeline) // composes nothing
        assertEquals("", editor.text)
        assertFalse(writer.inputRestarted(selStart = 0))
        writer.showPartial("um hello", pipeline)
        assertEquals("Hello", editor.text)
    }

    @Test
    fun `a restart that leaves text in the field is not a take (#161)`() {
        // The partial still composing (a Compose field keeps it).
        val composing = FakeEditor("Hi.")
        val w1 = writerFor(composing)
        w1.showPartial("how are you", pipeline)
        assertFalse(w1.inputRestarted())
        w1.showPartial("how are you doing", pipeline)
        assertEquals("Hi. How are you doing", composing.text)

        // Committed by the old connection's close (an EditText; #130's F7 takes it back).
        val committed = FakeEditor("Hi.")
        val w2 = writerFor(committed)
        w2.showPartial("how are you", pipeline)
        committed.closeConnection()
        assertFalse(w2.inputRestarted())

        // The app changed the text without sending it (a filter, a length limit, its own edit).
        val changed = FakeEditor("Hi.")
        val w3 = writerFor(changed)
        w3.showPartial("how are you", pipeline)
        changed.replaceAll("Hi. how are")
        assertFalse(w3.inputRestarted())

        // setText with the cursor left at 0: nothing before it, the text after it.
        val atStart = FakeEditor("Hi.")
        val w4 = writerFor(atStart)
        w4.showPartial("how are you", pipeline)
        atStart.replaceAll("Hi. how are you", cursorAt = 0)
        assertFalse(w4.inputRestarted())
    }

    @Test
    fun `an empty read before the cursor with unreadable or remaining text after it is not a take`() {
        val unreadable = FakeEditor()
        val w1 = writerFor(unreadable)
        w1.showPartial("there", pipeline)
        unreadable.sendAndClear()
        unreadable.nullTextAfter = true
        assertFalse(w1.inputRestarted())

        val unreadableBefore = FakeEditor()
        val w2 = writerFor(unreadableBefore)
        w2.showPartial("there", pipeline)
        unreadableBefore.sendAndClear()
        unreadableBefore.nullTextBefore = true
        assertFalse(w2.inputRestarted())

        assertFalse(writerFor(FakeEditor()).inputRestarted()) // nothing composing
        assertFalse(writerFor(null).inputRestarted())
    }

    // An app restarting input on the same field mid-utterance (#130 F7, #223). An EditText's old
    // connection commits the partial as it closes (finishComposingText); a Compose field keeps it.

    @Test
    fun `a partial committed by a restart is not left behind`() {
        val editor = FakeEditor()
        val writer = writerFor(editor)
        writer.showPartial("hello wor", pipeline)
        editor.finishComposingText() // the old connection closes
        assertFalse(writer.inputRestarted())
        assertEquals("Hello wor", editor.composingText)
        writer.showPartial("hello world", pipeline)
        writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello world.", editor.text)
        assertNull(editor.composing)
        assertEquals(0, editor.batchDepth)
    }

    @Test
    fun `with the cursor's offset a restart marks the committed partial as composing without touching the text`() {
        val editor = FakeEditor("Keep this.")
        val writer = writerFor(editor)
        writer.showPartial("hello wor", pipeline)
        editor.finishComposingText() // the old connection closes
        editor.calls.clear()
        assertFalse(writer.inputRestarted(selStart = editor.cursor))
        assertEquals(listOf("setComposingRegion(10, 20)"), editor.calls)
        assertEquals(" Hello wor", editor.composingText)
        writer.showPartial("hello world", pipeline)
        writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
        assertEquals("Keep this. Hello world.", editor.text)
    }

    @Test
    fun `a restart's cursor offset that disagrees with the field takes nothing back, doubling at worst (#238)`() {
        val editor = FakeEditor("Keep this.")
        val writer = writerFor(editor)
        writer.showPartial("hello wor", pipeline)
        editor.finishComposingText()
        editor.calls.clear()
        assertFalse(writer.inputRestarted(selStart = 12)) // the field's cursor is at 20
        assertEquals(emptyList<String>(), editor.calls)
        writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
        assertEquals("Keep this. Hello wor Hello world.", editor.text)
    }

    @Test
    fun `in a long field a restart takes the partial back only where the editor's offsets agree (#238)`() {
        val long = "x".repeat(1500) + "."
        for (offBy in listOf(0, 3)) {
            val editor = FakeEditor(long)
            val writer = startedWriter(editor)
            writer.showPartial("hello wor", pipeline)
            editor.report(writer)
            editor.finishComposingText()
            editor.calls.clear()
            // A full-length read can't pin the offset down: a stale one (here 3 too far) could mean the user's text.
            assertFalse(writer.inputRestarted(selStart = editor.cursor + offBy))
            if (offBy == 0) {
                assertEquals(listOf("finishComposingText", "deleteSurroundingText(10)", "setComposingText( Hello wor)"), editor.calls)
                writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
                assertEquals("$long Hello world.", editor.text)
            } else {
                assertEquals(emptyList<String>(), editor.calls)
                assertEquals("$long Hello wor", editor.text)
            }
        }
    }

    @Test
    fun `a restart's selection the field doesn't confirm is left alone (#238)`() {
        val editor = FakeEditor("Keep this.")
        val writer = writerFor(editor)
        writer.showPartial("hello wor", pipeline)
        editor.finishComposingText()
        editor.calls.clear()
        // The restart's offsets say "Keep" is selected; the field (no selection, its cursor at 20) disagrees.
        assertFalse(writer.inputRestarted(selStart = 0, selEnd = 4))
        assertEquals(emptyList<String>(), editor.calls)
        assertEquals("Keep this. Hello wor", editor.text)
    }

    @Test
    fun `in a long field a restart the offsets can't confirm keeps a partial that still composes (#238)`() {
        // A Compose field keeps composing across a restart; a stale offset mustn't make the keyboard forget it.
        val long = "x".repeat(1500) + "."
        for (final in listOf(false, true)) {
            val editor = FakeEditor(long)
            val writer = startedWriter(editor).says("One. Two.")
            editor.shows(writer, "scratch that")
            assertFalse(writer.inputRestarted(selStart = editor.cursor + 3))
            if (final) {
                assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
                assertEquals("x".repeat(1500) + ". One.", editor.text)
            } else {
                writer.clearPartial()
                assertEquals("$long One. Two.", editor.text)
            }
        }
    }

    @Test
    fun `scratch that after a restart deletes the right text`() {
        val editor = FakeEditor("Keep this.")
        val writer = writerFor(editor)
        writer.showPartial("this is a long second", pipeline)
        editor.finishComposingText()
        assertFalse(writer.inputRestarted())
        writer.showPartial("this is a long second sentence scratch that", pipeline)
        writer.commitFinal("This is a long second sentence. Scratch that.", nearSilent = false, pipeline = pipeline)
        assertEquals("Keep this.", editor.text)
    }

    @Test
    fun `a restart that keeps the composing region changes nothing and never shows a blank`() {
        val buffer = FakeEditor()
        val editor = DeferredEditor(buffer)
        val writer = ImeTextWriter { editor }
        writer.showPartial("hello wor", pipeline)
        assertFalse(writer.inputRestarted())
        assertEquals("Hello wor", buffer.composingText)
        writer.showPartial("hello world", pipeline)
        writer.commitFinal("Hello world.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello world.", buffer.text)
        assertFalse(editor.publishedTexts.any { it.isBlank() })
    }

    @Test
    fun `after a restart that replaced the text the next partial starts afresh`() {
        val editor = FakeEditor("Sent message.")
        val writer = writerFor(editor)
        writer.showPartial("and another", pipeline)
        editor.replaceAll("Edited.") // the app set its own text
        assertFalse(writer.inputRestarted())
        writer.showPartial("hello", pipeline)
        assertEquals("Edited. Hello", editor.text)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline)
        assertEquals("Edited. Hello.", editor.text)
    }

    @Test
    fun `a restart with no partial touches nothing`() {
        val editor = FakeEditor("Hi.")
        assertFalse(writerFor(editor).inputRestarted())
        assertEquals(emptyList<String>(), editor.log)
    }

    // An editor that finishes the composition itself, with no restart (#238): Chrome does when a page
    // script rewrites the text under it (a tap doesn't, in Chrome 124). It tells the keyboard by a
    // selection report with no composing region (-1, -1); the cursor may move too (to the start there).
    // Each edit here is followed by the editor's report of it, as onUpdateSelection follows every edit.

    /** A writer on a field whose input has started, its cursor where [editor] has it. */
    private fun startedWriter(editor: FakeEditor, stops: HeldStops = HeldStops()) = ImeTextWriter(stops) { editor }.apply {
        inputStarted(android.text.InputType.TYPE_CLASS_TEXT, editor.cursor, editor.cursor)
    }

    /** [writer] shows a partial and [this] editor reports it. */
    private fun FakeEditor.shows(writer: ImeTextWriter, text: String, with: TextPipeline = pipeline) {
        writer.showPartial(text, with)
        report(writer)
    }

    /** The editor finishes composing, its cursor then at [cursorAt] (default: where it is), and reports it. */
    private fun FakeEditor.finishOnItsOwn(writer: ImeTextWriter, cursorAt: Int = cursor) {
        finishComposingText()
        cursor = cursorAt
        report(writer)
    }

    @Test
    fun `a partial the editor finished composing is replaced by the next partial, not doubled (#238)`() {
        val editor = FakeEditor("Hi.")
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishOnItsOwn(writer)
        assertNull(editor.composing)
        editor.shows(writer, "how are you doing")
        assertEquals("Hi. How are you doing", editor.text)
        writer.commitFinal("How are you doing?", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. How are you doing?", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `a Final after the editor finished composing replaces the partial, not beside it (#238)`() {
        val editor = FakeEditor("Hi.")
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishOnItsOwn(writer)
        editor.calls.clear()
        assertTrue(writer.commitFinal("How are you?", nearSilent = false, pipeline = pipeline))
        assertEquals("Hi. How are you?", editor.text)
        // The short field pins the cursor's offset: the partial is marked again, never deleted and retyped.
        assertEquals(listOf("setComposingRegion(3, 15)", "commitText( How are you?)"), editor.calls)
    }

    @Test
    fun `cancel removes a partial the editor finished composing (#238)`() {
        val editor = FakeEditor("Hi.")
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishOnItsOwn(writer)
        writer.clearPartial()
        assertEquals("Hi.", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `scratch that after the editor finished composing deletes the partial and the sentence (#238)`() {
        val editor = FakeEditor()
        val writer = startedWriter(editor).says("One. Two.")
        editor.shows(writer, "scratch that")
        editor.finishOnItsOwn(writer)
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", editor.text)
    }

    @Test
    fun `a finished partial in a short field is found where it is when the cursor moved, and the utterance goes on there (#238)`() {
        val editor = FakeEditor("Hi. Bye.")
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishOnItsOwn(writer, cursorAt = 0)
        editor.shows(writer, "how are you doing")
        assertEquals("Hi. Bye. How are you doing", editor.text)
        writer.commitFinal("How are you doing?", nearSilent = false, pipeline = pipeline)
        assertEquals("Hi. Bye. How are you doing?", editor.text)
    }

    @Test
    fun `in a long field a finished partial is deleted and composed again in one batch where the offsets agree (#238)`() {
        val long = "x".repeat(1500) + "."
        val buffer = FakeEditor(long)
        val editor = DeferredEditor(buffer)
        val writer = ImeTextWriter { editor }.apply { inputStarted(android.text.InputType.TYPE_CLASS_TEXT, buffer.cursor, buffer.cursor) }
        writer.showPartial("how are you", pipeline)
        buffer.report(writer)
        buffer.finishOnItsOwn(writer)
        writer.commitFinal("How are you?", nearSilent = false, pipeline = pipeline)
        assertEquals("$long How are you?", buffer.text)
        assertFalse(editor.publishedTexts.any { it == long }) // the batch never shows the field without it
    }

    @Test
    fun `in a long field a finished partial away from the cursor is left alone (#238)`() {
        val long = "x".repeat(1500) + "."
        val editor = FakeEditor(long)
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishOnItsOwn(writer, cursorAt = 0)
        editor.calls.clear()
        writer.clearPartial() // the field can't be read whole: nothing is sure to be ours
        assertEquals(emptyList<String>(), editor.calls)
        assertEquals("$long How are you", editor.text)
    }

    @Test
    fun `the user's own copy of the words before the cursor is never taken for a removed partial (#238)`() {
        // Ours, " much", was reported at the end; a script removed it, leaving the user's "much" before the cursor.
        for (long in listOf(false, true)) {
            val start = if (long) "x".repeat(1500) + ". Thanks so much" else "Thanks so much"
            val editor = FakeEditor(start)
            val writer = startedWriter(editor)
            editor.shows(writer, "much")
            assertEquals("$start much", editor.text)
            editor.replaceAll(start)
            editor.report(writer)
            writer.clearPartial() // cancel
            assertEquals("long=$long", start, editor.text)
        }
    }

    @Test
    fun `a cursor put after the user's copy of the partial's words finds ours, where the editor had it (#238)`() {
        val editor = FakeEditor("I have a dog")
        val writer = startedWriter(editor)
        editor.shows(writer, "a")
        assertEquals("I have a dog a", editor.text)
        editor.finishOnItsOwn(writer, cursorAt = 8) // the user taps after "have a"
        editor.shows(writer, "a cat")
        assertEquals("I have a dog a cat", editor.text)
    }

    @Test
    fun `a finished partial the app rewrote is given up, never found in the user's copy (#238)`() {
        val editor = FakeEditor("I said hi")
        val writer = startedWriter(editor)
        editor.shows(writer, "hi")
        assertEquals("I said hi hi", editor.text)
        editor.replaceAll("I said hi Hi") // the app capitalised ours
        editor.report(writer)
        writer.clearPartial()
        assertEquals("I said hi Hi", editor.text)
    }

    @Test
    fun `a command Final after a take-back away from the cursor deletes from where the partial is (#238)`() {
        val editor = FakeEditor("I said scratch that.")
        val writer = startedWriter(editor).says("Ok.")
        editor.shows(writer, "scratch that")
        assertEquals("I said scratch that. Ok. scratch that", editor.text)
        editor.finishOnItsOwn(writer, cursorAt = 19) // after the user's own "scratch that"
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("I said scratch that.", editor.text)
    }

    @Test
    fun `a report of no composing region before the editor reported the partial is stale and changes nothing (#238)`() {
        // Sent for an edit before the partial composed (a Send's clear, the last Final). Deleting and
        // retyping the partial would show a blank field.
        val editor = FakeEditor("")
        val writer = startedWriter(editor)
        writer.showPartial("how are", pipeline)
        writer.selectionChanged(0, 0, -1, -1)
        editor.calls.clear()
        writer.showPartial("how are you", pipeline)
        assertEquals(listOf("setComposingText(How are you)"), editor.calls)
        writer.commitFinal("How are you?", nearSilent = false, pipeline = pipeline)
        assertEquals("How are you?", editor.text)
        assertFalse(editor.observedTexts.any { it.isEmpty() })
    }

    @Test
    fun `in a long field a stale report with a range selection keeps the partial, for cancel and a command Final (#238)`() {
        val long = "x".repeat(1500) + "."
        for (final in listOf(false, true)) {
            val editor = FakeEditor(long)
            val writer = startedWriter(editor).says("One. Two.")
            writer.showPartial("scratch that", pipeline)
            writer.selectionChanged(0, 3, -1, -1) // the user's selection, from before the partial composed
            if (final) {
                assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
                assertEquals("x".repeat(1500) + ". One.", editor.text)
            } else {
                writer.clearPartial()
                assertEquals("$long One. Two.", editor.text)
            }
        }
    }

    @Test
    fun `a finished partial that is also in the user's text is marked only where it went (#238)`() {
        // " a" is also the start of the user's " and": a search would mark their text.
        val editor = FakeEditor("Hello and goodbye").apply { cursor = 5 }
        val writer = startedWriter(editor)
        editor.shows(writer, "a")
        assertEquals("Hello a and goodbye", editor.text)
        editor.finishOnItsOwn(writer, cursorAt = 0)
        writer.showPartial("a cat", pipeline)
        assertEquals("Hello a cat and goodbye", editor.text)
        writer.clearPartial()
        assertEquals("Hello and goodbye", editor.text)
    }

    @Test
    fun `a first partial the app rewrites or removes within our own edit is never found in the user's copy (#238)`() {
        // A TextWatcher or a page's input handler acts inside our edit: the editor's first report already
        // says no composing region. No report placed the partial; where it went did.
        for (restart in listOf(false, true)) {
            val rewritten = FakeEditor("I said hi")
            val w1 = startedWriter(rewritten)
            w1.showPartial("hi", pipeline)
            assertEquals("I said hi hi", rewritten.text)
            rewritten.replaceAll("I said hi Hi") // the app capitalised ours
            if (restart) assertFalse(w1.inputRestarted(12)) else rewritten.report(w1)
            w1.clearPartial()
            assertEquals("restart=$restart", "I said hi Hi", rewritten.text)

            val removed = FakeEditor("Thanks so much")
            val w2 = startedWriter(removed)
            w2.showPartial("much", pipeline)
            removed.replaceAll("Thanks so much") // the app took ours out
            if (restart) assertFalse(w2.inputRestarted(14)) else removed.report(w2)
            w2.clearPartial()
            assertEquals("restart=$restart", "Thanks so much", removed.text)
        }
    }

    @Test
    fun `with no offset known (a long field before it) nothing is taken back (#238)`() {
        // The user's " Hi" near the start, ours at the end of a field longer than a read: no read placed it,
        // and there is no search for it.
        val start = "Go. Hi all. " + "x".repeat(1200) + "."
        val editor = FakeEditor(start)
        val writer = startedWriter(editor)
        writer.showPartial("hi", pipeline)
        assertEquals("$start Hi", editor.text)
        editor.finishOnItsOwn(writer, cursorAt = 0)
        writer.clearPartial()
        assertEquals("$start Hi", editor.text)
    }

    @Test
    fun `an empty partial takes out a partial the editor finished composing, wherever the cursor went (#238)`() {
        val editor = FakeEditor("Hi. Bye.")
        val writer = startedWriter(editor)
        editor.shows(writer, "see you")
        editor.finishOnItsOwn(writer, cursorAt = 0)
        writer.showPartial("", pipeline) // a dropped phantom
        assertEquals("Hi. Bye.", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `a field that rewrote a finished partial gets the next partial afresh (#238)`() {
        val editor = FakeEditor("Hi.")
        val writer = startedWriter(editor)
        editor.shows(writer, "how are you")
        editor.finishComposingText()
        editor.replaceAll("Hi. how r u") // the app's own autocorrect
        editor.report(writer)
        writer.showPartial("how are you doing", pipeline)
        // Not ours any more, so it stays; the next words compose after it.
        assertEquals("Hi. how r u how are you doing", editor.text)
    }

    @Test
    fun `a restart with a selection mid-utterance collapses it when the partial isn't back over it (#238)`() {
        // The app rewrote the text (ours gone) and selected "Keep" as it restarted.
        val editor = FakeEditor("Keep this.")
        val writer = startedWriter(editor)
        editor.shows(writer, "hello wor")
        editor.finishComposingText()
        editor.replaceAll("Keep this. Edited", cursorAt = 4)
        editor.selection = 0..3
        assertFalse(writer.inputRestarted(0, 4))
        assertTrue("setSelection(4, 4)" in editor.calls)
        writer.showPartial("hello world", pipeline)
        assertEquals("Keep hello world this. Edited", editor.text)

        // The selection can't be read (null), so ours can't be told from the field: it stays, "Keep" too.
        val hidden = FakeEditor("Keep this.").apply { hidesSelection = true }
        val w2 = startedWriter(hidden)
        hidden.shows(w2, "hello wor")
        hidden.finishComposingText()
        hidden.selection = 0..3
        hidden.cursor = 4
        assertFalse(w2.inputRestarted(0, 4))
        w2.showPartial("hello world", pipeline)
        assertTrue(hidden.text, hidden.text.startsWith("Keep "))
    }

    @Test
    fun `with no partial showing, a restart's selection is left to be replaced (#238)`() {
        // A search box selecting its query, or the user's own selection, between utterances.
        val editor = FakeEditor("Keep this.").apply { selection = 0..3; cursor = 4 }
        val writer = startedWriter(editor)
        assertFalse(writer.inputRestarted(0, 4))
        assertEquals(emptyList<String>(), editor.calls)
        writer.showPartial("lose", pipeline)
        assertEquals("Keep this.", editor.text) // only the Final replaces it (#282)
        writer.commitFinal("lose", nearSilent = false, pipeline = pipeline)
        assertEquals("Lose this.", editor.text)
    }

    // ---- a selection made before dictating (#282) --------------------------------------------------

    /** "keep this part" with "this" selected, and a writer whose input started on it. */
    private fun selected(hides: Boolean = false): Pair<FakeEditor, ImeTextWriter> {
        val editor = FakeEditor("keep this part").apply { selection = 5..8; cursor = 9; hidesSelection = hides }
        return editor to ImeTextWriter { editor }.apply { inputStarted(android.text.InputType.TYPE_CLASS_TEXT, 5, 9) }
    }

    @Test
    fun `a selection made before dictating is replaced by the Final, not by a partial (#282)`() {
        for (hides in listOf(false, true)) { // an editor that can't hand the selection over reports its bounds
            val (editor, writer) = selected(hides)
            writer.showPartial("that", pipeline)
            writer.showPartial("that other", pipeline)
            assertEquals("hides=$hides", "keep this part", editor.text)
            assertEquals("hides=$hides", emptyList<String>(), editor.calls)
            assertTrue(writer.commitFinal("that other", nearSilent = false, pipeline = pipeline))
            assertEquals("hides=$hides", "keep that other part", editor.text)
            // The next utterance composes again, after it.
            writer.showPartial("big", pipeline)
            assertEquals("hides=$hides", "keep that other big part", editor.text)
        }
    }

    @Test
    fun `a selection stays as it was when no words are written (#282)`() {
        val endings = mapOf<String, (ImeTextWriter) -> Unit>(
            "Cancel, an abort, NoSpeech or an error" to { it.clearPartial() },
            "a dropped phantom's empty partial" to { it.showPartial("", pipeline) },
            "a Final that cleans up to nothing" to { assertFalse(it.commitFinal("um", nearSilent = false, pipeline = pipeline)) },
        )
        for (hides in listOf(false, true)) {
            for ((label, end) in endings) {
                val (editor, writer) = selected(hides)
                writer.showPartial("that", pipeline)
                end(writer)
                assertEquals("$label, hides=$hides", "keep this part", editor.text)
                assertEquals("$label, hides=$hides", 5..8, editor.selection)
                assertEquals("$label, hides=$hides", emptyList<String>(), editor.calls)
                // The session listens on: the next words replace the selection.
                writer.showPartial("that", pipeline)
                writer.commitFinal("that", nearSilent = false, pipeline = pipeline)
                assertEquals("$label, hides=$hides", "keep that part", editor.text)
            }
        }
    }

    @Test
    fun `a Final whose edit deletes a space before the selection still replaces the selection (#282)`() {
        val spokenMarks = TextPipeline(TextProcConfig(spokenPunctuation = true))
        val editor = FakeEditor("hello world again").apply { selection = 6..10; cursor = 11 }
        val writer = ImeTextWriter { editor }.apply { inputStarted(android.text.InputType.TYPE_CLASS_TEXT, 6, 11) }
        writer.showPartial("comma", spokenMarks)
        assertEquals("hello world again", editor.text)
        writer.commitFinal("comma", nearSilent = false, pipeline = spokenMarks)
        assertEquals("hello, again", editor.text)
    }

    @Test
    fun `scratch that takes the sentence before a selection and leaves the selection (#282)`() {
        val editor = FakeEditor(" three").apply { cursor = 0 }
        val writer = startedWriter(editor).says("One. Two.")
        editor.selection = 9..14
        editor.cursor = 15
        editor.report(writer)
        writer.showPartial("scratch that", pipeline)
        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertTrue(editor.text, editor.text.startsWith("One.") && "Two" !in editor.text)
        assertEquals(" three", editor.getSelectedText(0))
    }

    @Test
    fun `a selection let go before the first words composes the next partial at the cursor (#282)`() {
        val (editor, writer) = selected(hides = true)
        writer.showPartial("that", pipeline)
        editor.selection = null
        editor.report(writer)
        writer.showPartial("that", pipeline)
        assertEquals("keep this that part", editor.text)
        writer.clearPartial()
        assertEquals("keep this part", editor.text)
    }

    @Test
    fun `an emptied field restarted with a selection from before is still a take, a selected one is not (#238)`() {
        val emptied = FakeEditor()
        val w1 = startedWriter(emptied)
        emptied.shows(w1, "hello")
        emptied.sendAndClear()
        assertTrue(w1.inputRestarted(0, 5)) // the restart's offsets are the old text's

        val all = FakeEditor()
        val w2 = startedWriter(all)
        all.shows(w2, "hello wor")
        all.finishComposingText()
        all.selection = 0..8 // the app selected everything
        assertFalse(w2.inputRestarted(0, 9))
        assertEquals("Hello wor", all.composingText)
    }

    @Test
    fun `remove trailing period - a held stop shown with the partial isn't doubled after the editor finished composing (#238)`() {
        val editor = FakeEditor()
        val writer = startedWriter(editor).apply { editorField = HeldStops.Field("app.chat", 1) }
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        editor.report(writer)
        editor.shows(writer, "how are you", noStop)
        assertEquals(". How are you", editor.composingText)
        editor.finishOnItsOwn(writer)
        editor.shows(writer, "how are you doing", noStop)
        assertEquals("Hello. How are you doing", editor.text)
        writer.commitFinal("How are you doing.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. How are you doing", editor.text)
        // And the stop it now holds goes back once, too.
        writer.commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. How are you doing. Bye", editor.text)
    }

    @Test
    fun `remove trailing period - a finished partial found away from the cursor reads its own paragraph's end (#238)`() {
        val editor = FakeEditor("Hi.")
        val writer = startedWriter(editor).apply { editorField = HeldStops.Field("app.chat", 1) }
        editor.shows(writer, "how are you", noStop)
        editor.finishOnItsOwn(writer, cursorAt = 0) // the text after the cursor is now the whole field
        writer.commitFinal("How are you.", nearSilent = false, pipeline = noStop)
        assertEquals("Hi. How are you", editor.text)
    }

    @Test
    fun `no editor is a no-op`() {
        val writer = writerFor(null)
        writer.showPartial("hello", pipeline)
        writer.commitFinal("hello", nearSilent = false, pipeline = pipeline)
        writer.clearPartial()
    }

    @Test
    fun `ordinary final replaces composition without publishing an intermediate deletion`() {
        // Observe EVERY edit, even within a batch. This does not assume the
        // editor hides intermediate values or invalidates blank connections.
        for (initial in listOf("", " ", "   ", "a", ".")) {
            val editor = FakeEditor(initial)
            val writer = writerFor(editor)
            writer.showPartial("hello", pipeline)
            editor.calls.clear()
            editor.observedTexts.clear()

            assertTrue(writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline))
            writer.clearPartial() // Session cleanup must not remove the final.

            val expected = initial + (if (initial.isNotEmpty() && !initial.last().isWhitespace()) " " else "") + "Hello."
            assertEquals(listOf(expected), editor.observedTexts)
            assertEquals(listOf("commitText(${expected.removePrefix(initial)})"), editor.calls)
            assertEquals(expected, editor.text)
            assertNull(editor.composing)
            assertEquals(0, editor.batchDepth)
        }
    }

    @Test
    fun `ordinary final needs no batch support`() {
        val editor = FakeEditor().apply { supportsBatch = false }
        val writer = writerFor(editor)
        writer.showPartial("hello", pipeline)
        editor.calls.clear()

        assertTrue(writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline))
        writer.clearPartial()

        assertEquals("Hello.", editor.text)
        assertEquals(listOf("commitText(Hello.)"), editor.calls)
        assertEquals(0, editor.batchRequests)
        assertEquals(0, editor.batchDepth)
    }

    @Test
    fun `commands work when batching is unsupported but edits are accepted`() {
        val editor = FakeEditor().apply { supportsBatch = false }
        val writer = writerFor(editor).says("One. Two.")
        writer.showPartial("scratch that", pipeline)

        assertFalse(writer.commitFinal("Scratch that.", nearSilent = false, pipeline = pipeline))
        assertEquals("One.", editor.text)
        assertEquals(1, editor.batchRequests) // the partial out and the command in one
        assertEquals(0, editor.batchDepth)
    }

    @Test
    fun `commitFinal in an empty field commits cleanly without leaving composing spans`() {
        val editor = FakeEditor("")
        val writer = writerFor(editor)
        writer.showPartial("hello", pipeline)
        assertEquals("Hello", editor.text)
        assertEquals("Hello", editor.composingText)

        writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline)
        assertEquals("Hello.", editor.text)
        assertNull(editor.composing)
        assertEquals(0, editor.batchDepth)
    }

    @Test
    fun `commitFinal in a whitespace field commits cleanly`() {
        val editor = FakeEditor("   ")
        val writer = writerFor(editor)
        writer.showPartial("hello", pipeline)
        assertEquals("   Hello", editor.text)
        assertEquals("Hello", editor.composingText)

        writer.commitFinal("Hello.", nearSilent = false, pipeline = pipeline)
        assertEquals("   Hello.", editor.text)
        assertNull(editor.composing)
        assertEquals(0, editor.batchDepth)
    }

    // ---- Remove trailing period (#249) -------------------------------------

    private val noStop = TextPipeline(TextProcConfig(removeTrailingPeriod = true))

    /** A writer on an ordinary field: one that holds stops. */
    private fun stopWriter(editor: FakeEditor, stops: HeldStops = HeldStops()) =
        ImeTextWriter(stops) { editor }.apply { editorField = HeldStops.Field("app.chat", 1) }

    @Test
    fun `remove trailing period - before input starts on a field, the writer holds nothing`() {
        val editor = FakeEditor()
        val writer = ImeTextWriter { editor }
        assertNull(writer.editorField)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello.", editor.text)
    }

    @Test
    fun `remove trailing period - the stop goes back when the next utterance joins on`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.showPartial("hello", noStop)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello", editor.text)
        // The next partial already shows the stop back, so a keyboard switch commits it right.
        writer.showPartial("i'll be there", noStop)
        assertEquals(". I'll be there", editor.composingText)
        writer.commitFinal("I'll be there soon.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. I'll be there soon", editor.text)
    }

    @Test
    fun `remove trailing period - a later session in the same field puts it back too`() {
        val editor = FakeEditor("Hi,")
        val writer = stopWriter(editor)
        writer.commitFinal("thanks.", nearSilent = false, pipeline = noStop)
        assertEquals("Hi, thanks", editor.text)
        // No partial this time: a Final read straight from the field.
        writer.commitFinal("See you.", nearSilent = false, pipeline = noStop)
        assertEquals("Hi, thanks. See you", editor.text)
    }

    @Test
    fun `remove trailing period - the stop survives a new keyboard service`() {
        // Switching away destroys the service: the next one shares the process's store.
        val stops = HeldStops()
        val editor = FakeEditor()
        stopWriter(editor, stops).commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        stopWriter(editor, stops).commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. Bye", editor.text)
    }

    @Test
    fun `remove trailing period - the service keeps the process's store and sets the field`() {
        val service = java.io.File("src/main/java/app/marmalade/stt/ime/VoiceInputService.kt").readText()
        assertTrue(service.contains("ImeTextWriter(HeldStops.PROCESS)"))
        assertTrue(service.contains("writer.editorField = HeldStops.fieldOf(info)"))
    }

    @Test
    fun `remove trailing period - a space typed after it, the stop goes back before the space`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        editor.commitText(" ", 1) // the user's space bar
        writer.showPartial("how are you", noStop) // can't show the stop: the space can't be deleted under it
        writer.commitFinal("how are you?", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. How are you?", editor.text)
    }

    @Test
    fun `remove trailing period - another app's field with the same text gets no stop`() {
        val stops = HeldStops()
        val a = FakeEditor()
        ImeTextWriter(stops) { a }.apply { editorField = HeldStops.Field("app.a", 1) }
            .commitFinal("Thanks.", nearSilent = false, pipeline = noStop)
        val b = FakeEditor("Thanks")
        ImeTextWriter(stops) { b }.apply { editorField = HeldStops.Field("app.b", 1) }
            .commitFinal("See you.", nearSilent = false, pipeline = noStop)
        assertEquals("Thanks See you", b.text)
    }

    @Test
    fun `remove trailing period - field A, then B, then A again keeps A's stop`() {
        val stops = HeldStops()
        val a = FakeEditor()
        val b = FakeEditor()
        var current = a
        val writer = ImeTextWriter(stops) { current }
        val fieldA = HeldStops.Field("app.a", 1)
        val fieldB = HeldStops.Field("app.b", 7)
        writer.editorField = fieldA
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        current = b
        writer.editorField = fieldB
        writer.commitFinal("Hi.", nearSilent = false, pipeline = noStop)
        current = a
        writer.editorField = fieldA
        writer.commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. Bye", a.text)
        assertEquals("Hi", b.text)
    }

    @Test
    fun `remove trailing period - a held stop expires`() {
        var now = 0L
        val stops = HeldStops { now }
        val editor = FakeEditor()
        val writer = stopWriter(editor, stops)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        now += HeldStops.MAX_AGE_MS + 1
        writer.commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello Bye", editor.text)
    }

    @Test
    fun `remove trailing period - a private field keeps its stops, as with the switch off`() {
        val stops = HeldStops()
        val editor = FakeEditor()
        val writer = ImeTextWriter(stops) { editor }.apply { editorField = null }
        writer.showPartial("hello", noStop)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello.", editor.text)
        assertNull(stops.get(HeldStops.Field("", 0)))
        writer.commitFinal("how are you?", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. How are you?", editor.text)
        assertEquals(0, editor.afterReads)
    }

    @Test
    fun `remove trailing period - fillers after a typed space keep holding the stop`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        editor.commitText(" ", 1)
        writer.commitFinal("Um.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello ", editor.text)
        writer.commitFinal("how are you?", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. How are you?", editor.text)
    }

    @Test
    fun `remove trailing period - an Enter typed after it loses the stop, no line break rewritten`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        editor.commitText("\n", 1) // the user's Enter key
        writer.showPartial("world", noStop)
        writer.commitFinal("World.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello\nWorld", editor.text)
    }

    @Test
    fun `remove trailing period - switched off, nothing after the cursor is read`() {
        val editor = FakeEditor("Hi.")
        val writer = stopWriter(editor)
        writer.showPartial("there", pipeline)
        writer.commitFinal("There.", nearSilent = false, pipeline = pipeline)
        writer.commitFinal("Bye.", nearSilent = false, pipeline = pipeline)
        assertEquals(0, editor.afterReads)
    }

    @Test
    fun `remove trailing period - switched on, the text after the cursor is read once per utterance`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.showPartial("hello", noStop)
        writer.showPartial("hello there", noStop)
        writer.showPartial("hello there friend", noStop)
        writer.commitFinal("Hello there, friend.", nearSilent = false, pipeline = noStop)
        assertEquals(1, editor.afterReads)
        writer.commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals(2, editor.afterReads)
    }

    @Test
    fun `remove trailing period - at the end of a paragraph, with more paragraphs after it`() {
        val editor = FakeEditor("\nSecond paragraph.")
        editor.cursor = 0
        stopWriter(editor).commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello\nSecond paragraph.", editor.text)
    }

    @Test
    fun `remove trailing period - typing after it keeps the stop out`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        editor.commitText(" there", 1) // the user typed
        writer.commitFinal("how are you?", nearSilent = false, pipeline = noStop)
        assertEquals("Hello there how are you?", editor.text)
    }

    @Test
    fun `remove trailing period - mid-field, text after the cursor keeps the stop`() {
        val editor = FakeEditor("See you.")
        editor.cursor = 0
        val writer = stopWriter(editor)
        writer.commitFinal("Hi there.", nearSilent = false, pipeline = noStop)
        assertEquals("Hi there.See you.", editor.text) // the pipeline adds no space after; the stop stays
        // A field that can't say what follows keeps it too.
        val unreadable = FakeEditor().apply { nullTextAfter = true }
        stopWriter(unreadable).commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello.", unreadable.text)
    }

    @Test
    fun `remove trailing period - a held stop before a closing bracket waits for the Final`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("(See below.)", nearSilent = false, pipeline = noStop)
        assertEquals("(See below)", editor.text)
        writer.showPartial("Next", noStop) // shown without the stop: the bracket can't be deleted under it
        assertEquals("(See below) Next", editor.text)
        writer.commitFinal("Next.", nearSilent = false, pipeline = noStop)
        assertEquals("(See below.) Next", editor.text)
    }

    @Test
    fun `remove trailing period - a phantom Final keeps the stop held`() {
        val editor = FakeEditor()
        val writer = stopWriter(editor)
        writer.commitFinal("Hello.", nearSilent = false, pipeline = noStop)
        writer.showPartial("thank you", noStop)
        assertFalse(writer.commitFinal("Thank you.", nearSilent = true, silent = true, pipeline = noStop))
        assertEquals("Hello", editor.text)
        writer.commitFinal("Bye.", nearSilent = false, pipeline = noStop)
        assertEquals("Hello. Bye", editor.text)
    }

    // ---- "Scratch that" and what wasn't dictated (#164) ----------------

    /** The user types [text] at the cursor. */
    private fun FakeEditor.type(text: String) = replaceAll(this.text.take(cursor) + text + this.text.drop(cursor), cursor + text.length)

    /** "Scratch that." as a session sends it: a partial, then the Final. */
    private fun ImeTextWriter.scratch(with: TextPipeline = pipeline) {
        showPartial("scratch that", with)
        assertFalse(commitFinal("Scratch that.", nearSilent = false, pipeline = with))
    }

    @Test
    fun `scratch that leaves typed text alone (#164)`() {
        val editor = FakeEditor("Hello there how are you")
        val writer = writerFor(editor)
        writer.scratch()
        assertEquals("Hello there how are you", editor.text)
        assertNull(editor.composing)
    }

    @Test
    fun `scratch that removes this session's utterances, back to where it started (#164)`() {
        val editor = FakeEditor("Hello there how are you")
        val writer = writerFor(editor).says("fine thanks").says("and you")
        assertEquals("Hello there how are you fine thanks and you", editor.text)
        repeat(2) {
            writer.scratch()
            assertEquals("Hello there how are you", editor.text)
        }
    }

    @Test
    fun `another field with the same text has nothing dictated (#164)`() {
        var editor = FakeEditor()
        val writer = ImeTextWriter { editor }.says("on my way")
        editor = FakeEditor("On my way")
        writer.inputStarted(android.text.InputType.TYPE_CLASS_TEXT, 9, 9)
        writer.scratch()
        assertEquals("On my way", editor.text)
    }

    @Test
    fun `once input on the field has finished its text isn't known any more, but for a rotation (#164)`() {
        for (rotation in listOf(true, false)) {
            val editor = FakeEditor("Typed text")
            val writer = startedWriter(editor).says("and dictated")
            writer.inputFinished(mayReturn = rotation)
            writer.inputStarted(android.text.InputType.TYPE_CLASS_TEXT, editor.cursor, editor.cursor, sameField = true)
            writer.scratch()
            assertEquals(if (rotation) "Typed text" else "Typed text and dictated", editor.text)
        }
    }

    @Test
    fun `the words of a sent message typed again are the user's (#164)`() {
        // With a restart (a messenger) and without one (a web page: only a report of the cursor at 0).
        for (restart in listOf(true, false)) {
            val editor = FakeEditor()
            val writer = startedWriter(editor).says("on my way")
            editor.sendAndClear()
            if (restart) writer.inputStarted(android.text.InputType.TYPE_CLASS_TEXT, 0, 0, sameField = true) else editor.report(writer)
            editor.type("On my")
            writer.scratch()
            assertEquals("restart=$restart", "On my", editor.text)
        }
    }

    @Test
    fun `the cursor put at the start and back again keeps what was dictated (#164)`() {
        val editor = FakeEditor()
        val writer = startedWriter(editor).says("on my way")
        editor.cursor = 0
        editor.report(writer)
        editor.cursor = editor.text.length
        editor.report(writer)
        writer.scratch()
        assertEquals("", editor.text)
    }

    @Test
    fun `a private field's text isn't kept past its session (#164)`() {
        for (field in listOf(null, HeldStops.Field("app.chat", 1))) {
            val editor = FakeEditor()
            val writer = startedWriter(editor).apply { editorField = field }.says("on my way")
            writer.endSession()
            writer.scratch()
            assertEquals(if (field == null) "On my way" else "", editor.text)
        }
    }

    @Test
    fun `text typed during the session ends what scratch that may reach (#164)`() {
        val editor = FakeEditor()
        val writer = writerFor(editor).says("dictated words")
        editor.type(" typed")
        writer.scratch()
        assertEquals("Dictated words typed", editor.text)
        // What it dictates after the typing is its own again.
        writer.says("more words").scratch()
        assertEquals("Dictated words typed", editor.text)
    }

    @Test
    fun `after a cursor move, typed text that looks like the session's stays (#164)`() {
        val editor = FakeEditor("Hi Bob, then Hi")
        val punct = TextPipeline(TextProcConfig(spokenPunctuation = true))
        val writer = writerFor(editor)
        writer.commitFinal("comma", nearSilent = false, pipeline = punct)
        assertEquals("Hi Bob, then Hi,", editor.text)
        editor.cursor = "Hi Bob,".length // the text before it ends with "," too
        writer.scratch(punct)
        assertEquals("Hi Bob, then Hi,", editor.text)
    }

    @Test
    fun `after the delete key, scratch that takes what is left of the session's sentence (#164)`() {
        val editor = FakeEditor("Typed text")
        val writer = writerFor(editor).says("and dictated words")
        writer.deleteWord()
        assertEquals("Typed text and dictated", editor.text)
        writer.scratch()
        assertEquals("Typed text", editor.text)
    }

    @Test
    fun `dictated over a selection, scratch that takes the new words only (#164)`() {
        val editor = FakeEditor("keep this please").apply { selection = 5..8; cursor = 9 }
        val writer = startedWriter(editor).apply { selectionChanged(5, 9, -1, -1) }.says("that")
        assertEquals("keep that please", editor.text)
        writer.scratch()
        assertEquals("keep  please", editor.text)
    }

    @Test
    fun `a field that comes back after a rotation still has the session's text (#164)`() {
        val editor = FakeEditor("Typed text")
        val writer = startedWriter(editor).says("and dictated")
        editor.shows(writer, "scratch")
        editor.closeConnection()
        writer.inputStarted(android.text.InputType.TYPE_CLASS_TEXT, editor.cursor, editor.cursor, sameField = true)
        writer.inputRestarted(editor.cursor)
        writer.scratch()
        assertEquals("Typed text", editor.text)
    }

    @Test
    fun `a session longer than the keyboard reads back scratches sentence by sentence, never the typed text (#164)`() {
        val editor = FakeEditor("Typed text")
        val writer = writerFor(editor)
        // Different words: one word many times over is a decoder loop, and the cleanup would cut it.
        val sentences = (0 until 10).map { n -> (0 until 40).joinToString(" ", postfix = ".") { "X${'a' + n}${'a' + it / 26}${'a' + it % 26}" } }
        sentences.forEach { writer.says(it) }
        assertTrue(editor.text.length > 1500)
        for (left in 9 downTo 1) {
            writer.scratch()
            assertEquals((listOf("Typed text") + sentences.take(left)).joinToString(" "), editor.text)
        }
        repeat(2) {
            writer.scratch()
            assertEquals("Typed text", editor.text)
        }
    }

    @Test
    fun `a session's sentence longer than the keyboard reads back goes in steps, never the typed text (#164)`() {
        val typed = "x".repeat(1500) + "."
        val editor = FakeEditor(typed)
        val writer = writerFor(editor).says((0 until 300).joinToString(" ", postfix = ".") { "X${'a' + it / 26}${'a' + it % 26}" })
        val full = editor.text
        writer.scratch()
        assertEquals(full.dropLast(1000), editor.text)
        repeat(2) {
            writer.scratch()
            assertEquals(typed, editor.text)
        }
    }

    @Test
    fun `in a long field the delete key leaves the rest of the session's sentence to scratch that (#164)`() {
        val typed = "x".repeat(1500) + "."
        val editor = FakeEditor(typed)
        val writer = writerFor(editor).says("and some dictated words")
        writer.deleteWord()
        assertEquals("$typed And some dictated", editor.text)
        writer.scratch()
        assertEquals(typed, editor.text)
    }

    @Test
    fun `a sentence typed further back than the keyboard reads stays when the scratches come to it (#164)`() {
        val editor = FakeEditor()
        val writer = writerFor(editor)
        val sentences = (0 until 10).map { n -> (0 until 40).joinToString(" ", postfix = ".") { "X${'a' + n}${'a' + it / 26}${'a' + it % 26}" } }
        sentences.forEach { writer.says(it) }
        // Between the third and fourth sentence, over 1000 characters before the cursor, which goes back to the end.
        val at = sentences.take(3).joinToString(" ").length
        editor.replaceAll(editor.text.take(at) + " Typed by hand." + editor.text.drop(at))
        repeat(12) { writer.scratch() }
        assertTrue(editor.text, "Typed by hand." in editor.text)
    }
}
