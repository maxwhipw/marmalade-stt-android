package app.marmalade.stt.data

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Reading the phone's languages survives a vendor's LocaleManager (#103
 * round 7, after Marmalade TTS #159's crash): missing or throwing, the
 * system list still comes from [Resources] and there is no app language.
 * With a per-app language, the system list is still the phone's (#312).
 * Robolectric runs at the app's targetSdk, so the Android 13+ path is the one tested.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AndroidPhoneLanguagesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val systemTags = Resources.getSystem().configuration.locales.toLanguageTags().split(',')

    /** [app] with the locale service replaced by [locale]. */
    private fun contextWith(locale: () -> Any?) = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = if (name == Context.LOCALE_SERVICE) locale() else super.getSystemService(name)
    }

    /** Android 13+'s own answer to which languages the phone is in and which this app has. */
    @Implements(LocaleManager::class)
    class GermanAppOnEnglishPhone {
        @Implementation
        fun getSystemLocales(): LocaleList = LocaleList.forLanguageTags("en-US,fr-FR")

        @Implementation
        fun getApplicationLocales(): LocaleList = LocaleList.forLanguageTags("de-DE")
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM], shadows = [GermanAppOnEnglishPhone::class])
    @Suppress("DEPRECATION") // the only way to change the system's resources here
    fun `an app in another language still reads the phone's languages`() {
        val before = Configuration(Resources.getSystem().configuration)
        // As Android does for a per-app language: it leads the process's whole configuration (seen on API 35, #300).
        val process = Configuration(before).apply { setLocales(LocaleList.forLanguageTags("de-DE,en-US,fr-FR")) }
        Resources.getSystem().updateConfiguration(process, null)
        try {
            val signals = AndroidPhoneLanguages(app).read()
            assertEquals(listOf("en-US", "fr-FR"), signals.system)
            assertEquals(listOf("de-DE"), signals.app)
        } finally {
            Resources.getSystem().updateConfiguration(before, null)
        }
    }

    @Test
    fun `a missing LocaleManager reads the system list from Resources`() {
        val signals = AndroidPhoneLanguages(contextWith { null }).read()
        assertEquals(emptyList<String>(), signals.app)
        assertEquals(systemTags, signals.system)
        assertTrue(signals.system.isNotEmpty())
    }

    @Test
    fun `a throwing LocaleManager reads the system list from Resources`() {
        val signals = AndroidPhoneLanguages(contextWith { throw SecurityException("vendor") }).read()
        assertEquals(emptyList<String>(), signals.app)
        assertEquals(systemTags, signals.system)
    }

    @Test
    fun `the real LocaleManager still gives the system list`() {
        assertEquals(systemTags, AndroidPhoneLanguages(app).read().system)
    }
}
