package app.marmalade.stt.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.text.TextUtils
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import app.marmalade.stt.R
import java.util.Locale

/**
 * The locale the UI's strings resolved to (#51): each `values-<locale>`
 * holds its own tag in `ui_locale`, English "en". On a phone language the
 * app doesn't ship (Thai, Greek, Persian) the UI falls back
 * to English, and so must the language names, their case and their sorting;
 * [Locale.getDefault] would still be the phone's ("γερμανικά" in an English
 * sentence). The language the user *speaks* still comes from the phone (or
 * the per-app language): that is the recognition language, not this.
 */
fun uiLocale(resources: Resources): Locale = Locale.forLanguageTag(resources.getString(R.string.ui_locale))

/**
 * The locale numbers and sizes in the UI's strings are written in (#308): the
 * phone's own while the UI is in its language, so its region still decides
 * (Arabic digits in Egypt, 1.5 or 1,5), else [uiLocale]. A phone set only to
 * Persian got "Step ۲ of ۶" in the English UI.
 */
fun numberLocale(resources: Resources): Locale {
    val ui = uiLocale(resources)
    val phone = resources.configuration.locales[0]
    return if (phone.language == ui.language) phone else ui
}

/** [numberLocale] in a composable; follows a configuration change. */
@Composable
fun rememberNumberLocale(): Locale {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    return remember(resources, configuration) { numberLocale(resources) }
}

/**
 * What an activity adds to its configuration so that Android fills the
 * numbers into its strings (`%1$d`) in [numberLocale] too: that locale where
 * the phone's differs, else null. Android itself uses the configuration's
 * first locale, whatever language the strings came out in.
 */
fun numberLocaleOverride(base: Context): Configuration? {
    val locale = numberLocale(base.resources)
    if (locale == base.resources.configuration.locales[0]) return null
    // 0 = not set: an override's font scale would replace the user's.
    return Configuration().apply { fontScale = 0f; setLocale(locale) }
}

/** [uiLocale] in a composable; follows a configuration change. */
@Composable
fun rememberUiLocale(): Locale {
    val tag = stringResource(R.string.ui_locale)
    return remember(tag) { Locale.forLanguageTag(tag) }
}

/**
 * The direction the UI's strings are written in, provided by the app theme
 * (#294). Android's own follows the phone's language, shipped or not: a phone
 * set only to Hebrew, Persian or Urdu got the English strings laid out right
 * to left, their full stops on the wrong side.
 */
@Composable
fun rememberUiLayoutDirection(): LayoutDirection {
    val locale = rememberUiLocale()
    return if (TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr
}
