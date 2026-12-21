package app.marmalade.stt.system

import android.os.Build

/** The phone's maker. Debug builds can fake it (`src/debug`, #97). */
internal object DeviceMaker {
    fun manufacturer(): String = Build.MANUFACTURER
}
