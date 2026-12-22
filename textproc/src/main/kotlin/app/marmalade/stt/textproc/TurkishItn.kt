package app.marmalade.stt.textproc

import java.util.Locale

/**
 * Turkish inverse text normalisation (#181): spoken numbers become digits. The Turkish streaming
 * Zipformer writes "iki bin yirmi altıda" where a dictation user wants "2026'da". The rules and
 * their limits are in `textproc/README.md` ("Numbers", Turkish).
 *
 * Conservative like [Itn]: a word becomes digits only when it is clearly a number.
 * - Numbers from ten up always are ("on gün" → "10 gün"); so is every compound of two or more
 *   number words ("yirmi bir", "bin dokuz yüz").
 * - One-word numbers below ten, and a bare "yüz" or "bin", stay words ("iki kişi", "yedi" the verb,
 *   "masanın altı", "yüz" the face) unless something around them makes them a quantity: "yüzde"
 *   before, a unit or a month after, a label word ("sayfa", "saat") before, "eksi", "virgül" or
 *   "nokta" and a number after.
 * - "bir" is also "a": it stays a word before a unit and after a label word too ("bir kilometre",
 *   "kapı bir anda açıldı"), and before "aralık", "ocak", "ekim" ("bir aralık" is "for a while");
 *   another month, "yüzde", "eksi", "virgül" or a compound still make it a number ("1 mayıs",
 *   "yüzde bir", "yirmi bir", "bir milyon"). A month takes case endings only: "martı" is a seagull.
 * - A suffix on the last word is kept after an apostrophe, as Turkish writes it ("yetmişten" →
 *   "70'ten", "bin sekiz yüzlerden" → "1800'lerden", "yirmi birinci" → "21'inci"). On its own,
 *   only a tens word converts with a suffix ("yirmili" → "20'li", "onuncu" → "10'uncu", but not
 *   "onu", "ona", "onlar", the pronouns); the others need context like any small number
 *   ("biri", "ikisi", "dördüncü", "bu yüzden" stay). A lone "yüz" or "bin" (also a noun and a
 *   verb) starts no compound with "bir" or a suffixed "on-": "otobüse bin ona söyle".
 * - Two numbers side by side, the second the larger, are a range and stay words ("beş on dakika",
 *   "on on beş gün"); after "saat" or a part of the day they are a time ("saat dokuz otuz" → "saat 9:30").
 *
 * - "on" is a word in many languages (English "on", French "on", Polish "he"). With one of those among the user's
 *   (#320) it converts only in a compound or with context, which then includes a time span or people after it
 *   ("on gün", "on kişi").
 *
 * Digits already in the text are left alone, so running it twice changes nothing.
 * Input is one line with single spaces ([TextPipeline] tidies it first).
 */
internal object TurkishItn {

    /**
     * The words that convert on their own and are words in other languages too, with those languages (Wiktionary,
     * checked against the benchmarks' reference texts). The other number words need Turkish context anyway.
     */
    private val WORDS_ELSEWHERE: Map<String, Set<String>> = mapOf(
        // Polish, Czech, Slovak, Slovenian, Croatian, Serbian, Bosnian "he", French "one", Finnish and Estonian "is",
        // Basque "good", Catalan and Occitan "where".
        "on" to setOf("en", "fr", "pl", "cs", "sk", "sl", "hr", "sr", "bs", "fi", "et", "eu", "ca", "oc"),
        "elli" to setOf("it", "fi", "is", "fo", "lv", "ca", "cy"), // Italian "they", Finnish "woman"
        "ellie" to setOf("en"), // the name, read as "elli" + "-e"
        "seksen" to setOf("nl"),
    )

    /** The words that are in one of [languages] too, for [apply]. */
    fun sharedWith(languages: Set<String>): Set<String> = Words.sharedWith(languages, WORDS_ELSEWHERE)

    /** [text] with its numbers as digits; those in [shared] ([sharedWith]) only where they are clearly numbers. */
    fun apply(text: String, shared: Set<String> = emptySet()): String {
        val toks = text.split(' ').filter { it.isNotEmpty() }.map(::Tok)
        val out = ArrayList<String>(toks.size)
        var i = 0
        var prevRaw = false // the token before i went out as it was, so a span may take it back
        while (i < toks.size) {
            val c = convert(toks, i, prevRaw, shared)
            if (c == null) {
                out += toks[i].raw
                i++
                prevRaw = true
            } else {
                repeat(i - c.start) { out.removeAt(out.lastIndex) }
                out += c.text
                i = c.end
                prevRaw = false
            }
        }
        return out.joinToString(" ")
    }

    private val TR = Locale.forLanguageTag("tr")

    /** A converted span: tokens [start] until [end] (exclusive) become [text]. */
    private class Span(val start: Int, val end: Int, val text: String)

    /** A whitespace-separated token split into leading punctuation, word and trailing punctuation. */
    private class Tok(val raw: String) {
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
            lower = if (core.all { it.isLetter() }) core.lowercase(TR) else ""
        }
    }

    private enum class Kind { UNIT, TENS, HUNDRED, SCALE }

    private class Entry(val kind: Kind, val value: Long)

    private val LEXICON: Map<String, Entry> = buildMap {
        fun add(words: String, kind: Kind, values: List<Long>) =
            words.split(' ').forEachIndexed { i, w -> put(w, Entry(kind, values[i])) }
        add("sıfır bir iki üç dört beş altı yedi sekiz dokuz", Kind.UNIT, (0L..9L).toList())
        add("on yirmi otuz kırk elli altmış yetmiş seksen doksan", Kind.TENS, (1L..9L).map { it * 10 })
        put("yüz", Entry(Kind.HUNDRED, 100))
        add("bin milyon milyar trilyon", Kind.SCALE, listOf(1_000L, 1_000_000L, 1_000_000_000L, 1_000_000_000_000L))
    }

    /** Longest first, so a word is split at its longest number stem. */
    private val STEMS = LEXICON.keys.sortedByDescending { it.length }

    /** Scale words kept as words after a round number: "1 milyon", "2,5 milyar". */
    private val KEPT_SCALES = listOf("milyon", "milyar", "trilyon")

    /**
     * Suffixes a word can carry, in order: ordinal or "-li", plural, possessive, case, "-ki".
     * On a number word [harmonic] checks the vowels too.
     */
    private val SUFFIX = Regex(
        "(?:[ıiuü]?nc[ıiuü]|l[ıiuü]k?)?(?:l[ae]r)?" +
            "(?:s?[ıiuü]|[ıiuü]m|[ıiuü]m[ıiuü]z|[ıiuü]n[ıiuü]z|l[ae]r[ıi])?" +
            "(?:y?[ae]|y?[ıiuü]|n?[ıiuü]n|n?[dt][ae]n?|y?l[ae]|n[ae])?(?:ki)?",
    )
    private val ORDINAL = Regex("[ıiuü]?nc[ıiuü].*")
    private val ADJECTIVE = Regex("l[ıiuü].*") // "iki yüzlü" is "two-faced"

    /** A number word: its entry, the stem as spoken and the suffix after it ("" for none). */
    private class Word(val entry: Entry, val stem: String, val suffix: String) {
        val ordinal get() = ORDINAL.matches(suffix)
    }

    /**
     * The distributives, "five each": beşer, altışar, yirmişer, dörder. Written as words; the ending
     * is ş after a vowel, then -er or -ar by harmony.
     */
    private val DISTRIBUTIVES: Set<String> = LEXICON.keys.mapTo(HashSet()) { stem ->
        val a = if (stem.last { it in VOWELS } in "aıou") "a" else "e"
        (if (stem == "dört") "dörd" else stem) + (if (stem.last() in VOWELS) "ş" else "") + a + "r"
    }

    /** "beşer", and with "-li" "beşerli" (in fives); no other suffix, or "onarım" (repair) would be one. */
    private fun isDistributive(t: Tok): Boolean =
        t.lower in DISTRIBUTIVES || t.lower.replace(DISTRIBUTIVE_LI, "") in DISTRIBUTIVES
    private val DISTRIBUTIVE_LI = Regex("l[ıi]$")

    /** Where the distributive at [j] ends, with its scale: "beşer bin lira" is 5,000 each, "ikişer yüz" 200. */
    private fun distributiveEnd(toks: List<Tok>, j: Int): Int {
        var end = j + 1
        if (toks[j].lower.startsWith("yüz") || toks[j].lower.startsWith("bin")) return end // also "swims", "gets on"
        while (at(toks, end)?.let(::word)?.entry?.kind.let { it == Kind.HUNDRED || it == Kind.SCALE }) end++
        return end
    }

    private fun word(t: Tok): Word? {
        val w = t.lower
        if (w.isEmpty()) return null
        LEXICON[w]?.let { return Word(it, w, "") }
        // "dört" + a vowel is "dörd-": dördüncü, dörde
        if (w.startsWith("dörd") && w.length > 4 && w[4] in VOWELS && SUFFIX.matches(w.substring(4)) && harmonic("dört", w.substring(4))) {
            return Word(LEXICON.getValue("dört"), "dörd", w.substring(4))
        }
        for (stem in STEMS) {
            if (w.length <= stem.length || !w.startsWith(stem)) continue
            val rest = w.substring(stem.length)
            if (!SUFFIX.matches(rest) || !harmonic(stem, rest) || (stem == "yüz" && ADJECTIVE.matches(rest))) continue
            return Word(LEXICON.getValue(stem), stem, rest)
        }
        return null
    }

    private const val VOWELS = "aeıioöuü"

    /**
     * True when [suffix]'s vowels follow [stem]'s by vowel harmony: "bine" is "to a thousand",
     * "bina" a building; "yetmişten", not "yetmiştan". The invariant "-ki" at the end is skipped.
     */
    private fun harmonic(stem: String, suffix: String): Boolean {
        var last = stem.last { it in VOWELS }
        for (c in suffix.removeSuffix("ki")) {
            if (c !in VOWELS) continue
            val back = last in "aıou"
            val want = when (c) {
                'a', 'e' -> if (back) 'a' else 'e'
                else -> when (last) { 'a', 'ı' -> 'ı'; 'o', 'u' -> 'u'; 'e', 'i' -> 'i'; else -> 'ü' }
            }
            if (c != want) return false
            last = c
        }
        return true
    }

    /** Words before a number that make even a small one a label: "sayfa 3", "saat 5'te". */
    private val KEYWORDS = setOf(
        "sayfa", "bölüm", "madde", "sürüm", "versiyon", "kapı", "peron", "seviye", "oda", "numara", "saat",
    )

    /** Words before a pair that make it a time: "saat dokuz otuz", "gece on bir otuz beşte". */
    private val TIME_BEFORE = setOf("saat", "sabah", "öğle", "öğlen", "akşam", "gece")

    private val MONTHS = listOf(
        "ocak", "şubat", "mart", "nisan", "mayıs", "haziran", "temmuz", "ağustos", "eylül", "ekim", "kasım", "aralık",
    )

    /**
     * Words after a number that make it a quantity. Time spans (saat, gün, yıl) and other counted
     * nouns are not here: "üç gün", "beş katı" stay.
     */
    private val UNITS = listOf(
        "kilometre", "metre", "santimetre", "milimetre", "kilogram", "kilo", "gram", "litre", "mililitre", "derece",
        "dolar", "avro", "euro", "lira", "kuruş", "sterlin", "puan", "gigabayt", "megabayt", "kilobayt", "volt", "vat",
        "watt", "kilovat", "hertz", "inç", "numaralı",
    )

    /** Short units, matched whole only ("mil" is in "milli", "ton" in "tonu"). */
    private val SHORT_UNITS = setOf("km", "cm", "mm", "kg", "tl", "gb", "mb", "mil", "ton")

    /** True when [w] is one of [stems], with or without a suffix ("kilometreye", "mayısta"). */
    private fun stemIn(w: String, stems: List<String>) =
        stems.any { w.startsWith(it) && (w.length == it.length || SUFFIX.matches(w.substring(it.length))) }

    private fun isUnit(t: Tok) = t.lower in SHORT_UNITS || stemIn(t.lower, UNITS)

    /** Month names that are also words: "bir aralık" is "for a while", "ocak" a stove, "ekim" sowing. */
    private val MONTH_WORDS = setOf("aralık", "ocak", "ekim")

    /** Case endings only: "mayısta", "nisandan"; "martı" is a seagull. */
    private val MONTH_SUFFIX = Regex("n?[dt][ae]n?|[ıiuü]n|y?[ae]")

    /** The month [t] names ("mayıs", "mayısta"), or null. */
    private fun month(t: Tok): String? = MONTHS.firstOrNull { m ->
        t.lower.startsWith(m) && t.lower.substring(m.length).let { it.isEmpty() || (MONTH_SUFFIX.matches(it) && harmonic(m, it)) }
    }

    /** Lots of: "on binlerce", "yüzlerce". */
    private val MANY = Regex("(?:yüz|bin|milyon|milyar)l[ae]rc[ae]")

    /** Words after a time that make it a span instead: "sabah beş on dakika yürüdüm". */
    private val SPANS = listOf("dakika", "saniye", "saat", "gün", "kişi")

    // ---- parsing ---------------------------------------------------------------------------------

    /** True when [j] continues the token before it: no punctuation in between. */
    private fun joined(toks: List<Tok>, j: Int) = j > 0 && j < toks.size && toks[j - 1].post.isEmpty() && toks[j].pre.isEmpty()

    private fun at(toks: List<Tok>, j: Int): Tok? = if (joined(toks, j)) toks[j] else null

    /** A parsed number: tokens until [end], [words] number words, the last one's [suffix]. */
    private class Num(val value: Long, val end: Int, val words: Int, val last: Word, val bare: Boolean) {
        val suffix get() = last.suffix
    }

    /**
     * The longest well-formed number starting at [i], Turkish order: "iki bin yirmi altı",
     * "bin dokuz yüz", "yüz bin". A word with a suffix ends it. "iki üç" or "yirmi otuz" stop
     * after the first word; [convert] reads those as ranges or times. Without [scales] it stops
     * before "bin", "milyon" (the digits after "virgül": "üç virgül beş milyar" is 3,5 milyar).
     */
    private fun parse(toks: List<Tok>, i: Int, scales: Boolean = true): Num? {
        var total = 0L
        var group = 0L
        var hundreds = false
        var tens = false
        var units = false
        var lastScale = Long.MAX_VALUE
        var j = i
        var last: Word? = null
        var words = 0
        while (j < toks.size && (j == i || joined(toks, j))) {
            val w = word(toks[j]) ?: break
            // "otobüse bin ona söyle", "bu yüz onun", "otobüse bin bir saat": a lone "yüz" or "bin" may be a
            // verb or a noun, so a pronoun "on-" or "bir" after it starts no compound.
            val lone = words == 1 && last!!.entry.kind.let { it == Kind.HUNDRED || it == Kind.SCALE }
            if (lone && ((w.stem == "on" && w.suffix.isNotEmpty() && !w.ordinal) || w.stem == "bir")) break
            val v = w.entry.value
            val ok = when (w.entry.kind) {
                Kind.UNIT -> !units && (v > 0 || words == 0)
                Kind.TENS -> !tens && !units
                // "beş yüz", "yüz", but not "bir yüz" or "on yüz"
                Kind.HUNDRED -> !hundreds && !tens && (if (units) group in 2..9 else group == 0L)
                // "bin" alone is a thousand; "bir bin" isn't said, "bir milyon" is
                Kind.SCALE -> scales && v < lastScale && (if (group == 0L) words == 0 && v == 1_000L else !(group == 1L && v == 1_000L))
            }
            if (!ok) break
            when (w.entry.kind) {
                Kind.UNIT -> { group += v; units = true }
                Kind.TENS -> { group += v; tens = true }
                Kind.HUNDRED -> { group = maxOf(group, 1) * 100; hundreds = true; units = false }
                Kind.SCALE -> {
                    total += maxOf(group, 1) * v
                    group = 0; hundreds = false; tens = false; units = false
                    lastScale = v
                }
            }
            last = w
            words++
            j++
            if (w.suffix.isNotEmpty() || (w.entry.kind == Kind.UNIT && v == 0L)) break // nothing follows "sıfır"
        }
        if (last == null) return null
        val bare = words == 1 && last.entry.kind != Kind.TENS // one unit word, or "yüz" / "bin" alone
        return Num(total + group, j, words, last, bare)
    }

    // ---- conversion ------------------------------------------------------------------------------

    /** The number starting at token [i]; [prevRaw]: the token before it is still as it was, free to take. */
    private fun convert(toks: List<Tok>, i: Int, prevRaw: Boolean, shared: Set<String>): Span? {
        if (isDistributive(toks[i])) {
            val end = distributiveEnd(toks, i)
            return Span(i, end, (i until end).joinToString(" ") { toks[it].raw })
        }
        if (word(toks[i]) == null) return null
        // "yüzde on": "yüzde" is the percent sign of the number after it, not "yüz" + "-de"
        val following = at(toks, i + 1)
        if (toks[i].lower == "yüzde" && following != null && (word(following) != null || following.core.firstOrNull()?.isDigit() == true)) {
            return null
        }
        val prev = at(toks, i)?.let { toks[i - 1] }
        val prevIsNumber = prev != null && at(toks, i - 1)?.let { word(toks[i - 2]) } != null // "iki yüzde"
        val percent = prevRaw && prev?.lower == "yüzde" && !prevIsNumber
        val minus = prevRaw && prev?.lower == "eksi" && !prevIsNumber
        val start = if (percent || minus) i - 1 else i

        val a = parse(toks, i) ?: return null
        val bir = a.bare && a.last.stem == "bir" && a.suffix.isEmpty() // "kapı bir anda açıldı": "bir" is "a"
        // After a label word a suffix is a pronoun ("oda onun", "kapı birine") and "altı" is "under"
        // ("sayfa altı"); "saat" takes both ("saat beşte", "saat altı").
        val keyword = prev != null && prev.lower in KEYWORDS && !bir &&
            (prev.lower == "saat" || (a.suffix.isEmpty() && !(a.bare && a.last.stem == "altı")))
        val keep = { end: Int -> Span(i, end, (i until end).joinToString(" ") { toks[it].raw }) }
        // "yirmi beşer lira" is 25 each: one number, so all of it stays words (#299).
        if (a.suffix.isEmpty() && at(toks, a.end)?.let(::isDistributive) == true) return keep(distributiveEnd(toks, a.end))
        // A single word with no number around it: only these convert ("on", "yirmide", "onuncu").
        // One that is a word in another of the user's languages too needs context ([WORDS_ELSEWHERE]).
        val lone = a.words == 1 && toks[i].lower in shared
        val strong = !lone && !a.bare && (a.words > 1 || a.suffix.isEmpty() || a.last.stem != "on" || a.last.ordinal)
        var context = percent || minus || keyword || a.words > 1
        var end = a.end
        var core = group(a.value)
        var suffix = a.suffix
        var decimal = false
        val next = at(toks, end)

        // "saat dokuz otuz", "gece on bir otuz beşte", "saat üç buçukta" → 9:30, 11:35'te, 3:30'da
        if (prev != null && prev.lower in TIME_BEFORE && a.suffix.isEmpty() && a.value in 0..24 && next != null) {
            val half = word(next) == null && next.lower.startsWith("buçuk") && SUFFIX.matches(next.lower.substring(5))
            val m = if (half) null else parse(toks, end)?.takeIf { it.value in 10..59 && !it.bare }
            val tail = at(toks, if (half) end + 1 else m?.end ?: end)
            val span = tail != null && (isUnit(tail) || stemIn(tail.lower, SPANS)) // "sabah beş on dakika"
            if (span && m != null) return keep(m.end) // a span, not a time: "saat dokuz on dakika" stays
            if ((half || m != null) && !span) {
                val minutes = if (half) "30" else m!!.value.toString()
                val after = if (half) end + 1 else m!!.end
                // "buçukta" → "3:30'da": the suffix follows "otuz" now
                val s = if (half) next.lower.substring(5).replaceFirst(Regex("^t"), "d") else m!!.suffix
                return Span(i, after, toks[i].pre + a.value + ":" + minutes + apostrophe(s) + toks[after - 1].post)
            }
        }

        if (suffix.isEmpty() && next != null && MANY.matches(next.lower)) return keep(end) // "on binlerce kişi"
        if (suffix.isEmpty() && next != null) {
            if (next.lower == "virgül" || next.lower == "nokta") {
                // "üç virgül beş" → 3,5; "sıfır virgül sıfır beş" → 0,05; "sekiz yüz iki nokta on bir" → 802.11
                val mark = if (next.lower == "virgül") ',' else '.'
                var k = end + 1
                val zeros = StringBuilder()
                while (at(toks, k)?.lower == "sıfır") { zeros.append('0'); k++ }
                val f = if (at(toks, k) != null) parse(toks, k, scales = false)?.takeIf { it.value > 0 } else null
                if (f != null) {
                    core += "$mark$zeros${f.value}"
                    suffix = f.suffix
                    end = f.end
                    context = true
                    decimal = true
                } else if (zeros.isNotEmpty()) {
                    core += "$mark$zeros"
                    end = k
                    context = true
                    decimal = true
                }
            } else if (next.lower.startsWith("buçuk") && SUFFIX.matches(next.lower.substring(5))) {
                // "iki buçuk milyon" → 2,5 milyon; without a quantity after it, all stays words ("saat on iki buçuk" was above).
                val after = at(toks, end + 1)
                val quantity = percent || (after != null && (stemIn(after.lower, KEPT_SCALES) || isUnit(after)))
                if (next.lower != "buçuk" || !quantity) return keep(end + 1)
                core += ",5"
                end++
                context = true
                decimal = true
            } else if (!context && word(next) != null) {
                // "beş on dakika", "on on beş gün": a range stays words. "yüz on iki kırk beş" goes on.
                val b = parse(toks, end)
                if (b != null && b.value > a.value) return keep(b.end)
            }
        }

        // "bir milyon" → 1 milyon, "üç yüz milyon" → 300 milyon, "iki virgül beş milyar" → 2,5 milyar
        val scale = if (suffix.isEmpty()) at(toks, end)?.takeIf { stemIn(it.lower, KEPT_SCALES) } else null
        val lastScale = a.last.entry.takeIf { a.last.stem in KEPT_SCALES && end == a.end }
        if (lastScale != null && a.value % lastScale.value == 0L && a.value / lastScale.value < 1000) {
            core = "${a.value / lastScale.value} ${toks[end - 1].core}"
            suffix = ""
            context = true
        } else if (scale != null && decimal) {
            core = "$core ${scale.core}"
            end++
        }

        val after = if (suffix.isEmpty()) at(toks, end) else null
        val monthAfter = after?.let(::month)
        if (after != null && ((monthAfter != null && !(bir && monthAfter in MONTH_WORDS)) || (isUnit(after) && !bir))) {
            context = true
        }
        if (lone && after != null && stemIn(after.lower, SPANS)) context = true // "on gün", "on kişi"
        if (!context && !strong) return if (a.bare) null else keep(end)
        return Span(
            start, end,
            toks[start].pre + (if (minus) "-" else "") + (if (percent) "%" else "") + core + apostrophe(suffix) + toks[end - 1].post,
        )
    }

    private fun apostrophe(suffix: String) = if (suffix.isEmpty()) "" else "'$suffix"

    /** Turkish grouping from 10.000 up; years and smaller numbers have none. */
    private fun group(v: Long): String = if (v < 10_000) v.toString() else String.format(Locale.ROOT, "%,d", v).replace(',', '.')
}
