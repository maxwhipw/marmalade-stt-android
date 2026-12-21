package app.marmalade.stt.data

import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.SttEngineCatalog
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * "Languages you speak" and what Auto stands for stay coherent (#244, Max's
 * cards H and R): Auto is the list, every tick and untick is the user's and
 * sticks, and a Recognition language chosen in Settings is never changed.
 */
class UserLanguageStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val file by lazy { File(tmp.root, "s.preferences_pb") }

    private val settings by lazy { SpeechSettings(stores.open(file)) }

    private val saved = Locale.getDefault()

    @Before
    fun setUp() = Locale.setDefault(Locale.US)

    @After
    fun close() = Locale.setDefault(saved)

    private fun store(vararg system: String, on: SpeechSettings = settings) =
        UserLanguageStore({ LanguageSignals(system = system.toList()) }, on)

    @Test
    fun `a Greek and English phone has both, Auto stands for both, and the recommendation does both`() = runBlocking {
        val store = store("el-GR", "en-US")
        store.syncAuto()
        assertEquals(listOf("el", "en"), store.current())
        assertEquals(listOf("el-GR", "en-US"), settings.current().autoLanguages)
        assertEquals(SpeechPrefs.AUTO, settings.current().recognitionLanguage)
        val recommendation = settings.current().recommendation(8L shl 30)
        for (code in listOf("el", "en")) assertEquals(code, true, EngineLanguages.supports(recommendation.engine, code))
    }

    @Test
    fun `an untick sticks across a refresh, a later setup and process death`() = runBlocking {
        val store = store("el-GR", "en-US")
        store.set(LanguageChoice("en", ticked = true, sources = setOf(LanguageSource.PHONE)), ticked = false)
        assertEquals(listOf("el-GR"), settings.current().autoLanguages)
        store.refresh()
        store.syncAuto()
        assertEquals(listOf("el"), store.current())
        // A new process: a fresh store on the same file.
        stores.close(file)
        val again = SpeechSettings(stores.open(file))
        val reopened = store("el-GR", "en-US", on = again)
        reopened.syncAuto()
        assertEquals(listOf("el"), reopened.current())
        assertEquals(listOf("el-GR"), again.current().autoLanguages)
        // Ticked again, it is back.
        reopened.set(LanguageChoice("en", ticked = false, sources = setOf(LanguageSource.PHONE)), ticked = true)
        assertEquals(listOf("el-GR", "en-US"), again.current().autoLanguages)
    }

    @Test
    fun `a Recognition language chosen in Settings is never changed by the list`() = runBlocking {
        val store = store("en-US", "vi-VN")
        store.setRecognitionLanguage("vi")
        store.refresh()
        store.add("de")
        assertEquals("vi", settings.current().recognitionLanguage)
        // It leads the list, but Auto keeps the list's own order.
        assertEquals(listOf("vi", "en", "de"), store.current())
        assertEquals(listOf("en-US", "vi-VN", "de"), settings.current().autoLanguages)
    }

    @Test
    fun `taking the chosen language off the list sets Auto, which then stands for the rest`() = runBlocking {
        val store = store("en-US", "vi-VN")
        store.setRecognitionLanguage("en")
        store.set(LanguageChoice("en", ticked = true, sources = setOf(LanguageSource.PHONE)), ticked = false)
        assertEquals(SpeechPrefs.AUTO, settings.current().recognitionLanguage)
        assertEquals(listOf("vi"), store.current())
        assertEquals(listOf("vi-VN"), settings.current().autoLanguages)
    }

    @Test
    fun `Detect automatically is never changed`() = runBlocking {
        val store = store("xh-ZA", "de-DE")
        store.setRecognitionLanguage(SpeechPrefs.DETECT)
        store.refresh()
        assertEquals(SpeechPrefs.DETECT, settings.current().recognitionLanguage)
        assertEquals("de", store.main())
    }

    @Test
    fun `a language no engine is for is on the list but not in Auto`() = runBlocking {
        val store = store("xh-ZA", "de-DE", "en-US")
        store.syncAuto()
        assertEquals(listOf("xh", "de", "en"), store.current())
        assertEquals(listOf("de-DE", "en-US"), settings.current().autoLanguages)
        assertEquals("de", store.main())
        // Nothing was stored as the user's: no additions, no Recognition language.
        assertEquals(emptyList<String>(), settings.current().addedLanguages)
        assertEquals(SpeechPrefs.AUTO, settings.current().recognitionLanguage)
    }

    @Test
    fun `a language added joins the list last and Auto`() = runBlocking {
        val store = store("en-US")
        store.add("ja")
        assertEquals(listOf("en", "ja"), store.current())
        assertEquals(listOf("en-US", "ja"), settings.current().autoLanguages)
        assertEquals(SpeechPrefs.AUTO, settings.current().recognitionLanguage)
    }

    /** Card H: a Hong Kong phone means Cantonese at every memory size; Chinese is one tap away. */
    @Test
    fun `a Hong Kong phone means Cantonese at 4 and 8 GB, with Chinese unticked`() = runBlocking {
        Locale.setDefault(Locale.forLanguageTag("zh-HK"))
        for (tag in listOf("zh-HK", "zh-Hant-HK")) for (gib in listOf(4L, 8L)) {
            val where = "$tag, $gib GB"
            settings.setDeviceTotalMem(gib shl 30)
            val store = store(tag)
            store.syncAuto()
            assertEquals(where, listOf("yue"), settings.current().autoLanguages)
            assertEquals(where, listOf("yue"), store.current())
            val rows = UserLanguages.choices(LanguageSignals(system = listOf(tag)), emptyList(), emptySet(), null, emptyList())
            assertEquals(where, listOf(true, false), rows.map { it.ticked })
            assertEquals(where, "zh", rows[1].code)
            val recommendation = settings.current().recommendation(gib shl 30, tag)
            assertEquals(where, "yue", EngineLanguages.normalize(recommendation.language))
        }
    }

    @Test
    fun `Chinese ticked on a Hong Kong phone joins Cantonese and sticks`() = runBlocking {
        Locale.setDefault(Locale.forLanguageTag("zh-HK"))
        val store = store("zh-HK")
        store.set(LanguageChoice("zh", ticked = false, sources = setOf(LanguageSource.PHONE)), ticked = true)
        store.refresh()
        assertEquals(listOf("yue", "zh"), store.current())
        // Chinese by the phone's tag: Traditional characters.
        assertEquals(listOf("yue", "zh-HK"), settings.current().autoLanguages)
    }

    /** Review: Chinese alone on a Hong Kong phone is asked for as zh-HK, Traditional characters, never X-ASR. */
    @Test
    fun `Chinese alone on a Hong Kong phone keeps Traditional characters`() = runBlocking {
        Locale.setDefault(Locale.forLanguageTag("zh-HK"))
        val store = store("zh-HK")
        store.set(LanguageChoice("zh", ticked = false, sources = setOf(LanguageSource.PHONE)), ticked = true)
        store.set(LanguageChoice("yue", ticked = true, sources = setOf(LanguageSource.PHONE)), ticked = false)
        assertEquals(listOf("zh"), store.current())
        assertEquals(listOf("zh-HK"), settings.current().autoLanguages)
        assertNotEquals(SttEngineCatalog.XASR_ZH_EN, settings.current().recommendation(8L shl 30, "zh-HK").engine.id)
    }

    /** Review: setup's last ticked chip stays, checked under the store's lock, so two quick taps can't empty the list. */
    @Test
    fun `setup can't untick the last language, however quick the taps`() = runBlocking {
        val store = store("el-GR", "en-US")
        val greek = LanguageChoice("el", ticked = true, sources = setOf(LanguageSource.PHONE))
        val english = LanguageChoice("en", ticked = true, sources = setOf(LanguageSource.PHONE))
        // Both taps read the chips before either was saved.
        store.set(greek, ticked = false, keepLast = true)
        store.set(english, ticked = false, keepLast = true)
        assertEquals(listOf("en"), store.current())
        assertEquals(setOf("el"), settings.current().excludedLanguages)
        // The languages screen has no such rule.
        store.set(english, ticked = false)
        assertEquals(setOf("el", "en"), settings.current().excludedLanguages)
    }

    /** Max's Q1: Macau like Hong Kong, unless the phone says Simplified itself; another Chinese beside it is on the list too. */
    @Test
    fun `a Macau phone means Cantonese, a Simplified one Chinese, and a mainland locale beside it stays`() = runBlocking {
        Locale.setDefault(Locale.forLanguageTag("zh-MO"))
        for (tag in listOf("zh-MO", "zh-Hant-MO")) {
            store(tag).syncAuto()
            assertEquals(tag, listOf("yue"), settings.current().autoLanguages)
            assertEquals(tag, "yue", EngineLanguages.normalize(settings.current().recommendation(8L shl 30, tag).language))
        }
        store("zh-Hans-MO").syncAuto()
        assertEquals(listOf("zh-Hans-MO"), settings.current().autoLanguages)
        assertEquals(SttEngineCatalog.XASR_ZH_EN, settings.current().recommendation(8L shl 30, "zh-Hans-MO").engine.id)
        // zh-CN beside zh-MO: both the user's, Cantonese first, Chinese ticked (not suggested).
        val both = store("zh-MO", "zh-CN")
        both.syncAuto()
        assertEquals(listOf("yue", "zh"), both.current())
        assertEquals(listOf("yue", "zh-CN"), settings.current().autoLanguages)
        val rows = UserLanguages.choices(LanguageSignals(system = listOf("zh-MO", "zh-CN")), emptyList(), emptySet(), null, emptyList())
        assertEquals(listOf("yue" to true, "zh" to true), rows.map { it.code to it.ticked })
    }

    @Test
    fun `Chinese picked next to a Taiwanese phone language keeps Traditional characters`() {
        val prefs = SpeechPrefs(recognitionLanguage = "zh")
        val tag = UserLanguages.recommendationTag("zh", LanguageSignals(system = listOf("en-US", "zh-TW")), "en-US")
        // X-ASR writes Simplified characters only: recommended for Chinese on an English phone, not here.
        assertEquals(SttEngineCatalog.XASR_ZH_EN, prefs.recommendation(8L shl 30, "en-US").engine.id)
        assertNotEquals(SttEngineCatalog.XASR_ZH_EN, prefs.recommendation(8L shl 30, tag).engine.id)
        assertNotEquals(SttEngineCatalog.XASR_ZH_EN, prefs.setupChoices(prefs.recommendation(8L shl 30, tag), 8L shl 30, tag).recommended.engine.id)
    }
}
