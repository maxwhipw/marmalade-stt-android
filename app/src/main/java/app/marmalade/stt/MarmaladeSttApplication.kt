package app.marmalade.stt

import android.app.Application
import android.util.Log
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.speech.CleanupPack
import app.marmalade.stt.speech.MediaFocus
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.SpeedCalibrator
import app.marmalade.stt.speech.VoiceEnrolment
import dagger.hilt.android.HiltAndroidApp
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point. `@HiltAndroidApp` generates the app-level Hilt
 * component that [MainActivity] and every `hiltViewModel()` draw from.
 *
 * At startup it loads the speech model in the background, if one is
 * installed, so the first dictation doesn't wait for it, starts keeping
 * engines that fall behind real time as speed-budget evidence (#30, #27),
 * and cleans up after models that left the app: their files (engines cut in
 * #45, the Smart Turn download from before #44) and stored picks of them, so
 * an upgrader on a removed engine ends up on the recommendation. Every
 * process (app, keyboard, recognition service) gets [MediaFocus], so media
 * pauses while the mic is open (#134), and knows where an enrolled voice
 * would be kept ([VoiceEnrolment], #189: `noBackupFilesDir`, resolved only when
 * the store is first used, which needs a model no build ships yet). The
 * voice-cleanup pack's installed models are used only when something asked for
 * the pack ([CleanupPack.useIfRequested], #192; nothing does in release builds).
 * What Recognition language's Auto stands for is re-read from the phone's
 * languages at each start, and the recommendation follows it (#244).
 */
@HiltAndroidApp
class MarmaladeSttApplication : Application() {

    @Inject lateinit var speechEngines: SpeechEngineManager

    @Inject lateinit var speedCalibrator: SpeedCalibrator

    @Inject lateinit var installer: ModelInstaller

    @Inject lateinit var speechSettings: SpeechSettings

    @Inject lateinit var cleanupPack: CleanupPack

    @Inject lateinit var userLanguages: UserLanguageStore

    override fun onCreate() {
        super.onCreate()
        MediaFocus.install(this)
        VoiceEnrolment.dir = { noBackupFilesDir }
        // A failure in this startup work is logged, never a crash of the process that also hosts the keyboard (A8).
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e(TAG, "Startup work failed", e) },
        )
        scope.launch {
            cleanupPack.useIfRequested() // before the warm-up starts the models loading
            // What Auto stands for, from the phone's languages now (#244): the keyboard may run with no screen opened.
            userLanguages.syncAuto()
            speechEngines.warmUp()
        }
        scope.launch {
            try {
                cleanUpRemovedEngines(installer, speechSettings, speedCalibrator)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't forget removed engines", e)
            }
            // After the startup step's sync (#117), so no recommendation runs on a stale set.
            speedCalibrator.watchPreviousFiles()
        }
        speedCalibrator.watch(speechEngines.tooSlow)
        speedCalibrator.watchAutoLanguages()
    }

    private companion object {
        const val TAG = "MarmaladeStt"
    }
}
