package app.marmalade.stt.textproc

import java.util.Locale

/**
 * English inverse text normalisation: spoken numbers become digits, by fixed
 * rules (ARCHITECTURE.md D7). Nemotron, Canary and Qwen3 write "twenty five
 * percent" where a dictation user wants "25%". The rules and their limits are
 * in `textproc/README.md` ("Numbers").
 *
 * Small numbers (zero to nine, first to ninth) stay words unless something
 * around them makes them a quantity: a unit, a currency, a time, a month, a
 * keyword like "page". So "one of them" and "three boxes" are left alone.
 * "A hundred" stays too, but with a further number it is one amount: "a hundred
 * and fifty" ([articleAmount]).
 * A word that is one in the user's other languages too (Polish "ten", #320) is left alone unless it
 * is clearly a number here ([clearNumber]).
 * Digits already in the text are left alone too, apart from three fix-ups
 * ([fixDigits]); running the rules twice changes nothing.
 *
 * Input is one line with single spaces ([TextPipeline] tidies it first).
 */
internal object Itn {

    /**
     * Number words that are words in other languages too, with those languages, and the words that mark a number but
     * may stand next to one of them there ("ten kilogram" is Polish "this kilogram"). From Wiktionary, checked
     * against the benchmarks' reference texts.
     */
    private val WORDS_ELSEWHERE: Map<String, Set<String>> = mapOf(
        // Polish, Czech, Slovak "this", Dutch "to the", Lithuanian "there", Spanish, Catalan "have", Galician "has",
        // Turkish "skin", Romanian "complexion".
        "ten" to setOf("pl", "cs", "sk", "nl", "lt", "es", "ca", "gl", "tr", "ro"),
        // Danish, Norwegian, Swedish "the pupil", Hungarian "lively", Spanish, Catalan "raise".
        "eleven" to setOf("da", "nb", "nn", "sv", "hu", "es", "ca"),
        "six" to setOf("fr"),
        "four" to setOf("fr"), // oven
        "one" to setOf("pl", "hr", "sr", "bs", "sl"), // they
        "forty" to setOf("pl"), // forts
        "seven" to setOf("tr", "br"), // loving, courteous
        "nine" to setOf("tr"), // grandmother
        "zero" to setOf("it", "pl", "pt", "ro", "ca", "id", "eu", "sq"),
        "minus" to setOf("pl", "cs", "sk", "da", "nb", "nn", "sv", "hr", "sr", "bs", "sl", "lt", "nl", "ro"),
        "android" to setOf("pl", "cs", "sk", "ro"),
        "ios" to setOf("pl", "cs", "sk", "ro"),
        "bus" to setOf("pl", "cs", "sk", "lt"),
        "level" to setOf("pl", "cs", "sk"),
        "euro" to setOf("pl", "cs", "sk", "it", "pt", "fr", "ro", "ca", "sq"),
        "euros" to setOf("fr", "pt", "ca"),
        "dollar" to setOf("fr"),
        "dollars" to setOf("fr"),
        "cent" to setOf("fr", "pl"),
        "cents" to setOf("fr"),
        "gram" to setOf("pl", "cs", "sk", "ro"),
        "kilogram" to setOf("pl", "cs", "sk", "ro"),
        "kilo" to setOf("pl", "cs", "sk", "ro"),
        "meter" to setOf("sk"),
        "kilometer" to setOf("sk"),
        "liter" to setOf("sk"),
        "km" to setOf("pl", "cs", "sk"),
        "kg" to setOf("pl", "cs", "sk"),
        "gb" to setOf("pl", "cs", "sk"),
        "mb" to setOf("pl", "cs", "sk"),
    )

    /** The words that are in one of [languages] too, for [apply]. */
    fun sharedWith(languages: Set<String>): Set<String> = Words.sharedWith(languages, WORDS_ELSEWHERE)

    /** [text] with its numbers as digits; those in [shared] ([sharedWith]) only where they are clearly numbers. */
    fun apply(text: String, shared: Set<String> = emptySet()): String {
        val toks = fixDigits(text).split(' ').filter { it.isNotEmpty() }.flatMap { word ->
            splitHyphens(word).split(' ').mapIndexed { k, part -> Tok(part, hyphened = k > 0) }
        }
        val out = ArrayList<String>(toks.size)
        var i = 0
        while (i < toks.size) {
            val c = convert(toks, i, shared)
            if (c == null) {
                out += toks[i].raw
                i++
            } else {
                repeat(i - c.start) { out.removeAt(out.lastIndex) }
                out += c.text
                i = c.end
            }
        }
        val joined = out.joinToString(" ")
        return if (joined.any { it.isDigit() }) Phones.apply(DATE_YEAR.replace(joined, "$1, $2")) else joined
    }

    /** A converted span: tokens [start] until [end] (exclusive) become [text]. */
    private class Span(val start: Int, val end: Int, val text: String)

    /**
     * A whitespace-separated token split into leading punctuation, word and trailing punctuation.
     * [hyphened]: it is the "five" of "twenty-five" ([splitHyphens]).
     */
    private class Tok(val raw: String, val hyphened: Boolean) {
        val pre: String
        val core: String
        val post: String
        val lower: String

        init {
            val a = raw.indexOfFirst { it.isLetterOrDigit() }
            val b = raw.indexOfLast { it.isLetterOrDigit() }
            pre = if (a < 0) raw else raw.substring(0, a)
            core = if (a < 0) "" else raw.substring(a, b + 1)
            post = if (a < 0) "" else raw.substring(b + 1)
            lower = core.lowercase(Locale.ROOT).replace('’', '\'')
        }
    }

    private enum class Kind { UNIT, TEEN, TENS, HUNDRED, SCALE }

    private class Entry(val kind: Kind, val value: Long, val ordinal: Boolean)

    /** A parsed cardinal or ordinal: tokens [start] until [end], [words] number words (not counting "and"). */
    private class Num(
        val value: Long,
        val end: Int,
        val words: Int,
        val ordinal: Boolean,
        val magnitude: Boolean, // contains "hundred" or a scale word
        val last: Kind,
        val lastWord: String,
    ) {
        val singleDigit get() = words == 1 && last == Kind.UNIT && !ordinal
        val twoDigit get() = value in 10..99 && !magnitude && !ordinal
        val hourLike get() = value in 1..12 && !magnitude && !ordinal
    }

    private val SCALE_VALUES: Map<String, Long> = mapOf(
        "thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L, "trillion" to 1_000_000_000_000L,
    )

    private val LEXICON: Map<String, Entry> = buildMap {
        fun add(words: String, kind: Kind, first: Long, step: Long, ordinal: Boolean) =
            words.split(' ').forEachIndexed { i, w -> put(w, Entry(kind, first + step * i, ordinal)) }
        add("zero one two three four five six seven eight nine", Kind.UNIT, 0, 1, false)
        add("ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen", Kind.TEEN, 10, 1, false)
        add("twenty thirty forty fifty sixty seventy eighty ninety", Kind.TENS, 20, 10, false)
        add("first second third fourth fifth sixth seventh eighth ninth", Kind.UNIT, 1, 1, true)
        add(
            "tenth eleventh twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth",
            Kind.TEEN, 10, 1, true,
        )
        add("twentieth thirtieth fortieth fiftieth sixtieth seventieth eightieth ninetieth", Kind.TENS, 20, 10, true)
        put("hundred", Entry(Kind.HUNDRED, 100, false))
        put("hundredth", Entry(Kind.HUNDRED, 100, true))
        for ((w, v) in SCALE_VALUES) {
            put(w, Entry(Kind.SCALE, v, false))
            put(w + "th", Entry(Kind.SCALE, v, true))
        }
    }

    /** Scale words kept as words after a round number: "1 million", "2.5 billion". */
    private val KEPT_SCALES = setOf("million", "billion", "trillion")

    private val MONTHS = setOf(
        "january", "february", "march", "april", "may", "june", "july", "august",
        "september", "october", "november", "december",
    )

    /** Words before a number that make even a small one a label: "page 3", "gate 4". */
    private val KEYWORDS = setOf(
        "page", "pages", "chapter", "section", "step", "room", "gate", "platform", "version", "level", "floor",
        "flight", "bus", "route", "channel", "episode", "season", "volume", "exit", "apartment", "suite", "unit",
        "figure", "verse", "row", "seat", "track", "android", "ios",
    )

    /** Words after a number that make it a quantity. Time spans (minutes, weeks) are not here: "three weeks" stays. */
    private val UNITS = setOf(
        "degree", "degrees", "percent",
        "millimeter", "millimeters", "millimetre", "millimetres", "mm", "centimeter", "centimeters", "centimetre",
        "centimetres", "cm", "meter", "meters", "metre", "metres", "kilometer", "kilometers", "kilometre", "kilometres",
        "km", "inch", "inches", "feet", "yard", "yards", "mile", "miles", "mph",
        "gram", "grams", "kilogram", "kilograms", "kilo", "kilos", "kg", "milligram", "milligrams", "mg",
        "ounce", "ounces", "oz", "pound", "pounds", "lbs",
        "liter", "liters", "litre", "litres", "milliliter", "milliliters", "millilitre", "millilitres", "ml",
        "gallon", "gallons", "cup", "cups", "teaspoon", "teaspoons", "tablespoon", "tablespoons",
        "kilobytes", "megabytes", "gigabytes", "terabytes", "kb", "mb", "gb", "tb",
        "volts", "watts", "amps", "hertz", "khz", "mhz", "ghz", "kilowatts", "kw", "kwh",
        "cents", "cent",
    )

    /** Words before a number that make a following pair a time: "at nine thirty" → "at 9:30". */
    private val TIME_BEFORE = setOf("at", "by", "until", "till", "around", "from")

    /** More words before "one" that make it the hour in "one in the morning", not a pronoun ("no one in the morning"). */
    private val ONE_OCLOCK_BEFORE = TIME_BEFORE + setOf("about", "before", "after", "past", "nearly", "almost", "it's")
    private val ONE_OCLOCK_BEFORE_2 = setOf("it is", "it was", "see you")

    /** "at exactly one", "it was already one": looked past for the word that says so. */
    private val ONE_OCLOCK_ADVERBS = setOf("exactly", "already", "just", "only", "probably", "still")

    /** "twelve or one", "midnight to one", "quarter to one": what may stand before "to", "and" or "or". */
    private val CLOCK_WORDS = setOf("midnight", "noon", "midday", "quarter", "half")
    private val AM_PM = Regex("[ap]\\.?m")
    private val DAYPARTS = setOf("morning", "afternoon", "evening")

    /** Time spans after a pair: "five ten minutes" is a range (#299). Not in [UNITS]: "three weeks" stays. */
    private val SPANS = setOf(
        "second", "seconds", "minute", "minutes", "hour", "hours", "day", "days", "week", "weeks", "month", "months",
        "year", "years",
    )

    /** Other counted nouns that make a pair a range: "twenty thirty people". */
    private val COUNTED = setOf("people", "person", "persons", "times")

    /** Words before a pair that make it a time or a year all the same: "at ten fifteen people arrived". */
    private val CLOCK_BEFORE = setOf("at", "by", "until", "till", "from", "since")
    private val CENTS = setOf("cents", "cent")
    private val MINUS = setOf("minus", "negative")

    /** Single letters that are words, not labels: "a four", "I two". */
    private val NOT_LETTERS = setOf("a", "i", "o")
    private val ARTICLES = setOf("a", "an")

    /** "a hundred and three quarters": the last number word belongs to the fraction. */
    private val FRACTIONS = setOf("half", "halves", "third", "thirds", "quarter", "quarters")
    private val CURRENCIES = mapOf("dollars" to "$", "dollar" to "$", "euros" to "€", "euro" to "€")

    // ---- digit fix-ups ---------------------------------------------------------------------------

    /** "9.30 am" → "9:30 am" (Whisper's British-style time). */
    private val DOT_TIME = Regex("(?<![\\d.,])(1[0-2]|0?[1-9])\\.([0-5]\\d)(?=\\s?[AaPp]\\.?[Mm](?!\\p{L}))")

    /** "came to$5" → "came to $5" (Parakeet glues the sign to the word before). */
    private val GLUED_CURRENCY = Regex("(?<=\\p{L})(?=[$€]\\d)")

    /** "$1800" → "$1,800". */
    private val UNGROUPED_MONEY = Regex("(?<=[$€])(\\d{4,})(?![\\d,])")

    /** Thousands commas in a run of digits of any length: a decoder loop's don't fit a Long (#299). */
    private fun groupDigits(digits: String) = digits.reversed().chunked(3).joinToString(",").reversed()

    private fun fixDigits(s: String): String {
        if (s.none { it.isDigit() }) return s
        var t = DOT_TIME.replace(s, "$1:$2")
        t = GLUED_CURRENCY.replace(t, " ")
        return UNGROUPED_MONEY.replace(t) { groupDigits(it.value) }
    }

    /** "March 14 2027" → "March 14, 2027". */
    private val DATE_YEAR = Regex(
        "(?i)(\\b(?:january|february|march|april|may|june|july|august|september|october|november|december) " +
            "\\d{1,2}(?:st|nd|rd|th)?) (\\d{4})(?![\\d,.:])",
    )

    /** "twenty-five" → "twenty five", but not "twenty-five-year-old". */
    private val HYPHENATED = Regex(
        "(?i)(?<![\\p{L}-])(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)-" +
            "(one|two|three|four|five|six|seven|eight|nine|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth)" +
            "(?![\\p{L}-])",
    )

    private fun splitHyphens(s: String) = if ('-' in s) HYPHENATED.replace(s, "$1 $2") else s

    // ---- parsing ---------------------------------------------------------------------------------

    /** True when [j] continues the token before it: no punctuation in between. */
    private fun joined(toks: List<Tok>, j: Int) = j > 0 && j < toks.size && toks[j - 1].post.isEmpty() && toks[j].pre.isEmpty()

    private fun entry(t: Tok): Entry? = if (t.core.length == t.lower.length) LEXICON[t.lower] else null

    /**
     * The longest well-formed number starting at [i]: "two hundred and forty nine", "twenty first".
     * "five five" or "twenty thirty" stop after the first word; the callers read those as digit
     * runs, years or times. An ordinal word ends the number. With [article], the token at [i] is
     * the "a" of "a hundred and fifty" and counts as one.
     */
    private fun parse(toks: List<Tok>, i: Int, limit: Int = toks.size, article: Boolean = false): Num? {
        var total = 0L
        var current = 0L
        var last: Kind? = null
        var lastScale = Long.MAX_VALUE
        var j = i
        var end = i
        var words = 0
        var ordinal = false
        var magnitude = false
        while (j < limit && (j == i || joined(toks, j))) {
            if (toks[j].lower == "and" && j > i && (last == Kind.HUNDRED || last == Kind.SCALE)) {
                val next = toks.getOrNull(j + 1)?.takeIf { joined(toks, j + 1) }?.let(::entry)
                if (next == null || next.kind == Kind.HUNDRED || next.kind == Kind.SCALE) break
                j++
                continue
            }
            val e = (if (article && j == i) LEXICON["one"] else entry(toks[j])) ?: break
            val ok = when (e.kind) {
                Kind.UNIT -> last == null || (e.value > 0 && last != Kind.UNIT && last != Kind.TEEN)
                Kind.TEEN, Kind.TENS -> last == null || last == Kind.HUNDRED || last == Kind.SCALE
                Kind.HUNDRED -> last != null && last != Kind.HUNDRED && last != Kind.SCALE && current in 1..99
                Kind.SCALE -> last != null && last != Kind.SCALE && current > 0 && e.value < lastScale
            }
            if (!ok || (last == Kind.UNIT && current == 0L)) break // nothing follows a bare "zero"
            when (e.kind) {
                Kind.HUNDRED -> current *= 100
                Kind.SCALE -> {
                    total += current * e.value
                    current = 0
                    lastScale = e.value
                }
                else -> current += e.value
            }
            if (e.kind == Kind.HUNDRED || e.kind == Kind.SCALE) magnitude = true
            last = e.kind
            words++
            j++
            end = j
            if (e.ordinal) {
                ordinal = true
                break
            }
        }
        if (words == 0 || last == null) return null
        return Num(total + current, end, words, ordinal, magnitude, last, toks[end - 1].lower)
    }

    /** A unit, currency or percent at [j]: the number before it is a quantity, not a time. */
    private fun quantityAt(toks: List<Tok>, j: Int): Boolean {
        val w = word(toks, j)
        return w in UNITS || w in CURRENCIES || (w == "per" && word(toks, j + 1) == "cent")
    }

    /**
     * "five ten minutes", "twenty thirty people", "ten twenty percent": [a] and [b] (from [pairAt]) are a
     * range said without "to", not one number. The second is the larger, but not by much, and something
     * counted follows: "three sixty five days", "one fifty pounds" and "nineteen fifty dollars" are one number.
     */
    private fun isRange(toks: List<Tok>, a: Num, b: Pair<Long, Int>, prev: String?): Boolean {
        val (second, end) = b
        val noun = word(toks, end) ?: return false
        if (second < 10 || second <= a.value || second > a.value * (if (noun in SPANS) 3 else 2)) return false
        // Ranges start at a round number or go up by one: "nineteen twenty five dollars" is a price.
        if (!(a.value < 10 || a.value % 5 == 0L || a.value == 12L || second == a.value + 1)) return false
        return when (noun) {
            "hours" -> prev !in CLOCK_BEFORE && prev != "before" && prev != "after" // "at fifteen thirty hours"
            "year" -> a.value !in 19..20 // "the twenty twenty five year end report"
            in SPANS -> true
            in COUNTED -> prev !in CLOCK_BEFORE && prev != "in" // "in twenty thirty people will"
            else -> quantityAt(toks, end)
        }
    }

    /**
     * Where the range of "twenty thirty second clips" ends, read [a] first; null if it isn't one. [parse] reads
     * "thirty second" as the ordinal 32nd, so [pairAt] finds no pair there (#311).
     */
    private fun secondsRangeEnd(toks: List<Tok>, a: Num, prev: String?): Int? {
        if (!a.twoDigit || !joined(toks, a.end)) return null
        val b = parse(toks, a.end)?.takeIf { it.ordinal && !it.magnitude && it.words == 2 && it.lastWord == "second" } ?: return null
        return b.end.takeIf { isRange(toks, a, b.value - 2 to b.end - 1, prev) }
    }

    /** Where "fifty fifty" or "twenty four seven" (always open), read [a] first, ends; null for anything else. */
    private fun idiomEnd(toks: List<Tok>, a: Num, pair: Pair<Long, Int>?): Int? = when {
        a.value == 50L && a.words == 1 && pair?.first == 50L -> pair.second
        a.value == 24L && a.words == 2 && word(toks, a.end) == "seven" &&
            (!joined(toks, a.end + 1) || entry(toks[a.end + 1]) == null) -> a.end + 1
        else -> null
    }

    /**
     * "one hundredth of a second", "one tenth the size", "a twentieth of it": the ordinal at [i] until
     * [end] is a fraction's, with "one" or "a" as its first word or before it (#299). After "the" it
     * is a rank ("the one hundredth of its kind"), unless "of a" follows.
     */
    private fun isFraction(toks: List<Tok>, i: Int, end: Int): Boolean {
        val inside = toks[i].lower == "one" || toks[i].lower in ARTICLES
        val lead = if (inside) i else i - 1
        if (!inside && !joined(toks, i)) return false
        val one = toks[lead].lower == "one"
        if (!one && toks[lead].lower !in ARTICLES) return false
        return when (word(toks, end)) {
            "of" -> word(toks, end + 1) in ARTICLES || !joined(toks, lead) || toks[lead - 1].lower != "the"
            "the", "as" -> one
            else -> false
        }
    }

    private fun isScale(e: Entry?) = e?.kind == Kind.HUNDRED || e?.kind == Kind.SCALE

    /** Whether [i] is the "a" of "a hundred", "a thousand" (not of "half a million", a different amount). */
    private fun articleAt(toks: List<Tok>, i: Int): Boolean =
        toks[i].lower in ARTICLES && joined(toks, i + 1) &&
            entry(toks[i + 1]).let { isScale(it) && !it!!.ordinal } &&
            !(joined(toks, i) && toks[i - 1].lower == "half")

    /**
     * "a hundred and fifty", "a thousand two hundred": the "a" at [i], a scale word and a further number, as
     * one amount. Null when the words should stay, and what follows "a hundred" is then read by itself:
     *
     * - no further number ("a hundred", "a hundred thousand"), or a fraction ("a hundred and three quarters");
     * - a second number of its own ("a million twenty million");
     * - a small number that may count something else ("a hundred two year olds"), or the idiom "a thousand
     *   and one", unless a unit or currency follows;
     * - an ordinal without "and" ("a hundred tenth graders"), except a duration ("a hundred twenty second delay").
     */
    private fun articleAmount(toks: List<Tok>, i: Int): Num? {
        val n = parse(toks, i, article = true) ?: return null
        val span = toks.subList(i + 1, n.end)
        if (span.all { it.lower == "and" || isScale(entry(it)) }) return null
        val and = span.any { it.lower == "and" }
        val after = word(toks, n.end)
        if (after in FRACTIONS || isScale(LEXICON[after])) return null
        if (n.ordinal) return n.takeIf { and || (n.words > 3 && n.lastWord == "second") }
        val small = n.words == 3 && n.last == Kind.UNIT && (!and || n.lastWord == "one")
        return n.takeIf { !small || quantityAt(toks, n.end) }
    }

    /** One digit word, or "oh" inside a run. */
    private fun digitAt(toks: List<Tok>, j: Int, first: Boolean): Char? {
        if (j >= toks.size || (!first && !joined(toks, j))) return null
        if (!first && (toks[j].lower == "oh" || toks[j].lower == "o")) return '0'
        val e = entry(toks[j]) ?: return null
        return if (e.kind == Kind.UNIT && !e.ordinal) ('0' + e.value.toInt()) else null
    }

    /** The second half of "nine thirty", "twenty twenty six", "nineteen oh five": 10–99 or "oh" + digit. */
    private fun pairAt(toks: List<Tok>, j: Int): Pair<Long, Int>? {
        if (!joined(toks, j)) return null
        if (toks[j].lower == "oh" || toks[j].lower == "o") {
            val d = digitAt(toks, j + 1, first = false) ?: return null
            return (d - '0').toLong() to j + 2
        }
        val b = parse(toks, j) ?: return null
        return if (b.twoDigit) b.value to b.end else null
    }

    /** "point five", "point one four", "point thirteen" after a number; repeated for "1.13.8". */
    private fun fractionAt(toks: List<Tok>, j: Int): Pair<String, Int>? {
        if (!joined(toks, j) || toks[j].lower != "point") return null
        val digits = StringBuilder()
        var k = j + 1
        while (true) {
            val d = digitAt(toks, k, first = false)?.takeIf { toks[k].lower != "o" } ?: break
            digits.append(d)
            k++
        }
        if (digits.isNotEmpty()) return digits.toString() to k
        if (!joined(toks, j + 1)) return null
        val b = parse(toks, j + 1)?.takeIf { it.twoDigit } ?: return null
        return b.value.toString() to b.end
    }

    private fun isMonth(t: Tok): Boolean =
        t.lower in MONTHS && (t.lower != "may" && t.lower != "march" || t.core[0].isUpperCase())

    private fun word(toks: List<Tok>, j: Int): String? = if (joined(toks, j)) toks[j].lower else null

    /**
     * "at one in the morning", "it was one at night", "from ten to one in the morning": the "one" at [i]
     * is the hour. "No one", "the one", "take one in the morning" are not, nor anything unclear (#299).
     */
    private fun oneOClock(toks: List<Tok>, i: Int): Boolean {
        var k = i
        while (joined(toks, k) && toks[k - 1].lower in ONE_OCLOCK_ADVERBS) k--
        if (!joined(toks, k)) return false
        val prev = toks[k - 1].lower
        if (prev in ONE_OCLOCK_BEFORE) return true
        if (!joined(toks, k - 1)) return false
        val before = toks[k - 2]
        return "${before.lower} $prev" in ONE_OCLOCK_BEFORE_2 ||
            (prev in setOf("to", "and", "or") && (isNumberish(before) || before.lower in CLOCK_WORDS))
    }

    private fun isNumberish(t: Tok) = t.core.isNotEmpty() && (t.core[0].isDigit() || entry(t) != null)

    // ---- conversion ------------------------------------------------------------------------------

    /**
     * Whether the one number word at [i], a word in another of the user's languages too, is clearly a number: the
     * word [before] it is a label, a month or "minus", or a unit, a time or something counted follows. Not when
     * that word is in [shared] as well, nor for a single letter before ("w ten sposób").
     */
    private fun clearNumber(toks: List<Tok>, i: Int, before: Tok?, shared: Set<String>, timeAfter: Boolean): Boolean {
        val after = word(toks, i + 1)
        return (before != null && before.lower !in shared &&
            (before.lower in KEYWORDS || before.lower in MINUS || isMonth(before))) ||
            (after != null && after !in shared &&
                (timeAfter || after in SPANS || after in COUNTED || quantityAt(toks, i + 1)))
    }

    private fun convert(toks: List<Tok>, i: Int, shared: Set<String>): Span? {
        val amount = if (articleAt(toks, i)) articleAmount(toks, i) ?: return null else null
        if (amount == null) {
            val first = entry(toks[i]) ?: return null
            if (first.kind == Kind.HUNDRED || first.kind == Kind.SCALE) return null // "a hundred" stays
        }

        // Prefixes: "minus four", "gate B twenty two".
        val prev = toks.getOrNull(i - 1)?.takeIf { joined(toks, i) }
        val minus = prev != null && prev.lower in MINUS &&
            toks.getOrNull(i - 2)?.takeIf { joined(toks, i - 1) }?.let(::isNumberish) != true
        val letter = amount == null && prev != null && prev.core.length == 1 && prev.core[0].isLetter() && prev.lower !in NOT_LETTERS
        val keyword = prev != null && prev.lower in KEYWORDS
        val month = amount == null && prev != null && isMonth(prev)
        val start = if (minus || letter) i - 1 else i
        val pre = toks[start].pre + when {
            minus -> "-"
            letter -> prev!!.core
            else -> ""
        }

        val a = amount ?: parse(toks, i) ?: return null
        // The "a" goes with the number ("150 people"), but stays where it belongs to the word after it.
        val keptArticle = if (amount != null) toks[i].core + " " else ""
        var end = a.end
        var core: String
        var value: Long? = a.value // null once the core isn't a plain integer
        var digitsOnly = false // a digit run or a year: never grouped with commas
        var context = minus || letter || keyword || month

        // After a month the first number is the day, unless the pair is the whole year:
        // "May twenty twenty six" → May 2026, "March fourteen twenty twenty seven" → March 14, 2027.
        val pair = if (a.ordinal) null else pairAt(toks, a.end)?.takeIf { (_, after) ->
            !month || (a.twoDigit && toks.getOrNull(after)?.takeIf { joined(toks, after) }?.let(::entry) == null)
        }
        if (amount == null && !a.ordinal && !minus && !letter && !keyword && !month) {
            val end = idiomEnd(toks, a, pair) ?: pair?.takeIf { isRange(toks, a, it, prev?.lower) }?.second
                ?: secondsRangeEnd(toks, a, prev?.lower)
            if (end != null) return asSaid(toks, i, end)
        }
        val timeAfter = { j: Int ->
            val w = word(toks, j)
            w != null && (AM_PM.matches(w) || w == "o'clock" ||
                (w == "in" && word(toks, j + 1) == "the" && word(toks, j + 2) in DAYPARTS) ||
                (w == "at" && word(toks, j + 1) == "night"))
        }
        var run = 0
        val runDigits = StringBuilder()
        while (true) runDigits.append(digitAt(toks, i + run, first = run == 0) ?: break).also { run++ }

        if (amount == null && a.words == 1 && toks[i].lower in shared && pair == null && run < 3 &&
            fractionAt(toks, a.end) == null && !clearNumber(toks, i, prev, shared, timeAfter(a.end))
        ) {
            return null
        }

        if (pair != null && !month && a.hourLike && pair.first <= 59 && !quantityAt(toks, pair.second) &&
            (timeAfter(pair.second) || prev?.lower in TIME_BEFORE || a.value >= 10)
        ) {
            // "nine thirty am", "at six forty five", "ten fifteen" → 9:30, 6:45, 10:15
            core = "${a.value}:${pair.first.toString().padStart(2, '0')}"
            value = null
            end = pair.second
            context = true
        } else if (run >= 3 && !month) {
            // "four eight two one three" → 48213, "four oh four" → 404
            core = runDigits.toString()
            value = null
            end = i + run
            context = true
        } else if (pair != null && (a.twoDigit || (a.singleDigit && pair.first >= 10))) {
            // "twenty twenty six" → 2026, "nineteen oh five" → 1905, "seven forty two" → 742
            value = a.value * 100 + pair.first
            core = value.toString()
            digitsOnly = true
            end = pair.second
            context = true
        } else {
            core = a.value.toString()
            if (!a.ordinal) {
                // "twelve point five" → 12.5, "one point thirteen point eight" → 1.13.8
                var f = fractionAt(toks, end)
                while (f != null) {
                    core += "." + f.first
                    value = null
                    context = true
                    end = f.second
                    f = fractionAt(toks, end)
                }
            }
        }

        // "one million" → "1 million", "two point five billion" → "2.5 billion"
        val scaleWord = when {
            value == a.value && a.last == Kind.SCALE && a.lastWord in KEPT_SCALES && !a.ordinal -> a.lastWord
            value == null && core.contains('.') && !core.contains(':') && word(toks, end) in KEPT_SCALES -> word(toks, end)
            else -> null
        }
        if (scaleWord != null) {
            val scale = SCALE_VALUES.getValue(scaleWord)
            if (value != null && value % scale == 0L && value / scale < 1000) {
                core = "${value / scale} ${toks[end - 1].core}"
                value = null
            } else if (value == null) {
                core = "$core ${toks[end].core}"
                end++
            }
        }

        if (a.ordinal) {
            val ofMonth = word(toks, end) == "of" &&
                toks.getOrNull(end + 1)?.takeIf { joined(toks, end + 1) }?.let(::isMonth) == true
            if (!ofMonth && isFraction(toks, i, end)) return asSaid(toks, i, end)
            val date = month || ofMonth
            // "twenty second" is as often a duration as a date: only after a month.
            val big = a.value >= 10 && !(a.words > 1 && a.lastWord == "second")
            if (!date && !big) {
                // "a twenty second delay": the number is "twenty"
                val c = if (a.words > 1) parse(toks, i, limit = a.end - 1, article = amount != null) else null
                if (c == null || c.singleDigit || (amount != null && c.words == 2)) return null // "a hundred and second"
                return Span(start, c.end, pre + keptArticle + (if (c.value >= 10_000) group(c.value) else c.value) + toks[c.end - 1].post)
            }
            return Span(start, end, pre + keptArticle + a.value + ordinalSuffix(a.value) + toks[end - 1].post)
        }

        var prefix = ""
        var suffix = ""
        val w = word(toks, end)
        // "a hundred and fifty dollar fine", "a hundred and twenty mile drive"
        val adjective = amount != null && w != null && (w + "s" in UNITS || w + "s" in CURRENCIES)
        if (adjective && toks.subList(i, a.end).none { it.lower == "and" }) {
            // "a hundred twenty dollar bills": $120, or a hundred of $20? The words stay.
            return asSaid(toks, i, a.end)
        }
        when {
            w == "percent" -> {
                suffix = "%"
                end++
                context = true
            }
            w == "per" && word(toks, end + 1) == "cent" -> {
                suffix = "%"
                end += 2
                context = true
            }
            w != null && w in CURRENCIES -> {
                prefix = CURRENCIES.getValue(w)
                end++
                context = true
                // "forty nine dollars and ninety nine cents" → $49.99
                if (!core.contains('.') && !core.contains(' ')) {
                    val c = if (word(toks, end) == "and") end + 1 else end
                    val cents = if (joined(toks, c)) parse(toks, c) else null
                    if (cents != null && !cents.ordinal && !cents.magnitude && cents.value in 1..99 &&
                        word(toks, cents.end) in CENTS
                    ) {
                        suffix = "." + cents.value.toString().padStart(2, '0')
                        end = cents.end + 1
                    }
                }
            }
            // "in the morning" or "at night" after "one" says too little: "no one at night".
            w != null && (w in UNITS || timeAfter(end)) ->
                if (!(a.singleDigit && a.value == 1L && (w == "in" || w == "at") && !oneOClock(toks, i))) context = true
        }

        if (a.singleDigit && !context) return null
        val money = prefix.isNotEmpty()
        val v = value
        if (v != null && ((money && v >= 1000) || (!digitsOnly && v >= 10_000))) core = group(v)
        return Span(start, end, pre + (if (adjective) keptArticle else "") + prefix + core + suffix + toks[end - 1].post)
    }

    /** Tokens [i] until [end] kept as words, "twenty-five" with its hyphen. */
    private fun asSaid(toks: List<Tok>, i: Int, end: Int) =
        Span(i, end, toks.subList(i + 1, end).fold(toks[i].raw) { s, t -> s + (if (t.hyphened) "-" else " ") + t.raw })

    private fun group(v: Long) = String.format(Locale.US, "%,d", v)

    private fun ordinalSuffix(v: Long): String = when {
        v % 100 in 11..13 -> "th"
        v % 10 == 1L -> "st"
        v % 10 == 2L -> "nd"
        v % 10 == 3L -> "rd"
        else -> "th"
    }
}
