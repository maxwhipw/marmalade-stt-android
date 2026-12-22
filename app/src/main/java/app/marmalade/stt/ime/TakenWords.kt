package app.marmalade.stt.ime

import app.marmalade.stt.speech.SttEvent

/**
 * The words of the session's text that the app has already taken (#161,
 * GitHub #26).
 *
 * A messenger's Send takes the box's text, our partial included, and clears
 * the box while the voice keyboard keeps listening. The session doesn't know:
 * its later partials and its Final still start with those words (in Tap to
 * stop and End word, with every utterance kept so far), and they would be
 * written into the empty box again. So once the app has taken a partial
 * ([ImeTextWriter.inputRestarted]; a web page that clears its box by script
 * with no restart: [ImeTextWriter.fieldCleared], #258), [strip] cuts the taken words off each
 * later event's raw text, before the cleanup:
 *
 * - The kept utterances ([SttEvent.Partial.utterance] tells them from the one
 *   in progress) only ever grow at the end, so the kept words taken come off
 *   as an exact prefix.
 * - The utterance in progress is decoded again as it goes on, and its words
 *   may change ("want to" → "wanna"). Its taken words are matched against the
 *   start of its later text ([cut]). When it ends, its finished text is kept
 *   (the match is made once, and becomes part of the prefix) or dropped (a
 *   phantom such as "Thank you." for noise, #158: nothing of it comes back).
 *
 * In scripts written without spaces (Chinese, Japanese, Thai, …) a "word" here
 * is one character ([words], #288): a whole utterance is one run of them.
 *
 * A Final ends what was taken: the next utterance (Pause, Smart Turn) or the
 * next session starts afresh.
 *
 * Not handled: a partial that reached the editor after the app read the box
 * but before the keyboard heard of the restart is taken whole, though the app
 * sent the one before it. The words it added are lost (a race of a few
 * milliseconds around the Send tap). Likewise when a web page clears its box
 * by script with no restart (#258): a partial that reaches the editor after the
 * clear but before the keyboard looked composes afresh in the empty box, the
 * editor's report of it clears the lost composition, and no take is counted:
 * the sent words come back.
 */
class TakenWords {

    /** The last partial as the session sent it: its kept words and the utterance in progress. */
    private var lastKept = emptyList<String>()
    private var lastUtterance = emptyList<String>()

    /** Words every later text starts with, all taken. */
    private var prefix = emptyList<String>()

    /** The taken words of the utterance that was in progress, until it ends. */
    private var pending = emptyList<String>()

    /** Words of the session's text were taken, and the text isn't final yet. */
    val any: Boolean get() = prefix.isNotEmpty() || pending.isNotEmpty()

    /** The app took the partial last shown, all of it. */
    fun tookPartial() {
        prefix = lastKept
        pending = lastUtterance
    }

    /** [event] without the taken words. A Final, [SttEvent.NoSpeech] or [SttEvent.Error] ends what was taken. */
    fun strip(event: SttEvent): SttEvent = when (event) {
        is SttEvent.Partial -> {
            val all = words(event.text)
            val utterance = words(event.utterance)
            val kept = all.dropLast(utterance.size)
            lastKept = kept
            lastUtterance = utterance
            if (!any) event else partial(stripKept(kept), all.drop(kept.size))
        }
        is SttEvent.Final -> {
            val stripped = if (!any) event else event.copy(text = join(stripKept(words(event.text)).let { it.drop(cut(pending, it)) }))
            reset()
            stripped
        }
        is SttEvent.NoSpeech, is SttEvent.Error -> event.also { reset() }
        else -> event
    }

    /** A new session. */
    fun reset() {
        lastKept = emptyList()
        lastUtterance = emptyList()
        prefix = emptyList()
        pending = emptyList()
    }

    /** [kept] without [prefix]; settles [pending] once its utterance has ended (kept or dropped). */
    private fun stripKept(kept: List<String>): List<String> {
        val start = if (kept.take(prefix.size) == prefix) prefix.size else commonPrefix(kept, prefix)
        var rest = kept.drop(start)
        if (pending.isNotEmpty() && rest.isNotEmpty()) {
            // The utterance in progress at the take has ended and was kept: its taken words are settled.
            val n = cut(pending, rest)
            prefix = kept.take(start + n)
            pending = emptyList()
            rest = rest.drop(n)
        }
        return rest
    }

    private fun partial(kept: List<String>, utterance: List<String>): SttEvent.Partial {
        val rest = when {
            pending.isEmpty() -> utterance
            // The utterance ended without a kept text (a dropped phantom): nothing of it comes back.
            utterance.isEmpty() -> utterance.also { pending = emptyList() }
            else -> utterance.drop(cut(pending, utterance))
        }
        return SttEvent.Partial(join(kept + rest), utterance = join(rest))
    }

    private fun commonPrefix(a: List<String>, b: List<String>): Int = a.zip(b).takeWhile { (x, y) -> x == y }.size

    companion object {
        private val WHITESPACE = Regex("\\s+")

        /**
         * [text] cut into words, each with the space before it, if any, so [join]
         * gives the session's own spacing back. A character of a script without
         * spaces is a word of its own, with the marks and punctuation after it
         * ("我用 iPhone。" → "我", "用", " iPhone。").
         */
        internal fun words(text: String): List<String> {
            val s = text.trim().replace(WHITESPACE, " ")
            val words = ArrayList<String>()
            var start = 0
            var unspaced = false // the word so far is one character of a script without spaces
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val single = WordDelete.isUnspaced(cp)
                val breaks = when {
                    cp == ' '.code -> true
                    i == start || s[i - 1] == ' ' || WordDelete.isExtender(cp) -> false
                    else -> single || (unspaced && Character.isLetterOrDigit(cp))
                }
                if (breaks) {
                    if (i > start) words += s.substring(start, i)
                    start = i
                    unspaced = false
                }
                if (single) unspaced = true
                i += Character.charCount(cp)
            }
            if (start < s.length) words += s.substring(start)
            return words
        }

        private fun join(words: List<String>): String = words.joinToString("").trimStart()

        /**
         * How many words at the start of [text] the [taken] words became: the
         * cut whose words are closest to [taken] (word edit distance; a
         * substitution costs less the longer the two words' common start, so
         * "want" → "wanna" is cheap, case and punctuation aside). On a tie the
         * shorter cut wins: when unsure, a word comes back twice rather than
         * being lost.
         */
        internal fun cut(taken: List<String>, text: List<String>): Int {
            if (taken.isEmpty() || text.isEmpty()) return 0
            val t = taken.map(::norm)
            val w = text.map(::norm)
            // d[j] = cost of aligning all of t with w[0 until j]; rolled over the rows of t.
            var row = DoubleArray(w.size + 1) { it.toDouble() }
            for (i in 1..t.size) {
                val next = DoubleArray(w.size + 1)
                next[0] = i.toDouble()
                for (j in 1..w.size) {
                    next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + substitution(t[i - 1], w[j - 1]))
                }
                row = next
            }
            var best = 0
            for (j in 1..w.size) if (row[j] < row[best] - EPSILON) best = j
            return best
        }

        private const val EPSILON = 1e-9

        /** By code point: a rare Chinese character is two chars, neither a letter by itself. */
        private fun norm(word: String) = buildString {
            word.codePoints().filter(Character::isLetterOrDigit).forEach(::appendCodePoint)
        }.lowercase()

        private fun substitution(a: String, b: String): Double {
            if (a == b) return 0.0
            val common = a.zip(b).takeWhile { (x, y) -> x == y }.size
            return 1.0 - common.toDouble() / maxOf(a.length, b.length)
        }
    }
}
