package app.marmalade.stt.speech

import android.util.Log
import app.marmalade.stt.install.CleanupModel
import app.marmalade.stt.install.CleanupModels
import app.marmalade.stt.install.ModelInstaller
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The voice-cleanup pack on the phone (#192): DF3, x7 and CAM++ ([CleanupModels]), installed by [ModelInstaller]
 * like engines. Once installed and asked for, the capture path reads them from there ([useInstalled]: each model's
 * [ModelSource.installed]); a debug knob naming a file or folder still wins ([ModelSource.override]).
 *
 * Nothing happens unless something asks. [download] is the only call that fetches the pack, and [requested] the
 * only thing that makes a process use an installed one at start ([useIfRequested]). In release builds nothing does
 * either yet: no request, no disk access, no thread. Debug builds ask through `DebugKnobs` (`cleanupPack=true`)
 * and SpeedBenchmarkService (`--es cmd cleanup`); the setup step and Settings will, once they ship.
 */
@Singleton
class CleanupPack @Inject constructor(private val installer: ModelInstaller) {

    /**
     * Downloads (or resumes) every model of the pack, in [CleanupModels.all] order, then uses it ([useInstalled]):
     * the first failure ends it (what was installed is used). The explicit request; the network is used only here.
     */
    suspend fun download(): Result<Unit> {
        for (m in CleanupModels.all) {
            val r = installer.install(m.id)
            if (r.isFailure) {
                Log.w(TAG, "Couldn't install ${m.id}", r.exceptionOrNull())
                useInstalled()
                return r
            }
        }
        useInstalled()
        return Result.success(Unit)
    }

    /**
     * Points each model at its install, or at none when it isn't installed ([ModelInstaller.installedDir]: the
     * install record and file sizes, no hashing, no network). Returns how many of the pack's models are installed.
     */
    suspend fun useInstalled(): Int = withContext(Dispatchers.IO) {
        pointAt(installer::installedDir)
    }

    /**
     * Removes the pack's installs. Each model stops reading its install first ([ModelSource.installed] cleared),
     * so no new session or enrolment opens a file being deleted, and a stored voice reads as outdated (G1). Each
     * deletion waits while that model is loading ([swapIfNotLoading]). A model already loaded stays loaded until
     * the process ends. Returns the first failure, if any.
     */
    suspend fun uninstall(): Result<Unit> {
        pointAt { null }
        return CleanupModels.all.map { installer.uninstall(it.id) }.firstOrNull { it.isFailure } ?: Result.success(Unit)
    }

    /** At process start, before the warm-up: [useInstalled] if something asked ([requested]), else nothing at all. */
    suspend fun useIfRequested() {
        if (requested) useInstalled()
    }

    companion object {
        /**
         * Something asked for the pack in this process: the debug knob today (`DebugKnobs`, set before the app
         * starts), the setup step or Settings later. False in release builds.
         */
        @Volatile var requested = false

        /**
         * Sets each model's [ModelSource.installed] from [dirOf] (its install dir, or null when not installed),
         * with the catalog's SHA-256 values, which the download verified: the models' ids (G1). Returns how many
         * are installed.
         */
        internal fun pointAt(dirOf: (String) -> File?): Int {
            fun installed(m: CleanupModel, path: (File) -> File): ModelSource.Installed? =
                dirOf(m.id)?.let { dir -> ModelSource.Installed(path(dir), m.files.map { it.sha256 }) }

            val df3 = CleanupModels.byId(CleanupModels.NOISE_REDUCTION)!!
            val x7 = CleanupModels.byId(CleanupModels.VOICE_ISOLATION)!!
            val cam = CleanupModels.byId(CleanupModels.SPEAKER_CHECK)!!
            NoiseReduction.source.installed = installed(df3) { File(it, df3.files.single().name) }
            VoiceIsolation.source.installed = installed(x7) { it }
            SpeakerCheck.source.installed = installed(cam) { File(it, cam.files.single().name) }
            val sources = listOf(NoiseReduction.source, VoiceIsolation.source, SpeakerCheck.source)
            return sources.count { it.installed != null }.also {
                Log.i(TAG, "Voice-cleanup models installed: $it of ${sources.size}")
            }
        }

        /**
         * For a pack model's id: runs [swap] (the installer deleting its files) unless that model is loading right
         * now ([SharedModel.ifNotLoading]: no load starts meanwhile), and says whether it ran; null for any other
         * id. The installer retries until it runs ([ModelInstaller.uninstall] through
         * [app.marmalade.stt.install.EngineRelease.swapIfIdle]), as it waits for an idle engine (#142). An enrolment
         * reads the files only in those loads; a model already loaded runs from memory, so a session or enrolment
         * using it is unaffected.
         */
        internal fun swapIfNotLoading(id: String, swap: () -> Unit): Boolean? {
            val run = { swap(); true }
            return when (id) {
                CleanupModels.NOISE_REDUCTION -> NoiseReduction.ifNotLoading(run)
                CleanupModels.VOICE_ISOLATION -> VoiceIsolation.ifNotLoading(run)
                CleanupModels.SPEAKER_CHECK -> SpeakerCheck.ifNotLoading(run)
                else -> return null
            } ?: false
        }

        private const val TAG = "CleanupPack"
    }
}
