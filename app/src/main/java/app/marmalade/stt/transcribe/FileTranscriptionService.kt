package app.marmalade.stt.transcribe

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
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.marmalade.stt.MainActivity
import app.marmalade.stt.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Keeps the process in the foreground, and the CPU awake, while a file is
 * transcribed ([FileTranscription], #137), so the run survives the screen
 * turning off and the user leaving the app; and shows its progress, with a
 * Cancel action. It does no work itself, and the "done" notification is
 * [FileTranscription]'s to post ([notifyDone]), so this service's own end
 * can't lose it.
 *
 * Its type is "media processing" on Android 15+, the type made for long work
 * on media files, and "data sync" before it (whose documented uses include
 * local file processing; media processing doesn't exist there). Both give
 * an app six hours a day on Android 15+; [onTimeout] then ends the run, with
 * what it transcribed kept. A partial wake lock, held from the start to the
 * end of the run (at most [WAKE_LOCK_MS]), keeps the decoding going with the
 * screen off: a foreground service alone doesn't stop the CPU sleeping.
 * [FileServiceControl] makes the start and stop decisions.
 *
 * The notification permission is asked for once, when the first file run
 * starts ([NotificationAsk], #232); without it, Android 13+ hides the
 * notification and still runs the service. On the lock screen it shows
 * without the file's name.
 */
@AndroidEntryPoint
class FileTranscriptionService : Service() {

    @Inject lateinit var files: FileTranscription

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastNotified = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    private val control by lazy { FileServiceControl(files.run, scope, platform) }

    private val platform =
        object : FileServiceControl.Platform {
            override fun goForeground(run: FileRun?): Boolean = try {
                // The platform's call, not ServiceCompat's: on an API 35 emulator ServiceCompat.startForeground
                // (androidx.core 1.15) started it with no type, and Android refused it (#137).
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification(run), foregroundType())
                } else {
                    startForeground(NOTIFICATION_ID, notification(run))
                }
                true
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException: the run goes on while the app is in front.
                Log.w(TAG, "Android refused the foreground service: ${e.javaClass.simpleName}")
                false
            }

            override fun holdWakeLock() {
                if (wakeLock != null) return
                wakeLock = getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MarmaladeStt:FileTranscription")
                    ?.apply {
                        setReferenceCounted(false)
                        acquire(WAKE_LOCK_MS)
                    }
            }

            override fun releaseWakeLock() {
                wakeLock?.takeIf { it.isHeld }?.release()
                wakeLock = null
            }

            override fun leaveForeground() = ServiceCompat.stopForeground(this@FileTranscriptionService, ServiceCompat.STOP_FOREGROUND_REMOVE)

            override fun stop(startId: Int): Boolean = stopSelfResult(startId)

            override fun show(run: FileRun) = update(run)
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            control.onCancelStart(startId)
            files.cancel()
        } else {
            // Android requires startForeground soon after startForegroundService, even when the run has already ended.
            control.onStart(startId)
        }
        return START_NOT_STICKY
    }

    /** Android 15+: the day's six hours of media processing (or data sync) are used up. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground time used up; ending the file run")
        // FileTranscription posts the "done" notification with the time-limit notice at the run's end.
        files.timedOut()
        control.onTimeout()
    }

    override fun onDestroy() {
        control.onDestroy()
        scope.cancel()
        super.onDestroy()
    }

    /** At most one update a second: Android drops an app's updates past a few per second. */
    @SuppressLint("NotificationPermission")
    private fun update(run: FileRun) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotified < UPDATE_INTERVAL_MS) return
        lastNotified = now
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(run))
    }

    private fun notification(run: FileRun?): Notification {
        ensureChannel(this)
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, FileTranscriptionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val fraction = run?.fraction
        fun builder() = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.dictate_file_transcribing))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply {
                if (fraction != null) setProgress(PROGRESS_MAX, (fraction * PROGRESS_MAX).toInt(), false) else setProgress(0, 0, true)
            }
        return builder()
            .setContentText(run?.name)
            .setContentIntent(openApp(this))
            .addAction(Notification.Action.Builder(null, getString(R.string.file_cancel), cancel).build())
            // The file's name is the user's business: the lock screen shows the public version, without it.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().build())
            .build()
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }

    companion object {
        private const val TAG = "FileTranscriptionSvc"
        private const val CHANNEL = "file_transcription"
        private const val NOTIFICATION_ID = 137
        private const val DONE_NOTIFICATION_ID = 138
        private const val PROGRESS_MAX = 1000
        private const val UPDATE_INTERVAL_MS = 1_000L
        private const val ACTION_CANCEL = "app.marmalade.stt.action.CANCEL_FILE"

        /**
         * The wake lock's ceiling, a safety net: on Android 15+ the six-hour limit ends a run first; below it
         * nothing does, and a day covers any recording someone would transcribe.
         */
        private const val WAKE_LOCK_MS = 24L * 60 * 60 * 1000

        /**
         * Start the service. Only while the app is in front (the user just
         * picked or shared a file): Android 12+ refuses a foreground service
         * started from the background, and then the run goes on without one
         * (logged, not fatal).
         */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, FileTranscriptionService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Couldn't start the file transcription service: ${e.javaClass.simpleName}")
            }
        }

        /**
         * A run ended with no Dictate screen on show: finished, or [stopped]
         * early (an error, a cut-short read, the time limit; the app says
         * which). A tap opens the app, where the text is. No file name.
         */
        @SuppressLint("NotificationPermission")
        fun notifyDone(context: Context, stopped: Boolean) {
            ensureChannel(context)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(context.getString(if (stopped) R.string.file_stopped else R.string.file_done))
                // On the Dictate tab, where the text is (#222), whichever tab the app was left on.
                .setContentIntent(
                    PendingIntent.getActivity(context, 2, MainActivity.dictateIntent(context), PendingIntent.FLAG_IMMUTABLE),
                )
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(DONE_NOTIFICATION_ID, notification)
        }

        /** The run's text reached a screen on show: the "done" notification has nothing left to say. */
        fun clearDone(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(DONE_NOTIFICATION_ID)
        }

        private fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.file_channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            0,
            MainActivity.openIntent(context),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/**
 * [FileTranscriptionService]'s decisions (#137, #218), apart from Android so
 * they are unit-tested: go foreground at every start (Android requires it),
 * but hold the wake lock, watch [runs] and stay only while a run goes on;
 * leave as soon as no run does, whether the end came before this start (a
 * start that arrives after its run already ended, or one whose end the flow
 * conflated away) or after it. Once it has left, nothing it watches shows the
 * notification again until a start brings it back: a progress update after a
 * refused start or the time limit would leave an ongoing notification behind.
 * Main thread: the service's calls and the watcher's ([scope] is the main one).
 */
internal class FileServiceControl(
    private val runs: StateFlow<FileRun?>,
    private val scope: CoroutineScope,
    private val platform: Platform,
) {

    interface Platform {
        /** startForeground with [run]'s notification; false if Android refused it. */
        fun goForeground(run: FileRun?): Boolean
        fun holdWakeLock()
        fun releaseWakeLock()
        fun leaveForeground()

        /** stopSelfResult: false when a newer start is on its way (which then decides again). */
        fun stop(startId: Int): Boolean

        /** Update the notification's progress. */
        fun show(run: FileRun)
    }

    private var lastStartId = 0
    private var watcher: Job? = null

    /** In the foreground for a run going on; false from the start, and again once it left. */
    private var serving = false

    fun onStart(startId: Int) {
        lastStartId = startId
        val run = runs.value
        val foreground = platform.goForeground(run)
        if (!foreground || run?.running != true) {
            end()
            return
        }
        serving = true
        platform.holdWakeLock()
        if (watcher == null) watcher = scope.launch { runs.collect { onRun(it) } }
    }

    /** A start for the notification's Cancel: the service stops unless it is serving a run (whose end then stops it). */
    fun onCancelStart(startId: Int) {
        lastStartId = startId
        if (!serving) platform.stop(startId)
    }

    private fun onRun(run: FileRun?) {
        if (!serving) return
        if (run?.running == true) platform.show(run) else end()
    }

    fun onTimeout() = end()

    fun onDestroy() {
        serving = false
        watcher?.cancel()
        platform.releaseWakeLock()
    }

    private fun end() {
        serving = false
        platform.releaseWakeLock()
        platform.leaveForeground()
        platform.stop(lastStartId)
    }
}
