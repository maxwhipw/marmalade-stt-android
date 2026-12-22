package app.marmalade.stt.textproc

import java.text.Normalizer
import java.util.Locale

private const val OPENING = "([{“‘\n"
private const val CLOSING = ",.!?;:…)]}”’%"

/**
 * Whether [after] follows text ending in [before] with a space between, as an
 * utterance joins the text so far ([TextPipeline.process]): none after
 * whitespace or an opening bracket or quote, before closing punctuation, or
 * between two Chinese or Japanese characters, which put no space between
 * sentences either: 「です。明日も」. A switch to another script keeps it:
 * 「東京」 + "and it was great". For text shown side by side too, as the
 * speak-now sheet's finished words and the utterance after them (#242).
 */
fun spaceBetween(before: String, after: String): Boolean =
    before.isNotEmpty() && after.isNotEmpty() && !before.last().isWhitespace() && before.last() !in OPENING &&
        after[0] !in CLOSING && !(Words.isCjk(before.codePointBefore(before.length)) && Words.isCjk(after.codePointAt(0)))

/**
 * Rule-based cleanup of speech-recognition output (ARCHITECTURE.md D7):
 * deterministic, on-device, no model. Build one per [config] and reuse it;
 * construction compiles the rules, [process] is cheap and thread-safe.
 *
 * Stages, in order (details in `textproc/README.md`). Stage 5 and the
 * commands of 8 are English-only and run only when [TextProcConfig.isEnglish];
 * stage 7 runs for English and Turkish ([TextProcConfig.hasNumberRules]);
 * the Japanese part of 6 runs only for Japanese ("ja") text with a kana or kanji in it.
 *
 * 1. normalise (NFC, whitespace, control characters, `<unk>`; Qwen3's and Canary's `<|…|>` tokens);
 *    with [TextProcConfig.foldIndicScripts], other Indic scripts into the language's ([IndicScripts])
 * 2. hallucination filter ([TextProcConfig.phantomFilter]): sound tags, decoder loops, phantom
 *    phrases, each recogniser's own ([TextProcConfig.recognizer], [Phantoms.isPhantom])
 * 3. snippets, whose text is then protected from every later stage
 * 4. replacement dictionary; with [TextProcConfig.lowerCaseLatin], short lower-case Latin runs
 *    outside its replacements in capitals ("fbi" → "FBI")
 * 5. filler removal
 * 6. punctuation and spacing tidy-up (no space after a full-width mark before a CJK character);
 *    in Japanese also: no space between two CJK characters,
 *    and 。 at the end of a Final
 * 7. numbers as digits ([TextProcConfig.numbersAsDigits], [Itn]; Turkish: [TurkishItn])
 * 8. spoken commands and punctuation, joined onto the existing text with
 *    spacing (none between two Chinese or Japanese characters) and sentence capitalisation
 *    (none in text with a kana or kanji)
 * 9. with [TextProcConfig.removeTrailingPeriod], the full stop at the end of the text comes off
 *    ([HeldStop], #249; the README's rule 10); it goes back when the next utterance joins on
 */
class TextPipeline(val config: TextProcConfig) {
    private val caseLocale = Words.caseLocale(config.languageCode)
    private val snippetMatcher = PhraseMatcher(config.snippets.map { it.trigger }, caseLocale)
    private val replacementMatcher = PhraseMatcher(config.replacements.map { it.from }, caseLocale)
    private val english = config.isEnglish
    private val french = config.languageCode == "fr"
    private val japanese = config.languageCode == "ja"
    private val turkish = config.languageCode == "tr"
    private val specialTokens = config.recognizer in SPECIAL_TOKEN_RECOGNIZERS
    private val foldIndic = config.foldIndicScripts
    private val fillers = if (english && config.removeFillers) Fillers(Fillers.without(config.fillerWords, config.otherLanguages)) else null
    private val commands = Commands(
        editing = english && config.spokenCommands,
        punctuation = english && config.spokenPunctuation,
        breaks = config.snippets.withIndex().mapNotNull { (i, snippet) ->
            snippet.lineBreak?.let { Words.placeholder(i) to it }
        }.toMap(),
        otherLanguages = config.otherLanguages,
    )

    /** Number words that are words in the user's other languages too: digits only in a clear number (#320). */
    private val sharedNumbers = when {
        !config.numbersAsDigits -> emptySet()
        english -> Itn.sharedWith(config.otherLanguages)
        turkish -> TurkishItn.sharedWith(config.otherLanguages)
        else -> emptySet()
    }

    init {
        require(config.snippets.size <= Words.PLACEHOLDER_LIMIT) { "too many snippets" }
    }

    /**
     * Cleans one final utterance and returns how to change the text before the cursor.
     *
     * @param utterance raw recogniser output for one utterance.
     * @param before the text already before the cursor (the transcript so far, or what an
     *   input method can read). Used for spacing, capitalisation and "scratch that". Empty
     *   when there is no prior text.
     * @param nearSilent the engine's judgement that this utterance's audio was near-silent
     *   (low RMS or low VAD speech probability). With [PhantomFilter.NEAR_SILENT] this is what
     *   lets a phantom "Thanks for watching!" be dropped while a spoken one is kept.
     * @param silent the audio was quieter still: digital silence or the mic floor, far below
     *   any soft speech. Only then do the ordinary phantoms go ("Thank you.", "Gracias.", 「我」),
     *   which a user may really say quietly. Implies [nearSilent].
     * @param partial [utterance] is still being spoken (an input method shows it cleaned up as
     *   it goes, #223): the sentence end only a finished utterance gets (Japanese 。) is left off.
     * @param held the [TextEdit.held] of the edit last applied to this text (#249): the full stop
     *   [TextProcConfig.removeTrailingPeriod] took off its end. When [before] still ends as that
     *   edit left it (spaces typed after it aside, not a line break), the stop goes back before this utterance joins
     *   on, so the text is what it would be with the switch off, less its own final stop.
     *   Otherwise it is ignored.
     * @param atEnd nothing follows the cursor in its paragraph. False (an input method writing
     *   mid-text, or one that can't read what follows): no stop comes off and none goes back, or
     *   the text after the cursor would join this sentence with none between them.
     * @param keepFinalStop this text keeps its final stop whatever the switch says: an audio
     *   file's transcript, which isn't a chat message (#249). A held stop still goes back.
     * @param dictated how many characters at the end of [before] were dictated:
     *   "scratch that" removes nothing before them (#164), so text the user typed, or that was there
     *   already, stays. The default protects all of [before]. More than [before] holds (an input
     *   method reads only so far back) means all of it. Carry it on with [TextEdit.dictatedAfter].
     */
    fun process(
        utterance: String,
        before: String = "",
        nearSilent: Boolean = false,
        silent: Boolean = false,
        partial: Boolean = false,
        held: HeldStop? = null,
        atEnd: Boolean = true,
        keepFinalStop: Boolean = false,
        dictated: Int = 0,
    ): TextEdit {
        val stop = held?.takeIf { atEnd && it.endsText(before) }
        var text = filtered(utterance, nearSilent, silent)
        if (text.isEmpty()) return if (stop == null) TextEdit.NONE else TextEdit(0, "", stop)
        // Japanese rules only for Japanese text: on a Japanese phone a multilingual engine may hear English.
        val japaneseText = japanese && KANJI_OR_KANA.containsMatchIn(text)

        text = expandSnippets(text)
        // Acronyms only between the dictionary's matches: its own text ("gh -> github") keeps its case.
        val between: (String) -> String = if (config.lowerCaseLatin && japaneseText) ::capitalizeAcronyms else { t -> t }
        text = replacementMatcher.replace(text, between) { i, matched ->
            adaptCase(matched, config.replacements[i].to, caseLocale).replace(Words.SENTINEL.toString(), "")
        }
        fillers?.let { text = it.remove(text) }
        text = tidy(text, french)
        if (japaneseText) text = SPACE_IN_CJK.replace(text, "").let { if (partial) it else endSentence(it) }
        if (config.numbersAsDigits) {
            if (english) text = Itn.apply(text, sharedNumbers) else if (turkish) text = TurkishItn.apply(text, sharedNumbers)
        }

        // #249: the held stop goes back first, so the text is what the switch-off text would be. It
        // is the text's, not this utterance's: a "new line" now keeps it, as it would have.
        var buf = stop?.restore(before) ?: before
        // Text from here on was written by this utterance; the index of the last character the
        // user asked for rather than the engine: a mark said aloud, or the end of a snippet's text.
        var fresh = buf.length
        // Where the held stop went back, and where the edit before put one back: either may come
        // off again, at the end (an utterance of fillers, a "scratch that" back to it).
        val restoredAt = stop?.takeIf { it.mark != null }?.restoredAt(before) ?: -1
        val earlier = stop?.restoredFromEnd?.takeIf { it >= 0 }?.let { HeldStop.end(before) - it } ?: -1
        var ownMark = -1
        // "Scratch that" stops here (#164): the dictated text starts here in buf. A held stop put
        // back before it is the earlier text's.
        val dictatedFrom = before.length - dictated.coerceIn(0, before.length)
        var floor = if (restoredAt in 0..dictatedFrom) dictatedFrom + 1 else dictatedFrom
        for (token in commands.split(text)) {
            val previous = buf
            buf = when (token) {
                is Token.Text -> join(buf, token.text).also {
                    if (it != buf && endsWithPlaceholder(token.text)) ownMark = it.trimEndHorizontal().length - 1
                }
                Token.NewLine -> dropEnginePeriod(buf, fresh, ownMark) + "\n"
                Token.NewParagraph -> dropEnginePeriod(buf, fresh, ownMark).let {
                    it + when {
                        it.endsWith("\n\n") -> ""
                        it.endsWith("\n") -> "\n"
                        else -> "\n\n"
                    }
                }
                Token.Scratch -> scratch(buf, floor).also {
                    fresh = minOf(fresh, it.length)
                    if (ownMark >= it.length) ownMark = -1
                }
                is Token.Punct -> (buf.trimEndHorizontal().trimEnd(*SPOKEN_PUNCT_REPLACES) + token.mark)
                    .also { ownMark = it.length - 1 }
            }
            // A line break or spoken mark may replace a space or mark before it: that place is dictated now.
            floor = minOf(floor, previous.commonPrefixWith(buf).length)
        }
        // Nothing added but the held stop (fillers alone, a "scratch that" back to it): leave the
        // text as it is and keep holding the stop, or it would go back in front of a typed space.
        if (stop != null && buf == stop.restore(before)) return TextEdit(0, "", stop)
        var dropped: Int? = null
        var mark: Char? = null
        if (config.removeTrailingPeriod && atEnd && !keepFinalStop) {
            dropped = trailingStop(buf, fresh, ownMark, earlier, restoredAt)?.also { i ->
                mark = buf[i]
                buf = buf.removeRange(i, i + 1)
            }
        }
        // The stop put back now, if it is still there and not the one just taken off again; else the
        // one the edit before put back, still standing (an utterance of fillers changed nothing).
        val kept = restoredAt.takeIf { it >= 0 && it != dropped && it < buf.length && buf[it] == stop?.mark }
            ?: earlier.takeIf { it >= 0 && it != dropped && it < buf.length && buf[it] in TRAILING_STOPS }
        val heldOut = if (dropped == null && kept == null) {
            null
        } else {
            val closers = dropped?.let { buf.substring(it) }.orEmpty()
            HeldStop.of(buf, mark, closers, restoredFromEnd = kept?.let { HeldStop.end(buf) - it } ?: -1)
        }
        val prefix = before.commonPrefixWith(buf).length
        return TextEdit(before.length - prefix, buf.substring(prefix), heldOut, earlier = (minOf(floor, buf.length) - prefix).coerceAtLeast(0))
    }

    /**
     * True when the hallucination filter (stages 1 and 2) leaves nothing of [utterance] as a Final
     * of its own, at its level ([nearSilent], [silent] as for [process]): a phantom phrase or sound
     * tags only. [process] then writes nothing for it. (It may write nothing for other reasons
     * too, a filler alone; those aren't phantoms and still go in the joined Final.) A session that joins its utterances into one Final (Tap stop, End
     * word) drops such an utterance before the join (#158): joined to speech, neither the phrase
     * nor the level would be judged on it alone any more.
     */
    fun isPhantom(utterance: String, nearSilent: Boolean, silent: Boolean): Boolean =
        filtered(utterance, nearSilent, silent).isEmpty()

    /** Stages 1 and 2: [utterance]'s text, or "" when the hallucination filter drops all of it. */
    private fun filtered(utterance: String, nearSilent: Boolean, silent: Boolean): String {
        var text = ownScript(normalize(utterance))
        if (specialTokens) text = stripSpecialTokens(text)
        if (config.phantomFilter != PhantomFilter.OFF) {
            text = Phantoms.stripNonSpeech(text)
            text = Phantoms.cutLoops(text)
            val always = config.phantomFilter == PhantomFilter.ALWAYS
            if ((always || nearSilent || silent) &&
                Phantoms.isPhantom(text, config.languageCode, config.recognizer, ordinaryToo = always || silent)
            ) {
                return ""
            }
        }
        return text
    }

    /**
     * Cleans a live partial (the utterance in progress) for display. Only the cheap parts
     * run: stage 1 and, unless [TextProcConfig.phantomFilter] is off, stage 2's sound-tag
     * strip and loop cut, so a decoder loop ("E E E …") or a noise caption ("(buzzing)")
     * doesn't flash on screen. Everything else waits for the Final, whose [process] output
     * replaces the partial anyway; the phantom-phrase drop needs the Final's audio judgement.
     * (The stricter [Phantoms.cutTailRepeats] runs in the engine's PartialStabilizer, #28,
     * before words become stable: here it would take back words already shown as stable.)
     *
     * @return the text to show, "" when nothing is left.
     */
    fun cleanPartial(partial: String): String {
        val text = ownScript(normalize(partial)).let { if (specialTokens) stripSpecialTokens(it) else it }
        if (config.phantomFilter == PhantomFilter.OFF) return text
        return Phantoms.cutLoops(Phantoms.stripNonSpeech(text))
    }

    /** [text] in the language's own Indic script, with [TextProcConfig.foldIndicScripts]. */
    private fun ownScript(text: String): String = if (foldIndic) IndicScripts.toScriptOf(text, config.languageCode) else text

    // Per snippet: its saved text ends in a sentence mark ("Best regards.").
    private val snippetEndsInMark = config.snippets.map { (it.text.trimEnd().lastOrNull() ?: ' ') in SNIPPET_MARKS }

    /** Snippet triggers become placeholders; [restore] swaps the saved text back in. */
    private fun expandSnippets(text: String): String {
        var out = snippetMatcher.replace(text) { i, _ -> Words.placeholder(i) }
        // "Signature." with "Best regards.": the engine's mark after it goes, or it doubles (#214).
        out = MARK_AFTER_PLACEHOLDER.replace(out) {
            if (snippetEndsInMark[Words.placeholderIndex(it.value)]) it.value.substring(0, 2) else it.value
        }
        // A trigger said on its own replaces the whole utterance, Whisper's punctuation included.
        val bare = out.filter { it.isLetterOrDigit() || Words.isPlaceholder(it) }
        return if (bare.length == 1 && Words.isPlaceholder(bare[0])) Words.PLACEHOLDER.find(out)!!.value else out
    }

    private fun restore(text: String): String {
        if (config.snippets.isEmpty()) return text
        return Words.PLACEHOLDER.replace(text) { config.snippets[Words.placeholderIndex(it.value)].text }
    }

    /** Appends dictated [raw] text to [buf] with a joining space and sentence capitalisation. */
    private fun join(buf: String, raw: String): String {
        var text = raw.trim()
        if (!text.any { it.isWordy() }) return buf
        var b = buf
        // capitalizeFirst stops at a placeholder, so a snippet at a sentence start keeps its case.
        // Chinese and Japanese have no capitals: in their text a Latin word keeps its own case ("npm。", "iPhone").
        if (config.capitalizeSentences && !Words.hasCjk(text) && atSentenceStart(b)) {
            text = Words.capitalizeFirst(text, caseLocale)
        }
        text = restore(text)
        if (text.isEmpty()) return buf // a snippet with empty text
        if (text[0] in CLOSING) b = b.trimEndHorizontal()
        return b + (if (spaceBetween(b, text)) " " else "") + text
    }

    private fun Char.isWordy() = !isWhitespace() && this !in ".,;:!?…-"

    private companion object {
        val CONTROL = Regex("[\\p{Cc}&&[^\\s]]")
        // Parakeet ja writes this for a character outside its vocabulary: 「骨<unk>う品」.
        const val UNK = "<unk>"

        // Between two letters (the first may end in a combining mark) outside Chinese and Japanese,
        // Parakeet Ultra's <unk> was a quote or dash that took the space with it
        // ("означає<unk>цивільний<unk>," for «цивільний», #105).
        val UNK_BETWEEN_LETTERS = Regex("(?<=[\\p{L}\\p{M}&&[^${Words.CJK}]])<unk>(?=[\\p{L}&&[^${Words.CJK}]])")
        // Parakeet ja sometimes splits a sentence with one: 「静かに まを開けた」.
        val SPACE_IN_CJK = Regex("(?<=[${Words.CJK}]) (?=[${Words.CJK}])")
        // In any language: a full-width mark carries its own spacing, so a space after one before a
        // Chinese or Japanese character goes, as between two utterances ([join]). X-ASR writes 「你好， 世界」 (#206, #234).
        val SPACE_AFTER_FULL_WIDTH_MARK = Regex("(?<=[，、。！？；：]) +(?=[${Words.CJK}])")
        // A kana or kanji: text with one is Japanese (or Chinese, which shares the kanji).
        val KANJI_OR_KANA = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]")
        // A run of ASCII letters and digits with no capital, starting with a letter.
        val LOWER_LATIN_RUN = Regex("(?<![A-Za-z0-9])[a-z][a-z0-9]*(?![A-Za-z0-9])")
        const val ACRONYM_MAX_LETTERS = 4
        val SPACE_BEFORE_PUNCT = Regex(" +(?=[,.!?;:…]+(?:\\s|$))") // not before ".NET"
        // French typography puts a space before ! ? ; : ("Et après ?"), so only , . … lose theirs.
        val SPACE_BEFORE_PUNCT_FR = Regex(" +(?=[,.…]+(?:\\s|$))")
        val COMMA_BEFORE_STOP = Regex("[,;:]+\\s*(?=[.!?]++(?![\\p{L}\\p{N}]))") // not before ".NET", ".env"
        // A removed filler's own full stop after a sentence: "I went there. Um. And" (#299). Not a spaced
        // ellipsis (". . .") nor another mark ("the U.S. , and").
        val STRAY_STOP = Regex("(?<=[^\\s][.!?])(?:\\s+\\.)+(?=\\s|$)")
        val LEADING_JUNK = Regex("^(?:[\\s,;:!?]|\\.(?![\\p{L}\\p{N}]))+") // keeps ".NET"
        val SENTENCE_END = Regex("(?<!\\.\\.)[.!?。！？][\"'”’)\\]]*$")
        val LAST_BOUNDARY = Regex("[.!?][\"'”’)\\]]*(?=\\s)|\\n")
        val SPOKEN_PUNCT_REPLACES = charArrayOf('.', ',', '!', '?', ';', ':')
        // Two or more single letters, each with its dot, at the end: "a.m.", "U.S.", "e.g." (#99).
        val LETTER_ABBREVIATION = Regex("(?<![\\p{L}\\p{N}.])(?:\\p{L}\\.){2,}$")
        const val FINAL_CLOSERS = ".!?…\"'”’)]"
        // #249: each script's sentence-final full stop: Latin and others, CJK, Devanagari and other
        // Indic danda, Myanmar, Ethiopic, Urdu (Arabic full stop).
        // Khmer, Armenian and the full-width stop too.
        const val TRAILING_STOPS = ".。।။።۔។։．"
        val TRAILING_STOP = Regex("[$TRAILING_STOPS][\"'”’»)\\]}」』）]*\\z")
        // A common abbreviation's dot at the end, which is the word's, not a stop ("and so on etc.").
        // "No." and "Co." are left out: in a chat, "No." is the word, and its stop goes.
        val ABBREVIATION_END = Regex(
            "(?<![\\p{L}\\p{N}])(?:etc|et al|vs|approx|usw|bzw)\\.\\z",
            RegexOption.IGNORE_CASE,
        )
        // Titles and company words, by case: "Dr." and "Inc." keep their dot, "20 ms." and "She has MS." don't.
        val TITLE_END = Regex("(?<![\\p{L}\\p{N}])(?:Mr|Mrs|Ms|Dr|St|Jr|Sr|Inc|Ltd|Corp|Ph\\.D)\\.\\z")
        const val SNIPPET_MARKS = ".!?。！？"
        // A placeholder, then one . ! ? (French: after a space), not the start of an ellipsis.
        val MARK_AFTER_PLACEHOLDER = Regex("${Words.PLACEHOLDER.pattern} ?[$SNIPPET_MARKS](?![.…])")

        /**
         * The recognisers whose special tokens can leak: Qwen3's chat template (#57) and Canary's
         * prompt tokens (`<|startofcontext|>`, `<|el|>`), which sherpa-onnx writes out like any
         * other token (#105; Canary 1B v2 did in 70 of #109's clips before sherpa patch 0009).
         */
        val SPECIAL_TOKEN_RECOGNIZERS = setOf(Recognizer.QWEN3, Recognizer.CANARY, Recognizer.ANY)

        /** A chat-template token such as `<|endoftext|>` or `<|im_end|>`. */
        val SPECIAL_TOKEN = Regex("<\\|[^|<>\\s]{1,40}\\|>")
        val END_TOKEN = Regex("<\\|(?:endoftext|im_end)\\|>")

        /**
         * Qwen3-ASR sometimes leaks its chat template's tokens into the text and goes on after
         * its end token (#57: "system<|endoftext|>#", "<|endoftext|>#system"): everything from
         * an end token on goes, and any other `<|…|>` token (Canary's too).
         */
        fun stripSpecialTokens(s: String): String {
            if (!s.contains("<|")) return s
            val kept = END_TOKEN.find(s)?.let { s.substring(0, it.range.first) } ?: s
            return SPECIAL_TOKEN.replace(kept, " ").replace(Words.WHITESPACE, " ").trim()
        }

        /**
         * NFC, strip control characters, the placeholder sentinel and `<unk>` (a space between two
         * letters, [UNK_BETWEEN_LETTERS]), collapse whitespace.
         */
        fun normalize(s: String): String {
            val nfc = Normalizer.normalize(s, Normalizer.Form.NFC)
            val known = if (UNK in nfc) UNK_BETWEEN_LETTERS.replace(nfc, " ").replace(UNK, "") else nfc
            return CONTROL.replace(known, "").replace(Words.SENTINEL.toString(), "")
                .replace(Words.WHITESPACE, " ").trim()
        }

        /**
         * Parakeet ja ([TextProcConfig.lowerCaseLatin]): its vocabulary has only lower-case
         * Latin letters, so it writes acronyms as "fbi", "f1", "m16". A run of ASCII letters and
         * digits with at most [ACRONYM_MAX_LETTERS] letters, starting with a letter and with no
         * capital, becomes upper case. Longer words ("safari"), mixed case ("iPhone") and runs
         * starting with a digit ("11n") stay. Engines that write case (Whisper, Qwen3) never
         * get it, so their "web" or romaji "desu" stay too.
         */
        fun capitalizeAcronyms(s: String): String = LOWER_LATIN_RUN.replace(s) { m ->
            if (m.value.count { it.isLetter() } <= ACRONYM_MAX_LETTERS) m.value.uppercase() else m.value
        }

        /**
         * Japanese: a Final that ends in a letter or digit gets 「。」. The Japanese models end
         * only some utterances with a mark, and a Final is one VAD segment ended by a pause,
         * so mostly a sentence (#60: Parakeet ja punctuation F1 26 → 56 on FLEURS-ja).
         * Nothing is added after any mark or bracket, after a snippet (its placeholder is
         * not a letter), or to empty text. Parakeet ja's vocabulary has no 「？」, so a question
         * gets 「。」 too, which is fine in formal Japanese.
         */
        fun endSentence(s: String): String =
            if (s.isNotEmpty() && Character.isLetterOrDigit(s.codePointBefore(s.length))) "$s。" else s

        /** Repairs the punctuation and spacing that filler and dictionary edits leave behind. */
        fun tidy(s: String, french: Boolean): String {
            var t = s.replace(Words.WHITESPACE, " ")
            t = STRAY_STOP.replace(t, "") // before the next rule, which takes the space it looks for
            t = (if (french) SPACE_BEFORE_PUNCT_FR else SPACE_BEFORE_PUNCT).replace(t, "")
            t = COMMA_BEFORE_STOP.replace(t, "")
            t = SPACE_AFTER_FULL_WIDTH_MARK.replace(t, "")
            return LEADING_JUNK.replace(t, "").trim()
        }

        /**
         * The command a snippet's saved text stands for when it is only line breaks (#99):
         * one is [Token.NewLine], more [Token.NewParagraph]. Null for any other text.
         */
        val Snippet.lineBreak: Token?
            get() {
                if (text.any { !it.isWhitespace() }) return null
                return when (text.count { it == '\n' }) {
                    0 -> null
                    1 -> Token.NewLine
                    else -> Token.NewParagraph
                }
            }

        /**
         * [buf] without trailing spaces, and without the full stop the recogniser put right
         * before a line break (#99): "Hello. New line. World." gives "Hello⏎World.", as
         * Apple's dictation does. The engine writes it because the speaker paused before the
         * command, not because they asked for it. Only a period this utterance wrote (at or
         * after [fresh]): one already in the field may be the user's own. Kept: a period said
         * aloud or ending a snippet's text ([ownMark]: "period new line", "Best regards."), an
         * ellipsis, an abbreviation of single letters ("a.m.", "U.S."), and ? and !.
         */
        fun dropEnginePeriod(buf: String, fresh: Int, ownMark: Int): String {
            val b = buf.trimEndHorizontal()
            val i = b.length - 1
            if (i < fresh || i == ownMark || b[i] != '.' || b.endsWith("..") || LETTER_ABBREVIATION.containsMatchIn(b)) {
                return b
            }
            return b.substring(0, i).trimEndHorizontal()
        }

        /**
         * Where [buf] ends in a full stop that [TextProcConfig.removeTrailingPeriod] takes off
         * (#249), or null: the last character, or the last before closing quotes and brackets
         * ('"Hello."' loses its stop, the quote stays). The stop is each script's own
         * ([TRAILING_STOPS]: . 。 । ။ ። ۔ ។ ։ ．). Only one this utterance wrote (at or after
         * [fresh]: one already in the text may be the user's, typed or a "period" said earlier),
         * the held stop it put back ([restored]), or the one the cleanup put back before that
         * ([earlier], [HeldStop.restoredFromEnd]: "Hello." + "Goodbye." + "Scratch that." gives
         * "Hello"); not one the user asked for ([ownMark]: a spoken "period", a snippet's text).
         * Kept, as in [dropEnginePeriod]: an ellipsis ("...", 「。。。」) and an abbreviation, of
         * single letters ("U.S.", "a.m.") or a common one ("etc.", [ABBREVIATION_END]; titles by
         * case, [TITLE_END]: "Dr." but not "20 ms."). A decimal point or a URL's dots never end
         * the text.
         */
        fun trailingStop(buf: String, fresh: Int, ownMark: Int, earlier: Int = -1, restored: Int = -1): Int? {
            val m = TRAILING_STOP.find(buf) ?: return null
            val i = m.range.first
            if ((i < fresh && i != earlier && i != restored) || ownMark >= i) return null
            val core = buf.substring(0, i + 1)
            if (core.endsWith("..") || core.endsWith("。。") || LETTER_ABBREVIATION.containsMatchIn(core) ||
                ABBREVIATION_END.containsMatchIn(core) || TITLE_END.containsMatchIn(core)
            ) {
                return null
            }
            return i
        }

        /** [raw] ends with a snippet placeholder (spaces aside): the text it joins ends with the snippet's. */
        fun endsWithPlaceholder(raw: String): Boolean {
            val t = raw.trimEnd()
            return t.length >= 2 && Words.isPlaceholder(t[t.length - 2])
        }

        fun String.trimEndHorizontal() = trimEnd { it == ' ' || it == '\t' || it == '\u00A0' }

        /** True at the start of the text, after a line break, or after . ! ? (not an ellipsis). */
        fun atSentenceStart(buf: String): Boolean {
            val b = buf.trimEndHorizontal()
            return b.isEmpty() || b.endsWith('\n') || SENTENCE_END.containsMatchIn(b)
        }

        /**
         * "Scratch that": if the text ends with line breaks, remove them. Otherwise remove
         * the last sentence: everything after the last . ! ? that is followed by whitespace,
         * or after the last line break. With no such boundary everything goes. Nothing before
         * [floor] ever goes (#164): the dictated text starts there.
         */
        fun scratch(buf: String, floor: Int): String {
            val kept = withoutLastSentence(buf)
            return if (kept.length >= floor) kept else buf.substring(0, floor)
        }

        /** [scratch] with no floor: always a prefix of [buf]. */
        private fun withoutLastSentence(buf: String): String {
            val b = buf.trimEndHorizontal()
            if (b.endsWith('\n')) return b.trimEnd()
            val core = b.trimEnd { it in FINAL_CLOSERS }
            val cut = LAST_BOUNDARY.findAll(core).lastOrNull() ?: return ""
            return core.substring(0, cut.range.last + 1).trimEndHorizontal()
        }

        /** Replacement text capitalisation, by [locale]'s rules ([Words.caseLocale]); see [Replacement]. */
        fun adaptCase(matched: String, to: String, locale: Locale): String {
            if (to.any { it.isUpperCase() }) return to
            val letters = matched.filter { it.isLetter() }
            if (letters.length >= 2 && letters.all { it.isUpperCase() }) return to.uppercase(locale)
            if (matched.firstOrNull { it.isLetter() }?.isUpperCase() == true) return Words.capitalizeFirst(to, locale)
            return to
        }
    }
}
