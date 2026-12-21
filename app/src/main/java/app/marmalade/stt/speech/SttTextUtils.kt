package app.marmalade.stt.speech

/** Whisper's eager end-of-chunk punctuation: `.?!,;:` runs at the very end. */
private val TRAILING_PUNCT = Regex("[.?!,;:]+$")

/**
 * Strip trailing punctuation from a partial result.
 *
 * Whisper punctuates every chunk it decodes as if it were a finished
 * sentence, so a partial of half a sentence ends in "." and the full stop
 * flickers on and off as the partial grows. Partials are display-only, so
 * [StreamingSession] strips it there. Finals keep Whisper's punctuation: that
 * is the real end of the utterance and `:textproc` relies on it.
 *
 * Only the end is touched: "Dr. Smith said" is unchanged.
 */
fun stripTrailingPunctuation(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.replace(TRAILING_PUNCT, "").trimEnd()
}

/** `<unk>` right after a lower-case Greek letter (modern or polytonic) and not followed by one. */
private val WORD_FINAL_GREEK_UNK = Regex("(?<=[ά-ώἀ-῿])<unk>(?![\\p{L}\\p{M}])")

/**
 * Canary 1B v2's and Parakeet Ultra's tokenizers have no final sigma (#109,
 * #112, #105): a word-final "ς" comes out as `<unk>` ("ο κύριο<unk> Αντώνη<unk>"),
 * or the model drops it unmarked. Read that `<unk>` as "ς": all 316 of them in
 * #109's 100 FLEURS-el clips (Canary) and 251 of Ultra's 253 followed a Greek
 * letter with no letter after them (one before a second `<unk>`),
 * where the missing letter is all but always ς (the vocabulary's other missing
 * Greek letters are rare capitals and diaeresis forms). FLEURS-el WER: Canary
 * 29.9 → 18.6, Ultra 38.2 → 29.8. Any other `<unk>` stays for the text cleanup
 * to strip (`TextPipeline.normalize`). Engine-scoped
 * ([app.marmalade.stt.install.SttEngineDescriptor.unkIsFinalSigma]); it must
 * run on the engine's raw text, before anything strips `<unk>`.
 */
fun unkAsFinalSigma(text: String): String =
    if ("<unk>" in text) WORD_FINAL_GREEK_UNK.replace(text, "ς") else text
