package app.marmalade.stt

import android.util.Log

/**
 * [read]'s value from an intent another app sent, or null when its extras can't be read (#300). An app may put an
 * object of its own class in them, which we can't load: until Android 12 the first read of any extra unpacks them all
 * and throws, from Android 13 only the read of that extra does. Uncaught, it would end the process, which the voice
 * keyboard runs in too. After the throw, Android 12 and older keep the extras they had unpacked by then.
 */
internal inline fun <T> readSent(read: () -> T): T? = try {
    read()
} catch (e: RuntimeException) { // BadParcelableException, and whatever else a malformed parcel makes Android throw
    Log.w("SentIntent", "Another app's extras can't be read: ${e.javaClass.simpleName}")
    null
}
