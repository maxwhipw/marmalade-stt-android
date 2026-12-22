package app.marmalade.stt.speech

import android.util.Log
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.data.forEngine
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The `TextPipeline` for the user's current cleanup settings, rebuilt each
 * time [TextProcSettings.config] emits a new config. The voice keyboard, the
 * speech-input activity and the RecognitionService each hold one for as long
 * as they live, in their own [scope].
 */
class LivePipeline(scope: CoroutineScope, settings: TextProcSettings) {

    private val latest: StateFlow<TextPipeline?> = settings.config
        // Unreadable settings are the defaults here, as for the other settings (#141): these scopes have no
        // handler, and an uncaught error would end the keyboard's process (#302). Not in TextProcSettings
        // itself: a screen that edits a list writes back what it read there.
        .catch { e ->
            if (e !is IOException) throw e
            Log.w(TAG, "Couldn't read the cleanup settings; using the defaults", e)
            emit(TextProcConfig())
        }
        .distinctUntilChanged()
        .map { TextPipeline(it) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The pipeline for the current settings. Waits only until the settings are first read. */
    suspend fun get(): TextPipeline = latest.filterNotNull().first()

    @Volatile
    private var overridden: TextPipeline? = null

    /**
     * The pipeline for the current settings, cleaning up [engine]'s text in
     * [language] (and [otherLanguages], [forEngine]) instead of the active engine's in the
     * settings' language: a request from another app, whose language may
     * route it to another engine (#139). Without [personal], the user's
     * snippets and replacement dictionary are left out. The last one is kept,
     * so a request doesn't rebuild it for every event.
     */
    suspend fun get(
        engine: SttEngineDescriptor,
        language: String,
        personal: Boolean = true,
        otherLanguages: Set<String> = emptySet(),
    ): TextPipeline {
        val current = get()
        val config = current.config.forEngine(engine, language, otherLanguages)
            .let { if (personal) it else it.copy(snippets = emptyList(), replacements = emptyList()) }
        if (config == current.config) return current
        overridden?.takeIf { it.config == config }?.let { return it }
        return TextPipeline(config).also { overridden = it }
    }

    private companion object {
        const val TAG = "LivePipeline"
    }
}
