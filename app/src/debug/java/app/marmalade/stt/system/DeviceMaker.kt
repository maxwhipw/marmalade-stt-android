package app.marmalade.stt.system

import android.os.Build
import java.io.IOException

/**
 * The phone's maker, as the setup guide sees it. Debug builds can fake it to
 * show a maker's own screens on the emulator (#97, the Samsung speech step):
 * `adb shell setprop debug.marmalade.manufacturer samsung`; an empty value
 * gives the real one back. Release builds read [Build.MANUFACTURER] only
 * (`src/release`).
 */
internal object DeviceMaker {

    private const val FAKE_PROP = "debug.marmalade.manufacturer"

    fun manufacturer(): String = fake() ?: Build.MANUFACTURER

    private fun fake(): String? = try {
        ProcessBuilder("getprop", FAKE_PROP).start().inputStream.bufferedReader().use { it.readText().trim() }
            .ifEmpty { null }
    } catch (e: IOException) {
        null
    }
}
