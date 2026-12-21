package app.marmalade.stt.recognizer

import app.marmalade.stt.speech.SessionStop
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The RecognitionService's requests over time (#90), apart from the
 * framework so it is unit-tested:
 *
 * - **One at a time.** Android lets one session run (it turns a second
 *   client away busy itself), so a request of ours still running when a new
 *   one starts is one the framework is done with: cancelled, or its client
 *   died and the cancel is still on its way. The new request cancels it and
 *   waits for it to let go of the engine (a model load can't be
 *   interrupted); starting before it has would fail busy. A request
 *   cancelled while it waits still ends only after the one it waited for,
 *   so the next request in line waits for the real holder too.
 * - **A stop belongs to its request** ([Request.sessionStop], #140). One
 *   that comes while the request waits for the previous one, routes its
 *   language or loads its engine is kept until the engine listens, and it
 *   never reaches another session: not the previous request's, nor the
 *   user's own while this one is still on its way to being turned away busy.
 * - **The caller's audio stream belongs to its request.** It is closed when
 *   the request ends, however it ends: an error before the engine started,
 *   a cancel while it waited for the previous request, a scope cancelled
 *   before it ran. The engine's capture closes it too when it is done with
 *   it; closing twice does nothing.
 *
 * Call [start], [stop] and [cancel] on one thread (the service's main thread).
 */
class ServiceRequests(private val scope: CoroutineScope) {

    /** One request. Its body runs as the receiver of this. */
    class Request internal constructor(private val onStop: () -> Unit) {
        /** The request's session's stop: listen with it (`ListenRequest.stop`). */
        val sessionStop = SessionStop()

        internal lateinit var job: Job

        internal fun stop() {
            onStop()
            sessionStop.stop()
        }
    }

    private var current: Request? = null

    /**
     * Start a request: [body] runs on [scope] once the previous request has
     * ended.
     *
     * @param stream the caller's audio stream, closed when this request ends;
     *   null for the mic.
     * @param onStop called on [stop] (`ServiceSession.stopped`).
     */
    fun start(stream: Closeable?, onStop: () -> Unit = {}, body: suspend Request.() -> Unit): Job {
        val previous = current?.job
        val request = Request(onStop)
        current = request
        request.job = scope.launch {
            try {
                previous?.cancelAndJoin()
            } finally {
                // Cancelled while waiting: still end after it, or the next request would start too early.
                withContext(NonCancellable) { previous?.join() }
            }
            request.body()
        }
        // Also when the job never ran (a cancelled scope): a handler on a finished job runs at once.
        if (stream != null) request.job.invokeOnCompletion { runCatching { stream.close() } }
        return request.job
    }

    /** `stopListening`: the running request stops gracefully (what was heard is still transcribed). */
    fun stop() {
        current?.takeIf { it.job.isActive }?.stop()
    }

    /** `cancel`: the running request ends at once, with no answer. */
    fun cancel() {
        current?.job?.cancel()
    }
}
