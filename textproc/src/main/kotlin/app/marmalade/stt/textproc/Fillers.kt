package app.marmalade.stt.textproc

/**
 * Removes filler words together with the commas Whisper puts around them:
 * "So, um, I think" → "So I think", "Yes, um I agree" → "Yes, I agree",
 * "Um, it works" → "It works" (a capitalised filler that started a sentence
 * hands its capital to the next word).
 */
internal class Fillers(words: List<String>) {
    private val regex: Regex? = words.map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .distinct()
        .sortedByDescending { it.length }
        // Lower case or capital first letter only: "ER" (emergency room) is not a filler.
        .flatMap { listOf(it, it.replaceFirstChar { c -> c.titlecase() }) }
        .takeIf { it.isNotEmpty() }
        ?.let { forms ->
            val body = forms.joinToString("|") { Regex.escape(it) }
            Regex("(,\\s*)?${Words.FILLER_START}($body)${Words.FILLER_END}(,|\\.\\.\\.|…)?")
        }

    fun remove(text: String): String {
        val r = regex ?: return text
        val out = r.replace(text) { m ->
            // "uh huh" (yes) as some engines spell it, with a space: not a filler. "uh-huh" is safe already.
            if (m.groupValues[2].equals("uh", ignoreCase = true) && m.groups[3] == null &&
                UH_HUH_TAIL.find(text, m.range.last + 1)?.range?.first == m.range.last + 1
            ) {
                return@replace m.value
            }
            val leadingComma = m.groups[1] != null
            val trailing = m.groups[3] != null
            val filler = m.groupValues[2]
            val before = text.substring(0, m.range.first).trimEnd()
            val sentenceStart = before.isEmpty() || before.last() in ".!?"
            val cap = if (!leadingComma && sentenceStart && filler[0].isUpperCase()) CAP else ""
            when {
                leadingComma && trailing -> " "
                leadingComma -> ", "
                else -> " "
            } + cap
        }
        if (CAP !in out) return out
        return CAP_TARGET.replace(out) { Words.capitalizeFirst(it.groupValues[1]) }.replace(CAP, "")
    }

    companion object {
        /**
         * The default fillers that are words in other languages, with those languages (ISO 639 codes as the app
         * normalises them): [TextProcConfig.otherLanguages] takes them off the list (#319). From Wiktionary,
         * checked against the benchmarks' reference texts. "ah" counts where it says something ("Ah bon ?");
         * hesitations ("uh", "hm") are fillers everywhere, so they stay on the list.
         */
        private val WORDS_ELSEWHERE: Map<String, Set<String>> = mapOf(
            // German "he", Dutch "there", Danish, Norwegian, Icelandic and Faroese "is", Swedish "you",
            // Turkish and Uzbek "man", Welsh "although", Breton "in the", Occitan (Gascon) "the".
            "er" to setOf("de", "nl", "da", "nb", "nn", "is", "fo", "sv", "tr", "uz", "cy", "br", "oc"),
            // German "around", Portuguese and Galician "a", Icelandic and Faroese "about", Luxembourgish "on the",
            // Croatian, Serbian, Bosnian, Slovenian and Slovak "mind", Czech "skill".
            "um" to setOf("de", "pt", "gl", "is", "fo", "lb", "hr", "sr", "bs", "sl", "sk", "cs"),
            // Slovak "uh-huh" (yes), Catalan "deserted".
            "uhm" to setOf("sk"),
            "erm" to setOf("ca"),
            // An interjection; also Albanian "beech", Somali "be", Turkish "sigh".
            "ah" to setOf(
                "de", "nl", "da", "nb", "nn", "sv", "fr", "es", "pt", "gl", "ca", "it", "ro", "fi", "hu", "pl", "cs",
                "sk", "sl", "hr", "sr", "bs", "tr", "az", "id", "ms", "la", "sq", "so",
            ),
        )

        /** [words] without those that are words in one of [languages] too. */
        fun without(words: List<String>, languages: Set<String>): List<String> =
            Words.sharedWith(languages, WORDS_ELSEWHERE).let { shared -> words.filter { it.trim().lowercase() !in shared } }

        private const val CAP = "\u0001"
        private val UH_HUH_TAIL = Regex("\\s+[Hh]uh(?![\\p{L}\\p{M}\\p{N}'’-])")
        private val CAP_TARGET = Regex("\u0001+([^\\p{L}\\p{N}\\uFDD0]*.)")
    }
}
