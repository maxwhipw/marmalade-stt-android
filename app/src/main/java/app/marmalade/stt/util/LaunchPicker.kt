package app.marmalade.stt.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.util.Log
import android.widget.Toast
import app.marmalade.stt.R

/**
 * Runs [launch], which opens Android's file or folder picker. A phone without
 * one (some stripped-down builds, or its Files app disabled) throws there;
 * a toast says so instead of the app closing (#301).
 */
inline fun launchPicker(context: Context, launch: () -> Unit) {
    try {
        launch()
    } catch (e: ActivityNotFoundException) {
        Log.w("LaunchPicker", "No document picker", e)
        Toast.makeText(context.applicationContext, R.string.file_no_picker, Toast.LENGTH_LONG).show()
    }
}
