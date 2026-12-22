package app.marmalade.stt.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast

/**
 * Open [url] in the user's browser. When no app can handle it (de-Googled or
 * work-profile devices with no browser), a toast shows the address, without
 * its query, and this returns false (#301).
 */
fun openUrl(context: Context, url: String): Boolean =
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    } catch (e: ActivityNotFoundException) {
        Log.w("OpenUrl", "No app can open $url", e)
        Toast.makeText(context.applicationContext, url.substringBefore('?'), Toast.LENGTH_LONG).show()
        false
    }
