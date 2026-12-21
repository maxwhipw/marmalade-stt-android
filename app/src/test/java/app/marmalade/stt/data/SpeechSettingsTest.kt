package app.marmalade.stt.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.marmalade.stt.di.AppModule
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [SpeechSettings] over a real DataStore in a temp file, built as the app builds it ([AppModule]). */
class SpeechSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val store by lazy { stores.open(File(tmp.root, "s.preferences_pb"), AppModule.settingsCorruptionHandler) }
    private val settings by lazy { SpeechSettings(store) }

    @Test
    fun `keep engine ready is off by default (42)`() = runBlocking {
        assertFalse(SpeechPrefs().keepModelLoaded)
        assertFalse(settings.current().keepModelLoaded)
    }

    @Test
    fun `keep engine ready that someone turned on stays on`() = runBlocking {
        store.edit { it[booleanPreferencesKey("speech_keep_model_loaded")] = true }
        assertTrue(settings.current().keepModelLoaded)
    }

    @Test
    fun `keep engine ready saves both ways`() = runBlocking {
        settings.setKeepModelLoaded(true)
        assertTrue(settings.current().keepModelLoaded)
        settings.setKeepModelLoaded(false)
        assertFalse(settings.current().keepModelLoaded)
    }

    /** #209: the cleanup switch is stored by the cleanup settings and read here for Cohere's mode. */
    @Test
    fun `Remove filler words as the cleanup settings save it`() = runBlocking {
        assertTrue(settings.current().removeFillers)
        val textProc = DataStoreTextProcSettings(store, settings)
        textProc.setRemoveFillers(false)
        assertFalse(settings.current().removeFillers)
        textProc.setRemoveFillers(true)
        assertTrue(settings.current().removeFillers)
    }

    /** #141 (F5): a damaged file must not fail every read, and with it every process start. */
    @Test
    fun `a corrupt settings file reads as the defaults (141)`() = runBlocking {
        File(tmp.root, "s.preferences_pb").writeBytes(byteArrayOf(-1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1))
        assertEquals(SpeechPrefs(), settings.current())
        // The damaged file was replaced: settings save again.
        settings.setKeepModelLoaded(true)
        assertTrue(settings.current().keepModelLoaded)
    }

    /** #141 (A8): a read that fails for another reason (the disk) is the defaults too, as for the other settings. */
    @Test
    fun `an unreadable settings file reads as the defaults (141)`() = runBlocking {
        assertEquals(SpeechPrefs(), SpeechSettings(UnreadableStore()).current())
    }

    // --- "Languages you speak" (#103, #244) -----------------------------------------

    @Test
    fun `nothing added or excluded by default`() = runBlocking {
        assertEquals(emptyList<String>(), settings.current().addedLanguages)
        assertEquals(emptySet<String>(), settings.current().excludedLanguages)
    }

    @Test
    fun `languages are added in order, once, and removed`() = runBlocking {
        settings.addUserLanguage("de")
        settings.addUserLanguage("he")
        settings.addUserLanguage("de")
        assertEquals(listOf("de", "he"), settings.current().addedLanguages)
        settings.removeUserLanguage("de", fromPhone = false)
        assertEquals(listOf("he"), settings.current().addedLanguages)
        assertEquals(emptySet<String>(), settings.current().excludedLanguages)
    }

    @Test
    fun `a language from the phone removed is excluded until added again`() = runBlocking {
        settings.removeUserLanguage("ja", fromPhone = true)
        assertEquals(setOf("ja"), settings.current().excludedLanguages)
        val signals = LanguageSignals(system = listOf("en", "ja"))
        assertEquals(listOf("en"), settings.current().userLanguages(signals).map { it.code })
        settings.addUserLanguage("ja")
        assertEquals(emptySet<String>(), settings.current().excludedLanguages)
        assertEquals(listOf("en", "ja"), settings.current().userLanguages(signals).map { it.code })
    }

    @Test
    fun `an install from before the list with a Recognition language starts with it on the list`() = runBlocking {
        store.edit { it[stringPreferencesKey("recognition_language")] = "he" }
        assertEquals(listOf("he"), settings.current().addedLanguages)
        // It leads: it was the language the recommendation was for.
        val signals = LanguageSignals(system = listOf("en-US"))
        assertEquals(listOf("he", "en"), settings.current().userLanguages(signals).map { it.code })
        // On Auto (no value) or Detect automatically (an old "" or "detect") nothing is added.
        for (stored in listOf("", SpeechPrefs.DETECT)) {
            store.edit { it[stringPreferencesKey("recognition_language")] = stored }
            assertEquals(emptyList<String>(), settings.current().addedLanguages)
        }
        store.edit { it.remove(stringPreferencesKey("recognition_language")) }
        assertEquals(emptyList<String>(), settings.current().addedLanguages)
    }

    @Test
    fun `the old Recognition language stays on the list once the user changes either`() = runBlocking {
        store.edit { it[stringPreferencesKey("recognition_language")] = "he" }
        settings.setRecognitionLanguage(SpeechPrefs.AUTO)
        assertEquals(listOf("he"), settings.current().addedLanguages)
        // Removing it from the list sticks, though it was the old choice, and the
        // engines are no longer told Hebrew.
        settings.setRecognitionLanguage("he")
        settings.removeUserLanguage("he", fromPhone = false)
        assertEquals(emptyList<String>(), settings.current().addedLanguages)
        assertEquals(SpeechPrefs.AUTO, settings.current().recognitionLanguage)
        // Another language's removal leaves the Recognition language alone.
        settings.setRecognitionLanguage("ja")
        settings.removeUserLanguage("de", fromPhone = true)
        assertEquals("ja", settings.current().recognitionLanguage)
    }

    @Test
    fun `choosing a Recognition language adds it to the list, Detect automatically adds nothing`() = runBlocking {
        settings.addUserLanguage("de")
        settings.setRecognitionLanguage("ja")
        assertEquals("ja", settings.current().recognitionLanguage)
        assertEquals(listOf("de", "ja"), settings.current().addedLanguages)
        settings.setRecognitionLanguage(SpeechPrefs.AUTO)
        settings.setRecognitionLanguage(SpeechPrefs.DETECT)
        assertEquals(SpeechPrefs.DETECT, settings.current().recognitionLanguage)
        assertEquals(listOf("de", "ja"), settings.current().addedLanguages)
    }

    @Test
    fun `what Auto stands for round-trips, and setting Auto leaves the list alone`() = runBlocking {
        assertEquals(emptyList<String>(), settings.current().autoLanguages)
        settings.setAutoLanguages(listOf("el-GR", "en-US"))
        assertEquals(listOf("el-GR", "en-US"), settings.current().autoLanguages)
        settings.removeUserLanguage("pt", fromPhone = true)
        settings.setRecognitionLanguage(SpeechPrefs.AUTO)
        // Auto doesn't take a language the user took off back onto the list (card R: their choice sticks).
        assertEquals(setOf("pt"), settings.current().excludedLanguages)
        assertEquals(listOf("el-GR", "en-US"), settings.current().autoLanguages)
    }
}

/** A Preferences DataStore whose file can't be read. */
internal class UnreadableStore : DataStore<Preferences> {
    override val data: Flow<Preferences> = flow { throw IOException("Unreadable settings") }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        throw IOException("Unwritable settings")
}
