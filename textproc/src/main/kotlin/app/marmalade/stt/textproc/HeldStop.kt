package app.marmalade.stt.textproc

/**
 * The full stop [TextPipeline.process] took off the end of a text
 * ([TextProcConfig.removeTrailingPeriod], #249), kept so it can go back when the next
 * utterance joins on: "Hello" + "I'll be there soon." gives "Hello. I'll be there soon",
 * not "Hello I'll be there soon".
 *
 * It holds what the text looked like when the stop came off ([tail]), so a text that
 * changed since (the user typed, moved the cursor, cleared it) doesn't get the stop back.
 * Spaces typed after it are the exception: the stop goes back before them ("Hello" + a
 * typed space + "how are you?" gives "Hello. How are you?"). A typed line break is not: the
 * stop would go back by deleting it and writing it again, which rich web editors mishandle
 * (#228), so after one nothing goes back.
 * A keyboard reading the field, a screen owning its transcript: each keeps the last
 * [TextEdit.held] and passes it back with the next utterance.
 *
 * @property mark the stop (., 。, ।, …), or null when the edit took none off but put an
 *   earlier one back ([restoredFromEnd]): "Hello" + "How are you?".
 * @property closers the closing quotes and brackets that stood after it and still end the text.
 * @property tail the end of the text after the stop came off, less any spaces that end it:
 *   its last [TAIL_CHARS] characters.
 * @property whole [tail] is the whole text: it must match exactly.
 * @property restoredFromEnd where the stop this edit put back stands, counted from the text's
 *   end (-1: none). A "scratch that" in the next utterance that comes back to it takes it off
 *   again: the engine wrote it, as it did the one at the end. A stop further back stays, as
 *   one the user typed or said would.
 */
data class HeldStop(
    val mark: Char?,
    val closers: String,
    val tail: String,
    val whole: Boolean,
    val restoredFromEnd: Int = -1,
) {

    /** [text] still ends as the edit that took the stop left it, but for spaces typed since. */
    fun endsText(text: String): Boolean = core(text).let { if (whole) it == tail else it.endsWith(tail) }

    /** [text] with the stop back before [closers] (and before spaces typed since). Call only when [endsText]. */
    fun restore(text: String): String {
        if (mark == null) return text
        val core = core(text)
        return core.dropLast(closers.length) + mark + closers + text.substring(core.length)
    }

    /** Where [restore] puts the stop in [text]. */
    fun restoredAt(text: String): Int = core(text).length - closers.length

    /**
     * [restore] on [text] only inserts at its end: no closers or spaces after the stop. An
     * input method's composing region, which can't delete the text before it, can show it then.
     */
    fun insertsOnly(text: String): Boolean = closers.isEmpty() && core(text).length == text.length

    companion object {
        /** Enough of the end to tell this text from an edited one; the whole text when shorter. */
        const val TAIL_CHARS = 64

        private fun core(text: String) = text.trimEnd { it == ' ' || it == '\t' || it == '\u00A0' }

        /** [text]'s length without the spaces at its end: what [restoredFromEnd] counts from. */
        fun end(text: String): Int = core(text).length

        /** The stop [mark] came off [text] (null: none did), before its [closers]. */
        fun of(text: String, mark: Char?, closers: String, restoredFromEnd: Int = -1): HeldStop {
            val core = core(text)
            return HeldStop(mark, closers, core.takeLast(TAIL_CHARS), whole = core.length <= TAIL_CHARS, restoredFromEnd)
        }
    }
}
