package app.marmalade.stt.system

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit

/** Whether the app may use the microphone. */
fun Context.hasMicPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Android's microphone prompt, for everything that asks: Dictate, the
 * benchmark, the setup guide and the keyboard's MicPermissionActivity (#301).
 *
 * After "Don't allow" twice Android refuses without showing the prompt, and
 * only the app's settings page can turn the microphone on. It doesn't say so:
 * `shouldShowRequestPermissionRationale` is false then, but also when the user
 * closed the very first prompt without answering (Android 11+), where asking
 * again works. So a refusal without the rationale counts as blocked only if
 * the one before it was a refusal too. That is kept on disk, or a phone
 * blocked long ago would need two taps after every app start.
 */
object MicPrompt {
    private const val PREFS = "mic_prompt"
    private const val REFUSED = "refused"

    /**
     * Call with every answer. Returns whether the prompt is blocked: send the
     * user to the app's settings page instead of asking again.
     */
    fun answered(activity: Activity, granted: Boolean): Boolean {
        val prefs = prefs(activity)
        val refusedBefore = prefs.getBoolean(REFUSED, false)
        prefs.edit { putBoolean(REFUSED, !granted) }
        return !granted && refusedBefore && !willAsk(activity)
    }

    /** Call where the microphone turns out to be allowed, say in Android's settings: earlier refusals no longer count. */
    fun allowed(context: Context) = prefs(context).edit { putBoolean(REFUSED, false) }

    /** True once the user has said no and Android will still ask again; false says nothing by itself. */
    fun willAsk(activity: Activity): Boolean =
        activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
