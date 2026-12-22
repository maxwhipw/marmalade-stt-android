package app.marmalade.stt.install

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.marmalade.stt.MainActivity
import app.marmalade.stt.R
import app.marmalade.stt.ui.byteProgress
import app.marmalade.stt.ui.numberLocale
import app.marmalade.stt.ui.screen.downloadingStatusRes
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   ModelDownloads.start(id) ──keepAlive──► startForegroundService(this)
//     onStartCommand: startForeground(dataSync) at once (Android's deadline)
//     downloads.running ──first id──► installer.activity(id) ──► the notification
//       (an update's progress too, #119)
//     running empty ──► stopForeground + stopSelfResult(last start id)
//   Android 15+'s 6-hour dataSync limit ──onTimeout──► downloads.cancelAll()
//     (each download is left Paused) and stop.
// -----------------------------------------------------------------------------

/**
 * A foreground service ("data sync") that runs while any model download does,
 * so Android doesn't cut the app's network when the screen turns off or the
 * user leaves the app (#74). It does no work itself: [ModelDownloads] runs
 * the downloads, this keeps the process in a state where they may use the
 * network, and shows their progress.
 *
 * A download never asks for the notification permission (Max, #232: only
 * the first file run does): without it Android 13+ hides the progress
 * notification but still runs the service (checked on the API 35 emulator:
 * the download survived the screen turning off). Android 12 and older, and
 * a phone whose user allowed it at a file run, show it.
 */
@AndroidEntryPoint
class ModelDownloadService : Service() {

    @Inject lateinit var downloads: ModelDownloads

    @Inject lateinit var installer: ModelInstaller

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    /**
     * In the foreground for a download; false from the start, and again once it left. The watcher shows nothing
     * then (#302): a cancelled download's last update would leave an ongoing notification behind the service.
     */
    private var serving = false
    private var lastStartId = 0
    private val throttle = NotifyThrottle()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Android requires startForeground soon after startForegroundService,
        // even when the download has already finished.
        val foreground = goForegroundOrPause(
            goForeground = { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(null), foregroundType()) },
            pause = downloads::cancelAll,
            stop = { stopSelfResult(startId) },
        )
        if (!foreground) return START_NOT_STICKY
        // Every download ended before this start came, and the watcher may have seen it already.
        if (downloads.running.value.isEmpty()) {
            end()
            return START_NOT_STICKY
        }
        serving = true
        if (!watching) {
            watching = true
            scope.launch { watch() }
        }
        return START_NOT_STICKY
    }

    /** Leaves the foreground and stops, unless a newer start is on its way: its onStartCommand decides again. */
    private fun end() {
        serving = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun watch() {
        downloads.running
            .flatMapLatest { ids ->
                val id = ids.firstOrNull() ?: return@flatMapLatest flowOf(null)
                installer.activity(id).map { id to it }
            }
            .collect { current ->
                if (!serving) return@collect
                if (current == null) end() else update(current.first, current.second)
            }
    }

    /** Called by Android 15+ when the day's 6 hours of data sync are used up. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground time used up; pausing the downloads")
        downloads.cancelAll()
        end()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Throttled ([NotifyThrottle]). Downloads don't ask for POST_NOTIFICATIONS (ARCHITECTURE, #74,
     * #232): on Android 13+ without it the notification just stays hidden, and the foreground
     * service runs regardless.
     */
    @SuppressLint("NotificationPermission")
    private fun update(engineId: String, state: InstallState) {
        if (!throttle.shouldPost(state, SystemClock.elapsedRealtime())) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, notification(engineId to state))
    }

    private fun notification(current: Pair<String, InstallState>?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.download_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            MainActivity.openIntent(this),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
        val engine = current?.first?.let(SttEngineCatalog::byId)
        val state = current?.second
        if (engine != null) builder.setContentTitle(engine.displayName)
        if (state is InstallState.Downloading) {
            val progress = byteProgress(state.bytesDone, state.totalBytes, numberLocale(resources))
            builder.setContentText(
                getString(downloadingStatusRes(state.trouble), getString(R.string.engine_progress_bytes, progress.done, progress.total)),
            )
            builder.setProgress(PROGRESS_MAX, scaled(state.bytesDone, state.totalBytes), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun scaled(done: Long, total: Long): Int =
        if (total <= 0L) 0 else (done.coerceIn(0L, total) * PROGRESS_MAX / total).toInt()

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0

    companion object {
        internal const val TAG = "ModelDownloadService"
        private const val CHANNEL = "model_downloads"
        private const val NOTIFICATION_ID = 74
        private const val PROGRESS_MAX = 1000

        /**
         * Start the service. Only while the app is in front: Android 12+
         * refuses a foreground service started from the background, and
         * then the download runs without one (logged, not fatal).
         */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ModelDownloadService::class.java))
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (API 31+) is an IllegalStateException.
                Log.w(TAG, "Couldn't start the download service", e)
            }
        }
    }
}

/**
 * Runs [goForeground]; when Android refuses (ForegroundServiceStartNotAllowedException,
 * an [IllegalStateException], e.g. a start that raced the app into the
 * background), the downloads would lose the network anyway, so they are
 * paused ([pause]: each left Paused with its bytes) and the service stops
 * ([stop]). Returns whether the service is in the foreground.
 */
internal fun goForegroundOrPause(goForeground: () -> Unit, pause: () -> Unit, stop: () -> Unit): Boolean =
    try {
        goForeground()
        true
    } catch (e: IllegalStateException) {
        Log.w(ModelDownloadService.TAG, "Android refused the foreground service; pausing the downloads", e)
        pause()
        stop()
        false
    }

/**
 * The download notification's throttle: at most one progress update a second, since Android
 * drops an app's updates past a few per second; but never held back when the trouble changes
 * ("can't reach", "stalled" or none, #233), which may then not change again for an hour.
 */
internal class NotifyThrottle(private val intervalMs: Long = 1_000L) {
    private var lastAt = 0L
    private var lastTrouble: DownloadTrouble? = null

    fun shouldPost(state: InstallState, nowMs: Long): Boolean {
        val trouble = (state as? InstallState.Downloading)?.trouble
        if (state is InstallState.Downloading && trouble == lastTrouble && nowMs - lastAt < intervalMs) return false
        lastAt = nowMs
        lastTrouble = trouble
        return true
    }
}
