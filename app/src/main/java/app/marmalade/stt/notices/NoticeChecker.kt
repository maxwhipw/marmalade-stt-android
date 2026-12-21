package app.marmalade.stt.notices

import app.marmalade.stt.BuildConfig
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * The notices check (#190): at most one attempt per [INTERVAL_MS], only when
 * the user has notices on, and only when the app's own screen asks
 * (NoticesViewModel: the Dictate tab starting, or the user turning notices
 * on). Nothing else calls it: not the voice keyboard, the speech popup or the
 * RecognitionService, and there is no background job. The attempt is stored
 * before the request goes out, in the same edit that checks notices are on
 * and a check is due ([NoticeSettings.claimAttempt]), so a failure, a kill or
 * a crash mid-fetch still waits for the next window, a switch-off just before
 * wins, and a check whose attempt can't be stored doesn't fetch.
 *
 * [requestCheck] runs in the checker's own scope, not the screen's: leaving
 * the screen mid-fetch doesn't throw away an attempt that was already
 * counted. It ends within the fetch's own time limits.
 *
 * What a fetch does to the stored file: a good file replaces it; a 404 or an
 * unusable answer (not format 1, too big, too deep, not JSON) removes it,
 * since the server no longer offers these notices; no answer (offline, a
 * timeout, any other status) keeps it until the next window. All of it
 * silently, and only while notices are still on.
 */
@Singleton
class NoticeChecker internal constructor(
    private val settings: NoticeSettings,
    private val fetcher: NoticeFetcher,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher,
    private val featureOn: Boolean,
) {
    @Inject
    constructor(settings: NoticeSettings) :
        this(settings, NoticeFetcher(), System::currentTimeMillis, Dispatchers.IO, BuildConfig.NOTICES_UI)

    private val running = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + io)

    /** [checkIfDue] in the checker's own scope; the job is for tests. */
    fun requestCheck(): Job = scope.launch { checkIfDue() }

    /** True when it fetched (for tests); a check already running makes this one a no-op. */
    suspend fun checkIfDue(): Boolean {
        if (!featureOn || !running.tryLock()) return false
        try {
            // On, due (a day away either way) and the attempt written, all in one edit; else no request.
            if (!settings.claimAttempt(clock(), INTERVAL_MS)) return false
            when (val result = withContext(io) { fetcher.fetch() }) {
                is FetchResult.Ok -> {
                    val usable = NoticeFile.parse(result.text) != null
                    settings.storeFetched(result.text.takeIf { usable }, NoticeFile.ids(result.text))
                }
                FetchResult.Gone -> settings.storeFetched(null, emptySet())
                FetchResult.Failed -> Unit
            }
            return true
        } catch (e: IOException) {
            // The settings file couldn't be read or written: no check this time, and no error either.
            return false
        } finally {
            running.unlock()
        }
    }

    companion object {
        const val INTERVAL_MS = 24 * 60 * 60 * 1000L
    }
}
