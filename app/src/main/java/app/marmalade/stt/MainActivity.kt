package app.marmalade.stt

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.OnboardingSettings
import app.marmalade.stt.ui.AppRoot
import app.marmalade.stt.ui.Routes
import app.marmalade.stt.ui.numberLocaleOverride
import app.marmalade.stt.ui.screen.SharedAudio
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.stt.ui.theme.ThemeMode
import app.marmalade.stt.ui.theme.ThemePreset
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * Single Activity host for the Compose UI. `@AndroidEntryPoint` plumbs Hilt
 * through to every `hiltViewModel()` call in the screen composables.
 *
 * The theme is Settings → Appearance's ([AppearanceSettings], #35): a colour
 * preset, and light, dark or the system's setting. It restyles live as it
 * changes; the system bars' icons follow the resolved light/dark.
 *
 * The NavHost's start destination (setup guide or Dictate) is decided here,
 * once, from [OnboardingSettings.done]. Until that DataStore read returns (a
 * few milliseconds, the appearance read with it) only the theme background is drawn, so a first launch
 * never flashes Dictate before the guide. The choice is saved
 * with the instance state: the restored back stack was built on that same
 * start destination, and finishing the guide later must not swap it (a new
 * start destination resets the NavHost's back stack).
 *
 * Started as the `SettingsActivity` alias (the manifest; the gear next to
 * Marmalade in Android's voice-input and keyboard settings, #90), it opens
 * on the Settings tab ([AppRoot]'s `initialTab`).
 *
 * An audio file shared from another app (#137) reaches it from
 * [ShareAudioActivity] as [transcribeIntent], in the app's own task (#219), and
 * goes to the Dictate screen to be transcribed ([AppRoot]'s `sharedAudio`): at
 * the activity's first creation (not a recreation, so a rotation doesn't start
 * it again) or as a new intent to the running activity.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var onboardingSettings: OnboardingSettings

    @Inject lateinit var appearanceSettings: AppearanceSettings

    /** Numbers in the language of the UI's strings, not always the phone's ([numberLocaleOverride], #308). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        numberLocaleOverride(newBase)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialTab = if (intent.component?.className == SETTINGS_ALIAS) Routes.Settings else null
        val transcribe = transcribeUri(intent)
        if (savedInstanceState == null) sharedAudio = transcribe?.let(::SharedAudio)
        setContent {
            val appearance by appearanceSettings.appearance.collectAsStateWithLifecycle(initialValue = null)
            val darkTheme = (appearance?.mode ?: ThemeMode.SYSTEM).isDark(isSystemInDarkTheme())
            // Key system-bar icon contrast off the resolved theme: the default
            // follows the system's dark setting, which Appearance can override.
            LaunchedEffect(darkTheme) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            var startDestination by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                if (startDestination == null) {
                    startDestination = if (onboardingSettings.done.first()) Routes.Dictate else Routes.Onboarding
                }
            }
            MarmaladeSttTheme(darkTheme = darkTheme, themePreset = appearance?.preset ?: ThemePreset.MARMALADE) {
                val start = startDestination
                if (start != null && appearance != null) {
                    AppRoot(startDestination = start, initialTab = initialTab, sharedAudio = { sharedAudio }, dictateRequest = { dictateRequest })
                } else {
                    // The theme's background, the same colour as the XML
                    // window background, so the wait looks like the app opening.
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                }
            }
        }
    }

    /** The latest share (#137), for Dictate; each one handled once ([SharedAudio.id]). */
    private var sharedAudio by mutableStateOf<SharedAudio?>(null)

    /** The latest ask to show the Dictate tab ([dictateIntent]), by when it came; each one handled once. */
    private var dictateRequest by mutableStateOf<Long?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        transcribeUri(intent)?.let {
            setIntent(intent)
            sharedAudio = SharedAudio(it)
        }
        // A cold start opens on Dictate anyway; a running activity may be on another tab.
        if (readSent { intent.getBooleanExtra(EXTRA_OPEN_DICTATE, false) } == true) dictateRequest = System.nanoTime()
    }

    internal companion object {
        /** The manifest's activity-alias for the system settings' gear. */
        private const val SETTINGS_ALIAS = "app.marmalade.stt.SettingsActivity"

        /** [ShareAudioActivity]'s hand-off: the audio file to transcribe. */
        private const val EXTRA_TRANSCRIBE = "app.marmalade.stt.extra.TRANSCRIBE_FILE"

        /** [dictateIntent]'s: show the Dictate tab. */
        internal const val EXTRA_OPEN_DICTATE = "app.marmalade.stt.extra.OPEN_DICTATE"

        /**
         * Opens the app from anywhere but the launcher (a notification, the
         * keyboard, the speak-now sheet): the launcher's own intent, with
         * `NEW_TASK`. Android brings an existing task of the app's to the
         * front only when this equals that task's root intent; otherwise it
         * stacks a new, empty Dictate on top. So the launcher's intent both
         * finds a task the launcher started and, when it starts the task
         * itself, leaves a root the launcher's icon later finds (#220).
         */
        fun openIntent(context: Context): Intent =
            Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /**
         * Opens [uri] on Dictate in the app's own task: the activity there
         * gets it at [onNewIntent] (`CLEAR_TOP | SINGLE_TOP` always delivers,
         * whatever the task's root intent), or a new one starts with it.
         *
         * It is [openIntent], with the file in an extra and in the ClipData
         * (which carries the read grant): neither is part of the intent's
         * identity, so a task it starts is one the launcher's icon brings
         * back (#219).
         */
        fun transcribeIntent(context: Context, uri: Uri): Intent =
            openIntent(context)
                .putExtra(EXTRA_TRANSCRIBE, uri)
                .apply { clipData = ClipData.newRawUri(null, uri) }
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /**
         * Opens the app on the Dictate tab, for the file transcription's done
         * notification (#222): its text waits there, and counts as seen only
         * once Dictate shows it. It is [openIntent] with an extra, which isn't
         * part of the intent's identity; `CLEAR_TOP | SINGLE_TOP` delivers it to
         * a running activity's [onNewIntent] on whatever tab it is (a plain
         * [openIntent] only brings the task to the front), as [transcribeIntent].
         */
        fun dictateIntent(context: Context): Intent =
            openIntent(context)
                .putExtra(EXTRA_OPEN_DICTATE, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** The audio file to transcribe, if this is [ShareAudioActivity]'s hand-off. */
        fun transcribeUri(intent: Intent): Uri? {
            // Read first, whatever comes of it: once an unreadable extra has thrown here, Android 12 and older
            // don't throw it again at the next one to read this intent (AndroidX does too).
            val uri = readSent { IntentCompat.getParcelableExtra(intent, EXTRA_TRANSCRIBE, Uri::class.java) }
            // Reopened from Recents, Android hands the old share back: it was transcribed then.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            // The activity is exported (the launcher's), so anyone can send this: the same check as a share.
            return uri?.takeIf(ShareAudioActivity::isContentUri)
        }
    }
}
