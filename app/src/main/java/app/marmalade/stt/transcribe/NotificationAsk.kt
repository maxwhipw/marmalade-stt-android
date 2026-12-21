package app.marmalade.stt.transcribe

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether to ask for the notification permission now (#232, Max 2026-12-19):
 * once, on Android 13+, at the first file run (the picker or a share), so
 * the run's progress and its "done" notice can show. Never for model
 * downloads or other background work, and never again after that first run,
 * whatever the answer: a no still leaves a working run, its progress and
 * Cancel on the Dictate screen.
 */
@Singleton
class NotificationAsk @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataStore: DataStore<Preferences>,
) {
    /** The phone's API level. Tests: another. */
    internal var sdk: Int = Build.VERSION.SDK_INT

    /** Whether the app may post notifications. Tests: a fake. */
    internal var granted: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    /** Spent in this process: [asked] was called, its write may still be under way. */
    @Volatile private var spent = false

    /**
     * A file run started: whether to ask now. True on Android 13+ until the
     * dialog has been shown once ([asked]), unless the permission is granted:
     * then the chance is spent here, so a permission granted at the first run
     * and revoked later in Android's settings isn't asked for either. Reads
     * only otherwise, so a process that dies before a screen shows the dialog
     * keeps the chance for the next run.
     */
    suspend fun shouldAsk(): Boolean {
        if (sdk < Build.VERSION_CODES.TIRAMISU || spent) return false
        val done = try {
            dataStore.data.first()[ASKED] == true
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read the notification ask; not asking", e)
            return false
        }
        if (done) return false
        if (granted()) {
            asked()
            return false
        }
        return true
    }

    /** The dialog is showing (or the permission was granted already): the one chance is spent, for good. */
    suspend fun asked() {
        spent = true
        try {
            dataStore.edit { it[ASKED] = true }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save the notification ask", e)
        }
    }

    private companion object {
        const val TAG = "NotificationAsk"
        val ASKED = booleanPreferencesKey("file_run_notifications_asked")
    }
}
