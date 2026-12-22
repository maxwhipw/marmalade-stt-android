package app.marmalade.stt.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.NoiseReduction
import app.marmalade.stt.speech.OrtTuning
import app.marmalade.stt.speech.Patience
import app.marmalade.stt.speech.SessionOptions
import app.marmalade.stt.speech.VoiceIsolation
import app.marmalade.stt.speech.WarmHoldTime
import app.marmalade.stt.speech.turn.TurnDetector
import app.marmalade.stt.textproc.TextEdit
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Which engine runs and with which language hint, as the speech layer reads
 * them from [SpeechPrefs], plus the DataStore round trip of the per-engine
 * language keys (parsed back out of the key names).
 */
class SpeechPrefsTest {

    private val default = SttEngineCatalog.default
    private val granite = SttEngineCatalog.byId("granite-speech-5-470m")!!
    private val turbo = SttEngineCatalog.byId("whisper-turbo")!!
    private val canary = SttEngineCatalog.byId("canary-180m-flash")!!

    @Test
    fun `nothing selected runs the default`() {
        assertEquals(default, SpeechPrefs().activeEngine)
        assertEquals(default, SpeechPrefs(developerEngines = true).activeEngine)
    }

    @Test
    fun `a developer engine runs only while developer engines are shown`() {
        assertEquals(granite, SpeechPrefs(selectedEngineId = granite.id, developerEngines = true).activeEngine)
        // Toggle off: the default runs, but the choice is remembered for later.
        val hidden = SpeechPrefs(selectedEngineId = granite.id, developerEngines = false)
        assertEquals(default, hidden.activeEngine)
        assertEquals(granite.id, hidden.selectedEngineId)
    }

    @Test
    fun `an unknown engine id runs the default`() {
        assertEquals(default, SpeechPrefs(selectedEngineId = "removed-in-an-update", developerEngines = true).activeEngine)
    }

    private val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!
    private val dev = SpeechPrefs(developerEngines = true)

    @Test
    fun `the developer override is the hint while it is an option, else the engine default`() {
        assertEquals("en", dev.languageFor(canary, "en-US"))
        assertEquals("de", dev.copy(engineLanguages = mapOf(canary.id to "de")).languageFor(canary, "en-US"))
        // Japanese isn't one of Canary's languages (a stale or hand-edited value).
        assertEquals("en", dev.copy(engineLanguages = mapOf(canary.id to "ja")).languageFor(canary, "en-US"))
        // Auto-detect is a pick like any other where it is offered, and not where it isn't.
        assertEquals("fr", dev.copy(engineLanguages = mapOf(turbo.id to "fr")).languageFor(turbo, "en-US"))
        assertEquals(LanguageOptions.AUTO, dev.copy(engineLanguages = mapOf(turbo.id to LanguageOptions.AUTO)).languageFor(turbo, "en-US"))
        assertEquals("en", dev.copy(engineLanguages = mapOf(canary.id to LanguageOptions.AUTO)).languageFor(canary, "en-US"))
        // Another engine's pick doesn't leak.
        assertEquals("en", dev.copy(engineLanguages = mapOf(canary.id to "de")).languageFor(turbo, "en-US"))
        // It beats the recognition language.
        assertEquals("fr", dev.copy(recognitionLanguage = "de", engineLanguages = mapOf(turbo.id to "fr")).languageFor(turbo, "en-US"))
    }

    @Test
    fun `the developer override is ignored with developer engines off`() {
        val prefs = SpeechPrefs(engineLanguages = mapOf(nemotron.id to "hi"))
        assertEquals("vi", prefs.languageFor(nemotron, "vi-VN"))
        assertEquals("ar", prefs.copy(recognitionLanguage = "ar").languageFor(nemotron, "en-US"))
    }

    @Test
    fun `a chosen recognition language is the hint where the engine takes it`() {
        val japanese = SpeechPrefs(recognitionLanguage = "ja")
        assertEquals("ja", japanese.languageFor(turbo, "en-US"))
        // Nemotron 3.5 has no Japanese since #37: it detects. Canary has no Japanese and no
        // auto-detect: its default.
        assertEquals(LanguageOptions.AUTO, japanese.languageFor(nemotron, "en-US"))
        assertEquals("en", japanese.languageFor(canary, "en-US"))
        // Nemotron 3.5 takes each of its three languages.
        assertEquals("hi", SpeechPrefs(recognitionLanguage = "hi").languageFor(nemotron, "en-US"))
        assertEquals("ar", SpeechPrefs(recognitionLanguage = "ar").languageFor(nemotron, "en-US"))
        assertEquals("vi", SpeechPrefs(recognitionLanguage = "vi").languageFor(nemotron, "en-US"))
        // Turbo takes the hint for the languages it shares only with Nemotron (#37), Norwegian
        // as the app's "nb" (SherpaBackends sends Whisper "no"), those auto-detect mishears (#108,
        // Telugu among them), and Indonesian (#173); others, such as Persian, fall back to detection.
        // Thai, Tamil and Armenian detect since #127: they were hints only for their token budgets.
        assertEquals("hi", SpeechPrefs(recognitionLanguage = "hi").languageFor(turbo, "en-US"))
        assertEquals("nb", SpeechPrefs(recognitionLanguage = "nb").languageFor(turbo, "en-US"))
        assertEquals("te", SpeechPrefs(recognitionLanguage = "te").languageFor(turbo, "en-US"))
        assertEquals("id", SpeechPrefs(recognitionLanguage = "id").languageFor(turbo, "en-US"))
        for (language in listOf("fa", "th", "ta", "hy")) {
            assertEquals(language, LanguageOptions.AUTO, SpeechPrefs(recognitionLanguage = language).languageFor(turbo, "en-US"))
        }
    }

    @Test
    fun `on Auto with one language every engine that takes it is told it`() {
        val auto = SpeechPrefs()
        val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!
        // #247: all of them, not only Cohere Nano (#205) and GigaAM Multilingual (#208).
        for (engine in listOf(turbo, qwen, nemotron)) assertEquals(engine.id, "hi", auto.languageFor(engine, "hi-IN"))
        assertEquals("de", auto.languageFor(turbo, "de-DE"))
        assertEquals("id", auto.languageFor(turbo, "id-ID"))
        assertEquals("th", auto.languageFor(qwen, "th-TH"))
        assertEquals("ar", SpeechPrefs(autoLanguages = listOf("ar-EG")).languageFor(nemotron, "en-US"))
        // Not one it takes: it detects, or where it can't, its default.
        assertEquals(LanguageOptions.AUTO, auto.languageFor(nemotron, "ja-JP"))
        assertEquals("de", auto.languageFor(canary, "de-DE"))
        assertEquals("en", auto.languageFor(canary, "ja-JP"))
    }

    private val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!

    /** #205: Nano on auto-detect switched language on short phrases; the phone's language prevents it. */
    @Test
    fun `on the phone's language Cohere Nano is told it, when it is one of its 14`() {
        val phone = SpeechPrefs()
        assertEquals("pl", phone.languageFor(nano, "pl-PL"))
        assertEquals("en", phone.languageFor(nano, "en-US"))
        assertEquals("pt", phone.languageFor(nano, "pt-BR"))
        assertEquals("zh", phone.languageFor(nano, "zh-Hant-TW"))
        // Not one of its languages: it detects, as before.
        assertEquals(LanguageOptions.AUTO, phone.languageFor(nano, "sv-SE"))
        // The cleanup follows the hint.
        assertEquals("pl", phone.copy(selectedEngineId = nano.id).cleanupLanguage("pl-PL"))
        // A chosen language still wins, where Nano has it.
        assertEquals("de", SpeechPrefs(recognitionLanguage = "de").languageFor(nano, "pl-PL"))
        assertEquals(LanguageOptions.AUTO, SpeechPrefs(recognitionLanguage = "sv").languageFor(nano, "pl-PL"))
        // The developer override's Auto-detect still detects.
        assertEquals(LanguageOptions.AUTO, dev.copy(engineLanguages = mapOf(nano.id to LanguageOptions.AUTO)).languageFor(nano, "pl-PL"))
    }

    /**
     * #244, Max's card R: Auto stands for the user's languages. With one, the engine is told it (#205, #247);
     * with two or more it detects among them, and an engine that can't detect gets the main one, the first.
     */
    @Test
    fun `on Auto the user's languages decide, one is told, several are detected`() {
        val one = SpeechPrefs(autoLanguages = listOf("pl-PL"))
        // The list wins over the system locale.
        assertEquals("pl", one.languageFor(nano, "en-US"))
        assertEquals("pl", one.languageFor(turbo, "en-US"))
        val two = SpeechPrefs(autoLanguages = listOf("el-GR", "en-US"))
        assertEquals(LanguageOptions.AUTO, two.languageFor(nano, "en-US"))
        assertEquals(LanguageOptions.AUTO, two.languageFor(turbo, "en-US"))
        val germanFirst = SpeechPrefs(autoLanguages = listOf("de-DE", "en-US"))
        assertEquals("de", germanFirst.languageFor(canary, "en-US"))
        // It has no Hebrew: the next of the user's languages it has, not its default (#247).
        assertEquals("de", SpeechPrefs(autoLanguages = listOf("he-IL", "de-DE")).languageFor(canary, "he-IL"))
        // A language chosen in Settings still wins.
        assertEquals("en", two.copy(recognitionLanguage = "en").languageFor(nano, "el-GR"))
    }

    /** #247, sherpa patch 0018: Nano, Whisper and Qwen3 choose among the user's languages only. */
    @Test
    fun `with several languages the engines that can be held to them detect among those`() {
        val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!
        val two = SpeechPrefs(autoLanguages = listOf("pl-PL", "en-US"))
        for (engine in listOf(nano, turbo, qwen)) {
            assertEquals(engine.id, listOf("en", "pl"), two.detectAmongFor(engine))
            assertEquals(engine.id, LanguageOptions.AUTO, two.languageFor(engine, "pl-PL"))
        }
        // The order on the list doesn't matter, so moving a language up reloads nothing.
        assertEquals(two.detectAmongFor(nano), two.copy(autoLanguages = listOf("en-US", "pl-PL")).detectAmongFor(nano))
        // These detect freely: they never name a language, and know others than they are offered for.
        val hindi = SpeechPrefs(autoLanguages = listOf("hi-IN", "en-IN"))
        for (engine in listOf(nemotron, gigaamMl, default)) assertEquals(engine.id, emptyList<String>(), hindi.detectAmongFor(engine))
        assertEquals(LanguageOptions.AUTO, hindi.languageFor(nemotron, "hi-IN"))
        assertEquals(LanguageOptions.AUTO, SpeechPrefs(autoLanguages = listOf("kk-KZ", "en-US")).languageFor(gigaamMl, "kk-KZ"))
    }

    /**
     * #316, sherpa patch 0019: told the wrong language Canary translates, so 1B v2 chooses among the user's
     * languages, on Detect automatically too: it can't choose among all it knows. 180M can't choose at all.
     */
    @Test
    fun `Canary 1B v2 chooses among several languages and is told one everywhere else`() {
        val canary1b = SttEngineCatalog.byId(SttEngineCatalog.CANARY_1B_V2)!!
        val two = SpeechPrefs(autoLanguages = listOf("da-DK", "en-US"))
        assertEquals(LanguageOptions.AUTO, two.languageFor(canary1b, "da-DK"))
        assertEquals(listOf("da", "en"), two.detectAmongFor(canary1b))
        // Picked by hand it is the same: the engine in use doesn't matter.
        assertEquals(listOf("da", "en"), two.copy(selectedEngineId = canary1b.id).let { it.detectAmongFor(it.activeEngine) })
        assertEquals("da", two.copy(selectedEngineId = canary1b.id).cleanupLanguage("da-DK"))
        // Cleanup goes by a language it can write: the first of the user's among the set, not Turkish.
        val turkishFirst = SpeechPrefs(selectedEngineId = canary1b.id, autoLanguages = listOf("tr-TR", "en-US", "da-DK"))
        assertEquals("en", turkishFirst.cleanupLanguage("tr-TR"))
        assertEquals("pl", SpeechPrefs(selectedEngineId = nano.id, autoLanguages = listOf("sv", "pl", "en")).cleanupLanguage("sv-SE"))
        // Only the languages it has count: one left is told, none left gets its default.
        assertEquals(listOf("da", "en"), SpeechPrefs(autoLanguages = listOf("da", "tr", "en")).detectAmongFor(canary1b))
        val one = SpeechPrefs(autoLanguages = listOf("tr-TR", "da-DK"))
        assertEquals("da", one.languageFor(canary1b, "tr-TR"))
        assertEquals(emptyList<String>(), one.detectAmongFor(canary1b))
        assertEquals("en", SpeechPrefs(autoLanguages = listOf("tr-TR", "ja-JP")).languageFor(canary1b, "tr-TR"))
        // Detect automatically: the same for Canary, while the engines that can detect do so freely.
        val detect = two.copy(recognitionLanguage = SpeechPrefs.DETECT)
        assertEquals(LanguageOptions.AUTO, detect.languageFor(canary1b, "da-DK"))
        assertEquals(listOf("da", "en"), detect.detectAmongFor(canary1b))
        for (engine in listOf(nano, turbo, SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!)) {
            assertEquals(engine.id, LanguageOptions.AUTO, detect.languageFor(engine, "da-DK"))
            assertEquals(engine.id, emptyList<String>(), detect.detectAmongFor(engine))
        }
        // One language, a chosen one, a caller's and a developer's: told.
        val told = listOf(
            "da" to SpeechPrefs(autoLanguages = listOf("da-DK")),
            "en" to two.copy(recognitionLanguage = "en"),
            "en" to two.forRequestLanguage("en-GB"),
            "de" to two.copy(developerEngines = true, engineLanguages = mapOf(canary1b.id to "de")),
            "da" to SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT, autoLanguages = listOf("da-DK")),
            "da" to SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT),
        )
        for ((language, prefs) in told) {
            assertEquals(language, prefs.languageFor(canary1b, "da-DK"))
            assertEquals(language, emptyList<String>(), prefs.detectAmongFor(canary1b, "da-DK"))
        }
        assertEquals("de", SpeechPrefs(autoLanguages = listOf("de-DE", "en-US")).languageFor(canary, "de-DE"))
        assertEquals(emptyList<String>(), SpeechPrefs(autoLanguages = listOf("de-DE", "en-US")).detectAmongFor(canary))
    }

    @Test
    fun `a set counts the languages the engine has, and one left is told`() {
        // Nano has no Swedish: of Polish, Swedish and English two are left, of Swedish and Polish one.
        assertEquals(listOf("en", "pl"), SpeechPrefs(autoLanguages = listOf("pl", "sv-SE", "en")).detectAmongFor(nano))
        val one = SpeechPrefs(autoLanguages = listOf("sv-SE", "pl-PL"))
        assertEquals("pl", one.languageFor(nano, "sv-SE"))
        assertEquals(emptyList<String>(), one.detectAmongFor(nano))
        // None left: it detects, as with one language it doesn't have.
        val none = SpeechPrefs(autoLanguages = listOf("sv-SE", "fi-FI"))
        assertEquals(LanguageOptions.AUTO, none.languageFor(nano, "sv-SE"))
        assertEquals(emptyList<String>(), none.detectAmongFor(nano))
        // Two tags of one language are one language.
        val portuguese = SpeechPrefs(autoLanguages = listOf("pt-BR", "pt-PT"))
        assertEquals("pt", portuguese.languageFor(nano, "pt-BR"))
        assertEquals(emptyList<String>(), portuguese.detectAmongFor(nano))
    }

    /** Turbo has hints for some languages only; a set of one tells it the others. */
    @Test
    fun `one language the engine has no hint for is a set of one`() {
        for (language in listOf("th-TH" to "th", "yue" to "yue", "cs-CZ" to "cs")) {
            val (tag, code) = language
            for (prefs in listOf(SpeechPrefs(), SpeechPrefs(autoLanguages = listOf(tag)))) {
                assertEquals(tag, LanguageOptions.AUTO, prefs.languageFor(turbo, tag))
                assertEquals(tag, listOf(code), prefs.detectAmongFor(turbo, tag))
            }
        }
        // With a hint, that is enough; a language turbo doesn't write (Bengali) leaves it detecting freely.
        assertEquals(emptyList<String>(), SpeechPrefs().detectAmongFor(turbo, "de-DE"))
        assertEquals(emptyList<String>(), SpeechPrefs().detectAmongFor(turbo, "bn-IN"))
        // Two languages, one of them turbo's: that one.
        assertEquals(listOf("th"), SpeechPrefs(autoLanguages = listOf("bn-IN", "th-TH")).detectAmongFor(turbo, "bn-IN"))
        // An app asking for Thai may be a keyboard's guess: a hint would hold English to Thai (#127).
        assertEquals(emptyList<String>(), SpeechPrefs().forRequestLanguage("th-TH").detectAmongFor(turbo, "en-US"))
    }

    @Test
    fun `Detect automatically, a chosen language and a developer's override know no set`() {
        val two = SpeechPrefs(autoLanguages = listOf("pl-PL", "en-US"))
        assertEquals(emptyList<String>(), two.copy(recognitionLanguage = SpeechPrefs.DETECT).detectAmongFor(nano))
        assertEquals(emptyList<String>(), two.copy(recognitionLanguage = "pl").detectAmongFor(nano))
        assertEquals(emptyList<String>(), two.forRequestLanguage("pl-PL").detectAmongFor(nano))
        val override = two.copy(developerEngines = true, engineLanguages = mapOf(nano.id to LanguageOptions.AUTO))
        assertEquals(emptyList<String>(), override.detectAmongFor(nano))
        assertEquals(listOf("en", "pl"), override.detectAmongFor(turbo))
    }

    @Test
    fun `on Auto the spoken language is the list's first, else the system's`() {
        assertEquals("el", SpeechPrefs(autoLanguages = listOf("el-GR", "en-US")).spokenLanguage("en-US"))
        assertEquals("yue", SpeechPrefs(autoLanguages = listOf("yue")).spokenLanguage("zh-HK"))
        assertEquals("ja", SpeechPrefs(recognitionLanguage = "ja", autoLanguages = listOf("el-GR")).spokenLanguage("de-DE"))
    }

    @Test
    fun `Detect automatically detects wherever the engine can`() {
        val detect = SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT)
        assertEquals(LanguageOptions.AUTO, detect.languageFor(nano, "pl-PL"))
        assertEquals(LanguageOptions.AUTO, detect.languageFor(turbo, "de-DE"))
        assertEquals(LanguageOptions.AUTO, detect.languageFor(nemotron, "hi-IN"))
        // Canary can't detect: the phone's language where it has it, else its default.
        assertEquals("de", detect.languageFor(canary, "de-DE"))
        assertEquals("en", detect.languageFor(canary, "ja-JP"))
        assertEquals("", detect.languageFor(default, "pl-PL"))
        // The language the user speaks is still the phone's, for the recommendation and cleanup.
        assertNull(detect.chosenLanguage)
        assertEquals("pl", detect.spokenLanguage("pl-PL"))
        assertEquals("pl", detect.copy(selectedEngineId = nano.id).cleanupLanguage("pl-PL"))
    }

    private val gigaamMl = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_MULTILINGUAL)!!

    /** #208: on auto-detect, short Uzbek phrases came out in Cyrillic 29 times in 697; with Uzbek set, none. */
    @Test
    fun `on the phone's language GigaAM Multilingual is told it, when it is one of its nine`() {
        val phone = SpeechPrefs()
        for (lang in listOf("kk", "ky", "uz", "be", "tg", "az", "hy", "ka", "ru")) {
            assertEquals(lang, phone.languageFor(gigaamMl, "$lang-XX"))
        }
        assertEquals("uz", phone.languageFor(gigaamMl, "uz-Latn-UZ"))
        // It transcribes Polish and English too, on its auto slot: no hint there.
        assertEquals(LanguageOptions.AUTO, phone.languageFor(gigaamMl, "pl-PL"))
        assertEquals(LanguageOptions.AUTO, phone.languageFor(gigaamMl, "en-US"))
        assertEquals(LanguageOptions.AUTO, SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT).languageFor(gigaamMl, "kk-KZ"))
        assertEquals("ru", SpeechPrefs(recognitionLanguage = "ru").languageFor(gigaamMl, "kk-KZ"))
    }

    @Test
    fun `engines without language options get no hint`() {
        assertEquals("", SpeechPrefs().languageFor(default, "de-DE"))
        assertEquals("", SpeechPrefs(recognitionLanguage = "de").languageFor(default, "en-US"))
        assertEquals("", dev.copy(engineLanguages = mapOf(granite.id to "de")).languageFor(granite, "en-US"))
    }

    @Test
    fun `the spoken language is the chosen one, else the system's`() {
        assertEquals("pt", SpeechPrefs().spokenLanguage("pt-BR"))
        assertEquals("nb", SpeechPrefs().spokenLanguage("no-NO"))
        assertEquals("ja", SpeechPrefs(recognitionLanguage = "ja").spokenLanguage("de-DE"))
    }

    /** #127: Whisper's token budget on auto-detect goes by the spoken language; with a hint, by the hint. */
    @Test
    fun `turbo on auto-detect budgets for the spoken language, other engines and hints need none`() {
        assertEquals("ta", SpeechPrefs().budgetLanguageFor(turbo, "ta-IN"))
        assertEquals("ta", SpeechPrefs(recognitionLanguage = "ta").budgetLanguageFor(turbo, "en-US"))
        assertEquals("th", SpeechPrefs().forRequestLanguage("th-TH").budgetLanguageFor(turbo, "en-US"))
        assertEquals("ja", SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT).budgetLanguageFor(turbo, "ja-JP"))
        assertEquals("ja", SpeechPrefs(autoLanguages = listOf("ja-JP", "en-US")).budgetLanguageFor(turbo, "ja-JP"))
        // Languages whose budget never passes 224 (none, or English's) change nothing, so set nothing: a
        // different budget language reloads the engine.
        assertEquals("", SpeechPrefs().budgetLanguageFor(turbo, "de-DE"))
        assertEquals("", SpeechPrefs().budgetLanguageFor(turbo, "en-US"))
        assertEquals("", SpeechPrefs().forRequestLanguage("fa-IR").budgetLanguageFor(turbo, "en-US"))
        // Hinted, the budget is the hint's (Telugu, Hindi).
        assertEquals("", SpeechPrefs(recognitionLanguage = "te").budgetLanguageFor(turbo, "ta-IN"))
        assertEquals("", SpeechPrefs().forRequestLanguage("hi-IN").budgetLanguageFor(turbo, "ta-IN"))
        assertEquals("", dev.copy(engineLanguages = mapOf(turbo.id to "gu")).budgetLanguageFor(turbo, "ta-IN"))
        // Not Whisper: no budget.
        assertEquals("", SpeechPrefs().budgetLanguageFor(nemotron, "ta-IN"))
        assertEquals("", SpeechPrefs(recognitionLanguage = "ta").budgetLanguageFor(default, "en-US"))
    }

    /** #209: Cohere runs clean unless Remove filler words is off where it applies (English). */
    @Test
    fun `Cohere decodes clean by default, verbatim only with Remove filler words off in English`() {
        // The Nano: release builds don't carry the 2B (OFFER_COHERE_2); the rule goes by family.
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        assertTrue(SpeechPrefs().removeFillers)
        assertFalse(SpeechPrefs().cohereVerbatimFor(nano, "en-US"))
        assertFalse(SpeechPrefs().cohereVerbatimFor(nano, "de-DE"))
        val off = SpeechPrefs(removeFillers = false)
        assertTrue(off.cohereVerbatimFor(nano, "en-US"))
        assertTrue(off.cohereVerbatimFor(nano, "en-GB"))
        // The switch is greyed out for other languages: clean there, whatever it was left at.
        assertFalse(off.cohereVerbatimFor(nano, "de-DE"))
        assertFalse(off.copy(recognitionLanguage = "fr").cohereVerbatimFor(nano, "en-US"))
        assertFalse(off.forRequestLanguage("ja-JP").cohereVerbatimFor(nano, "en-US"))
        assertTrue(off.forRequestLanguage("en-AU").cohereVerbatimFor(nano, "de-DE"))
        // Other engines have no such mode: the switch never reloads them.
        assertFalse(off.cohereVerbatimFor(turbo, "en-US"))
        assertFalse(off.cohereVerbatimFor(default, "en-US"))
    }

    // ---- End of speech (#43) ------------------------------------------------

    @Test
    fun `defaults - keyboard and other apps Smart Turn at Normal, Dictate Pause, over, 1_2 s`() {
        val prefs = SpeechPrefs()
        // Max 2026-12-19 (#235): a keyboard tap stops on its own at the end of speech.
        assertEquals(EndOfDictation.SMART_TURN, prefs.keyboardEnd)
        assertEquals("Settings lists the default first", EndOfDictation.SMART_TURN, SpeechPrefs.KEYBOARD_ENDS.first())
        assertEquals(EndOfDictation.SMART_TURN, prefs.appsEnd)
        assertEquals(Patience.NORMAL, prefs.patience)
        assertEquals(listOf("over"), prefs.endWords)
        assertEquals(1.2f, prefs.minSilenceSeconds)
        assertEquals(1.2f, SessionOptions.DEFAULT_MIN_SILENCE_SECONDS)
        assertEquals(EndOfDictation.PAUSE, prefs.endFor(ListenSurface.DICTATE))
        assertEquals(EndOfDictation.SMART_TURN, prefs.endFor(ListenSurface.KEYBOARD))
        assertEquals(EndOfDictation.SMART_TURN, prefs.endFor(ListenSurface.APPS))
    }

    @Test
    fun `the keyboard allows all four ends, other apps never Tap to stop, Dictate is always Pause`() {
        assertEquals(EndOfDictation.entries.toSet(), SpeechPrefs.KEYBOARD_ENDS.toSet())
        assertEquals(listOf(EndOfDictation.SMART_TURN, EndOfDictation.PAUSE, EndOfDictation.END_WORD), SpeechPrefs.APPS_ENDS)
        for (mode in EndOfDictation.entries) {
            val prefs = SpeechPrefs(keyboardEnd = mode, appsEnd = mode)
            assertEquals(mode, prefs.endFor(ListenSurface.KEYBOARD))
            assertEquals(if (mode == EndOfDictation.TAP_STOP) EndOfDictation.SMART_TURN else mode, prefs.endFor(ListenSurface.APPS))
            assertEquals(EndOfDictation.PAUSE, prefs.endFor(ListenSurface.DICTATE))
        }
    }

    @Test
    fun `other apps' short commands get Pause until the user chooses an end for other apps`() {
        // #120 (Max, 2026-10-25): Waze-style commands and searches end with Auto-stop, longer speech with Smart Turn.
        val defaults = SpeechPrefs()
        assertEquals(EndOfDictation.PAUSE, defaults.endFor(ListenSurface.APPS, shortCommand = true))
        assertEquals(EndOfDictation.SMART_TURN, defaults.endFor(ListenSurface.APPS))
        // The keyboard and Dictate never see one.
        assertEquals(EndOfDictation.SMART_TURN, defaults.endFor(ListenSurface.KEYBOARD, shortCommand = true))
        assertEquals(EndOfDictation.PAUSE, defaults.endFor(ListenSurface.DICTATE, shortCommand = true))
        // A choice the user made wins, Smart Turn and End word included.
        for (mode in SpeechPrefs.APPS_ENDS) {
            val chosen = SpeechPrefs(appsEnd = mode, appsEndChosen = true)
            assertEquals(mode, chosen.endFor(ListenSurface.APPS, shortCommand = true))
            assertEquals(mode, chosen.endFor(ListenSurface.APPS))
        }
        // No Smart Turn detector for a short command's session.
        val detector = TurnDetector { 1f }
        defaults.sessionOptions(ListenSurface.APPS, shortCommand = true, turnDetector = detector).let {
            assertEquals(EndOfDictation.PAUSE, it.end)
            assertNull(it.turnDetector)
        }
        assertEquals(detector, defaults.sessionOptions(ListenSurface.APPS, turnDetector = detector).turnDetector)
    }

    @Test
    fun `a stored end is read only when the surface allows it, else its default`() {
        assertEquals(EndOfDictation.END_WORD, SpeechPrefs.endFrom("END_WORD", SpeechPrefs.KEYBOARD_ENDS))
        assertEquals(EndOfDictation.SMART_TURN, SpeechPrefs.endFrom(null, SpeechPrefs.KEYBOARD_ENDS))
        assertEquals(EndOfDictation.SMART_TURN, SpeechPrefs.endFrom("SOMETHING_NEW", SpeechPrefs.KEYBOARD_ENDS))
        assertEquals(EndOfDictation.TAP_STOP, SpeechPrefs.endFrom("TAP_STOP", SpeechPrefs.KEYBOARD_ENDS))
        assertEquals(EndOfDictation.PAUSE, SpeechPrefs.endFrom("PAUSE", SpeechPrefs.APPS_ENDS))
        assertEquals(EndOfDictation.SMART_TURN, SpeechPrefs.endFrom(null, SpeechPrefs.APPS_ENDS))
        assertEquals(EndOfDictation.SMART_TURN, SpeechPrefs.endFrom("TAP_STOP", SpeechPrefs.APPS_ENDS))
        assertEquals(Patience.RELAXED, SpeechPrefs.patienceFrom("RELAXED"))
        assertEquals(Patience.NORMAL, SpeechPrefs.patienceFrom(null))
        assertEquals(Patience.NORMAL, SpeechPrefs.patienceFrom("SLEEPY"))
    }

    @Test
    fun `stored end words are one per line, normalised, never empty`() {
        assertEquals(listOf("over", "send it"), SpeechPrefs.endWordsFrom(" Over \nsend  it\n\nOVER"))
        assertEquals(listOf("over"), SpeechPrefs.endWordsFrom(null))
        assertEquals(listOf("over"), SpeechPrefs.endWordsFrom(" \n "))
    }

    @Test
    fun `session options follow the surface`() {
        val prefs = SpeechPrefs(
            keyboardEnd = EndOfDictation.END_WORD,
            appsEnd = EndOfDictation.PAUSE,
            patience = Patience.RELAXED,
            minSilenceSeconds = 0.7f,
            endWords = listOf("send it"),
        )
        assertEquals(EndOfDictation.PAUSE, prefs.sessionOptions(ListenSurface.DICTATE).end)
        assertEquals(EndOfDictation.END_WORD, prefs.sessionOptions(ListenSurface.KEYBOARD).end)
        assertEquals(EndOfDictation.PAUSE, prefs.sessionOptions(ListenSurface.APPS).end)
        for (surface in ListenSurface.entries) {
            val options = prefs.sessionOptions(surface)
            assertEquals(0.7f, options.minSilenceSeconds)
            assertEquals(listOf("send it"), options.endWords)
            assertEquals(Patience.RELAXED, options.patience)
        }
        // The detector goes only to Smart Turn sessions: never Dictate.
        val detector = TurnDetector { 1f }
        val smart = SpeechPrefs(keyboardEnd = EndOfDictation.SMART_TURN)
        assertEquals(detector, smart.sessionOptions(ListenSurface.KEYBOARD, turnDetector = detector).turnDetector)
        assertEquals(detector, smart.sessionOptions(ListenSurface.APPS, turnDetector = detector).turnDetector)
        assertNull(smart.sessionOptions(ListenSurface.DICTATE, turnDetector = detector).turnDetector)
        assertNull(SpeechPrefs(keyboardEnd = EndOfDictation.TAP_STOP).sessionOptions(ListenSurface.KEYBOARD, turnDetector = detector).turnDetector)
    }

    @Test
    fun `sessions run noise reduction only with its model, by the language the engine writes (169)`() {
        val en = SpeechPrefs(recognitionLanguage = "en")
        val fr = SpeechPrefs(recognitionLanguage = "fr")
        assertFalse(SessionOptions().noiseReduction)
        // Off by default: no model ships yet, so not even English gets it.
        for (surface in ListenSurface.entries) assertFalse(en.sessionOptions(surface).noiseReduction)
        assertFalse(en.noiseReduction)
        val model = tmp.newFile("df3_stream.onnx")
        try {
            NoiseReduction.modelFile = model
            for (surface in ListenSurface.entries) {
                assertTrue(en.sessionOptions(surface).noiseReduction)
                assertFalse(fr.sessionOptions(surface).noiseReduction)
            }
            // A caller's language counts for its request.
            assertFalse(en.forRequestLanguage("fr-FR").noiseReduction)
            assertTrue(fr.forRequestLanguage("en-GB").noiseReduction)
        } finally {
            NoiseReduction.modelFile = null
        }
    }

    @Test
    fun `sessions run voice isolation only with both models, for English, on a fast enough phone (188)`() {
        val en = SpeechPrefs(recognitionLanguage = "en", deviceProbeMs = 282) // a Pixel 6a
        val fr = SpeechPrefs(recognitionLanguage = "fr", deviceProbeMs = 282)
        assertFalse(SessionOptions().voiceIsolation)
        for (surface in ListenSurface.entries) assertFalse(en.sessionOptions(surface).voiceIsolation)
        assertFalse(en.voiceIsolation)
        val df3 = tmp.newFile("df3_stream.onnx")
        val x7 = tmp.newFolder("x7")
        File(x7, VoiceIsolation.ENROLL_FILE).writeText("x")
        File(x7, VoiceIsolation.CHUNK_FILE).writeText("x")
        try {
            VoiceIsolation.modelDir = x7
            assertFalse("not without noise reduction's model", en.voiceIsolation)
            NoiseReduction.modelFile = df3
            for (surface in ListenSurface.entries) {
                assertTrue(en.sessionOptions(surface).voiceIsolation)
                assertFalse(fr.sessionOptions(surface).voiceIsolation)
            }
            assertTrue(fr.forRequestLanguage("en-GB").voiceIsolation)
            assertFalse(en.forRequestLanguage("es").voiceIsolation) // es gets DF3, not isolation
            assertTrue(en.forRequestLanguage("es").noiseReduction)
            assertFalse("speed not measured", en.copy(deviceProbeMs = null).voiceIsolation)
            assertFalse("a phone three times slower than a 6a", en.copy(deviceProbeMs = 850).voiceIsolation)
        } finally {
            NoiseReduction.modelFile = null
            VoiceIsolation.modelDir = null
        }
    }

    @Test
    fun `Smart Turn without its model runs as Pause with the slider, with it the VAD proposes at the patience's pause`() {
        val without = SpeechPrefs(minSilenceSeconds = 1.3f).sessionOptions(ListenSurface.APPS)
        assertEquals(EndOfDictation.PAUSE, without.effectiveEnd)
        assertEquals(1.3f, without.vadMinSilenceSeconds)
        for (patience in Patience.entries) {
            val with = SpeechPrefs(minSilenceSeconds = 1.3f, patience = patience).sessionOptions(ListenSurface.APPS) { 0f }
            assertEquals(EndOfDictation.SMART_TURN, with.effectiveEnd)
            assertEquals(patience.proposeSeconds, with.vadMinSilenceSeconds)
        }
        for (mode in listOf(EndOfDictation.END_WORD, EndOfDictation.TAP_STOP)) {
            val options = SpeechPrefs(keyboardEnd = mode, minSilenceSeconds = 1.3f).sessionOptions(ListenSurface.KEYBOARD)
            assertEquals(1.3f, options.vadMinSilenceSeconds)
        }
        assertEquals(1.3f, SpeechPrefs(minSilenceSeconds = 1.3f).sessionOptions(ListenSurface.DICTATE) { 0f }.vadMinSilenceSeconds)
    }

    @Test
    fun `the Smart Turn model is warmed up while any surface uses it`() {
        assertTrue(SpeechPrefs().usesSmartTurn) // other apps, by default
        assertTrue(SpeechPrefs(appsEnd = EndOfDictation.PAUSE, keyboardEnd = EndOfDictation.SMART_TURN).usesSmartTurn)
        assertTrue("the keyboard, by default (#235)", SpeechPrefs(appsEnd = EndOfDictation.PAUSE).usesSmartTurn)
        assertFalse(SpeechPrefs(appsEnd = EndOfDictation.PAUSE, keyboardEnd = EndOfDictation.TAP_STOP).usesSmartTurn)
    }

    @Test
    fun `usesEndWord is true only while a surface ends at an end word`() {
        assertFalse(SpeechPrefs().usesEndWord)
        assertTrue(SpeechPrefs(keyboardEnd = EndOfDictation.END_WORD).usesEndWord)
        assertTrue(SpeechPrefs(appsEnd = EndOfDictation.END_WORD).usesEndWord)
        // Tap to stop isn't an Other-apps choice: it reads as Smart Turn there.
        assertFalse(SpeechPrefs(keyboardEnd = EndOfDictation.PAUSE, appsEnd = EndOfDictation.TAP_STOP).usesEndWord)
    }

    @Test
    fun `the cleanup language is the spoken one for an engine without a hint`() {
        assertEquals("de", SpeechPrefs().cleanupLanguage("de-DE"))
        assertEquals("en", SpeechPrefs(recognitionLanguage = "en").cleanupLanguage("de-DE"))
        assertEquals("ja", SpeechPrefs(recognitionLanguage = "ja").cleanupLanguage("en-US"))
    }

    @Test
    fun `an English-only engine cleans up as English whatever the phone's language`() {
        assertEquals("en", SpeechPrefs(selectedEngineId = "parakeet-tdt-110m-en").cleanupLanguage("de-DE"))
        assertEquals("en", dev.copy(selectedEngineId = granite.id, recognitionLanguage = "fr").cleanupLanguage("fr-FR"))
    }

    @Test
    fun `an engine's language hint is the cleanup language`() {
        val onCanary = dev.copy(selectedEngineId = canary.id)
        assertEquals("de", onCanary.cleanupLanguage("de-DE"))
        // Canary can't do Japanese, so it runs (and writes) English.
        assertEquals("en", onCanary.cleanupLanguage("ja-JP"))
        assertEquals("fr", onCanary.copy(engineLanguages = mapOf(canary.id to "fr")).cleanupLanguage("en-US"))
        // Whisper turbo on Auto detects the language: fall back to the spoken one.
        val onTurbo = dev.copy(selectedEngineId = turbo.id)
        assertEquals("de", onTurbo.cleanupLanguage("de-DE"))
        assertEquals("es", onTurbo.copy(recognitionLanguage = "es").cleanupLanguage("en-US"))
    }

    @Test
    fun `English heard on a Japanese phone stays plain English`() {
        // Ultra takes no hint and turbo on Auto detects: both clean up in the phone's Japanese (#60).
        for (prefs in listOf(SpeechPrefs(), dev.copy(selectedEngineId = turbo.id))) {
            val language = prefs.cleanupLanguage("ja-JP")
            assertEquals("ja", language)
            val pipeline = TextPipeline(TextProcConfig(language = language, lowerCaseLatin = prefs.activeEngine.lowerCaseLatin))
            assertEquals(TextEdit(0, "The app is ok"), pipeline.process("the app is ok"))
            assertEquals(TextEdit(0, " And it was great"), pipeline.process("and it was great", "東京。"))
        }
    }

    @Test
    fun `cleanupLanguageFor is the cleanup language with that engine active, whatever is selected`() {
        val onCanary = dev.copy(selectedEngineId = canary.id)
        // Canary on a German phone writes German; an English-only engine would write English.
        assertEquals("de", onCanary.cleanupLanguage("de-DE"))
        assertEquals("en", onCanary.cleanupLanguageFor(granite, "de-DE"))
        assertEquals(onCanary.copy(selectedEngineId = turbo.id).cleanupLanguage("de-DE"), onCanary.cleanupLanguageFor(turbo, "de-DE"))
        assertEquals(onCanary.cleanupLanguage("de-DE"), onCanary.cleanupLanguageFor(canary, "de-DE"))
    }

    @Test
    fun `a caller's language is the hint and the cleanup language for its request only`() {
        val onNemotron = SpeechPrefs(selectedEngineId = nemotron.id)
        val request = onNemotron.forRequestLanguage("hi-IN")
        assertEquals("hi", request.languageFor(nemotron, "en-US"))
        assertEquals("hi", request.cleanupLanguage("en-US"))
        // The stored settings are untouched: back on Auto, Nemotron detects.
        assertEquals(LanguageOptions.AUTO, onNemotron.languageFor(nemotron, "en-US"))
        // It beats a chosen recognition language and a developer override.
        val pinned = dev.copy(selectedEngineId = turbo.id, recognitionLanguage = "fr", engineLanguages = mapOf(turbo.id to "es"))
        assertEquals("ja", pinned.forRequestLanguage("ja").languageFor(turbo, "en-US"))
        // An English-only engine still writes English.
        assertEquals("en", SpeechPrefs(selectedEngineId = "parakeet-tdt-110m-en").forRequestLanguage("de").cleanupLanguage("de-DE"))
    }

    @Test
    fun `a new recommendation pins the installed engine running on the old one`() {
        val tiny = "parakeet-tdt-110m-en"
        val nemotronId = nemotron.id
        val onTiny = SpeechPrefs(recommendedEngineId = tiny)
        // 110M runs as the recommendation and is installed: pinned before Nemotron takes over.
        assertEquals(tiny, onTiny.engineToPin(nemotronId) { it == tiny })
        // Not installed: nothing to keep.
        assertNull(onTiny.engineToPin(nemotronId) { false })
        // The user picked one, or the recommendation doesn't change: nothing to do.
        assertNull(onTiny.copy(selectedEngineId = tiny).engineToPin(nemotronId) { true })
        assertNull(onTiny.engineToPin(tiny) { true })
        // No recommendation yet: the default runs, and is pinned if installed.
        assertEquals(default.id, SpeechPrefs().engineToPin(nemotronId) { true })
        // A developer pick hidden while Developer engines are off stays the selection (#89).
        assertNull(onTiny.copy(selectedEngineId = "granite-speech-5-470m").engineToPin(nemotronId) { true })
    }

    // ---- DataStore round trip ---------------------------------------------

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    /** A new DataStore on the same file, as after a process restart. */
    private fun openStore(): DataStore<Preferences> = stores.open(File(tmp.root, "settings.preferences_pb"))

    @Test
    fun `selection, developer toggle and per-engine languages survive a restart`() = runBlocking {
        val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!! // takes a language hint
        val granite = SttEngineCatalog.byId("granite-speech-5-470m")!! // a developer engine
        val settings = SpeechSettings(openStore())
        settings.setDeveloperEngines(true)
        settings.setSelectedEngine(granite.id)
        settings.setEngineLanguage(qwen.id, "fr")
        settings.setEngineLanguage(canary.id, "de")
        settings.setEngineLanguage(qwen.id, LanguageOptions.AUTO)
        settings.setRecognitionLanguage("ja")

        val prefs = SpeechSettings(openStore()).current()
        assertEquals("ja", prefs.recognitionLanguage)
        assertEquals(granite, prefs.activeEngine)
        // Only the engine_language_ keys, by engine id; the last write wins, "" included.
        assertEquals(mapOf(qwen.id to LanguageOptions.AUTO, canary.id to "de"), prefs.engineLanguages)
        assertEquals(LanguageOptions.AUTO, prefs.languageFor(qwen, "en-US"))
        assertEquals("de", prefs.languageFor(canary, "en-US"))

        SpeechSettings(openStore()).setDeveloperEngines(false)
        assertEquals(default, SpeechSettings(openStore()).current().activeEngine)
    }

    @Test
    fun `the recognition language survives a restart, and an old explicit Auto reads as Detect`() = runBlocking {
        val key = stringPreferencesKey("recognition_language")
        // Never touched: the phone's language.
        assertEquals(SpeechPrefs.AUTO, SpeechSettings(openStore()).current().recognitionLanguage)
        // Before #205 picking "Auto" stored "": that user keeps auto-detect.
        openStore().edit { it[key] = "" }
        assertEquals(SpeechPrefs.DETECT, SpeechSettings(openStore()).current().recognitionLanguage)
        SpeechSettings(openStore()).setRecognitionLanguage(SpeechPrefs.AUTO)
        assertEquals(SpeechPrefs.AUTO, SpeechSettings(openStore()).current().recognitionLanguage)
        assertNull(openStore().data.first()[key])
        SpeechSettings(openStore()).setRecognitionLanguage(SpeechPrefs.DETECT)
        assertEquals(SpeechPrefs.DETECT, SpeechSettings(openStore()).current().recognitionLanguage)
        SpeechSettings(openStore()).setRecognitionLanguage("pl")
        assertEquals("pl", SpeechSettings(openStore()).current().recognitionLanguage)
    }

    @Test
    fun `the ends, patience and end words survive a restart`() = runBlocking {
        SpeechSettings(openStore()).setKeyboardEnd(EndOfDictation.END_WORD)
        SpeechSettings(openStore()).setAppsEnd(EndOfDictation.PAUSE)
        SpeechSettings(openStore()).setPatience(Patience.QUICK)
        SpeechSettings(openStore()).setEndWords(listOf(" Send it", "OVER", "", "over"))
        var prefs = SpeechSettings(openStore()).current()
        assertEquals(EndOfDictation.END_WORD, prefs.keyboardEnd)
        assertEquals(EndOfDictation.PAUSE, prefs.appsEnd)
        assertEquals(Patience.QUICK, prefs.patience)
        assertEquals(listOf("send it", "over"), prefs.endWords)

        // An empty list is never stored.
        SpeechSettings(openStore()).setEndWords(listOf(" ", ""))
        prefs = SpeechSettings(openStore()).current()
        assertEquals(listOf("send it", "over"), prefs.endWords)

        // Tap to stop isn't one of the other apps' ends: stored anyway, it reads as the default.
        SpeechSettings(openStore()).setAppsEnd(EndOfDictation.TAP_STOP)
        assertEquals(EndOfDictation.SMART_TURN, SpeechSettings(openStore()).current().appsEnd)
    }

    @Test
    fun `a fresh install gets the defaults, and patient mode from before #43 isn't read`() = runBlocking {
        val fresh = SpeechSettings(openStore()).current()
        assertEquals(EndOfDictation.SMART_TURN, fresh.keyboardEnd)
        assertEquals(EndOfDictation.SMART_TURN, fresh.appsEnd)
        assertEquals(Patience.NORMAL, fresh.patience)
        // It never shipped in a release (removed before 1.0.0).
        for (patient in listOf(true, false)) {
            openStore().edit { it[booleanPreferencesKey("speech_patient_mode")] = patient }
            val prefs = SpeechSettings(openStore()).current()
            assertEquals(EndOfDictation.SMART_TURN, prefs.keyboardEnd)
            assertEquals(EndOfDictation.SMART_TURN, prefs.appsEnd)
        }
    }

    @Test
    fun `a keyboard end the user chose survives the new default, Tap to stop included`() = runBlocking {
        // #235: only Settings stores it, so a stored value is a choice; none is "never chose".
        for (chosen in SpeechPrefs.KEYBOARD_ENDS) {
            SpeechSettings(openStore()).setKeyboardEnd(chosen)
            assertEquals(chosen, SpeechSettings(openStore()).current().keyboardEnd)
        }
        // What 1.2.3 and older wrote for a user who picked Tap to stop.
        openStore().edit { it[stringPreferencesKey("speech_keyboard_end")] = "TAP_STOP" }
        assertEquals(EndOfDictation.TAP_STOP, SpeechSettings(openStore()).current().keyboardEnd)
    }

    @Test
    fun `an unmoved slider follows the default, a moved one keeps its value`() = runBlocking {
        // Nothing stored (never moved, including everyone who had 0.9 s by default before #43): 1.2 s.
        assertEquals(1.2f, SpeechSettings(openStore()).current().minSilenceSeconds)
        // Someone who moved it, even to the old default, keeps what they chose.
        SpeechSettings(openStore()).setMinSilenceSeconds(0.9f)
        assertEquals(0.9f, SpeechSettings(openStore()).current().minSilenceSeconds)
        openStore().edit { it[floatPreferencesKey("speech_min_silence_seconds")] = 0.7f }
        assertEquals(0.7f, SpeechSettings(openStore()).current().minSilenceSeconds)
    }

    @Test
    fun `the probe and the recommendation survive a restart and set the budget`() = runBlocking {
        val unmeasured = SpeechSettings(openStore()).current()
        assertNull(unmeasured.deviceProbeMs)
        assertNull(unmeasured.deviceSpeedFactor)
        assertNull(unmeasured.recommendedEngineId)
        assertEquals(SpeedBudget.REFERENCE_BUDGET, unmeasured.speedBudget, 0.0)

        // Half the reference time: twice a Pixel 8a.
        SpeechSettings(openStore()).setDeviceProbe(SpeedBudget.PROBE_REFERENCE_MS / 2, SpeedBudget.REFERENCE_THREADS)
        SpeechSettings(openStore()).setRecommendedEngine("qwen3-asr-0-6b")
        val prefs = SpeechSettings(openStore()).current()
        assertEquals(SpeedBudget.PROBE_REFERENCE_MS / 2, prefs.deviceProbeMs)
        assertEquals(SpeedBudget.REFERENCE_THREADS, prefs.deviceProbeThreads)
        assertEquals(2.0, prefs.deviceSpeedFactor!!, 0.02) // the reference / 2 rounds down to whole ms
        assertEquals(prefs.deviceSpeedFactor!! * SpeedBudget.REFERENCE_BUDGET, prefs.speedBudget, 1e-9)
        assertEquals("qwen3-asr-0-6b", prefs.recommendedEngineId)
        // Stored with the rules it was made under (#50).
        assertEquals(EngineRecommender.RULES_VERSION, prefs.recommendationRules)
        assertFalse(prefs.recommendationOutdated)
        assertEquals(SpeedBudget.REFERENCE, prefs.engineCosts)
        // The RAM (#47) is stored with the recommendation. On a 3 GB phone Ultra runs without ORT's
        // arena (#119: 4 GB since its 4-bit encoder): its card counts the lean memory and the slower
        // cost; an 8 GB phone's doesn't.
        assertNull(prefs.deviceTotalMemBytes)
        val threeGb = (2.7 * (1L shl 30)).toLong()
        SpeechSettings(openStore()).setDeviceTotalMem(threeGb)
        val small = SpeechSettings(openStore()).current()
        assertEquals(threeGb, small.deviceTotalMemBytes)
        val ultra = SttEngineCatalog.PARAKEET_ULTRA
        val reference = SpeedBudget.REFERENCE.getValue(ultra)
        val lean = reference.lean!!
        assertEquals(lean.peakRssMb, small.engineCosts.getValue(ultra).peakRssMb)
        assertEquals(reference.relativeCost * lean.costFactor, small.engineCosts.getValue(ultra).relativeCost, 1e-9)
        val big = small.copy(deviceTotalMemBytes = 8L shl 30)
        assertEquals(reference, big.engineCosts.getValue(ultra))
    }

    @Test
    fun `a phone with fewer recognizer threads pays each engine's thread penalty`() {
        val parakeet = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val pixel = SpeechPrefs(deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS, deviceProbeThreads = 4)
        val twoThreads = pixel.copy(deviceProbeThreads = 2)
        // The same probe time is the same budget: the thread count moves the costs instead.
        assertEquals(pixel.speedBudget, twoThreads.speedBudget, 0.0)
        val base = SpeedBudget.REFERENCE.getValue(parakeet.id).relativeCost
        assertEquals(base * 1.45, twoThreads.engineCosts.getValue(parakeet.id).relativeCost, 1e-9)
        assertEquals(
            SpeedBudget.speedTier(parakeet, twoThreads.speedBudget, twoThreads.engineCosts),
            twoThreads.speedTier(parakeet),
        )
    }

    @Test
    fun `an engine on its previous files is priced on them everywhere, and only it (#117)`() = runBlocking {
        SpeechSettings(openStore()).setDeviceProbe(SpeedBudget.PROBE_REFERENCE_MS, SpeedBudget.REFERENCE_THREADS)
        val current = SpeechSettings(openStore()).current()
        assertEquals(SpeedBudget.REFERENCE, current.costReference)
        assertTrue(SpeechSettings(openStore()).setPreviousFilesEngines(setOf(canary.id)))
        assertFalse(SpeechSettings(openStore()).setPreviousFilesEngines(setOf(canary.id)))
        val previous = SpeechSettings(openStore()).current()
        assertEquals(setOf(canary.id), previous.previousFilesEngineIds)
        assertEquals(1.92, previous.engineCosts.getValue(canary.id).relativeCost, 1e-9)
        assertEquals(current.engineCosts - canary.id, previous.engineCosts - canary.id)
        assertEquals(SpeedBudget.speedTier(canary, previous.speedBudget, previous.engineCosts), previous.speedTier(canary))
        // The recommender's table is the same one (before the RAM, which recommend() applies).
        assertEquals(
            EngineRecommender.recommend("de", 8L shl 30, previous.speedBudget, SpeedBudget.costsAt(SpeedBudget.REFERENCE_THREADS, SpeedBudget.withPrevious(setOf(canary.id)))),
            previous.recommendation(8L shl 30, "de-DE"),
        )
        assertTrue(SpeechSettings(openStore()).setPreviousFilesEngines(emptySet()))
        assertEquals(current.engineCosts, SpeechSettings(openStore()).current().engineCosts)
    }

    @Test
    fun `engines that fell behind survive a restart until cleared`() = runBlocking {
        assertEquals(emptySet<String>(), SpeechSettings(openStore()).current().tooSlowEngineIds)
        SpeechSettings(openStore()).addTooSlowEngine(turbo.id)
        SpeechSettings(openStore()).addTooSlowEngine(canary.id)
        SpeechSettings(openStore()).addTooSlowEngine(turbo.id)
        assertEquals(setOf(turbo.id, canary.id), SpeechSettings(openStore()).current().tooSlowEngineIds)
        SpeechSettings(openStore()).clearTooSlowEngines()
        assertEquals(emptySet<String>(), SpeechSettings(openStore()).current().tooSlowEngineIds)
    }

    @Test
    fun `a developer engine runs only while Developer engines are on`() = runBlocking {
        val granite = SttEngineCatalog.byId("granite-speech-5-470m")!! // a developer engine
        SpeechSettings(openStore()).setRecommendedEngine(SttEngineCatalog.PARAKEET_ULTRA)
        SpeechSettings(openStore()).setDeveloperEngines(true)
        SpeechSettings(openStore()).setSelectedEngine(granite.id)
        var prefs = SpeechSettings(openStore()).current()
        assertEquals(granite, prefs.activeEngine)
        // Retired since #240: it runs where installed, but is on offer nowhere (the Engines tab lists it where installed).
        assertFalse(granite in prefs.visibleEngines)
        // Off: the recommendation runs, and the pick comes back when they are turned on again.
        SpeechSettings(openStore()).setDeveloperEngines(false)
        prefs = SpeechSettings(openStore()).current()
        assertEquals(SttEngineCatalog.PARAKEET_ULTRA, prefs.activeEngine.id)
        assertFalse(granite in prefs.visibleEngines)
        assertEquals(granite.id, prefs.selectedEngineId)
    }

    @Test
    fun `the warm hold choice and the Advanced section's state survive a restart`() = runBlocking {
        var prefs = SpeechSettings(openStore()).current()
        assertEquals(WarmHoldTime.AUTOMATIC, prefs.warmHold)
        assertEquals(false, prefs.advancedExpanded)
        SpeechSettings(openStore()).setWarmHold(WarmHoldTime.SECONDS_30)
        SpeechSettings(openStore()).setAdvancedExpanded(true)
        prefs = SpeechSettings(openStore()).current()
        assertEquals(WarmHoldTime.SECONDS_30, prefs.warmHold)
        assertEquals(true, prefs.advancedExpanded)
        SpeechSettings(openStore()).setWarmHold(WarmHoldTime.AUTOMATIC)
        assertEquals(WarmHoldTime.AUTOMATIC, SpeechSettings(openStore()).current().warmHold)
    }

    @Test
    fun `the Other engines state survives a restart`() = runBlocking {
        assertEquals(false, SpeechSettings(openStore()).current().otherEnginesExpanded)
        SpeechSettings(openStore()).setOtherEnginesExpanded(true)
        assertEquals(true, SpeechSettings(openStore()).current().otherEnginesExpanded)
    }

    @Test
    fun `the runtime tuning is a developer setting over each engine's own`() {
        // Each engine's own tuning, and the override over it: SpeechEngineManagerTuningTest.
        val pinned = OrtTuning(pin = true)
        assertNull(SpeechPrefs().ortTuningOverride)
        assertNull(SpeechPrefs(ortTuningId = pinned.id).ortTuningOverride)
        assertEquals(pinned, SpeechPrefs(ortTuningId = pinned.id, developerEngines = true).ortTuningOverride)
        assertNull(SpeechPrefs(developerEngines = true).ortTuningOverride)
        assertNull(SpeechPrefs(ortTuningId = "gpu", developerEngines = true).ortTuningOverride)
    }

    @Test
    fun `the runtime tuning survives a restart and clears`() = runBlocking {
        assertNull(SpeechSettings(openStore()).current().ortTuningId)
        val tuning = OrtTuning(spinning = false, pin = true)
        SpeechSettings(openStore()).setOrtTuning(tuning.id)
        SpeechSettings(openStore()).setDeveloperEngines(true)
        SpeechSettings(openStore()).current().let {
            assertEquals(tuning.id, it.ortTuningId)
            assertEquals(tuning, it.ortTuningOverride)
        }
        SpeechSettings(openStore()).setOrtTuning(null)
        SpeechSettings(openStore()).current().let {
            assertNull(it.ortTuningId)
            assertNull(it.ortTuningOverride)
        }
    }

    @Test
    fun `a stored runtime tuning that isn't a preset reads as none`() = runBlocking {
        openStore().edit { it[stringPreferencesKey("ort_tuning")] = "gpu-turbo" }
        assertNull(SpeechSettings(openStore()).current().ortTuningId)
        // Parses, but a benchmark-only core override isn't a Settings choice.
        openStore().edit { it[stringPreferencesKey("ort_tuning")] = "cpu-pin:0.1" }
        assertNull(SpeechSettings(openStore()).current().ortTuningId)
    }

    @Test
    fun `only an end chosen in Settings counts as the user's choice`() = runBlocking {
        assertFalse(SpeechSettings(openStore()).current().appsEndChosen)
        // Choosing the default is a choice too.
        SpeechSettings(openStore()).setAppsEnd(EndOfDictation.SMART_TURN)
        SpeechSettings(openStore()).current().let {
            assertTrue(it.appsEndChosen)
            assertEquals(EndOfDictation.SMART_TURN, it.endFor(ListenSurface.APPS, shortCommand = true))
        }
        // A stored value Settings doesn't offer reads as the default, and isn't a choice.
        openStore().edit { it[stringPreferencesKey("speech_apps_end")] = "TAP_STOP" }
        assertFalse(SpeechSettings(openStore()).current().appsEndChosen)
    }
}
