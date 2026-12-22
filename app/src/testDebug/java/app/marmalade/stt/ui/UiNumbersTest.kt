package app.marmalade.stt.ui

import android.app.Application
import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.MainActivity
import app.marmalade.stt.R
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.setThemedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Numbers in the UI follow the language its strings are in (#308): on a phone
 * set to Persian, which the app has no translation for, the English UI has
 * Western digits. Both ways a number gets into a string: Android fills it in
 * (`%1$d`, from the activity's configuration), or the app formats it first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class UiNumbersTest {
    @get:Rule
    val rule = createComposeRule()

    /** The app's activity as Android attaches it, before onCreate (Hilt has no application here). */
    private fun activity() = Robolectric.buildActivity(MainActivity::class.java).get()

    private fun size(bytes: Long, shown: String) {
        rule.setThemedContent { Text(formatBytes(bytes)) }
        rule.onNodeWithText(shown).assertExists()
    }

    @Test
    @Config(qualifiers = "fa-ldrtl-$A11Y_QUALIFIERS")
    fun `Persian gets Western digits in the English steps`() {
        assertEquals("Step 2 of 6", activity().getString(R.string.onboarding_step_of, 2, 6))
    }

    @Test
    @Config(qualifiers = "fa-ldrtl-$A11Y_QUALIFIERS")
    fun `Persian gets Western digits and English units in sizes`() = size(298_876_082L, "299 MB")

    @Test
    @Config(qualifiers = "el-$A11Y_QUALIFIERS")
    fun `Greek gets English decimals and units in sizes`() = size(1_500_000L, "1.5 MB")

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-$A11Y_QUALIFIERS")
    fun `Arabic in Egypt keeps Arabic digits`() {
        assertEquals("الخطوة ٢ من ٦", activity().getString(R.string.onboarding_step_of, 2, 6))
        size(298_876_082L, "٢٩٩ م.ب")
    }

    @Test
    @Config(qualifiers = "de-rAT-$A11Y_QUALIFIERS")
    fun `a translated language keeps the phone's region, with nothing overridden`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNull(numberLocaleOverride(context))
        assertEquals("de-AT", numberLocale(context.resources).toLanguageTag())
        size(1_500_000L, "1,5 MB")
    }

    @Test
    @Config(qualifiers = "fa-ldrtl-$A11Y_QUALIFIERS", fontScale = 1.5f)
    fun `the user's font size stays`() {
        assertEquals(1.5f, activity().resources.configuration.fontScale)
    }
}
