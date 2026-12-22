package app.marmalade.stt.textproc

import java.util.Locale

/**
 * Recogniser hallucinations: Whisper's silence phrases and sound tags, and
 * decoder loops. Public so an engine can test a result without running the
 * whole pipeline.
 */
object Phantoms {
    /** Whisper's non-speech tags: `[BLANK_AUDIO]`, `[Music]`, music notes. */
    private val NON_SPEECH = Regex("\\[[\\p{L}\\p{M}_ '’-]{1,40}]|[♪♫]+")

    /** A bracketed group such as `(laughs)` or `(after five)`; [stripNonSpeech] decides which are tags. */
    private val PAREN_TAG = Regex("\\(([\\p{L}\\p{M}_ '’-]{1,40})\\)")

    /** Whisper's other caption style, `*Klopfen*` or `* Musik *` (#57): removed only when it names a sound. */
    private val STAR_TAG = Regex("\\*\\s*([\\p{L}\\p{M}_ '’-]{1,40}?)\\s*\\*")

    /** Lone opening brackets, like the "( ( ( (" Whisper writes for mains hum. */
    private val STRAY_BRACKETS = Regex("(?<!\\S)[(\\[]+(?:\\s+[(\\[]+)*(?!\\S)")
    /** Sentence ends: ". ! ?" before a space, or a Chinese or Japanese full stop or mark anywhere. */
    private val SENTENCE_SPLIT = Regex("(?<=[.!?])\\s+|(?<=[。！？])")
    private val NOT_WORDY = Regex("[^\\p{L}\\p{M}\\p{N}' ]")
    private val DIGITS = Regex("\\p{N}+")

    /** Sound words from Whisper's and Qwen3's noise captions. A tag needs at least one. */
    private val NOISE_WORDS = setOf(
        "applause", "applauding", "clapping", "laugh", "laughs", "laughing", "laughter", "chuckles", "chuckling",
        "giggles", "giggling", "cough", "coughs", "coughing", "sigh", "sighs", "sighing", "sneezes", "sneezing",
        "sniffs", "sniffing", "sniffles", "breathing", "breathes", "gasps", "gasping", "groans", "groaning",
        "clears", "throat", "music", "singing", "sings", "humming", "hums", "whistling", "whistles",
        "buzzing", "buzzes", "buzzer", "beep", "beeps", "beeping", "ringing", "rings", "click", "clicks", "clicking",
        "tapping", "taps", "typing", "knocking", "knocks", "banging", "bangs", "thud", "thumping", "rustling",
        "rattling", "static", "noise", "noises", "silence", "inaudible", "indistinct", "unintelligible", "crosstalk",
        "mumbling", "mumbles", "murmuring", "chattering", "chatter", "footsteps", "howling", "blowing", "rushing",
        "splashing", "dripping", "thunder", "revving", "roaring", "rumbling", "whirring", "whooshing", "hissing",
        "crackling", "sizzling", "barking", "barks", "meowing", "chirping", "crying", "cries", "sobbing",
        "screaming", "screams", "shouting", "cheering", "cheers", "honking", "siren", "sirens", "alarm",
        "vibrating", "creaking", "creaks", "slams", "blank_audio",
        // #57: Whisper turbo's captions in other languages ("* Musik *", "*Klopfen*", "*Gelach*", "*cris*", "*groan*").
        "musik", "klopfen", "applaus", "gelach", "cris", "groan",
    )

    /** Words that may sit next to a sound word in a tag: "(dog barking)", "(soft music playing)". */
    private val NOISE_CONTEXT = setOf(
        "a", "an", "the", "and", "of", "in", "on", "with", "background", "distant", "soft", "softly", "loud",
        "loudly", "faint", "gentle", "upbeat", "dramatic", "man", "woman", "men", "women", "people", "person",
        "child", "baby", "crowd", "audience", "dog", "dogs", "bird", "birds", "wind", "water", "rain", "engine",
        "car", "cars", "traffic", "door", "phone", "keyboard", "bell", "bells", "playing", "plays", "continues",
        "fades", "sound", "sounds", "effect", "effects", "speaking", "talking", "foreign", "language", "audio",
    )

    /**
     * True for a noise caption like "buzzing", "wind howling" or "MUSIC": all capitals (with
     * [caps]), or at most four words that are all sound or context words with at least one
     * sound word. A real parenthetical like "after five" or "the music was loud" is not a tag.
     */
    private fun isNoiseTag(inner: String, caps: Boolean = true): Boolean {
        val letters = inner.filter { it.isLetter() }
        if (caps && letters.length >= 2 && letters.all { it.isUpperCase() }) return true
        val words = inner.lowercase(Locale.ROOT).split(Words.WHITESPACE).filter { it.isNotEmpty() }
        return words.size in 1..4 && words.any { it in NOISE_WORDS } && words.all { it in NOISE_WORDS || it in NOISE_CONTEXT }
    }

    /**
     * Removes non-speech tags. Square-bracket tags, music notes, lone opening brackets and
     * noise captions in round brackets or asterisks ("(buzzing)", "(MUSIC)", "*coughs*",
     * "* Musik *") go wherever they are. Any other round-bracket group only goes when the
     * utterance is nothing but such groups. Any other asterisk group stays, even alone: a
     * user may really write "*important*" (#57's review).
     */
    fun stripNonSpeech(text: String): String {
        val keepSpeech: (MatchResult) -> CharSequence = { if (isNoiseTag(it.groupValues[1])) " " else it.value }
        var t = NON_SPEECH.replace(text, " ")
        t = STAR_TAG.replace(PAREN_TAG.replace(t, keepSpeech)) { if (isNoiseTag(it.groupValues[1], caps = false)) " " else it.value }
        t = STRAY_BRACKETS.replace(t, " ").replace(Words.WHITESPACE, " ").trim()
        return if (PAREN_TAG.replace(t, "").isBlank()) "" else t
    }

    /** A block repeated this many times in a row is a decoder loop, not speech. Real speech peaks at 3–4 ("no no no"). */
    const val LOOP_MIN_REPEATS = 6

    /** The longest block a loop may cycle through: "S E S E S E …" has 2. */
    private const val LOOP_MAX_PERIOD = 3

    /**
     * Digits repeat for real ("five five five five five five zero one four two" is a phone number), in every
     * language (#311: "cinco cinco cinco"). One set, as nothing here knows the language. Left out: "one" and "two"
     * where the word is as often a filler or a small word a decoder loops on ("um", "un", "en", "to", "du"; Hindi
     * "दो", and Vietnamese "hai", which is Hindi's "is": both loop in the benchmarks' Finals), and Chinese,
     * Japanese and Thai, which put no spaces between digits.
     */
    private val DIGIT_WORDS = setOf(
        // English.
        "zero", "oh", "o", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        // Spanish, Portuguese, Italian, French, Romanian.
        "cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "dois", "três",
        "quatro", "sete", "oito", "nove", "meia", "due", "tre", "quattro", "cinque", "sei", "sette", "otto",
        "zéro", "deux", "trois", "quatre", "cinq", "sept", "huit", "neuf", "unu", "doi", "trei", "patru", "cinci",
        "șase", "şase", "șapte", "şapte", "opt", "nouă",
        // German, Dutch, Swedish, Danish, Norwegian.
        "null", "eins", "zwei", "zwo", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "nul", "één",
        "twee", "drie", "vijf", "zes", "zeven", "negen", "noll", "ett", "två", "fyra", "fem", "sex", "sju", "åtta",
        "nio", "fire", "seks", "syv", "otte", "åtte", "ni",
        // Polish, Czech, Slovak, Slovenian, Croatian.
        "jeden", "dwa", "trzy", "cztery", "pięć", "sześć", "siedem", "osiem", "dziewięć", "nula", "jedna", "dva",
        "tři", "čtyři", "pět", "šest", "sedm", "osm", "devět", "tri", "štyri", "päť", "šesť", "sedem", "osem",
        "deväť", "ena", "štiri", "pet", "devet", "jedan", "četiri", "sedam", "osam",
        // Hungarian, Finnish, Estonian, Latvian, Lithuanian.
        "nulla", "egy", "kettő", "két", "három", "négy", "öt", "hat", "hét", "nyolc", "kilenc", "nolla", "yksi",
        "kaksi", "kolme", "neljä", "viisi", "kuusi", "seitsemän", "kahdeksan", "yhdeksän", "üks", "kaks", "kolm",
        "neli", "viis", "kuus", "seitse", "kaheksa", "üheksa", "nulle", "viens", "divi", "trīs", "četri", "pieci",
        "seši", "septiņi", "astoņi", "deviņi", "nulis", "vienas", "trys", "keturi", "penki", "šeši", "septyni",
        "aštuoni", "devyni",
        // Russian, Ukrainian, Bulgarian, Serbian, Macedonian.
        "ноль", "нуль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять", "чотири",
        "шість", "сім", "вісім", "нула", "едно", "две", "четири", "пет", "шест", "седем", "осем", "девет", "један",
        "седам", "осам", "еден", "седум", "осум",
        // Greek.
        "μηδέν", "ένα", "δύο", "δυο", "τρία", "τέσσερα", "πέντε", "έξι", "επτά", "εφτά", "οκτώ", "οχτώ", "εννέα",
        "εννιά",
        // Turkish, Indonesian, Malay, Vietnamese.
        "sıfır", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz", "nol", "kosong", "satu",
        "dua", "tiga", "empat", "lima", "enam", "tujuh", "delapan", "sembilan", "sifar", "lapan", "không", "một",
        "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín",
        // Arabic, Hebrew.
        "صفر", "واحد", "اثنان", "اثنين", "ثلاثة", "أربعة", "اربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة", "אפס",
        "אחת", "שתיים", "שלוש", "ארבע", "חמש", "שש", "שבע", "שמונה", "תשע",
        // Hindi, Korean.
        "शून्य", "एक", "तीन", "चार", "पांच", "पाँच", "छह", "छः", "सात", "आठ", "नौ", "영", "공", "일", "이", "삼",
        "사", "오", "육", "칠", "팔", "구",
    )

    /**
     * Cuts decoder loops: a word, letter or block of up to [LOOP_MAX_PERIOD] of them repeated
     * [LOOP_MIN_REPEATS] or more times in a row ("E E E E …", "the the the …", "S E S E S E …"),
     * compared without case and punctuation. Canary falls into these about once in 200
     * utterances and then repeats until its token cap; Whisper and Nemotron do it more rarely
     * (#14, #15, #18).
     *
     * A loop that runs to the end of the utterance is the decoder never finding its way out, so
     * it is cut from its first word: "E E E … E" becomes "". The end counts even when the cap
     * cut the last repeat short ("Uh, Uh, U"). A loop followed by more words is a stutter the
     * decoder recovered from, so one copy stays: "No the the … the scrolling" becomes
     * "No the scrolling". Single letters are never kept: "T T T … T Looks" becomes "Looks". A
     * Hangul syllable, a Han character or a Devanagari letter is a word, not a single letter (#299).
     * Digits and digit words are never a loop.
     *
     * Loops with no spaces in them are cut first, inside each space-separated word (in
     * Chinese, Japanese or Thai that can be the whole utterance): see [cutLoopsInWord].
     * Words left empty by that cut go; when that is the last word, a comma, semicolon or
     * colon before it goes too, as for a loop of words ("Hello, ออออ…" leaves "Hello").
     */
    fun cutLoops(text: String): String {
        val words = text.split(' ')
        val cut = words.map(::cutLoopsInWord)
        if (cut == words) return cutWordLoops(text)
        val kept = cut.filterIndexed { i, w -> w.isNotEmpty() || words[i].isEmpty() }.toMutableList()
        val lastWord = words.indexOfLast { it.isNotEmpty() }
        val lastKept = kept.indexOfLast { it.isNotEmpty() }
        if (cut[lastWord].isEmpty() && lastKept >= 0) kept[lastKept] = kept[lastKept].trimEnd(*CLAUSE_MARKS)
        return cutWordLoops(kept.joinToString(" "))
    }

    /** Marks that join a clause to what follows; one left at the end of the text goes. */
    private val CLAUSE_MARKS = charArrayOf(',', ';', ':', '，', '；', '：', '、')

    /**
     * How words are compared: [word]'s letters, combining marks and digits, lower case. The marks
     * count: Hindi का, की and के differ only in their vowel signs (#299).
     */
    fun wordKey(word: String): String = word.filter(::isWordChar).lowercase(Locale.ROOT)

    /**
     * A letter, digit or combining mark (an Indic vowel sign or virama, a Thai tone mark): part of a
     * word. Not a variation selector, the mark after an emoji.
     */
    fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || (c.isMark() && c !in '\uFE00'..'\uFE0F')

    /** The scripts where a letter on its own is seldom a word. In the others (Hangul, Han, Devanagari) it is a syllable. */
    private val ALPHABETS = setOf(
        Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC,
        Character.UnicodeScript.ARMENIAN, Character.UnicodeScript.GEORGIAN, Character.UnicodeScript.HEBREW,
        Character.UnicodeScript.ARABIC, Character.UnicodeScript.THAI, Character.UnicodeScript.LAO,
    )

    /** A [wordKey] that is one letter of an alphabet: repeated, it is noise ("E E E"), not a word like 네 or जी. */
    private fun isStrayLetter(key: String): Boolean =
        key.length == 1 && Character.UnicodeScript.of(key[0].code) in ALPHABETS

    /** [cutLoops] for loops of whole words. */
    private fun cutWordLoops(text: String): String {
        val words = text.split(' ')
        if (words.size < LOOP_MIN_REPEATS) return text
        val keys = words.map(::wordKey)
        val loopable = keys.map { it.isNotEmpty() && it !in DIGIT_WORDS && !it.all(Char::isDigit) }
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            // The period whose repeats cover the most words from i.
            var period = 0
            var end = i
            for (p in 1..LOOP_MAX_PERIOD) {
                if (i + p > words.size || (i until i + p).any { !loopable[it] }) break
                var j = i + p
                while (j + p <= words.size && (0 until p).all { keys[j + it] == keys[i + it] }) j += p
                if ((j - i) / p >= LOOP_MIN_REPEATS && j > end) {
                    period = p
                    end = j
                }
            }
            if (period == 0) {
                out += words[i++]
                continue
            }
            val block = keys.subList(i, i + period)
            val rest = keys.subList(end, keys.size).filter { it.isNotEmpty() }
            val cutShort = rest.size <= period && rest.indices.all { k ->
                if (k == rest.lastIndex) block[k].startsWith(rest[k]) else block[k] == rest[k]
            }
            if (cutShort) {
                // Runs to the end: the decoder never recovered. "Um, Uh, Uh, …" leaves "Um".
                if (out.isNotEmpty()) out[out.lastIndex] = out.last().trimEnd(',', ';', ':')
                break
            }
            if (!block.all(::isStrayLetter)) out.addAll(words.subList(i, i + period))
            i = end
        }
        return if (out.size == words.size) text else out.joinToString(" ")
    }

    /**
     * One letter repeated this many times in a row inside a word is a decoder loop. Loops run
     * on to the token cap, so they are long: Nemotron's "อ" runs inside Chinese are 15 to 200+,
     * Whisper's "xxxx…" tail 46. Real runs are short: laughter ("哈哈哈哈", "ㅋㅋㅋㅋ", "www")
     * and drawn-out words ("Hmmmm", "Sooooo") stay well under ten.
     */
    const val LETTER_LOOP_MIN_RUN = 10

    /**
     * A unit of 2 to 10 letters repeated [LOOP_MIN_REPEATS] or more times with nothing or one
     * joining mark between the copies; the last copy needs no joiner after it.
     */
    private val UNIT_LOOP = Regex("""((?:\p{L}\p{M}*){2,10}?)([.,/\-，、]?)(?:\1\2){${LOOP_MIN_REPEATS - 2},}\1""")

    /** "xxxx": one letter repeated, which [UNIT_LOOP] leaves to [LETTER_RUN]. */
    private val ONE_LETTER_REPEATED = Regex("""(\p{L}\p{M}*)\1+""")

    /** A letter with its combining marks, [LETTER_LOOP_MIN_RUN] or more times. Not modifier letters (Lm). */
    private val LETTER_RUN = Regex("""([\p{Lu}\p{Ll}\p{Lt}\p{Lo}]\p{M}*)\1{${LETTER_LOOP_MIN_RUN - 1},}""")

    /**
     * Cuts the loops [cutWordLoops] can't see because they have no spaces in them, inside one
     * space-separated [word] (in Chinese, Japanese or Thai that can be the whole utterance).
     * Only letters loop: digits ("1000000", "1.1.1.1") and punctuation ("...", "!!!") never do.
     *
     * - A unit of 2 to 10 letters repeated [LOOP_MIN_REPEATS] or more times back to back, with
     *   or without one joining mark (`. , - /` or `，、`) between the copies, keeps one copy:
     *   "xlsx.xlsx.xlsx.xlsx.xlsx.xlsx" becomes "xlsx". The copy stays even when the loop
     *   runs to the end of the utterance, unlike a loop of words: the first copy is glued to
     *   the word the speaker said ("It's an xlsx.xlsx.…"), so it is that word, not noise. Up to
     *   the word's last letter, what follows the loop goes too when it is made only of the
     *   unit's letters and joiner: that is the decoder stumbling out of the loop
     *   ("….xxlsx.xx.xxx.xxxx", or a copy cut short by the token cap), as [cutWordLoops] treats
     *   an unfinished copy. Punctuation after the last letter stays. "haha", "lalala",
     *   "bye-bye" and "Baden-Baden" have too few copies, and "a.b.c.d" too short a unit.
     * - A run of [LETTER_LOOP_MIN_RUN] or more of one letter (with its combining marks) goes
     *   whole: "港神อออ…อ出道" becomes "港神出道". A stray repeated letter is noise, so no copy
     *   stays, as single letters don't in [cutWordLoops]. The exception is a run that
     *   continues a word in the same script, which is a drawn-out sound: "Nooooooooooo"
     *   becomes "No", "すごいいいいいいいいいい" "すごい" (kana count as the script of kanji).
     *   Modifier letters such as the Japanese long-vowel mark "ー" never count: repeating
     *   them is how a long sound is written.
     *
     * The unit cut runs first, so the "xxxx…" that ends Whisper's "xlsx" loop goes with the
     * loop instead of leaving its "." behind.
     */
    private fun cutLoopsInWord(word: String): String = cutLetterRuns(cutUnitLoops(word))

    private fun cutUnitLoops(word: String): String {
        if (word.length < 2 * LOOP_MIN_REPEATS) return word
        val lastLetter = word.indexOfLast { it.isLetter() || it.isMark() } + 1
        val out = StringBuilder()
        var from = 0 // word[from until …] is not in out yet
        var search = 0
        while (true) {
            val m = UNIT_LOOP.find(word, search) ?: break
            val unit = m.groupValues[1]
            if (ONE_LETTER_REPEATED.matches(unit)) {
                search = m.range.first + 1
                continue
            }
            val joiner = m.groupValues[2]
            out.append(word, from, m.range.first).append(unit)
            var end = m.range.last + 1
            if (end < lastLetter && (end until lastLetter).all { word[it] in unit || word[it] in joiner }) end = lastLetter
            from = end
            search = end
        }
        return if (from == 0) word else out.append(word, from, word.length).toString()
    }

    private fun cutLetterRuns(word: String): String {
        if (word.length < LETTER_LOOP_MIN_RUN) return word
        return LETTER_RUN.replace(word) { m ->
            var i = m.range.first
            while (i > 0 && word[i - 1].isMark()) i--
            val before = if (i > 0) word.codePointBefore(i) else -1
            val drawnOut = before != -1 && Character.isLetter(before) && script(before) == script(m.value.codePointAt(0))
            if (drawnOut) m.groupValues[1] else ""
        }
    }

    private fun Char.isMark() = category.code[0] == 'M'

    /** The Unicode script, with kana counted as Han: Japanese mixes them within a word. */
    private fun script(codePoint: Int): Character.UnicodeScript = when (val s = Character.UnicodeScript.of(codePoint)) {
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> Character.UnicodeScript.HAN
        else -> s
    }

    /** A block repeated this many times at the end of a partial is cut by [cutTailRepeats]. */
    const val TAIL_REPEATS = 3

    /**
     * Cuts a repeat at the end of a live partial: a word or block of up to [LOOP_MAX_PERIOD]
     * words repeated [TAIL_REPEATS] or more times in a row at the very end ("a test test test")
     * keeps one copy ("a test"), compared without case and punctuation, until the end is no
     * longer a repeat. An unfinished copy after the repeats ("test test test te", "the shop
     * the shop the shop the sh") goes with them, and so does a comma after the copy kept ("a
     * test, test, test," leaves "a test"). A block of single letters ("E E E") leaves nothing,
     * as in [cutLoops], except "a" and "I" ("네 네 네" keeps one copy); digits and digit words ([DIGIT_WORDS]) are never cut. Punctuation-only
     * tokens after the repeats go with them.
     *
     * For live partials only (#28, the engine's PartialStabilizer): a partial's audio ends
     * wherever the speaker is, often mid-word, and small Whisper models then repeat the last
     * word until their token cap. Real "no no no" loses two words here, but the Final replaces
     * the partial, and Finals keep [cutLoops]'s [LOOP_MIN_REPEATS].
     */
    fun cutTailRepeats(text: String): String {
        var words = text.split(' ').filter { it.isNotEmpty() }
        var cutAny = false
        while (true) {
            val keys = words.map(::wordKey)
            // Punctuation after the repeats ('and "s" and "s" and "s" and "') goes with them.
            val end = keys.indexOfLast { it.isNotEmpty() } + 1
            val cut = tailRepeat(keys.subList(0, end)) ?: break
            words = words.subList(0, cut)
            cutAny = true
        }
        if (cutAny && words.isNotEmpty()) words = words.dropLast(1) + words.last().trimEnd(',', ';', ':')
        val out = words.joinToString(" ")
        return if (out == text) text else out
    }

    /** Sentence ends for [cutRestart]: also the Devanagari danda, which Whisper writes in Hindi. */
    private val RESTART_SPLIT = Regex("(?<=[.!?।])\\s+|(?<=[。！？])")

    /**
     * An unfinished end for [cutRestart]: a letter, mark or digit, or a [CLAUSE_MARKS] one (the loop
     * guard's copy of 「文明とは、」 ends in its comma), not "؟", "…" or a quote.
     */
    private val UNFINISHED_END = Regex("[\\p{L}\\p{M}\\p{N},;:，；：、]$")

    /**
     * Cuts Whisper starting its transcript over at the end of a decode (#77): when the text
     * ends in an unfinished piece after a sentence end, and that piece is the beginning of the
     * text's first sentence, or that beginning again and again, the piece goes.
     * 「昆虫学者はこの昆虫群について…使用しています。昆虫学者は」 keeps its first sentence. Whisper turbo
     * does this after the last word: it reads the audio again from the top, and either stops
     * after a word or two or loops, and the loop guard (#104) keeps the loop's first copy.
     *
     * Only for a decode the loop guard stopped (sherpa patch 0012, `WHISPER_LOOP_STOPPED` in the
     * app): the text alone can't tell a restart from a sentence the speaker really began before a
     * pause or the decode cap ("I need milk. I" … "also need eggs"). Before that rule, on 11,197
     * turbo Finals from 96 benchmark runs it cut five pieces (that Japanese clip in three runs,
     * "…stanovnika. Apija" and one more in Croatian) and nothing else
     * (`docs/benchmarks/2026-11-whisper-tail-repeats.md`).
     *
     * Only an unfinished piece goes: one that ends in punctuation is a sentence Whisper meant,
     * so a sentence said twice ("I hate him. I hate him.") stays, and so does the whole first
     * sentence again, with or without one. The piece is compared as [phraseKey] compares phrases, by
     * whole words, or by characters (at least two) when it has Chinese, Japanese, Thai, Lao,
     * Khmer or Burmese in it. For one decode's text: joined utterances would make
     * any utterance's first words a restart of the dictation's first sentence.
     */
    fun cutRestart(text: String): String {
        val trimmed = text.trimEnd()
        if (!UNFINISHED_END.containsMatchIn(trimmed)) return text
        val pieces = trimmed.split(RESTART_SPLIT)
        if (pieces.size < 2) return text
        val first = phraseKey(pieces.first())
        val last = phraseKey(pieces.last())
        if (last.isEmpty()) return text
        val restart = if (last.codePoints().anyMatch(::writtenWithoutSpaces)) {
            val chars = last.replace(" ", "")
            val block = chars.substring(0, period(chars.length) { i, j -> chars[i] == chars[j] })
            val firstChars = first.replace(" ", "")
            block.codePointCount(0, block.length) >= 2 && firstChars.length > block.length &&
                firstChars.startsWith(block)
        } else {
            val words = last.split(' ')
            val block = words.subList(0, period(words.size) { i, j -> words[i] == words[j] })
            first.startsWith(block.joinToString(" ") + " ")
        }
        return if (restart) trimmed.dropLast(pieces.last().length).trimEnd() else text
    }

    /** The shortest p for which [n] items are whole copies of their first p ([same] compares two). */
    private fun period(n: Int, same: (Int, Int) -> Boolean): Int =
        (1..n).first { p -> n % p == 0 && (p until n).all { same(it, it - p) } }

    private fun writtenWithoutSpaces(c: Int): Boolean = when (Character.UnicodeScript.of(c)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR -> true
        else -> false
    }

    /**
     * Where [cutTailRepeats] cuts [keys], or null if their end isn't a repeat: the reading that
     * cuts the most. [keys] may end in an unfinished copy of the block, its first `rest` words
     * with the last one possibly cut short: "the shop the shop the shop the sh" is three
     * "the shop" and "the sh", not "the" and three "shop the" and "sh".
     */
    private fun tailRepeat(keys: List<String>): Int? {
        var best: Int? = null
        for (p in 1..LOOP_MAX_PERIOD) {
            for (rest in 0..p) {
                val end = keys.size - rest // where the whole copies end
                if (end < p * TAIL_REPEATS) continue
                val block = keys.subList(end - p, end)
                if (block.any { it.isEmpty() || it in DIGIT_WORDS || it.all(Char::isDigit) }) continue
                val unfinished = (0 until rest).all { k ->
                    val key = keys[end + k]
                    key.isNotEmpty() && if (k == rest - 1) block[k].startsWith(key) else block[k] == key
                }
                if (!unfinished) continue
                var start = end - p
                while (start - p >= 0 && (0 until p).all { keys[start - p + it] == block[it] }) start -= p
                if ((end - start) / p < TAIL_REPEATS) continue
                // One copy stays, unless it is single letters (a hallucination, not a word).
                val cut = if (block.all { isStrayLetter(it) && it != "a" && it != "i" }) start else start + p
                if (best == null || cut < best) best = cut
            }
        }
        return best
    }

    /**
     * One recogniser's phantom phrases (#57): what it writes for silence or noise. Every
     * phrase is written as the recogniser wrote it and compared by [phraseKey]: case,
     * punctuation and the number in it don't matter, nor how many times it is repeated
     * ([foldCopies]).
     *
     * @param distinctive phrases nobody dictates as a whole message: subtitle credits,
     *   "thanks for watching". Dropped when the audio was near-silent, in every language: the
     *   text shows its own language (Whisper on Auto may write Japanese for noise on an
     *   English phone).
     * @param ordinary words and sentences a user may really say on their own ("Gracias",
     *   "Thank you", 「我」), by language. Dropped only when the audio was silent (digital
     *   silence or the mic floor, far below soft speech) and only in their own language;
     *   the list under [EVERY_LANGUAGE] counts in all of them.
     * @param preSpeech the phrases held back when they come first in a session
     *   ([isPreSpeechPhantom]).
     */
    class PhantomList(distinctive: Set<String>, ordinary: Map<String, Set<String>>, preSpeech: Set<String>) {
        internal val distinctive: Set<String> = distinctive.mapTo(HashSet(), ::sentenceKey)
        internal val ordinary: Map<String, Set<String>> = ordinary.mapValues { (_, v) -> v.mapTo(HashSet(), ::sentenceKey) }
        internal val preSpeech: Set<String> = preSpeech.mapTo(HashSet(), ::sentenceKey)

        internal fun matches(key: String, language: String, ordinaryToo: Boolean): Boolean =
            key in distinctive || ordinaryToo &&
                (key in ordinary[language].orEmpty() || key in ordinary[EVERY_LANGUAGE].orEmpty())
    }

    /** The [PhantomList.ordinary] key for a list that counts in every language. */
    const val EVERY_LANGUAGE = "*"

    /** [WHISPER]'s distinctive phrases, which are also its pre-speech ones. */
    private val WHISPER_DISTINCTIVE = setOf(
        // English, from marmalade-stt-cli's filter and common YouTube-subtitle leftovers
        "thanks for watching", "thank you for watching", "thanks for listening", "thank you for listening",
        "please subscribe", "like and subscribe",
        "ترجمة نانسي قنقر", // ar "translation by Nancy Qunqar": 25 / 44
        "اشتركوا في القناة", // ar "subscribe to the channel": 15 / 5
        "Untertitelung des ZDF, 2020", // 6 / 0, any year
        "Gracias por ver el video.", // 24 / 34
        "¡Suscríbete al canal!", // 11 / 9
        "Sous-titrage ST' 501", // 8 / 4
        "Il nostro corso gratuito è www.mesmerism.info", // 5 / 0
        "ご視聴ありがとうございました", // ja "thank you for watching": 43 / 48; lead-ins: turbo 2 of 100 FLEURS-ja, ACFT 13 to 17 (#55)
        "다음 영상에서 만나요.", // ko "see you in the next video": 37 / 45
        "Teksting av Nicolai Winther", // nb: 46 / 50
        "Dziękuje za oglądanie.", "Dzięki za oglądanie!", // pl: 27 / 42, 8 / 1
        "Wielkie prawa zastrzeżone.", // pl: 2 / 0
        "Продолжение следует...", // ru "to be continued": 36 / 46
        "Субтитры сделал DimaTorzok", "Субтитры создавал DimaTorzok", // ru: 4 / 4, 3 / 0
        "Altyazı M.K.", // tr: 33 / 45
        "İzlediğiniz için teşekkür ederim.", // tr "thanks for watching": 17 / 5
        "Hãy subscribe cho kênh Ghiền Mì Gõ Để không bỏ lỡ những video hấp dẫn", // vi: 17 / 38
        "Hãy subscribe cho kênh La La School Để không bỏ lỡ những video hấp dẫn", // vi: 17 / 1
        "Cảm ơn các bạn đã theo dõi và hẹn gặp lại.", "Cảm ơn các bạn đã theo dõi.", // vi: 10 / 6, 6 / 5
        "字幕志愿者 李宗盛", "字幕志愿者 杨栋梁", "字幕志愿者 杨茜茜", // zh subtitle credits: 8 / 3, 2 / 0, 1 / 0
        "请不吝点赞 订阅 转发 打赏支持明镜与点点栏目", // zh: 8 / 0
    )

    /**
     * Whisper turbo (and #55's ACFT fine-tune). Measured with `tools/asr-bench/run_57.sh`
     * (`docs/benchmarks/2026-10-phantoms.md`): 27 noise clips (silence, the mic floor, room
     * tone, a breath, taps, clicks, hum; 1 to 10 s) with every language hint the app offers,
     * with and without gain: 50 clips per hint, digital silence counted once. Counts are
     * turbo / ACFT clips. A lead-in is FLEURS audio before speech that became a segment of
     * its own. Listed: what one model wrote alone on 3 or more clips with one hint (2 for
     * subtitle credits, outros and thanks). Left out: yes/no answers and fillers (はい, sí, 嗯,
     * 아, 好), ordinary sentences seen on fewer than 10 clips ("Das war's", "Zobaczcie").
     */
    val WHISPER = PhantomList(
        distinctive = WHISPER_DISTINCTIVE,
        ordinary = mapOf(
            // English everywhere: on Auto, Whisper writes English for noise whatever the phone's
            // language (every Auto clip in #57). From marmalade-stt-cli's filter.
            EVERY_LANGUAGE to setOf(
                "thank you", "thank you very much", "thank you so much", "thanks", "subscribe",
                "bye", "bye bye", "goodbye", "you", "okay", "so",
            ),
            "ar" to setOf("شكرا", "موسيقى"), // "thanks" 7 / 0, "music" 3 / 1
            "de" to setOf(
                "Vielen Dank.", // 17 / 11
                "Das war's für heute.", // 0 / 5
                "Ich bin der Fall.", "Ich bin der Karte.", "Ich bin ein.", // 2 / 5, 3 / 2, 3 / 0
                "Musik", // 6 / 10, mostly as "* Musik *"
            ),
            "es" to setOf("Gracias."), // 9 / 0
            // Turbo writes प्रवाद and प्रूप 2 to 11 times in a row, for noise louder than any level gate
            // (-22 to -40 dBFS on all 12 clips); a loop of 6 or more is cut whole anyway (#160).
            "hi" to setOf("झाल", "प्रप्राइब दो", "प्रवाद", "प्रूप"), // 32 / 50, 3 / 0, 6 / 0, 6 / 0
            "it" to setOf("Grazie a tutti.", "Grazie."), // 37 / 50, 8 / 0
            "ja" to setOf("おわり"), // "the end": lead-ins, 15 of 100 FLEURS-ja clips (4 without the AGC stand-in)
            "ko" to setOf("감사합니다."), // "thank you": 7 / 0
            "pl" to setOf("Dziękuję.", "KONIEC"), // 4 / 0, 1 / 2
            "pt" to setOf("E aí", "Obrigado."), // 44 / 50, 3 / 0
            "ru" to setOf("Спасибо."), // 2 / 0
            "zh" to setOf("我可以做的", "我", "你"), // 10 / 11, 3 / 18, 1 / 15
        ),
        // The distinctive phrases, and おわり: the FLEURS-ja lead-ins measure -30 to -36 dBFS, a
        // breath or a click before the first word, too loud for any level gate.
        preSpeech = WHISPER_DISTINCTIVE + "おわり",
    )

    /**
     * Qwen3-ASR 0.6B writes "system" for noise under every language hint (8 to 41 of 50 clips
     * per Latin-script hint, and with zh and ru) or its translation. Distinctive in any
     * language for Qwen3 alone: no other engine's text is checked against it.
     */
    val QWEN3 = PhantomList(
        distinctive = setOf(
            "the system is now running", // #14
            "system", "a system", "the system", "systeme", "systemus", // en 8, 7 clips; de/es/fr/it/nl 3 to 9
            "el sistema", "sistema", "le système", "un système", "système", "il sistema", "o sistema", // 2 to 9
            "система", "системы", "システム", "시스템", "系统", // 10, 3, 34, 24, 21
        ),
        ordinary = emptyMap(),
        // システム before speech: 14 of 100 FLEURS-ja lead-ins (13 without the AGC stand-in), -30 to
        // -54 dBFS. The others never came before speech in #57.
        preSpeech = setOf("システム", "the system is now running"),
    )

    /** Canary 180M Flash: "T S F" on 30 of 50 noise clips with the de hint, 3 with en. */
    val CANARY = PhantomList(distinctive = setOf("T S F"), ordinary = emptyMap(), preSpeech = emptySet())

    private fun listsFor(recognizer: Recognizer): List<PhantomList> = when (recognizer) {
        Recognizer.ANY -> listOf(WHISPER, QWEN3, CANARY)
        Recognizer.WHISPER -> listOf(WHISPER)
        Recognizer.QWEN3 -> listOf(QWEN3)
        Recognizer.CANARY -> listOf(CANARY)
        Recognizer.OTHER -> emptyList()
    }

    /**
     * True when [text] is nothing but [recognizer]'s phantom phrases, e.g. "Thanks for
     * watching! Bye." or 「ご視聴ありがとうございました」. A phrase inside a longer sentence doesn't
     * count. [ordinaryToo]: the ordinary tier counts too ([PhantomList.ordinary], in
     * [language], a [TextProcConfig.languageCode]); the caller passes it only for silent audio.
     */
    fun isPhantom(
        text: String,
        language: String = "",
        recognizer: Recognizer = Recognizer.ANY,
        ordinaryToo: Boolean = true,
    ): Boolean {
        val lists = listsFor(recognizer)
        val keys = sentenceKeys(text)
        return keys.isNotEmpty() && keys.all { k -> lists.any { it.matches(k, language, ordinaryToo) } }
    }

    /**
     * True when [text] is nothing but [recognizer]'s [PhantomList.preSpeech] phrases: what it
     * writes for the breath or click before the first word. The app holds such a text back
     * when it comes first in a session and drops it when speech follows (as #60 does for
     * Parakeet ja's 「うん」), at any level.
     */
    fun isPreSpeechPhantom(text: String, recognizer: Recognizer): Boolean {
        val lists = listsFor(recognizer)
        val keys = sentenceKeys(text)
        return keys.isNotEmpty() && keys.all { k -> lists.any { k in it.preSpeech } }
    }

    private fun sentenceKeys(text: String): List<String> =
        text.split(SENTENCE_SPLIT).map(::sentenceKey).filter { it.isNotEmpty() }

    private fun sentenceKey(sentence: String): String = foldCopies(phraseKey(sentence))

    /**
     * A [phraseKey] that is two or more copies of one block of words, as that block:
     * 「प्रवाद प्रवाद」 or 「प्रवाद। प्रवाद।」 is 「प्रवाद」 (#160). Whisper repeats a noise word fewer
     * times than [cutLoops] cuts. An unfinished copy after the whole ones counts too (the
     * token cap cut it: 「प्रवाद प्रवाद प्रवाद प्」). `asrbench.phantoms.fold_copies` counts the
     * same way.
     */
    private fun foldCopies(key: String): String {
        val words = key.split(' ')
        for (p in 1..words.size / 2) {
            val block = words.subList(0, p)
            var n = 1
            while ((n + 1) * p <= words.size && words.subList(n * p, (n + 1) * p) == block) n++
            if (n < 2) continue
            val tail = words.subList(n * p, words.size)
            if (tail.isEmpty() ||
                tail.size <= p && tail.dropLast(1) == block.take(tail.size - 1) && block[tail.size - 1].startsWith(tail.last())
            ) {
                return block.joinToString(" ")
            }
        }
        return key
    }

    /**
     * How a sentence is compared with the phrase lists: lower case, punctuation as spaces,
     * every run of digits as "0" (Whisper's subtitle credits carry a year), and Turkish
     * dotted and dotless i as a plain "i" ("ALTYAZI" and "İZLEDİĞİNİZ" match "altyazı" and
     * "izlediğiniz" whatever the locale).
     */
    private fun phraseKey(sentence: String): String = NOT_WORDY
        .replace(sentence.lowercase(Locale.ROOT).replace("i̇", "i").replace('ı', 'i').replace('’', '\''), " ")
        .replace(DIGITS, "0")
        .trim().replace(Words.WHITESPACE, " ")
}
