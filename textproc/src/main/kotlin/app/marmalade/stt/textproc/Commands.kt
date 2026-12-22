package app.marmalade.stt.textproc

/** An utterance split into dictated text and spoken commands. */
internal sealed interface Token {
    data class Text(val text: String) : Token
    data object NewLine : Token
    data object NewParagraph : Token
    data object Scratch : Token
    data class Punct(val mark: String) : Token
}

/**
 * Splits text at spoken commands. A command is a whole phrase (any case, any
 * whitespace between its words); punctuation Whisper put right after it
 * ("New line.") belongs to the command and is dropped.
 *
 * [breaks] are snippet placeholders ([Words.placeholder]) whose saved text is
 * only line breaks (#99): they split the text like "new line" and "new
 * paragraph", in any language and with the commands off, so a French "à la
 * ligne" snippet doesn't leave the engine's period after the break.
 *
 * The marks dropped after a command are [MARKS]: ASCII and the full-width ones
 * Chinese and Japanese engines write (「改行。」), and one after spaces (French
 * "à la ligne !") unless it starts a word (".NET").
 *
 * A punctuation word that is a word in one of [otherLanguages] too stays a word (#320).
 */
internal class Commands(
    editing: Boolean,
    punctuation: Boolean,
    breaks: Map<String, Token> = emptyMap(),
    otherLanguages: Set<String> = emptySet(),
) {
    private val table: Map<String, Token> = buildMap {
        putAll(breaks)
        if (editing) {
            listOf("new line", "newline", "next line").forEach { put(it, Token.NewLine) }
            listOf("new paragraph", "next paragraph").forEach { put(it, Token.NewParagraph) }
            put("scratch that", Token.Scratch)
        }
        if (punctuation) {
            put("period", Token.Punct("."))
            put("full stop", Token.Punct("."))
            put("comma", Token.Punct(","))
            put("question mark", Token.Punct("?"))
            put("exclamation mark", Token.Punct("!"))
            put("exclamation point", Token.Punct("!"))
            put("colon", Token.Punct(":"))
            put("semicolon", Token.Punct(";"))
            keys.removeAll(Words.sharedWith(otherLanguages, WORDS_ELSEWHERE))
        }
    }

    private val regex: Regex? = table.keys.takeIf { it.isNotEmpty() }?.let { keys ->
        val (placeholders, phrases) = keys.partition { Words.isPlaceholder(it[0]) }
        val body = phrases.sortedByDescending { it.length }.joinToString("|") { Words.phrasePattern(it) }
        val alternatives = listOfNotNull(
            body.takeIf { it.isNotEmpty() }?.let { "${Words.START}(?:$it)${Words.COMMAND_END}" },
        ) + placeholders.map { Regex.escape(it) }
        Regex("(?iu)(?:${alternatives.joinToString("|")})(?:[$MARKS]|[ \\u00A0]+[$MARKS](?![\\p{L}\\p{N}]))*")
    }

    private val trailingPunct = Regex("[\\s$MARKS]+$")

    fun split(text: String): List<Token> {
        val r = regex ?: return listOf(Token.Text(text))
        val out = mutableListOf<Token>()
        var last = 0
        for (m in r.findAll(text)) {
            out += Token.Text(text.substring(last, m.range.first))
            // Unicode case folding can match a spelling lowercase() doesn't map back (e.g. "ſ"); keep it as text.
            out += table[Words.key(trailingPunct.replace(m.value, ""))] ?: Token.Text(m.value)
            last = m.range.last + 1
        }
        out += Token.Text(text.substring(last))
        return out
    }

    private companion object {
        /**
         * Punctuation words that are words in other languages too (Wiktionary), with those languages. Not "comma",
         * which in Italian is a paragraph of a law: that is rare, and whoever turned these words on says "comma"
         * all the time, so losing it would be the bigger fault.
         */
        val WORDS_ELSEWHERE: Map<String, Set<String>> = mapOf(
            // Swedish, Croatian, Serbian, Bosnian, Slovenian: a span of time.
            "period" to setOf("sv", "hr", "sr", "bs", "sl"),
            // A settler, or the bowel.
            "colon" to setOf("es", "ca", "fr", "it", "ro", "cy", "la"),
        )

        /** Punctuation a recogniser writes after a command: ASCII, and 。、，！？；： (full-width). */
        const val MARKS = ".,!?;:\\u3001\\u3002\\uFF0C\\uFF01\\uFF1F\\uFF1B\\uFF1A"
    }
}
