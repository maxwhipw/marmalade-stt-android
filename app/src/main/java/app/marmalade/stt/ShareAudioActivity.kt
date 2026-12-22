package app.marmalade.stt

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.content.IntentCompat

/**
 * Where another app's share of an audio file (`ACTION_SEND` of any audio type) lands
 * (#137, #219). It draws nothing: it hands the file to [MainActivity] in the
 * app's own task and finishes.
 *
 * Why not take the share in [MainActivity] itself: a sender that starts the
 * share with `FLAG_ACTIVITY_NEW_TASK`, with an intent equal to the root intent
 * of an existing task of ours (the same file shared again), only gets that task
 * brought to the front. Android calls no `onNewIntent`, so nothing would start.
 * Here, every share is a fresh activity: its own task (`taskAffinity=""`,
 * excluded from Recents) or the sender's, never one of the app's, and gone
 * once it has handed the file on. The hand-off ([MainActivity.transcribeIntent])
 * is `CLEAR_TOP | SINGLE_TOP` into the app's task, which Android always
 * delivers: the open Dictate screen gets it at `onNewIntent`, or a new one
 * starts with it.
 *
 * The read grant goes with it (`FLAG_GRANT_READ_URI_PERMISSION`), so it lasts
 * after this activity, which held the sender's, has gone.
 */
class ShareAudioActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedUri(intent)?.let { forward(this, it) }
        finish()
    }

    internal companion object {
        private const val TAG = "ShareAudio"

        /** The audio file another app shared, if this is a share of one (that can be read). */
        fun sharedUri(intent: Intent): Uri? {
            if (intent.action != Intent.ACTION_SEND || intent.type?.startsWith("audio/") != true) return null
            return readSent { IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }?.takeIf(::isContentUri)
        }

        /**
         * `content:` only: a `file:` URI would open the app's own private
         * files. A `content:` URI is still read with whatever grants the app
         * holds, not just the sender's; its text only ever shows on the
         * user's own Dictate screen.
         */
        fun isContentUri(uri: Uri): Boolean = uri.scheme == "content"

        /** Hands [uri] to [MainActivity] in the app's own task, with the read grant. */
        fun forward(context: Context, uri: Uri) {
            val intent = MainActivity.transcribeIntent(context, uri)
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: SecurityException) {
                // A sender that shared without granting us the file: we can't pass on what we
                // don't hold. Hand it on anyway, so Dictate says it can't read the file.
                Log.w(TAG, "No read grant to pass on with the shared file")
                intent.removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(intent)
            }
        }
    }
}
