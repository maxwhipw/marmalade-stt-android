package app.marmalade.stt.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred

/** False from the moment the screen goes off, before [Intent.ACTION_SCREEN_OFF] arrives. */
val Context.isScreenOn: Boolean get() = getSystemService(PowerManager::class.java).isInteractive

/**
 * Returns once the screen is off (at once if it is already). A listening session of ours watches this
 * instead of its panel being hidden (#325) or its screen being stopped (#326): right after a turn, on
 * Android 15 and 16, those can come seconds after the screen went off.
 *
 * The signal arrives on a thread of its own: on the main thread it waits while an activity is rebuilt after
 * a turn (1.2 s seen on a Pixel 6a, debug build).
 */
suspend fun Context.awaitScreenOff() {
    val off = CompletableDeferred<Unit>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            off.complete(Unit)
        }
    }
    val thread = HandlerThread("ScreenOff").apply { start() }
    val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
    ContextCompat.registerReceiver(this, receiver, filter, null, Handler(thread.looper), ContextCompat.RECEIVER_NOT_EXPORTED)
    try {
        if (isScreenOn) off.await()
    } finally {
        unregisterReceiver(receiver)
        thread.quitSafely()
    }
}
