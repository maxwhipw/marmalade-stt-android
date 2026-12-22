package app.marmalade.stt.recognizer

import android.app.Application
import android.app.LocaleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.Looper
import android.speech.RecognizerIntent
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * #300: other apps are told the phone's language, not the one Android's settings give this app alone, and
 * as a plain tag: they look for their own locale in the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [PhoneLanguageAnswerTest.PhoneLocales::class])
class PhoneLanguageAnswerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    /** Android 13+'s own answer to which languages the phone is in. */
    @Implements(LocaleManager::class)
    class PhoneLocales {
        @Implementation
        fun getSystemLocales(): LocaleList = phone

        companion object {
            var phone: LocaleList = LocaleList.getEmptyLocaleList()
        }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val appLocale = Locale.getDefault()
    private val phoneConfig = Configuration(Resources.getSystem().configuration)

    @After
    fun restore() {
        processLanguages(phoneConfig)
        Locale.setDefault(appLocale)
    }

    @Suppress("DEPRECATION") // the only way to change the system's resources here
    private fun processLanguages(config: Configuration) = Resources.getSystem().updateConfiguration(config, null)

    /** The answer to `ACTION_GET_LANGUAGE_DETAILS` on a phone in [phone], with this app set to [appLanguage]. */
    private fun details(phone: String, appLanguage: String): Bundle {
        PhoneLocales.phone = LocaleList.forLanguageTags(phone)
        // As Android does for a per-app language: it leads the process's whole configuration (seen on API 35).
        processLanguages(Configuration(phoneConfig).apply { setLocales(LocaleList.forLanguageTags(setOf(appLanguage, phone).joinToString(","))) })
        Locale.setDefault(Locale.forLanguageTag(appLanguage))

        val files = tmp.newFolder()
        val engine = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val dir = File(files, "${ModelInstaller.MODELS_DIR}/${engine.id}").apply { mkdirs() }
        for (f in engine.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            engine.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
        val receiver = manifestLanguageDetailsReceiver()
        receiver.speechSettings = SpeechSettings(stores.open(File(files, "s.preferences_pb")))
        receiver.installer = ModelInstaller(ModelFilesDir { files }, FakeFetcher(), EngineRelease {})
        var answer: Bundle? = null
        val answered = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                answer = getResultExtras(true)
            }
        }
        app.sendOrderedBroadcast(Intent(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS), null, answered, null, 0, null, null)
        val end = System.nanoTime() + 10_000_000_000L
        while (answer == null) {
            assertTrue("no answer", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return answer!!
    }

    private fun Bundle.installed() = getStringArrayList(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES).orEmpty()

    @Test
    fun `an app in another language still reports the phone's`() {
        val details = details(phone = "en-US", appLanguage = "de-DE")
        assertTrue("${details.installed()}", "en-US" in details.installed())
        assertTrue("${details.installed()}", "de-DE" !in details.installed())
        assertEquals("en-US", details.getString(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `before Android 13 it is the system's own configuration`() {
        val details = details(phone = "en-US", appLanguage = "en-US")
        assertEquals("en-US", details.getString(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE))
    }

    @Test
    fun `a regional preference isn't part of the tag`() {
        val details = details(phone = "en-US-u-mu-celsius", appLanguage = "en-US-u-mu-celsius")
        assertTrue("${details.installed()}", "en-US" in details.installed())
        assertEquals("en-US", details.getString(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE))
    }
}
