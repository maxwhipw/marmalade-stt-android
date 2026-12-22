package app.marmalade.stt.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** The activity this context belongs to, or null (a service's, the application's). */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
