package app.marmalade.stt.ui.onboarding

import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.LanguageSource.ADDED
import app.marmalade.stt.data.LanguageSource.PHONE
import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertEquals
import org.junit.Test

/** The model step's "Languages you speak" (#244, Max's card R and walkthrough). */
class SetupLanguageTest {

    private val offered = listOf("de", "el", "en", "zh", "yue")

    @Test
    fun `the step's languages are the ticked ones an engine is for, in order`() {
        val rows = listOf(
            LanguageChoice("el", true, setOf(PHONE)),
            LanguageChoice("xh", true, setOf(PHONE)),
            LanguageChoice("en", false, setOf(PHONE)),
            LanguageChoice("ja", true, setOf(ADDED)),
            LanguageChoice("de", false, emptySet()),
        )
        assertEquals(listOf("el"), SetupLanguage.ticked(rows, offered))
        assertEquals(listOf("el", "ja"), SetupLanguage.ticked(rows, offered + "ja"))
    }

    @Test
    fun `also transcribes names the user's other languages the engine has`() {
        val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
        val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
        assertEquals(listOf("en"), SetupLanguage.alsoWrites(ultra, listOf("de", "en"), listOf("de")))
        assertEquals(emptyList<String>(), SetupLanguage.alsoWrites(small, listOf("de", "en"), listOf("en")))
        assertEquals(emptyList<String>(), SetupLanguage.alsoWrites(ultra, listOf("de"), listOf("de")))
        // Picked for both: nothing "also".
        assertEquals(emptyList<String>(), SetupLanguage.alsoWrites(ultra, listOf("de", "en"), listOf("de", "en")))
    }
}
