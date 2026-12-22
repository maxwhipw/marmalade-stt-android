package app.marmalade.stt.ime

import android.os.SystemClock
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import app.marmalade.stt.textproc.HeldStop
import app.marmalade.stt.textproc.TextEdit
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.ui.screen.Dictation

/**
 * The part of [InputConnection] the voice keyboard uses. Same signatures, so
 * tests can stand in a fake editor.
 */
interface EditorConnection {
    fun getTextBeforeCursor(n: Int, flags: Int): CharSequence?
    fun getTextAfterCursor(n: Int, flags: Int): CharSequence?
    fun getSelectedText(flags: Int): CharSequence?
    fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean
    fun setComposingRegion(start: Int, end: Int): Boolean
    fun finishComposingText(): Boolean
    fun setSelection(start: Int, end: Int): Boolean
    fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean
    fun commitText(text: CharSequence, newCursorPosition: Int): Boolean
    fun beginBatchEdit(): Boolean
    fun endBatchEdit(): Boolean
    fun sendKeyEvent(event: KeyEvent): Boolean
}

/** Adapts a real [InputConnection]. */
fun InputConnection.asEditorConnection(): EditorConnection {
    val ic = this
    return object : EditorConnection {
        override fun getTextBeforeCursor(n: Int, flags: Int) = ic.getTextBeforeCursor(n, flags)
        override fun getTextAfterCursor(n: Int, flags: Int) = ic.getTextAfterCursor(n, flags)
        override fun getSelectedText(flags: Int) = ic.getSelectedText(flags)
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
            ic.setComposingText(text, newCursorPosition)
        override fun setComposingRegion(start: Int, end: Int) = ic.setComposingRegion(start, end)
        override fun finishComposingText() = ic.finishComposingText()
        override fun setSelection(start: Int, end: Int) = ic.setSelection(start, end)
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            ic.deleteSurroundingText(beforeLength, afterLength)
        override fun commitText(text: CharSequence, newCursorPosition: Int) = ic.commitText(text, newCursorPosition)
        override fun beginBatchEdit() = ic.beginBatchEdit()
        override fun endBatchEdit() = ic.endBatchEdit()
        override fun sendKeyEvent(event: KeyEvent) = ic.sendKeyEvent(event)
    }
}

/**
 * Writes one listening session's text into the editor the keyboard is
 * attached to.
 *
 * Partials go into the composing region (underlined, not yet committed) so
 * the user sees them in place; a Final replaces the partial with the
 * `:textproc` output, applied as a [app.marmalade.stt.textproc.TextEdit]
 * against the text before the cursor. An aborted partial is removed, never
 * committed. While the user has text selected, partials stay out of the
 * editor: only a Final replaces it ([showPartial], #282).
 *
 * A partial is shown already cleaned up (replacements, snippets, numbers,
 * fillers; #223, GitHub #16): switching to another keyboard makes the editor
 * commit the composing region as it stands, before this keyboard can act, so
 * what it holds must be what the Final would write (less a sentence end still
 * to come, the Japanese 。). A composing region can't delete the text before
 * it: when the edit would delete only spaces or marks there (a spoken "comma"
 * after a space, "question mark" after a full stop), the cleaned text shows
 * after them ("Hello.?") until the Final tidies them; when it would delete
 * words ("scratch that"), the partial shows as heard.
 *
 * An app may restart input on the same field while a partial shows. A
 * messenger's Send does: it takes the box's text, partial included, clears
 * the box (`setText("")` restarts input) and keeps the keyboard. [inputRestarted]
 * tells whether the partial went with it, so the session's later text can
 * leave those words out ([TakenWords], #161). When the field still holds it,
 * closing the old connection may have committed it (an `EditText` does; a
 * Compose field keeps it composing): [inputRestarted] then takes it back under
 * the composing region and reads the context afresh (#130 F7, #223). An editor
 * may also end the composing region with no restart (Chrome, when a page script
 * rewrites the text under it): its selection report says so ([selectionChanged]),
 * and the next edit takes the partial back first (#238). When
 * focus moves to another field instead, the old field's connection is already
 * closed by the time the keyboard hears of it: a partial its editor committed
 * stays there, cleaned as shown. Nothing can reach it afterwards.
 *
 * "Scratch that" removes only what was dictated here (#164), in this session or an
 * earlier one while the panel stays on the field: the writer keeps
 * the text its last Final left before the cursor ([wrote]) and how much of it was
 * dictated. Text that was there before, or typed, stays.
 *
 * @param heldStops where the full stop "Remove trailing period" took off the
 *   last Final waits, by field (#249). The service passes one that outlives it
 *   ([HeldStops.PROCESS]): switching to another keyboard destroys the
 *   service, and the next session in the same field must still find it.
 * @param editor the current connection, resolved at each call (the service
 *   passes `currentInputConnection`). Null means no editor: every call is a
 *   no-op.
 */
class ImeTextWriter(
    private val heldStops: HeldStops = HeldStops(),
    private val editor: () -> EditorConnection?,
) {

    /**
     * The field being written, for [heldStops] (#249): the service sets it at
     * each start of input ([HeldStops.fieldOf]). Null for a private field,
     * whose text isn't kept: there the writer works as with the switch off,
     * stops kept and none held. Private until input starts on a field.
     */
    var editorField: HeldStops.Field? = null

    /**
     * Whether partials go into the editor at all. False for editors without
     * text support (`InputType.TYPE_NULL`), where a composing region makes no
     * sense; the panel still shows the partial.
     */
    var usesComposing: Boolean = true

    /** A password field: the delete key takes one character, not the whole password behind the dots (#228). */
    private var password = false

    /**
     * The editor's selection as last reported ([inputStarted], [selectionChanged]); -1 when unknown.
     * Any edit of ours makes it unknown until the next report: the editor moves its selection then,
     * and a range it reported before must not be deleted again (#228).
     */
    private var selStart = -1
    private var selEnd = -1

    /** Input has started on the current field; reports before it are a previous field's. */
    private var inputOpen = false

    /** A read of the text before the cursor has answered in this input session: a later null is a timeout. */
    private var answered = false

    /** A partial is in the editor's composing region. */
    private var composing = false

    /** Context at the composing region's start, before the editor can filter or truncate a partial. */
    private var beforeComposing = ""

    /** Goes before the partial ("" or " "), fixed when composing starts: afterwards the text before the cursor includes the partial. */
    private var separator = ""

    /** The composing region's text as last set, to find it again after a restart. */
    private var shown = ""

    /** The editor's last report said no composing region while [shown] composed (#238). */
    private var compositionLost = false

    /**
     * Where [shown] composes, an offset in the field: where it went (the length of a read before
     * it that reached the field's start), as the editor last reported it, or where [retake] found
     * it; -1 when unknown.
     */
    private var composingAt = -1

    /**
     * The editor has reported this composition (a composing region in a selection report). Reports
     * come in order, so a "none" before that one was sent for an earlier edit: it is stale (#238).
     */
    private var acknowledged = false

    /**
     * The composing region ends at a collapsed cursor, as after our own `setComposingText`; false
     * after [retake] found it away from the cursor or a report put the cursor elsewhere. A command
     * Final reads the text before the cursor as the text before the partial only then (#238).
     */
    private var regionAtCursor = true

    /**
     * The full stop "Remove trailing period" took off the end of the last Final
     * this keyboard wrote (#249). The next utterance puts it back when the text
     * before the cursor still ends as that Final left it, in this session or a
     * later one in the same field; typing, moving the cursor or another field
     * breaks the match, and nothing goes back. Lost when the app's process
     * ends, or after [HeldStops.MAX_AGE_MS]: the text can't say whether a stop
     * was taken. None in a private field, which keeps its stops.
     */
    private var held: HeldStop?
        get() = heldStops.get(editorField)
        set(value) = heldStops.set(editorField, value)

    /** A password or no-personalised-learning field ([editorField] null): its stops stay, as with the switch off. */
    private val privateField get() = editorField == null

    /**
     * What was dictated into this field (#164), in this session and the ones before it; null before the
     * first Final. It goes with the field ([inputStarted], [inputFinished]), when the field is emptied (a
     * sent message), and in a private field with the session ([endSession]).
     */
    private var wrote: Wrote? = null

    /**
     * The text before the cursor as a Final left it: worked out, not read back, since a Compose field may
     * answer a read from before the edit.
     *
     * @property text all of it that is known: the read before the first Final and everything since.
     * @property whole [text] starts at the field's start.
     * @property dictated how many characters at its end were dictated.
     */
    private class Wrote(val text: String, val whole: Boolean, val dictated: Int)

    /** Whether the utterance in progress writes at the end of its paragraph ([atEnd]), read once per utterance. */
    private var utteranceAtEnd: Boolean? = null

    /** A listening session ended, or was dropped: a private field's text isn't kept past it (#164). */
    fun endSession() {
        if (privateField) wrote = null
    }

    /** The field is gone for good, or it was emptied: nothing in it is known to be dictated (#164). */
    fun forgetWrote() {
        wrote = null
    }

    /**
     * Forgets what was dictated once the field reads empty (a messenger's Send): the same words typed there
     * afterwards are the user's. Reads the field only where it can be empty, with the cursor at its start.
     */
    private fun forgetIfEmptied() {
        if (wrote == null || selStart > 0 || selEnd > 0) return
        val ed = editor() ?: return
        if (ed.getTextBeforeCursor(1, 0)?.isEmpty() == true && ed.getTextAfterCursor(1, 0)?.isEmpty() == true) wrote = null
    }

    /**
     * What was dictated of [before], the text before the cursor as read now. In a field known from its
     * start: also after the user deleted some of its end or put the cursor back into it, as long as all the
     * text up to there is as the dictation left it. In a longer one, all that is read must be. Nothing after
     * anything else (typing, an app that rewrote the text): what can't be told apart from the user's stays.
     */
    private fun wroteIn(before: String): Wrote {
        val last = wrote
        val full = before.length == BEFORE_CURSOR_CHARS
        return when {
            last == null -> null
            last.whole && last.text.startsWith(before) ->
                Wrote(before, whole = true, maxOf(0, last.dictated - (last.text.length - before.length)))
            full && last.text.endsWith(before) -> last
            // A spoken mark or line break took a character or two of the first read: the field now shows more.
            full && !last.whole && last.text.length >= HeldStop.TAIL_CHARS && before.endsWith(last.text) ->
                Wrote(before, whole = false, last.dictated)
            else -> null
        } ?: Wrote(before, whole = !full, dictated = 0)
    }

    /** [edit] was applied after [before]. */
    private fun applied(edit: TextEdit, before: String) {
        wrote = wroteIn(before).let { Wrote(edit.applyTo(it.text), it.whole, edit.dictatedAfter(it.dictated)) }
    }

    /**
     * Input starts on a field (`onStartInputView`, a restart included): its
     * `EditorInfo.inputType` and selection ([initialSelStart], [initialSelEnd]).
     * [sameField]: it is the field input was on before (a restart, a rotation), so what was dictated there
     * can still be scratched (#164).
     */
    fun inputStarted(inputType: Int, initialSelStart: Int, initialSelEnd: Int, sameField: Boolean = false) {
        usesComposing = inputType != InputType.TYPE_NULL
        password = isPassword(inputType)
        answered = false
        inputOpen = true
        selStart = initialSelStart
        selEnd = initialSelEnd
        if (sameField) forgetIfEmptied() else forgetWrote()
    }

    /**
     * Input on the field has finished (`onFinishInputView`): its selection is no longer ours to track, nor
     * is its text, unless [mayReturn] (right after a rotation).
     */
    fun inputFinished(mayReturn: Boolean = false) {
        inputOpen = false
        if (!mayReturn) forgetWrote()
        forgetSelection()
    }

    /**
     * The editor moved its selection or its composing region (`onUpdateSelection`); ignored before
     * [inputStarted], when it's a previous field's. A report of no composing region
     * ([candidatesStart] -1) while a partial shows, after the editor has reported it composing
     * ([acknowledged]), means the editor finished composing it itself, with no restart (Chrome,
     * when a page script rewrites the text under it, #238): the next edit looks for it first
     * ([takeBack]). One before that is stale and ignored: at worst the next partial lands beside a
     * partial an app took out of composing within our own edit (a page's input handler).
     */
    fun selectionChanged(newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        if (!inputOpen) return
        selStart = newSelStart
        selEnd = newSelEnd
        if (!composing) return forgetIfEmptied()
        if (candidatesStart < 0) {
            if (acknowledged) compositionLost = true
        } else {
            // The latest report wins.
            acknowledged = true
            compositionLost = false
            regionAtCursor = newSelStart == newSelEnd && candidatesEnd == newSelEnd
            // A report for an earlier, shorter partial says nothing of where this one starts.
            if (candidatesEnd - candidatesStart == shown.length) composingAt = candidatesStart
        }
    }

    /** Text is selected: as the editor hands it over or, where it can't (null), by its reported bounds. */
    private fun hasSelection(ed: EditorConnection): Boolean =
        !ed.getSelectedText(0).isNullOrEmpty() || (selStart >= 0 && selEnd >= 0 && selStart != selEnd)

    /** After an edit of ours: the selection is unknown until the editor reports it. */
    private fun forgetSelection() {
        selStart = -1
        selEnd = -1
    }

    /**
     * Show [text], the utterance in progress, as [pipeline] would write it
     * (#223). A partial that cleans up to nothing (only fillers, a "scratch
     * that" of its own words) leaves the last one showing until the Final or
     * the next partial: an empty composing region would publish a blank, and
     * a field that resets on a blank could drop the dictation (#226). An empty
     * [text] is the session taking back what it showed (a dropped phantom, a
     * noise caption): the partial comes out. Line breaks at the partial's end
     * ("new line" just said) wait for the text after them or the Final: Chrome
     * leaves an empty line behind each composing region that ended in one when
     * it is replaced (a `contenteditable`, #223 round 1).
     *
     * While text is selected and nothing composes, the partial shows in the
     * panel only (#282): composing it would delete the selected text, and a
     * cancel, a dropped phantom or a Final that cleans up to nothing has no
     * words to put there instead. Only the Final replaces a selection.
     */
    fun showPartial(text: String, pipeline: TextPipeline) {
        if (!usesComposing) return
        if (text.isEmpty()) {
            clearPartial() // which takes a finished partial back first, by the selection as reported
            return
        }
        val ed = editor()
        if (ed != null) takeBack(ed)
        // Text is selected: the partial would replace it before any words are written (#282).
        if (ed != null && !composing && hasSelection(ed)) return
        forgetSelection()
        if (ed == null) return
        if (!composing) utteranceAtEnd = null
        val read = if (composing) null else readBefore(ed)
        val before = if (composing) beforeComposing else read.orEmpty()
        val sep = if (composing) separator else Dictation.partialSeparator(before)
        // A held stop that goes back before a closing quote or bracket, or before a space typed
        // after it, can't show: the composing region can't delete them ('(See below).) Next').
        val edit = pipeline.process(
            text, before = before, partial = true, held = held?.takeIf { it.insertsOnly(before) }, atEnd = atEnd(pipeline, ed),
            keepFinalStop = privateField, dictated = wroteIn(before).dictated,
        )
        val cleaned = if (onlySpacesAndMarks(before.takeLast(edit.deleteBefore))) edit.insert else sep + text
        val shown = cleaned.trimEnd('\n')
        if (shown.isEmpty()) return
        // The return value only says the request was sent: an inactive connection says true too.
        ed.setComposingText(shown, 1)
        if (!composing) {
            // A read that reached the field's start says where it went; the editor's reports may correct it.
            composingAt = read?.length?.takeIf { it < BEFORE_CURSOR_CHARS } ?: -1
            acknowledged = false
        }
        composing = true
        regionAtCursor = true
        beforeComposing = before
        separator = sep
        this.shown = shown
    }

    /**
     * The app restarted input on the same field (`onStartInputView` with
     * `restarting`) while a partial showed, its selection [selStart]..[selEnd]
     * from the restart's `EditorInfo`.
     *
     * Returns true when the field is now empty: nothing before or after the
     * cursor, and no selected text. The app took the text (a messenger's Send
     * clears its box) or discarded it, and the next partial composes afresh
     * (#161). Only an empty field counts, so a false take, which would cut words
     * the app never sent, needs an editor that reads empty while it isn't; a
     * field that can't be read is left as it was. An editor that can't hand over
     * the selected text (`getSelectedText` null) and restarts with everything
     * selected counts as a take, as before #238.
     *
     * Otherwise returns false, and the partial, committed by the old connection's
     * close (an `EditText`) or still composing (a Compose field), becomes the
     * composing region again where [retake] can be sure it is ours (#130 F7,
     * #238); the next partial then replaces it instead of adding a second copy.
     * When it can't, a selection the app restarted with is collapsed to its end,
     * so the next partial can't replace the selected text (#238), but only one
     * the field confirms (the restart's offsets can be the old text's). With no
     * partial showing, a selection is left for the next Final to replace, as typing would.
     */
    fun inputRestarted(selStart: Int = -1, selEnd: Int = selStart): Boolean {
        if (!composing) return false
        val ed = editor() ?: return false
        val first = ed.getTextBeforeCursor(1, 0) ?: return false
        val after = ed.getTextAfterCursor(1, 0) ?: return false
        // Everything selected reads empty on both sides: the selection says whether text is left.
        if (first.isEmpty() && after.isEmpty() && (selStart == selEnd || ed.getSelectedText(0).isNullOrEmpty())) {
            resetComposition()
            forgetWrote()
            return true
        }
        if (retake(ed, selStart, selEnd)) return false
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        if (start >= 0 && start != end && selectionConfirmed(ed, start, end)) {
            ed.setSelection(end, end)
            forgetSelection()
        }
        return false
    }

    /**
     * Before the session's next event: whether the app took the partial with no restart (#258). A
     * web page's Send can clear its box by script (`textarea.value = ""`) and keep focus: Chrome
     * then drops the composing region and reports none ([selectionChanged]), but doesn't restart
     * input, so [inputRestarted] never hears of it. True when the editor had reported the partial
     * composing, then reported no composing region, and the field now reads empty before and after
     * the cursor with no text selected, as [inputRestarted]'s take requires. The partial is then
     * gone and the next one composes afresh. A field that holds any text, or can't be read, is no
     * take: the next edit looks for the partial by #238's rules instead ([takeBack]).
     */
    fun fieldCleared(): Boolean {
        if (!composing || !compositionLost) return false
        val ed = editor() ?: return false
        val before = ed.getTextBeforeCursor(1, 0) ?: return false
        val after = ed.getTextAfterCursor(1, 0) ?: return false
        if (before.isNotEmpty() || after.isNotEmpty() || selStart != selEnd || !ed.getSelectedText(0).isNullOrEmpty()) return false
        resetComposition()
        forgetWrote()
        return true
    }

    /** The field has a selection [start]..[end]: its text reads that long, or a read before it reaches the field's start there. */
    private fun selectionConfirmed(ed: EditorConnection, start: Int, end: Int): Boolean =
        ed.getSelectedText(0)?.length == end - start ||
            ed.getTextBeforeCursor(BEFORE_CURSOR_CHARS, 0)?.length?.let { it < BEFORE_CURSOR_CHARS && it == start } == true

    /**
     * Before an edit: if the editor reported no composing region while the partial
     * showed ([selectionChanged]), it may have finished composing it itself, with no
     * restart (Chrome, when a page script rewrites the text under it, #238). The
     * partial is then ordinary text, and the next `setComposingText` or `commitText`
     * would land beside it: take it back first ([retake]).
     */
    private fun takeBack(ed: EditorConnection) {
        if (!composing || !compositionLost) return
        retake(ed, selStart, selEnd)
    }

    /**
     * Make the partial as last shown ([shown]) the composing region again where the
     * field shows it is ours, and read the context before it afresh (#130 F7, #238).
     * [selStart]..[selEnd] is the editor's selection: the restart's, or as last
     * reported; -1 when unknown. Returns whether the partial is the composing region
     * now. Never at a copy of the same words the user wrote: the partial may have been
     * moved, rewritten or removed, and a later cancel would delete their text. It needs
     * to know where the partial is ([composingAt]); there is no search for it.
     *
     * - A read that fails keeps everything as it was, the lost composition included.
     * - The editor's offset for the cursor, when known, must agree with a read that
     *   reached the field's start; else nothing is taken back.
     * - The text before the cursor ends with the partial and [composingAt] ends at the
     *   cursor: with a read that reached the field's start, `setComposingRegion`, which
     *   leaves the text as it is; in a longer field, where the editor's offset agrees,
     *   one batch edit deletes the partial and composes it again, which an `EditText`'s
     *   watchers see as a moment without it.
     * - Elsewhere (the cursor moved, the app restarted input with a selection): when a
     *   read before the cursor (or the selection) reached the field's start, the
     *   selection reads in full and the partial is still at [composingAt].
     *   `setComposingRegion` again, so the selected text is never replaced.
     * - Otherwise, when the text before the cursor ends with the partial's words, they
     *   may be ours or the user's copy, still composing or not: nothing changes, and the
     *   command path no longer trusts the text before the cursor. At worst the next
     *   partial lands beside it; nothing of the user's is deleted.
     */
    private fun retake(ed: EditorConnection, selStart: Int, selEnd: Int): Boolean {
        val partial = shown
        val asked = BEFORE_CURSOR_CHARS + partial.length
        // With a selection, the text before its start.
        val before = ed.getTextBeforeCursor(asked, 0)?.toString() ?: return false
        val shortRead = before.length < asked
        val known = composingAt
        val collapsed = selStart == selEnd
        val endsBefore = collapsed && before.endsWith(partial)
        // A short read pins the cursor down, and the editor's offset (when known) must agree with it;
        // otherwise the offset says where the cursor is.
        val cursor = if (shortRead) before.length else selStart
        val offsetsAgree = !(collapsed && shortRead && selStart >= 0 && selStart != cursor)
        if (endsBefore && offsetsAgree && known >= 0 && cursor >= 0 && known + partial.length == cursor) {
            resetComposition()
            if (shortRead) {
                ed.setComposingRegion(known, cursor)
            } else {
                batch(ed) {
                    // A composing region would protect the partial from deleteSurroundingText: finish it first.
                    ed.finishComposingText()
                    ed.deleteSurroundingText(partial.length, 0)
                    ed.setComposingText(partial, 1)
                }
            }
            composedAgain(partial, known, before.dropLast(partial.length), atCursor = true)
            return true
        }
        val field = if (known >= 0 && offsetsAgree) fieldFromStart(ed, before, shortRead, selStart, selEnd) else null
        if (field != null && field.startsWith(partial, known)) {
            resetComposition()
            ed.setComposingRegion(known, known + partial.length)
            composedAgain(partial, known, field.substring(0, known), atCursor = collapsed && known + partial.length == before.length)
            // The Final writes there, not at the cursor: whether text follows it in its paragraph (#249).
            utteranceAtEnd = field.substring(known + partial.length).substringBefore('\n').isBlank()
            return true
        }
        if (endsBefore) {
            // Ours or the user's copy, still composing or not: leave it, and stop trusting the text before the cursor.
            compositionLost = false
            regionAtCursor = false
            return false
        }
        resetComposition()
        return false
    }

    /**
     * The field's text from its start: [before] (the text before the cursor or the
     * selection) when it reached the field's start ([shortRead]), then the selection,
     * read in full and agreeing with [selStart]..[selEnd], then up to
     * [BEFORE_CURSOR_CHARS] characters after; otherwise null. Offsets in it are the
     * field's.
     */
    private fun fieldFromStart(ed: EditorConnection, before: String, shortRead: Boolean, selStart: Int, selEnd: Int): String? {
        if (!shortRead) return null
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        val selected = if (start == end) "" else ed.getSelectedText(0)?.toString() ?: return null
        if (start != end && (start < 0 || before.length != start || selected.length != end - start)) return null
        val after = ed.getTextAfterCursor(BEFORE_CURSOR_CHARS, 0)?.toString() ?: return null
        return before + selected + after
    }

    /** [partial] composes again at [at] in the field, [textBefore] before it; [atCursor]: it ends at the cursor. */
    private fun composedAgain(partial: String, at: Int, textBefore: String, atCursor: Boolean) {
        composing = true
        shown = partial
        composingAt = at
        acknowledged = false // a "none" sent before the editor saw this is stale
        regionAtCursor = atCursor
        beforeComposing = textBefore.takeLast(BEFORE_CURSOR_CHARS)
        separator = Dictation.partialSeparator(beforeComposing)
    }

    /**
     * Returns once the editor has applied every edit sent so far (#161). Edits
     * go to the app one way and queue for its main thread, while a keyboard
     * switch reaches it by another route and closes the connection: edits
     * still queued are then dropped ("commitText on inactive InputConnection"),
     * which lost the Final after Done in 2 of 3 runs on a Pixel 6a. A read is
     * answered in order behind them. Call it before switching keyboards.
     */
    fun awaitEdits() {
        editor()?.getTextBeforeCursor(1, 0)
    }

    /**
     * Replace the partial with the cleaned-up [text] of a finished utterance.
     * Returns whether it added words to the editor (#163,
     * [app.marmalade.stt.textproc.TextEdit.addsWords]):
     * false when the cleanup left nothing (e.g. a filtered hallucination), when
     * the utterance was only commands ("scratch that", "new line"), or when
     * there is no editor.
     */
    fun commitFinal(text: String, nearSilent: Boolean, pipeline: TextPipeline, silent: Boolean = false): Boolean {
        val ed = editor()
        if (ed != null) takeBack(ed)
        forgetSelection()
        if (ed == null) {
            resetComposition()
            return false
        }
        // While composing, the context cached when the partial started: an editor may have filtered the partial since.
        val before = if (composing) beforeComposing else readBefore(ed).orEmpty()
        if (!composing) utteranceAtEnd = null
        val atEnd = atEnd(pipeline, ed)
        val edit = pipeline.process(
            text, before = before, nearSilent = nearSilent, silent = silent, held = held, atEnd = atEnd, keepFinalStop = privateField,
            dictated = wroteIn(before).dictated,
        )
        if (!edit.isEmpty && edit.deleteBefore == 0) {
            // commitText replaces the composing span itself. This single edit
            // needs no batching and never exposes an intermediate blank value.
            ed.commitText(edit.insert, 1)
            resetComposition()
            held = edit.held
            applied(edit, before)
            return edit.addsWords
        }
        if (!composing) {
            held = edit.held
            if (edit.isEmpty) return false
            batch(ed) {
                // With a selection, the text before its start; the commit then replaces the selection.
                ed.deleteSurroundingText(edit.deleteBefore, 0)
                if (edit.insert.isNotEmpty()) ed.commitText(edit.insert, 1)
            }
            applied(edit, before)
            return edit.addsWords
        }
        // Commands reach into the text before the partial ("scratch that"), and
        // that text may have changed under it since the partial started (a field
        // that finished composing, #226 B2). Read it now, before any edit: a
        // Compose field answers reads from its last published value, so a read
        // after taking the partial out can still see it. When the text still ends
        // with the partial, the partial is ours wherever the composing region
        // went: finish composing and delete it with the command, in one batch.
        // Otherwise the editor filtered the partial: empty the composing region
        // and work against the cached context.
        // Only where the partial ends at the cursor: elsewhere the text before the cursor isn't the
        // text before the partial, and may end with the user's own copy of its words (#238).
        val partial = shown
        val beforePartial = if (!regionAtCursor) null else ed.getTextBeforeCursor(BEFORE_CURSOR_CHARS + partial.length, 0)?.toString()
            ?.takeIf { it.endsWith(partial) }?.dropLast(partial.length)?.takeLast(BEFORE_CURSOR_CHARS)
        val command = beforePartial?.let {
            pipeline.process(
                text, before = it, nearSilent = nearSilent, silent = silent, held = held, atEnd = atEnd, keepFinalStop = privateField,
                dictated = wroteIn(it).dictated,
            )
        } ?: edit
        batch(ed) {
            if (beforePartial != null) {
                ed.finishComposingText()
                ed.deleteSurroundingText(partial.length + command.deleteBefore, 0)
            } else {
                removeComposing(ed)
                if (command.deleteBefore > 0) ed.deleteSurroundingText(command.deleteBefore, 0)
            }
            if (command.insert.isNotEmpty()) ed.commitText(command.insert, 1)
        }
        resetComposition()
        held = command.held
        applied(command, beforePartial ?: before)
        return command.addsWords
    }

    /**
     * The panel's delete key (#168, #228): delete the selection, or else the
     * word before the cursor and the spaces before it ([WordDelete]), in one
     * batch edit after finishing any composing region left by another
     * keyboard (deleteSurroundingText skips a live one).
     *
     * A Delete key press instead, which the editor handles itself: in a
     * password field (one character, not the password behind the dots), for
     * a line break (rich web editors join blocks, leave lists and quotes on
     * the key; a "\r\n" in an `EditText` takes two presses), and where the
     * text before the cursor can't be read: a `TYPE_NULL` editor (a terminal;
     * before any selection bounds), one that reads as empty (a terminal or
     * game view, or the field's start, where the key can still remove a
     * chip), or one that has never answered a read. A field that answered
     * before and now doesn't has timed out: that press does nothing rather
     * than delete a character, so a held key can't eat a word letter by letter.
     *
     * Reads are trusted as they come: a Compose field's fast double tap,
     * feared to read the text from before the first press, read correctly on
     * the emulator at 20 to 80 ms between taps (#228 round 1).
     *
     * Does nothing while a partial is composing, so the next partial or the
     * Final can't land where the user's text was; the panel disables the key
     * then.
     */
    fun deleteWord() {
        if (composing) return
        val ed = editor() ?: return
        if (!ed.getSelectedText(0).isNullOrEmpty()) {
            forgetSelection()
            batch(ed) {
                // Not ours, but a composing region would take the commit instead of the selection.
                ed.finishComposingText()
                ed.commitText("", 1)
            }
            return
        }
        if (!usesComposing) return sendDeleteKey(ed)
        // An editor that can't hand the selection over (null): delete it by its reported bounds, as AOSP's
        // keyboard does. Only a range reported since our last edit: the next press mustn't delete it again.
        if (selStart >= 0 && selEnd >= 0 && selStart != selEnd) {
            val start = minOf(selStart, selEnd)
            val end = maxOf(selStart, selEnd)
            forgetSelection()
            batch(ed) {
                ed.finishComposingText()
                ed.setSelection(end, end)
                ed.deleteSurroundingText(end - start, 0)
            }
            return
        }
        if (password) return sendDeleteKey(ed)
        val before = readBefore(ed)
        when {
            before == null -> if (!answered) sendDeleteKey(ed)
            before.isEmpty() -> sendDeleteKey(ed)
            else -> {
                val length = WordDelete.length(before)
                if (length == 0) return
                forgetSelection()
                if (before.takeLast(length).all(WordDelete::isLineBreak)) return sendDeleteKey(ed)
                batch(ed) {
                    ed.finishComposingText()
                    ed.deleteSurroundingText(length, 0)
                }
                if (wrote != null) applied(TextEdit(length, ""), before)
            }
        }
    }

    /** The text before the cursor, noting that the editor answers ([answered]). */
    private fun readBefore(ed: EditorConnection): String? =
        ed.getTextBeforeCursor(BEFORE_CURSOR_CHARS, 0)?.toString()?.also { answered = true }

    /** A soft-keyboard Delete key press, as `InputMethodService.sendDownUpKeyEvents` sends it. */
    private fun sendDeleteKey(ed: EditorConnection) {
        val time = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            ed.sendKeyEvent(
                KeyEvent(
                    time, time, action, KeyEvent.KEYCODE_DEL, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                ),
            )
        }
    }

    /** Whether the editor answers a read: one whose app has closed the connection doesn't (#306). */
    fun fieldAnswers(): Boolean = editor()?.getTextBeforeCursor(1, 0) != null

    /** The partial's field is gone, and the partial with it: nothing to take out, least of all of another field (#306). */
    fun forgetPartial() = resetComposition()

    /** Remove the partial from the editor (cancel, abort, keyboard dismissed). */
    fun clearPartial() {
        val ed = editor()
        if (ed == null) {
            resetComposition()
            return
        }
        if (!composing) return
        takeBack(ed)
        forgetSelection()
        batch(ed) { removeComposing(ed) }
    }

    /**
     * Nothing but spaces follows the cursor before the paragraph's end (#249): "Remove
     * trailing period" leaves a stop written mid-text, or the text after it would join the
     * sentence with none between them. A field that can't say keeps it too. Read only with
     * the switch on, once per utterance, and never in a private field.
     */
    private fun atEnd(pipeline: TextPipeline, ed: EditorConnection): Boolean {
        if (!pipeline.config.removeTrailingPeriod || privateField) return true
        return utteranceAtEnd ?: (
            ed.getTextAfterCursor(AFTER_CURSOR_CHARS, 0)?.toString()?.substringBefore('\n')?.isBlank() == true
            ).also { utteranceAtEnd = it }
    }

    /** Batching is advisory: BaseInputConnection can return false even when usable. */
    private inline fun batch(ed: EditorConnection, edits: () -> Unit) {
        ed.beginBatchEdit()
        try {
            edits()
        } finally {
            ed.endBatchEdit()
        }
    }

    private fun removeComposing(ed: EditorConnection) {
        if (!composing) return
        // Empty it first: finishComposingText alone would keep the partial as text.
        ed.setComposingText("", 1)
        ed.finishComposingText()
        resetComposition()
    }

    private fun resetComposition() {
        composing = false
        beforeComposing = ""
        shown = ""
        compositionLost = false
        composingAt = -1
        acknowledged = false
        regionAtCursor = true
        utteranceAtEnd = null
    }

    private companion object {
        /** Whitespace and punctuation only (what spoken punctuation deletes), never words. */
        fun onlySpacesAndMarks(s: String): Boolean = s.all { c ->
            c.isWhitespace() || when (Character.getType(c).toByte()) {
                Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                Character.OTHER_PUNCTUATION,
                -> true
                else -> false
            }
        }

        /** How much context `:textproc` gets for spacing, capitalisation and "scratch that"; also the longest word the delete key takes in one press. */
        const val BEFORE_CURSOR_CHARS = 1000

        /** Enough of the text after the cursor to see whether any follows in its paragraph ([atEnd]). */
        const val AFTER_CURSOR_CHARS = 64
    }
}
