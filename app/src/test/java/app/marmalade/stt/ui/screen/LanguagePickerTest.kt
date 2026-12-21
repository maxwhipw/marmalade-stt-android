package app.marmalade.stt.ui.screen

import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.LanguageSource
import app.marmalade.stt.install.EngineLanguages
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The languages screen (#103, layout C2): which languages it offers and how its search finds them. */
class LanguagePickerTest {

    @Test
    fun `it offers the languages an engine counts for`() {
        val all = LanguagesViewModel.pickable()
        // About 90: Whisper turbo alone offers 89.
        assertTrue(all.size.toString(), all.size in 80..110)
        assertTrue(all.containsAll(listOf("de", "he", "hi", "ja", "yue", "zh")))
        // Every one is offered by a user engine; none outside.
        assertTrue((all - EngineLanguages.userChoices().toSet()).isEmpty())
        // Bengali: turbo can't write it (#108), so no engine.
        assertFalse("bn" in all)
    }

    @Test
    fun `search matches the name in the UI language, the language's own name or its code, without accents`() {
        val codes = listOf("de", "es", "fr", "he", "ja", "zh")
        assertEquals(listOf("de"), LanguagesViewModel.search(codes, "germ", Locale.ENGLISH))
        assertEquals(listOf("de"), LanguagesViewModel.search(codes, "Deutsch", Locale.ENGLISH))
        assertEquals(listOf("es"), LanguagesViewModel.search(codes, "espanol", Locale.ENGLISH))
        assertEquals(listOf("fr"), LanguagesViewModel.search(codes, "FRANÇ", Locale.ENGLISH))
        assertEquals(listOf("he"), LanguagesViewModel.search(codes, "עבר", Locale.ENGLISH))
        assertEquals(listOf("ja"), LanguagesViewModel.search(codes, "ja", Locale.ENGLISH))
        // German names in a German UI.
        assertEquals(listOf("fr"), LanguagesViewModel.search(codes, "franz", Locale.GERMAN))
        assertEquals(codes, LanguagesViewModel.search(codes, "  ", Locale.ENGLISH))
        assertEquals(emptyList<String>(), LanguagesViewModel.search(codes, "klingon", Locale.ENGLISH))
    }

    @Test
    fun `search keeps the rows' order, so the user's own matches come first`() {
        val rows = listOf(
            LanguageChoice("en", true, setOf(LanguageSource.PHONE)),
            LanguageChoice("de", true, setOf(LanguageSource.ADDED)),
            LanguageChoice("da", false, emptySet()),
            LanguageChoice("nl", false, emptySet()),
        )
        // "d": German's code de, Danish's code da, Dutch's own name Nederlands.
        assertEquals(listOf("de", "da", "nl"), LanguagesViewModel.searchRows(rows, "d", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("de"), LanguagesViewModel.searchRows(rows, "Ger", Locale.ENGLISH).map { it.code })
        assertEquals(rows, LanguagesViewModel.searchRows(rows, "", Locale.ENGLISH))
        assertEquals(emptyList<LanguageChoice>(), LanguagesViewModel.searchRows(rows, "klingon", Locale.ENGLISH))
    }
}
