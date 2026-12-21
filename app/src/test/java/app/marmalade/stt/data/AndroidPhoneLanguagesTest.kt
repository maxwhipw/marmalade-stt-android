package app.marmalade.stt.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Reading the phone's languages survives a vendor's LocaleManager (#103
 * round 7, after Marmalade TTS #159's crash): missing or throwing, the
 * system list still comes from [Resources] and there is no app language.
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
