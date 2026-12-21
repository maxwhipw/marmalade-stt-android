package app.marmalade.stt.data

import app.marmalade.stt.install.EngineLanguages
import java.util.Locale

/*
 * "Languages you speak" (#103, the rule shared with Marmalade TTS,
 * Max 2026-11-07; chosen in setup and
 * editable afterwards, Max's ruling 23, #244): who the user is, as an
 * ordered list of languages, from what the phone says and what the user
 * added. Setup, the languages screen and UserLanguageStore read it. Plain
 * functions, unit-tested (UserLanguagesTest); the Android side only reads
 * the signals (AndroidPhoneLanguages).
 */

/** Where a language on the list came from. */
enum class LanguageSource {
    /** Android's per-app language for this app (Settings → Apps → Marmalade STT → Language). */
    APP,

    /** Android's system language list (`LocaleList`), any position. */
    PHONE,

    /** A keyboard-mode subtype of an enabled keyboard (Gboard reports them; FUTO Keyboard doesn't). */
    KEYBOARD,

    /** Added in the app's own list. */
    ADDED,
}

/**
 * What the phone says about the user's languages, as BCP-47 tags in the
 * phone's order. Read by [PhoneLanguages].
 *
 * @property app the per-app language list (empty unless one is set).
 * @property system the whole system language list.
 * @property keyboards the enabled keyboards' keyboard-mode subtypes.
 */
data class LanguageSignals(
    val app: List<String> = emptyList(),
    val system: List<String> = emptyList(),
    val keyboards: List<String> = emptyList(),
)

/** One language on the list: its code ([UserLanguages.primary]) and every source that named it. */
data class UserLanguage(val code: String, val sources: Set<LanguageSource>)

/**
 * One row of the languages screen (#103, Max's layout C2): [code] ticked
 * (on the list) or not, with every source that names it. An unticked row
 * with sources is a phone language the user took off; one without is a
 * language the user can add.
 */
data class LanguageChoice(val code: String, val ticked: Boolean, val sources: Set<LanguageSource>) {
    /** Where the code comes from besides the user: unticking it stores it as excluded. */
    val fromPhone: Boolean get() = sources.any { it != LanguageSource.ADDED }
}

object UserLanguages {

    /** The language when nothing names one (the spec: an empty result means English). */
    const val FALLBACK = "en"

    /**
     * Codes that name no language: undetermined, ISO's codes for no, many
     * and uncoded languages, and the "No language (QWERTY)" keyboard
     * subtype (`zz`, AOSP and its forks).
     */
    private val NO_LANGUAGE = setOf("und", "zxx", "mul", "mis", "zz")

    /** Developer options' pseudo-locales (`LocaleList.isPseudoLocale`): accented English en-XA, mirrored English ar-XB. */
    private val PSEUDO_REGIONS = setOf("XA", "XB")

    /** Chinese read as Cantonese: Max's card H (Hong Kong) and Q1 (Macau, "if it's not clear otherwise"), 2026-12-20. */
    private val CANTONESE_REGIONS = setOf("HK", "MO")

    /**
     * [tag]'s primary language as the engine tables use it
     * ([EngineLanguages.normalize]: `de-AT` → `de`, `iw` → `he`). Cantonese
     * is not Mandarin: `yue`, and Chinese with the Hong Kong or Macau region
     * (`zh-HK`, `zh-Hant-HK`, `zh-MO`, `zh-Hant-MO`), are `yue` (Max's card H
     * and Q1, 2026-12-20), unless the tag itself says Simplified characters
     * (`zh-Hans-HK`, `zh-Hans-MO`): that is Chinese, as are `zh-TW`, `zh-CN`
     * and plain `zh`. Keyboard subtypes' old locale field (`iw_IL`) reads the
     * same.
     */
    fun primary(tag: String): String {
        if (readsAsCantonese(tag)) return "yue"
        return EngineLanguages.normalize(tag)
    }

    /**
     * Chinese with the Hong Kong or Macau region and no Simplified script:
     * Cantonese ([primary]), with Chinese one tap away ([suggested]). Another
     * Chinese elsewhere on the phone (zh-CN beside zh-MO) doesn't change it:
     * that one is on the list too.
     */
    private fun readsAsCantonese(tag: String): Boolean {
        val locale = looseLocale(tag)
        return locale.language == "zh" && locale.country.uppercase() in CANTONESE_REGIONS && !locale.script.equals("Hans", ignoreCase = true)
    }

    /**
     * Languages the phone suggests without the user speaking them for sure,
     * shown unticked (one tap away, Max's card H): Chinese (Mandarin) on a
     * phone whose Chinese reads as Cantonese, unless the phone also names
     * Chinese itself.
     */
    fun suggested(signals: LanguageSignals): List<String> {
        val tags = signals.app + signals.system + signals.keyboards
        if (tags.none(::readsAsCantonese) || tags.any { isLanguage(it) && primary(it) == "zh" }) return emptyList()
        return listOf("zh")
    }

    /**
     * Whether [tag] names a language a row can show (#103 round 7, the cases
     * Marmalade TTS #159 found). Not: the [NO_LANGUAGE] codes, the
     * pseudo-locales, or a code with no name, such as a script-only tag that
     * reads as a language (`Latn`) or a private-use code (`qaa`). The user
     * can still tick any language by hand.
     */
    fun isLanguage(tag: String): Boolean {
        val code = primary(tag)
        if (code.isEmpty() || code in NO_LANGUAGE || looseLocale(tag).country in PSEUDO_REGIONS) return false
        val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
        return name.isNotBlank() && !name.equals(code, ignoreCase = true)
    }

    /**
     * A keyboard subtype's language: its `languageTag`, else its old `locale`
     * string, whichever first [isLanguage]. Keyboards fill these in loosely:
     * `en_US` in the tag, `und` with only the old `iw_IL`, `Locale.toString`'s
     * script form `sr__#Latn`.
     */
    fun keyboardTag(languageTag: String, legacyLocale: String): String? = sequenceOf(languageTag, legacyLocale).firstOrNull(::isLanguage)

    /** `en_US`, `sr__#Latn` or a BCP-47 tag as a [Locale] (the script form keeps only what parses). */
    private fun looseLocale(tag: String): Locale = Locale.forLanguageTag(tag.trim().replace('_', '-'))

    /**
     * The user's languages: the app's language, the system list, the
     * keyboards' languages, then [added], each once at its first place, minus
     * [excluded] (a language the user removed that the phone still names;
     * adding it again wins). [FALLBACK] alone when nothing is left. A language
     * the phone gains later appears by itself: nothing here is a snapshot.
     *
     * [chosen], Settings → Recognition language when one is chosen, leads
     * when it is on the list: the user said that is what they dictate in, and
     * before #103 it alone picked the recommended engine.
     */
    fun merge(
        signals: LanguageSignals,
        added: List<String>,
        excluded: Set<String>,
        chosen: String? = null,
    ): List<UserLanguage> {
        val sources = linkedMapOf<String, MutableSet<LanguageSource>>()
        fun add(tags: List<String>, source: LanguageSource) {
            for (tag in tags) {
                if (!isLanguage(tag)) continue
                val code = primary(tag)
                if (source != LanguageSource.ADDED && code in excluded) continue
                sources.getOrPut(code) { mutableSetOf() } += source
            }
        }
        add(signals.app, LanguageSource.APP)
        add(signals.system, LanguageSource.PHONE)
        add(signals.keyboards, LanguageSource.KEYBOARD)
        add(added, LanguageSource.ADDED)
        if (sources.isEmpty()) return listOf(UserLanguage(FALLBACK, emptySet()))
        val list = sources.map { (code, from) -> UserLanguage(code, from) }
        val lead = chosen?.let(::primary)?.let { code -> list.firstOrNull { it.code == code } } ?: return list
        return listOf(lead) + (list - lead)
    }

    /**
     * The languages screen's rows (Max's layout C2, 2026-11-07): the user's
     * languages in [merge]'s order, each phone language the user took off
     * ([excluded]) in its place but unticked, then [offered] (the others an
     * engine is for, already in display order) unticked. Ticking adds a
     * language, unticking removes it ([LanguageChoice.fromPhone]: excluded).
     */
    fun choices(
        signals: LanguageSignals,
        added: List<String>,
        excluded: Set<String>,
        chosen: String?,
        offered: List<String>,
    ): List<LanguageChoice> {
        val ticked = merge(signals, added, excluded, chosen)
        val all = merge(signals, added, emptySet(), chosen).filter { it.sources.isNotEmpty() } +
            suggested(signals).map { UserLanguage(it, setOf(LanguageSource.PHONE)) }
        val tickedCodes = ticked.map { it.code }.toSet()
        val mine = (ticked.filterNot { t -> all.any { it.code == t.code } }.map { LanguageChoice(it.code, true, it.sources) } +
            all.map { LanguageChoice(it.code, it.code in tickedCodes, it.sources) }).distinctBy { it.code }
        val codes = mine.map { it.code }.toSet()
        return mine + offered.filter { it !in codes }.distinct().map { LanguageChoice(it, false, emptySet()) }
    }

    /**
     * [rows] in the order the screen first showed ([frozen], codes), so a
     * row the user ticks or unticks stays where it is until the screen is
     * opened again. A code [frozen] doesn't have (the phone gained a
     * language meanwhile) goes before the first row that was neither ticked
     * nor the user's then ([frozenMine]: how many leading rows were).
     */
    fun keepOrder(frozen: List<String>, frozenMine: Int, rows: List<LanguageChoice>): List<LanguageChoice> {
        val byCode = rows.associateBy { it.code }
        val kept = frozen.mapNotNull(byCode::get)
        val new = rows.filter { it.code !in frozen }
        val split = frozen.take(frozenMine).count { it in byCode }
        return kept.take(split) + new + kept.drop(split)
    }

    // --- The main language and Recognition language (#244) ----------------------

    /** [languages]' codes an engine is for ([offered], [EngineLanguages.userChoices]), in order. */
    fun offered(languages: List<UserLanguage>, offered: Collection<String>): List<String> {
        val codes = offered.toSet()
        return languages.map { it.code }.filter { it in codes }
    }

    /**
     * The main language of [codes] (the list, a chosen Recognition language
     * first, [merge]): the first an engine is for ([offered]), else the first:
     * the recommendation then falls back to English and says why.
     */
    fun main(codes: List<String>, offered: Collection<String>): String =
        codes.firstOrNull { it in offered.toSet() } ?: codes.firstOrNull() ?: FALLBACK

    /**
     * What Recognition language's Auto stands for (#244, Max's card R): the
     * list's languages an engine is for, in order, the main one first, each
     * as the phone's own tag for it ([phoneTag]: zh-TW keeps Traditional
     * characters, #234) or else its code. Stored as a derived default
     * ([SpeechPrefs.autoLanguages]), never as the user's choice.
     */
    fun autoTags(languages: List<UserLanguage>, signals: LanguageSignals, offered: Collection<String>): List<String> =
        offered(languages, offered).map { code -> phoneTag(code, signals) ?: code }

    /**
     * The tag to ask the recommendation for, for Recognition language [code]
     * (null on Auto: [systemLocale]): the phone's own tag for it when it names
     * one ([signals]: the app's, the system's, the keyboards'), so Chinese
     * listed as zh-TW keeps Traditional characters (#244 review); else
     * [systemLocale].
     */
    fun recommendationTag(code: String?, signals: LanguageSignals, systemLocale: String): String {
        if (code == null) return systemLocale
        if (EngineLanguages.normalize(systemLocale) == code) return systemLocale
        return phoneTag(code, signals) ?: systemLocale
    }

    /**
     * The phone's own tag for [code] ([signals]: the app's, the system's, the
     * keyboards'), or null when none names it. Only a tag the engine tables
     * read as [code] ([EngineLanguages.normalize]): zh-HK is Cantonese on the
     * list, but the tables read it as Chinese, so Cantonese stays `yue`, and
     * Chinese ticked on a Hong Kong or Macau phone is asked for by its tag, Traditional
     * characters, unless the phone names another Chinese.
     */
    fun phoneTag(code: String, signals: LanguageSignals): String? {
        val tags = (signals.app + signals.system + signals.keyboards).filter { isLanguage(it) && EngineLanguages.normalize(it) == code }
        return tags.firstOrNull { primary(it) == code } ?: tags.firstOrNull()
    }
}
