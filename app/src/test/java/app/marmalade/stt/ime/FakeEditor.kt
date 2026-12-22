package app.marmalade.stt.ime

import android.view.KeyEvent

/**
 * A fake editor that behaves like a text field: a buffer, a cursor (at the
 * end of what was written) and a composing region. [calls] records the edits;
 * [log] records the edits and the reads, in order.
 */
internal class FakeEditor(text: String = "", private val maxLength: Int = Int.MAX_VALUE) : EditorConnection {
    private val buf = StringBuilder(text)
    var cursor = text.length
    var composing: IntRange? = null
    var batchDepth = 0
    var nullTextBefore = false
    var nullTextAfter = false

    /**
     * A selection that ends at [cursor]. As in Android, the text before the cursor is read up to
     * its start, commitText, or setComposingText with nothing composing, replaces it, and
     * deleteSurroundingText deletes before its start and keeps it.
     */
    var selection: IntRange? = null

    /** getSelectedText answers null even with a selection (an editor that doesn't implement it, #228). */
    var hidesSelection = false

    var supportsBatch = true
    var batchRequests = 0
    val observedTexts = mutableListOf<String>()
    val calls = mutableListOf<String>()
    val log = mutableListOf<String>()

    /** Reads of the text after the cursor (#249: none with "Remove trailing period" off). */
    var afterReads = 0

    val text: String get() = buf.toString()
    val composingText: String? get() = composing?.let { buf.substring(it.first, it.last + 1) }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
        log += "read"
        if (nullTextBefore) return null
        val end = selection?.first ?: cursor
        return buf.substring(maxOf(0, end - n), end)
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? {
        log += "read"
        afterReads++
        return if (nullTextAfter) null else buf.substring(cursor, minOf(buf.length, cursor + n))
    }

    override fun getSelectedText(flags: Int): CharSequence? {
        log += "read"
        if (hidesSelection) return null
        return selection?.let { buf.substring(it.first, it.last + 1) }
    }

    /** Logged as its key and action, e.g. "key(DEL down)"; a Delete key-down deletes one character, as an EditText does. */
    override fun sendKeyEvent(event: KeyEvent): Boolean {
        val action = if (event.action == KeyEvent.ACTION_DOWN) "down" else "up"
        // Named here: Robolectric's keyCodeToString answers the number.
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> "DEL"
            KeyEvent.KEYCODE_FORWARD_DEL -> "FORWARD_DEL"
            else -> event.keyCode.toString()
        }
        edit("key($key $action)")
        if (event.keyCode == KeyEvent.KEYCODE_DEL && event.action == KeyEvent.ACTION_DOWN && cursor > 0) {
            buf.deleteCharAt(cursor - 1)
            cursor--
        }
        return true
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        edit("setSelection($start, $end)")
        selection = if (start == end) null else minOf(start, end) until maxOf(start, end)
        cursor = maxOf(start, end)
        return true
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
        edit("setComposingText($text)")
        if (composing == null) deleteSelection()
        selection = null // the cursor goes after the composing text
        val replacedLength = composing?.let { it.last + 1 - it.first } ?: 0
        val available = (maxLength - (buf.length - replacedLength)).coerceAtLeast(0)
        val accepted = text.take(available)
        val start = replaceComposingOrInsert(accepted)
        composing = start until start + accepted.length
        observedTexts += this.text
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        edit("setComposingRegion($start, $end)")
        composing = start until end
        return true
    }

    override fun finishComposingText(): Boolean {
        edit("finishComposingText")
        composing = null
        observedTexts += this.text
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        edit("deleteSurroundingText($beforeLength)")
        val end = selection?.first ?: cursor
        val start = maxOf(0, end - beforeLength)
        buf.delete(start, end)
        selection = selection?.let { it.first - (end - start)..it.last - (end - start) }
        cursor -= end - start
        observedTexts += this.text
        return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        edit("commitText($text)")
        if (composing == null) deleteSelection()
        selection = null
        replaceComposingOrInsert(text)
        composing = null
        observedTexts += this.text
        return true
    }

    override fun beginBatchEdit(): Boolean {
        batchRequests++
        batchDepth++
        return supportsBatch
    }

    override fun endBatchEdit(): Boolean {
        batchDepth--
        return true
    }

    /** The app takes the text, as a messenger's Send does, and clears the box (`setText("")`). Returns what it took. */
    fun sendAndClear(): String {
        val sent = text
        replaceAll("", cursorAt = 0)
        return sent
    }

    /** The app sets the box's text itself, composing region gone, the cursor at [cursorAt]. */
    fun replaceAll(text: String, cursorAt: Int = text.length) {
        buf.replace(0, buf.length, text)
        cursor = cursorAt
        composing = null
    }

    /**
     * The app rewrites the text before the composing region (it trims or edits an earlier
     * sentence) while the partial still composes; the region and the cursor move with it.
     */
    fun replaceBeforeComposing(text: String) {
        val region = requireNotNull(composing) { "nothing is composing" }
        val shift = text.length - region.first
        buf.replace(0, region.first, text)
        composing = (region.first + shift)..(region.last + shift)
        cursor += shift
    }

    /** The old connection closes on a restart; an `EditText` commits the composing text as it stands. */
    fun closeConnection() {
        composing = null
    }

    /** The editor's `onUpdateSelection` as it stands: the cursor (or selection) and the composing region. */
    fun report(writer: ImeTextWriter) {
        val start = selection?.first ?: cursor
        writer.selectionChanged(start, cursor, composing?.first ?: -1, composing?.let { it.last + 1 } ?: -1)
    }

    private fun deleteSelection() {
        selection?.let {
            buf.delete(it.first, it.last + 1)
            cursor = it.first
            selection = null
        }
    }

    private fun edit(call: String) {
        calls += call
        log += call
    }

    /** Replaces the composing region (or inserts at the cursor); the cursor ends after [text]. */
    private fun replaceComposingOrInsert(text: CharSequence): Int {
        val region = composing
        val start = region?.first ?: cursor
        val end = region?.let { it.last + 1 } ?: cursor
        buf.replace(start, end, text.toString())
        cursor = start + text.length
        return start
    }
}
