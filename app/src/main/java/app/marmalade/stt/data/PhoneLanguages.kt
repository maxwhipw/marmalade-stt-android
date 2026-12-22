package app.marmalade.stt.data

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import android.util.Log
import android.view.inputmethod.InputMethodManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject

/**
 * What the phone says about the user's languages ([LanguageSignals], #103).
 * An interface so the JVM tests run without Android; the default reads only
 * the JVM's locale.
 */
fun interface PhoneLanguages {
    /** Reads the signals now. Cheap (a few binder calls); call it off the main thread. */
    fun read(): LanguageSignals

    companion object {
        /** The JVM's default locale as the only system language: what the app read before #103. */
        val DEFAULT_LOCALE = PhoneLanguages { LanguageSignals(system = listOf(Locale.getDefault().toLanguageTag())) }
    }
}

/**
 * The languages the phone is set to, in the user's order: not the one Android's settings give this app alone. From
 * Android 13, the first with a per-app language, only [LocaleManager.getSystemLocales] knows them: the process's
 * configuration, and with it [Resources.getSystem], starts with the app's (`[de-DE, en-US]` on API 35, #300).
 */
private fun phoneLocales(context: Context): LocaleList {
    val phone = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // Missing or throwing on some vendors' phones (TTS #159).
        runCatching { context.getSystemService(LocaleManager::class.java)!!.systemLocales }.getOrNull()
    } else {
        null
    }
    return phone?.takeUnless { it.isEmpty } ?: Resources.getSystem().configuration.locales
}

/**
 * The phone's main language as other apps name it (#300): the first of [phoneLocales], without extensions (a
 * regional preference makes the tag `en-US-u-mu-celsius`).
 */
fun phoneLanguageTag(context: Context): String = phoneLocales(context)[0].stripExtensions().toLanguageTag()

/**
 * [PhoneLanguages] on the device, read on the device and never sent anywhere
 * (PRIVACY.md). No permission is needed.
 *
 * - The per-app language: [LocaleManager.getApplicationLocales] (Android 13+),
 *   none if a vendor's LocaleManager is missing or throws.
 * - The whole system language list ([phoneLocales]), without the per-app
 *   language (#312).
 * - The keyboard-mode subtypes of every enabled keyboard. Other apps'
 *   keyboards are visible through the manifest's InputMethod `<queries>`
 *   (Android 11+). Gboard reports its languages; FUTO Keyboard reports a
 *   subtype with no language (#103, Pixel 6a). Gboard's built-in Hebrew has
 *   only the old locale field (`iw_IL`, #103 on the emulator).
 *   [UserLanguages.keyboardTag] reads the loose forms.
 *
 * Debug builds can fake all three for screenshots ([FakeLanguages]).
 */
class AndroidPhoneLanguages @Inject constructor(@ApplicationContext private val context: Context) : PhoneLanguages {
    override fun read(): LanguageSignals = FakeLanguages.signals() ?: LanguageSignals(
        app = appLanguages(),
        system = phoneLocales(context).tags(),
        keyboards = keyboardLanguages(),
    )

    /** The per-app language; none when a vendor's LocaleManager is missing or throws (TTS #159 saw an NPE). */
    private fun appLanguages(): List<String> {
        if (Build.VERSION.SDK_INT < 33) return emptyList()
        return runCatching { context.getSystemService(LocaleManager::class.java)!!.applicationLocales.tags() }
            .onFailure { Log.w(TAG, "LocaleManager unreadable, no app language", it) }
            .getOrDefault(emptyList())
    }

    private fun keyboardLanguages(): List<String> {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return emptyList()
        return imm.enabledInputMethodList.flatMap { imi ->
            imm.getEnabledInputMethodSubtypeList(imi, true)
                .filter { it.mode == KEYBOARD_MODE && !it.isAuxiliary }
                .mapNotNull { subtype ->
                    @Suppress("DEPRECATION")
                    UserLanguages.keyboardTag(subtype.languageTag.orEmpty(), subtype.locale.orEmpty())
                }
        }
    }

    private fun LocaleList.tags(): List<String> = (0 until size()).map { get(it).toLanguageTag() }

    private companion object {
        const val KEYBOARD_MODE = "keyboard"
        const val TAG = "PhoneLanguages"
    }
}
