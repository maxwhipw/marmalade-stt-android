package app.marmalade.stt.textproc

/**
 * The change one utterance makes to the text before the cursor: delete
 * [deleteBefore] characters, then insert [insert].
 *
 * An input method maps this to `deleteSurroundingText(deleteBefore, 0)` and
 * `commitText(insert, 1)`. A screen that owns its buffer uses [applyTo].
 * [deleteBefore] is non-zero only when the edit reaches back into existing
 * text: a command ("scratch that", or spoken punctuation replacing a trailing
 * space), or a held full stop going back before a closing quote or bracket
 * ([held], #249).
 *
 * [held] is the full stop the edit took off the end of the text
 * ([TextProcConfig.removeTrailingPeriod], #249), and where it put an earlier one
 * back ([HeldStop.mark] null when it took none); null when neither. Keep it with
 * the text and pass it to the next [TextPipeline.process] for the same text, so
 * the stop goes back when more words follow.
 *
 * [earlier] is how many characters at the start of [insert] belong to the text from before the
 * dictation (#164): its held stop going back, and what stood after that. See [dictatedAfter].
 */
data class TextEdit(val deleteBefore: Int, val insert: String, val held: HeldStop? = null, val earlier: Int = 0) {
    /** True when the edit changes nothing. */
    val isEmpty: Boolean get() = deleteBefore == 0 && insert.isEmpty()

    /**
     * True when the edit adds visible words: [insert] has a letter or digit (#163). An
     * utterance of commands only ("scratch that", "new line", a spoken "comma") changes
     * the text but adds none, so the Auto-stop modes keep listening after it.
     */
    val addsWords: Boolean get() = insert.codePoints().anyMatch(Character::isLetterOrDigit)

    /** Applies the edit to [before], which must be the same text passed to [TextPipeline.process]. */
    fun applyTo(before: String): String = before.substring(0, before.length - deleteBefore) + insert

    /**
     * How many characters at the end of [applyTo]'s result were dictated (#164), when the
     * last [dictated] of the text before were: pass it to the next [TextPipeline.process].
     */
    fun dictatedAfter(dictated: Int): Int = maxOf(0, dictated - deleteBefore) + insert.length - earlier

    companion object {
        /** No change. */
        val NONE = TextEdit(0, "")
    }
}
