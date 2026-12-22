package app.marmalade.stt.data

import app.marmalade.stt.data.LanguageSource.ADDED
import app.marmalade.stt.data.LanguageSource.APP
import app.marmalade.stt.data.LanguageSource.KEYBOARD
import app.marmalade.stt.data.LanguageSource.PHONE
import app.marmalade.stt.install.EngineLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The user's languages from the phone's signals and the user's changes (#103, the shared spec's section 1). */
class UserLanguagesTest {

    private fun codes(
        signals: LanguageSignals,
        added: List<String> = emptyList(),
        excluded: Set<String> = emptySet(),
        chosen: String? = null,
    ) = UserLanguages.merge(signals, added, excluded, chosen).map { it.code }

    @Test
    fun `the primary language only, with Android's old codes mapped`() {
        assertEquals("de", UserLanguages.primary("de-AT"))
        assertEquals("pt", UserLanguages.primary("pt-BR"))
        assertEquals("he", UserLanguages.primary("iw"))
        assertEquals("he", UserLanguages.primary("iw-IL"))
        assertEquals("id", UserLanguages.primary("in-ID"))
        assertEquals("yi", UserLanguages.primary("ji"))
        // A keyboard subtype's old locale field.
        assertEquals("he", UserLanguages.primary("iw_IL"))
        assertEquals("en", UserLanguages.primary("en_US"))
    }

    @Test
    fun `Cantonese is not Mandarin`() {
        // Max's card H and Q1 (2026-12-20): Cantonese, and Chinese with the Hong Kong or Macau region.
        for (tag in listOf("yue", "yue-HK", "zh-HK", "zh-Hant-HK", "zh_HK", "zh-MO", "zh-Hant-MO", "zh_MO")) {
            assertEquals(tag, "yue", UserLanguages.primary(tag))
        }
        // Chinese like Taiwan and the mainland, and a Hong Kong or Macau tag that says Simplified characters itself.
        for (tag in listOf("zh", "zh-CN", "zh-TW", "zh-Hans", "zh-Hant-TW", "zh-SG", "zh-Hans-HK", "zh-Hans-MO")) {
            assertEquals(tag, "zh", UserLanguages.primary(tag))
        }
        // Mandarin under its own code says so itself, Hong Kong or not (#296).
        for (tag in listOf("cmn", "cmn-Hans-CN", "cmn-Hant-TW", "cmn-Hant-HK")) {
            assertEquals(tag, "zh", UserLanguages.primary(tag))
        }
    }

    @Test
    fun `a Hong Kong phone lists Cantonese, with Chinese one tap away`() {
        val hk = LanguageSignals(system = listOf("zh-HK"))
        assertEquals(listOf("yue"), codes(hk))
        assertEquals(listOf("zh"), UserLanguages.suggested(hk))
        val rows = UserLanguages.choices(hk, emptyList(), emptySet(), null, offered = emptyList())
        assertEquals(listOf(LanguageChoice("yue", true, setOf(PHONE)), LanguageChoice("zh", false, setOf(PHONE))), rows)
        // Ticked, Chinese is added; the phone naming Chinese itself suggests nothing.
        assertEquals(listOf("yue", "zh"), codes(hk, added = listOf("zh")))
        assertEquals(emptyList<String>(), UserLanguages.suggested(LanguageSignals(system = listOf("zh-HK", "zh-TW"))))
        // Macau too (Q1); a Simplified Hong Kong tag is Chinese already.
        assertEquals(listOf("zh"), UserLanguages.suggested(LanguageSignals(system = listOf("zh-MO"))))
        assertEquals(emptyList<String>(), UserLanguages.suggested(LanguageSignals(system = listOf("zh-Hans-HK"))))
        // The phone's own tags: Chinese there is asked for as zh-HK (Traditional); Cantonese has none the tables read.
        assertEquals("zh-HK", UserLanguages.phoneTag("zh", hk))
        assertEquals(null, UserLanguages.phoneTag("yue", hk))
        assertEquals("zh-TW", UserLanguages.phoneTag("zh", LanguageSignals(system = listOf("zh-HK", "zh-TW"))))
    }

    @Test
    fun `the app's language, the whole system list, the keyboards, then the added ones, each once`() {
        val signals = LanguageSignals(
            app = listOf("fr-FR"),
            system = listOf("en-US", "de-DE", "fr-CA", "ja-JP"),
            keyboards = listOf("en-US", "iw_IL", "de-CH"),
        )
        assertEquals(listOf("fr", "en", "de", "ja", "he", "es"), codes(signals, added = listOf("es", "de")))
    }

    @Test
    fun `each language knows every source that named it`() {
        val list = UserLanguages.merge(
            LanguageSignals(app = listOf("en"), system = listOf("en-GB", "de"), keyboards = listOf("en-US", "he")),
            added = listOf("de", "es"),
            excluded = emptySet(),
        )
        assertEquals(
            listOf(
                UserLanguage("en", setOf(APP, PHONE, KEYBOARD)),
                UserLanguage("de", setOf(PHONE, ADDED)),
                UserLanguage("he", setOf(KEYBOARD)),
                UserLanguage("es", setOf(ADDED)),
            ),
            list,
        )
    }

    @Test
    fun `nothing at all means English`() {
        assertEquals(listOf(UserLanguage("en", emptySet())), UserLanguages.merge(LanguageSignals(), emptyList(), emptySet()))
        // Unusable tags count as nothing.
        assertEquals(listOf("en"), codes(LanguageSignals(system = listOf("und", ""), keyboards = listOf(""))))
        // AOSP keyboards' "No language (QWERTY)" subtype is zz.
        assertEquals(listOf("en"), codes(LanguageSignals(system = listOf("en-US"), keyboards = listOf("zz", "zz_ZZ"))))
        // Everything excluded: English too.
        assertEquals(listOf("en"), codes(LanguageSignals(system = listOf("de")), excluded = setOf("de")))
    }

    @Test
    fun `an excluded language stays off while the phone names it, until the user adds it again`() {
        val signals = LanguageSignals(system = listOf("en", "ja"))
        assertEquals(listOf("en"), codes(signals, excluded = setOf("ja")))
        assertEquals(listOf("en", "ja"), codes(signals, added = listOf("ja"), excluded = setOf("ja")))
    }

    @Test
    fun `a language the phone gains later shows up by itself`() {
        val added = listOf("de")
        assertEquals(listOf("en", "de"), codes(LanguageSignals(system = listOf("en")), added))
        assertEquals(listOf("en", "he", "de"), codes(LanguageSignals(system = listOf("en"), keyboards = listOf("he-IL")), added))
    }

    @Test
    fun `a chosen Recognition language leads when it is on the list`() {
        val signals = LanguageSignals(system = listOf("en-US"))
        assertEquals(listOf("he", "en"), codes(signals, added = listOf("he"), chosen = "he"))
        assertEquals(listOf("he", "en"), codes(signals, added = listOf("he"), chosen = "iw"))
        // Taken off the list, it doesn't come back by itself.
        assertEquals(listOf("en"), codes(signals, chosen = "he"))
    }

    // --- The languages screen (Max's layout C2) ---------------------------------

    private val phone = LanguageSignals(system = listOf("en-US", "ja-JP"), keyboards = listOf("en-US"))
    private val offered = listOf("de", "en", "es", "fr", "ja")

    @Test
    fun `the screen lists the user's languages, a phone language taken off unticked in its place, then the others`() {
        assertEquals(
            listOf(
                LanguageChoice("en", true, setOf(PHONE, KEYBOARD)),
                LanguageChoice("ja", false, setOf(PHONE)),
                LanguageChoice("de", false, emptySet()),
                LanguageChoice("es", false, emptySet()),
                LanguageChoice("fr", false, emptySet()),
            ),
            UserLanguages.choices(phone, added = emptyList(), excluded = setOf("ja"), chosen = null, offered = offered),
        )
    }

    @Test
    fun `an added language is ticked among the user's, and leaves the others`() {
        val rows = UserLanguages.choices(phone, added = listOf("de"), excluded = emptySet(), chosen = null, offered = offered)
        assertEquals(listOf("en", "ja", "de", "es", "fr"), rows.map { it.code })
        assertEquals(LanguageChoice("de", true, setOf(ADDED)), rows[2])
        assertFalse(rows[2].fromPhone)
        assertTrue(rows[1].fromPhone)
    }

    @Test
    fun `with every phone language taken off, the English that stands for none is ticked on top`() {
        val rows = UserLanguages.choices(LanguageSignals(system = listOf("de")), emptyList(), setOf("de"), null, offered)
        assertEquals(LanguageChoice("en", true, emptySet()), rows.first())
        assertEquals(LanguageChoice("de", false, setOf(PHONE)), rows[1])
    }

    @Test
    fun `rows keep the order the screen first showed, until it is opened again`() {
        val first = UserLanguages.choices(phone, emptyList(), emptySet(), null, offered)
        val frozen = first.map { it.code }
        // German ticked: fresh, it sits among the user's; kept, it stays where it was, ticked.
        val fresh = UserLanguages.choices(phone, listOf("de"), emptySet(), null, offered)
        val kept = UserLanguages.keepOrder(frozen, frozenMine = 2, rows = fresh)
        assertEquals(frozen, kept.map { it.code })
        assertTrue(kept.single { it.code == "de" }.ticked)
        // English unticked stays on top, unticked.
        val unticked = UserLanguages.keepOrder(frozen, 2, UserLanguages.choices(phone, emptyList(), setOf("en"), null, offered))
        assertEquals(LanguageChoice("en", false, setOf(PHONE, KEYBOARD)), unticked.first())
        // A language the phone gained meanwhile goes after the user's languages.
        val gained = UserLanguages.keepOrder(frozen, 2, UserLanguages.choices(phone.copy(keyboards = listOf("en-US", "he")), emptyList(), emptySet(), null, offered))
        assertEquals(listOf("en", "ja", "he", "de", "es", "fr"), gained.map { it.code })
    }

    // --- The main language and Recognition language (#244) ----------------------

    private val engines = EngineLanguages.userChoices()

    private fun offered(vararg system: String, keyboards: List<String> = emptyList()) =
        UserLanguages.offered(UserLanguages.merge(LanguageSignals(system = system.toList(), keyboards = keyboards), emptyList(), emptySet()), engines)

    @Test
    fun `the list's languages an engine is for, in order, and a list with none has none`() {
        assertEquals(listOf("de", "en"), offered("de-DE", "en-US"))
        assertEquals(listOf("en", "he"), offered("en-GB", keyboards = listOf("iw_IL")))
        assertEquals(listOf("de"), offered("xh", "de-DE").also { check("xh" !in engines) })
        assertEquals(emptyList<String>(), offered("xh"))
    }

    @Test
    fun `the main language is the first an engine is for, else the first`() {
        assertEquals("de", UserLanguages.main(listOf("xh", "de", "en"), engines))
        assertEquals("xh", UserLanguages.main(listOf("xh"), engines))
        assertEquals(UserLanguages.FALLBACK, UserLanguages.main(emptyList(), engines))
    }

    @Test
    fun `Auto stands for the list's languages an engine is for, by the phone's own tags`() {
        val signals = LanguageSignals(system = listOf("el-GR", "xh-ZA", "en-US", "zh-TW"))
        val list = UserLanguages.merge(signals, added = listOf("de"), excluded = emptySet())
        assertEquals(listOf("el-GR", "en-US", "zh-TW", "de"), UserLanguages.autoTags(list, signals, engines))
        // Cantonese from a Hong Kong tag stays yue: the engine tables read zh-HK as Chinese.
        val hk = LanguageSignals(system = listOf("zh-HK"))
        assertEquals(listOf("yue"), UserLanguages.autoTags(UserLanguages.merge(hk, emptyList(), emptySet()), hk, engines))
    }

    @Test
    fun `the recommendation asks for the chosen language by the phone's own tag for it`() {
        val signals = LanguageSignals(system = listOf("en-US", "zh-TW"))
        // Chinese picked on an English phone that also lists Taiwanese Chinese: Traditional characters.
        assertEquals("zh-TW", UserLanguages.recommendationTag("zh", signals, "en-US"))
        // Nothing chosen, or a language the phone doesn't name: the system locale.
        assertEquals("en-US", UserLanguages.recommendationTag(null, signals, "en-US"))
        assertEquals("en-US", UserLanguages.recommendationTag("ja", signals, "en-US"))
        // The system locale's own language keeps its tag.
        assertEquals("zh-TW", UserLanguages.recommendationTag("zh", LanguageSignals(system = listOf("zh-TW")), "zh-TW"))
    }
}
