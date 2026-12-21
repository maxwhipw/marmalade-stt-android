package app.marmalade.stt.data

import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.screen.languageName
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The odd values real phones hand the user's languages (#103 round 7, the
 * cases Marmalade TTS #159 found): keyboards' loosely filled subtypes,
 * Developer options' pseudo-locales, tags that name no language. Junk is
 * dropped silently (the user can still tick the language by hand); no row
 * may show a bare code.
 */
class LanguageSignalOddsTest {

    private fun codes(signals: LanguageSignals) = UserLanguages.merge(signals, emptyList(), emptySet()).map { it.code }

    private fun keyboards(vararg subtypes: Pair<String, String>) =
        LanguageSignals(keyboards = subtypes.mapNotNull { (tag, legacy) -> UserLanguages.keyboardTag(tag, legacy) })

    // -- keyboard subtypes ----------------------------------------------------

    @Test
    fun `an empty languageTag falls back to the old locale string`() {
        assertEquals(listOf("en"), codes(keyboards("" to "en_US")))
        assertEquals(listOf("de"), codes(keyboards("" to "de")))
    }

    @Test
    fun `a languageTag written with underscores keeps its language`() {
        assertEquals(listOf("en"), codes(keyboards("en_US" to "")))
        assertEquals(listOf("pt"), codes(keyboards("pt_BR" to "pt_BR")))
    }

    @Test
    fun `the old locale string's script form keeps its language`() {
        assertEquals(listOf("sr"), codes(keyboards("" to "sr__#Latn")))
        assertEquals(listOf("sr"), codes(keyboards("" to "sr_RS_#Latn")))
        assertEquals(listOf("zh"), codes(keyboards("" to "zh_TW_#Hant")))
    }

    @Test
    fun `a languageTag naming no language falls back to the old locale string`() {
        assertEquals(listOf("he"), codes(keyboards("und" to "iw_IL")))
        assertEquals(listOf("de"), codes(keyboards("zz" to "de_DE")))
    }

    @Test
    fun `a subtype naming no language gives nothing`() {
        assertNull(UserLanguages.keyboardTag("", ""))
        assertNull(UserLanguages.keyboardTag("und", ""))
        assertNull(UserLanguages.keyboardTag("zz", "zz"))
    }

    @Test
    fun `odd keyboard values end up as the right languages`() {
        val signals = keyboards(
            "" to "en_US", "" to "sr__#Latn", "zz" to "zz", "" to "zz", "und" to "", "FIL" to "", "" to "yue",
            "pt_BR" to "", "und" to "iw_IL", "en-US" to "en_US",
        )
        assertEquals(listOf("en", "sr", "fil", "yue", "pt", "he"), codes(signals))
    }

    // -- tags that name no language ---------------------------------------------

    @Test
    fun `special codes for no language add none`() {
        val signals = LanguageSignals(system = listOf("en-US", "zz", "qaa", "xx", "mul"), keyboards = listOf("zxx", "mis", "und", "zz-ZZ"))
        assertEquals(listOf("en"), codes(signals))
    }

    @Test
    fun `a script-only tag adds no language`() {
        assertEquals(listOf("sr"), codes(LanguageSignals(system = listOf("Latn", "sr-Latn"), keyboards = listOf("Hant"))))
    }

    @Test
    fun `the pseudo-locales en-XA and ar-XB are no languages`() {
        assertEquals(listOf("de"), codes(LanguageSignals(system = listOf("en-XA", "de-DE"))))
        assertEquals(listOf("en"), codes(LanguageSignals(system = listOf("en-US", "ar-XB"))))
        assertEquals(listOf("ar"), codes(LanguageSignals(system = listOf("ar-XB", "ar-EG"))))
        val onlyPseudo = UserLanguages.merge(LanguageSignals(system = listOf("en-XA", "ar-XB")), emptyList(), emptySet())
        assertEquals("only pseudo-locales: the English fallback", listOf(UserLanguage(UserLanguages.FALLBACK, emptySet())), onlyPseudo)
    }

    @Test
    fun `three-letter codes with names are kept`() {
        assertEquals(listOf("fil", "yue", "haw", "en"), codes(LanguageSignals(system = listOf("fil-PH", "yue-HK", "haw", "en"))))
    }

    @Test
    fun `every language an engine is for is still a language`() {
        val all = SttEngineCatalog.engines.flatMap { EngineLanguages.of(it) }.distinct()
        assertEquals(all, UserLanguages.merge(LanguageSignals(), all, emptySet()).map { it.code })
    }

    @Test
    fun `no language shows a bare code`() {
        val odd = listOf(
            "zz", "und", "en-XA", "ar-XB", "Latn", "Hant", "qaa", "xx", "zxx", "mis", "mul", "EN-us", "fil", "yue",
            "iw", "in", "ji", "sr-Latn", "zh-Hant", "en_US", "sr__#Latn",
        )
        val found = codes(LanguageSignals(system = odd, keyboards = odd))
        for (code in found) assertNotEquals(code, languageName(code, Locale.ENGLISH).lowercase(Locale.ROOT))
        assertEquals(listOf("en", "fil", "yue", "he", "id", "yi", "sr", "zh"), found)
    }
}
