package app.marmalade.stt.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow

private const val TAG = "MicCapture"

/** The part of `AudioManager` [MediaFocus] uses; tests fake it. */
internal interface FocusSystem {
    /** Something plays on the media stream: music, a podcast, a video, a game. */
    fun isMediaPlaying(): Boolean

    /**
     * Asks for transient exclusive focus: the function that gives it back
     * when granted, null when denied. Each grant is its own request, so one
     * capture closing can't give back another's focus.
     */
    fun request(): (() -> Unit)?
}

/**
 * Pauses other apps' media while the microphone is open (#134, GitHub #19).
 * Each real mic capture asks for transient exclusive audio focus as it opens
 * and gives it back when it closes, so a player pauses (or ducks, its own
 * choice) and resumes after. Exclusive is the kind Android names for speech
 * recognition: no notification sounds meanwhile either.
 *
 * - Only when media is playing. With nothing to pause, focus would only send
 *   a focus loss to whichever app holds it, which may be the app that asked
 *   us to listen (a RecognitionService caller).
 * - A caller's own audio stream (`EXTRA_AUDIO_SOURCE`, Waze) takes no focus:
 *   the caller records it and manages focus itself. Only [openAndroidMic]'s
 *   captures do.
 * - Released on [MicCapture.close], which every session's exit path calls
 *   (stop, cancel, error, a lost mic). If our process dies, Android drops its
 *   focus and the player gets it back.
 * - Android 16 grants focus to apps targeting SDK 35+ (we do) only while
 *   their process counts as foreground (AOSP `HardeningEnforcer`: the
 *   `TAKE_AUDIO_FOCUS` app op, foreground-only from Android 16). Our
 *   activities and the shown voice keyboard (bound with
 *   `BIND_FOREGROUND_SERVICE`) do. So does a RecognitionService request
 *   while we are the phone's speech recognition service: the system binds
 *   its default recognizer with `BIND_FOREGROUND_SERVICE` too
 *   (`SpeechRecognitionManagerServiceImpl.checkPrivilege`). Only an app
 *   that asks for our component by name while another service is the
 *   default gets a plain bind and is denied (#174, API 36 emulator); a
 *   microphone foreground service can't fix that, Android refuses to start
 *   one from there. A denial is logged and listening goes on without the
 *   pause.
 */
internal object MediaFocus {

    /** Set by the Application; null (JVM tests, before startup) takes no focus. */
    @Volatile
    var system: FocusSystem? = null

    fun install(context: Context) {
        system = AndroidFocusSystem(context.applicationContext.getSystemService(AudioManager::class.java))
    }

    /**
     * Opens the mic with [open] while holding focus, if media is playing.
     * The returned capture gives focus back on close; so does a failed open.
     */
    fun around(open: () -> MicCapture, focus: FocusSystem? = system): MicCapture {
        if (focus == null) return open()
        val release = try {
            hold(focus)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't ask for audio focus", e)
            null
        } ?: return open()
        val mic = try {
            open()
        } catch (e: Throwable) {
            release()
            throw e
        }
        return FocusedMic(mic, release)
    }

    private fun hold(focus: FocusSystem): (() -> Unit)? {
        if (!focus.isMediaPlaying()) return null
        val release = focus.request()
        Log.i(TAG, if (release != null) "Media playing: audio focus taken" else "Media playing: audio focus denied")
        return release
    }
}

/** [mic], giving its focus back ([release]) once it closes. */
private class FocusedMic(private val mic: MicCapture, private val release: () -> Unit) : MicCapture {
    private val closed = AtomicBoolean(false)

    override val hops: Flow<FloatArray> get() = mic.hops
    override val hasPlatformAgc: Boolean get() = mic.hasPlatformAgc
    override val live: Boolean get() = mic.live
    override val paced: Boolean get() = mic.paced
    override val pendingHops: Int get() = mic.pendingHops
    override val backlogHops: Int get() = mic.backlogHops

    override fun close() {
        try {
            mic.close()
        } finally {
            if (closed.compareAndSet(false, true)) {
                runCatching { release() }.onFailure { Log.w(TAG, "Couldn't give back audio focus", it) }
            }
        }
    }
}

private class AndroidFocusSystem(private val audio: AudioManager) : FocusSystem {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun isMediaPlaying(): Boolean = audio.isMusicActive

    override fun request(): (() -> Unit)? {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
        return { audio.abandonAudioFocusRequest(request) }
    }
}
