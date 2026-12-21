package app.marmalade.stt.ime

import android.icu.text.BreakIterator

/**
 * What the voice keyboard's delete key removes (#168): one word before the
 * cursor and the spaces before it, so "Hello world" becomes "Hello" and the
 * next utterance adds its own space.
 *
 * - A word runs back to the previous space, so punctuation stays with its
 *   word ("world." goes in one press) and an emoji goes whole.
 * - Scripts written without spaces (Chinese, Japanese, Thai, …) go one
 *   dictionary word at a time ("今天很高兴" → "今天很"), with punctuation after
 *   it ("天気。" goes in one press). Mixed text stops where the script changes.
 * - A line break is a press of its own, and the spaces before a word never
 *   include one: the word at the start of a line goes, the line stays.
 * - Only spaces before the cursor on this line: those go.
 * - Combining marks go with their letter; a zero-width space counts as a space.
 */
internal object WordDelete {

    /** How many UTF-16 chars at the end of [before] (the text before the cursor) one press deletes. */
    fun length(before: CharSequence): Int {
        val s = before.toString()
        val end = s.length
        if (end == 0) return 0
        if (s.endsWith("\r\n")) return 2
        if (isLineBreak(s[end - 1])) return 1

        var i = end
        while (i > 0 && isSpace(s[i - 1])) i--
        if (i == 0 || isLineBreak(s[i - 1])) return end - i

        // The word: back to a space, a line break or a script without spaces.
        var start = i
        while (start > 0) {
            val char = charStart(s, start)
            val cp = s.codePointAt(char)
            if (isSpace(cp) || isLineBreak(cp) || isUnspaced(cp)) break
            start = char
        }
        // Nothing, or only punctuation, after unspaced text: that text's last word goes too.
        if (start > 0 && isUnspaced(s.codePointAt(charStart(s, start))) && isPunctuation(s, start, i)) {
            start = previousWordStart(s, start)
        }
        // A voicing mark never stays behind without its kana, wherever the dictionary broke.
        while (start in 1 until end && isVoicingMark(s.codePointAt(start))) start = charStart(s, start)
        while (start > 0 && isSpace(s[start - 1])) start--
        return end - start
    }

    /** Where the unspaced word ending at [end] starts, by ICU's dictionary, within its run. */
    private fun previousWordStart(s: String, end: Int): Int {
        var run = end
        while (run > 0) {
            val char = charStart(s, run)
            if (!isUnspaced(s.codePointAt(char))) break
            run = char
        }
        val words = BreakIterator.getWordInstance()
        words.setText(s.substring(run, end))
        val start = words.preceding(end - run)
        return if (start == BreakIterator.DONE) run else run + start
    }

    /**
     * Where the character ending at [end] starts: its base, plus the marks and
     * variation selectors after it, which are classed by that base.
     */
    private fun charStart(s: String, end: Int): Int {
        var i = end
        while (i > 0 && isExtender(s.codePointBefore(i))) i -= Character.charCount(s.codePointBefore(i))
        if (i > 0) i -= Character.charCount(s.codePointBefore(i))
        return i
    }

    /** Combining marks, variation selectors, half-width kana voicing marks: part of the character before. */
    private fun isExtender(cp: Int): Boolean =
        Character.getType(cp).toByte() in MARKS || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || cp == 0xFF9E || cp == 0xFF9F

    /** Kana voicing marks, combining, spacing and half-width: part of the kana before them. */
    private fun isVoicingMark(cp: Int): Boolean = cp in 0x3099..0x309C || cp == 0xFF9E || cp == 0xFF9F

    private fun isPunctuation(s: String, from: Int, to: Int): Boolean =
        s.substring(from, to).codePoints().allMatch { Character.getType(it).toByte() in PUNCTUATION }

    /** A line break of any kind (the delete key sends these as a Delete key press, #228). */
    fun isLineBreak(c: Char): Boolean = isLineBreak(c.code)

    private fun isLineBreak(cp: Int): Boolean =
        cp == '\n'.code || cp == '\r'.code || cp == 0x0B || cp == 0x0C || cp == 0x85 || cp == 0x2028 || cp == 0x2029

    /** A space on the line: ordinary, no-break and the other Unicode spaces, tabs, and the zero-width space that separates Thai or Khmer words. */
    private fun isSpace(c: Char): Boolean = isSpace(c.code)

    private fun isSpace(cp: Int): Boolean =
        cp == 0x200B || !isLineBreak(cp) && (Character.isWhitespace(cp) || Character.isSpaceChar(cp))

    /** Written without spaces between words. Kana's length and voicing marks are "Common" but belong to the word. */
    private fun isUnspaced(cp: Int): Boolean =
        Character.UnicodeScript.of(cp) in UNSPACED || cp == 0x30FC || cp == 0xFF70 || cp in 0x3099..0x309C

    private val UNSPACED = setOf(
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.BOPOMOFO,
        Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO,
        Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
    )

    private val MARKS = setOf(Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK)

    private val PUNCTUATION = setOf(
        Character.CONNECTOR_PUNCTUATION,
        Character.DASH_PUNCTUATION,
        Character.START_PUNCTUATION,
        Character.END_PUNCTUATION,
        Character.INITIAL_QUOTE_PUNCTUATION,
        Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION,
    )
}
