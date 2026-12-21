package app.marmalade.stt.install

import android.util.Log
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MalformedURLException
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The one network call the installer makes. Production is [UrlHttpFetcher];
 * unit tests serve bytes from memory.
 */
interface HttpFetcher {
    /**
     * GET [url] starting at byte [fromBytes] (0 = the whole file). Follows
     * redirects (https only, at most [MAX_REDIRECTS]), calling [onRedirect]
     * with the host that answered as each one is followed: the next host
     * starts its own wait (#233).
     * [onConnected]: a TCP connection to the current host (named) is up, before TLS
     * (#233: from then on a slow answer is a slow link, not an unreachable
     * host). Not called for plain http.
     * Throws [InstallException] ([InstallFailure.NOT_AVAILABLE])
     * for 404/410, [HttpStatusException] for any other non-2xx, and
     * [IOException] for a connection error ([UrlHttpFetcher]: a [HostIOException]
     * naming the host, also from the stream's reads, #215). A server that ignores the Range header still returns a working
     * stream, with [RangeResult.startedAtBytes] = 0. The caller closes the
     * stream; closing it from another thread aborts a blocked read.
     * Cancelling the caller should end a connect or a wait for the headers
     * (the installer stops waiting for it either way, #142).
     */
    @Throws(IOException::class)
    suspend fun openRange(
        url: String,
        fromBytes: Long,
        onConnected: (host: String) -> Unit = {},
        onRedirect: (from: String) -> Unit = {},
    ): RangeResult
}

/**
 * Redirects [HttpFetcher.openRange] follows: a GitHub release asset takes one (to its CDN).
 * Past this many, it fails with an [HttpStatusException] from the host that sent the last one.
 */
const val MAX_REDIRECTS = 5

/**
 * @property stream the body.
 * @property startedAtBytes the file offset of the body's first byte:
 *   `fromBytes` when the server honoured the range (HTTP 206), 0 when it
 *   sent the whole file (HTTP 200).
 * @property totalBytes the size of the whole file as the server states it
 *   (a 200's Content-Length, a 206's Content-Range total), or null when it
 *   doesn't. A captive portal's login page fails the installer's check of
 *   it against the catalog size (#74).
 * @property host the host that answered (after redirects), for messages (#215).
 */
data class RangeResult(
    val stream: InputStream,
    val startedAtBytes: Long,
    val totalBytes: Long? = null,
    val host: String? = null,
)

/**
 * A non-2xx answer other than 404/410 (those are [InstallFailure.NOT_AVAILABLE]),
 * from [host] when known (#215).
 * Only [retryable] codes are worth asking again (#74): a timeout, a rate
 * limit or a server error; 401, 403, 416 and the other 4xx won't change.
 */
class HttpStatusException(val code: Int, val host: String? = null) : IOException("HTTP $code${host?.let { " from $it" }.orEmpty()}") {
    val retryable: Boolean get() = code == 408 || code == 429 || code in 500..599
}

/**
 * [HttpFetcher] over `HttpURLConnection`. A GitHub release asset answers with
 * a 302 to a short-lived signed CDN URL; every request starts again from the
 * release URL.
 *
 * It follows redirects itself, one connection per hop (#233), so the installer
 * times each host on its own, and says when each hop's TCP connection is up
 * ([ConnectSignal]), so only a host that takes no connection is "can't reach":
 * on a slow link a TLS handshake and a 302 can take 15 s (the emulator's EDGE
 * and UMTS), and that's slow, not unreachable. Each hop sends the same headers,
 * the Range included, so a resume survives the 302. Only to https (http only
 * from http, for local test servers), as `instanceFollowRedirects` did: a
 * redirect elsewhere, or past [MAX_REDIRECTS], fails as an [HttpStatusException]
 * with that redirect's code and host.
 *
 * A cancel while it connects or waits for the headers hangs up
 * (`disconnect()`), which ends them at once instead of after the timeouts (#142).
 *
 * Every connection error, opening or reading, comes wrapped in a [HostIOException]
 * naming the host it happened on (#215): the hop's own, so a blocked CDN is named,
 * not the github.com URL that redirected to it.
 *
 * [connect] is a seam so tests can hand in a fake connection instead of
 * opening a socket; [readTimeoutMs], the stall window, so they needn't wait 20 s.
 */
class UrlHttpFetcher internal constructor(
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
    private val connect: (String) -> HttpURLConnection,
) : HttpFetcher {

    constructor() : this(READ_TIMEOUT_MS, { url -> URL(url).openConnection() as HttpURLConnection })

    /** Tests: a stall window other than [READ_TIMEOUT_MS]. */
    internal constructor(readTimeoutMs: Int) : this(readTimeoutMs, { url -> URL(url).openConnection() as HttpURLConnection })

    override suspend fun openRange(url: String, fromBytes: Long, onConnected: (String) -> Unit, onRedirect: (String) -> Unit): RangeResult {
        val line = Line()
        return try {
            disconnectOnCancel(line) { follow(url, fromBytes, line, onConnected, onRedirect) }
        } catch (e: CancellationException) {
            // Cancelled as it opened: the body never reaches the caller.
            line.hangUp()
            throw e
        }
    }

    /** The hop being opened, for a cancel to hang up; once hung up, no further hop starts. */
    private class Line {
        private val conn = AtomicReference<HttpURLConnection?>()

        @Volatile private var hungUp = false

        fun use(c: HttpURLConnection) {
            conn.set(c)
            if (hungUp) {
                c.disconnect()
                throw CancellationException("Cancelled between redirects")
            }
        }

        val cancelled: Boolean get() = hungUp

        fun hangUp() {
            hungUp = true
            conn.get()?.disconnect()
        }
    }

    private fun request(url: String, fromBytes: Long, onConnected: (String) -> Unit): HttpURLConnection = connect(url).apply {
        // This connection only, around its own factory: trust, hostname checks and TLS settings unchanged.
        if (this is HttpsURLConnection) {
            val host = this.url.host
            sslSocketFactory = ConnectSignal(sslSocketFactory) { onConnected(host) }
        }
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = readTimeoutMs
        instanceFollowRedirects = false
        requestMethod = "GET"
        // Android's default names the phone model and its build (#142).
        setRequestProperty("User-Agent", USER_AGENT)
        // Byte offsets must refer to the file itself, not a gzip of it.
        setRequestProperty("Accept-Encoding", "identity")
        // Never kept for a later request: each connection has its own ConnectSignal factory.
        setRequestProperty("Connection", "close")
        if (fromBytes > 0L) setRequestProperty("Range", "bytes=$fromBytes-")
    }

    private fun follow(
        url: String,
        fromBytes: Long,
        line: Line,
        onConnected: (String) -> Unit,
        onRedirect: (String) -> Unit,
    ): RangeResult {
        var at = url
        var redirects = 0
        while (true) {
            val conn = request(at, fromBytes, onConnected)
            line.use(conn)
            when (val hop = open(conn, fromBytes)) {
                is Hop.Opened -> return hop.range
                is Hop.Redirect -> {
                    redirects++
                    val to = hop.to
                    if (to == null || redirects > MAX_REDIRECTS || !followable(conn.url, to)) {
                        Log.w(TAG, "Not following redirect $redirects from ${hop.host} to ${to?.protocol ?: "a bad URL"}")
                        throw HttpStatusException(hop.code, hop.host)
                    }
                    if (line.cancelled) throw CancellationException("Cancelled between redirects")
                    onRedirect(hop.host)
                    at = to.toString()
                }
            }
        }
    }

    /** What one request got: the file, or a redirect ([to] null when its `Location` isn't a URL). */
    private sealed interface Hop {
        class Opened(val range: RangeResult) : Hop
        class Redirect(val code: Int, val host: String, val to: URL?) : Hop
    }

    private fun open(conn: HttpURLConnection, fromBytes: Long): Hop {
        try {
            conn.connect()
            val code = conn.responseCode
            val host = conn.url.host
            val location = if (code in REDIRECT_CODES) conn.getHeaderField("Location") else null
            if (location != null) {
                conn.disconnect()
                val to = try {
                    URL(conn.url, location)
                } catch (e: MalformedURLException) {
                    null
                }
                return Hop.Redirect(code, host, to)
            }
            if (code !in 200..299) {
                // The host only: a hop's URL can be a short-lived signed CDN link.
                Log.w(TAG, "HTTP $code for a model file from $host")
                if (code == 404 || code == 410) {
                    throw InstallException(InstallFailure.NOT_AVAILABLE, NOT_AVAILABLE_MESSAGE)
                }
                throw HttpStatusException(code, host)
            }
            val contentRange = conn.getHeaderField("Content-Range")
            val startedAt = if (code == 206 && fromBytes > 0L) contentRangeStart(contentRange) ?: fromBytes else 0L
            val total = if (code == 206) {
                contentRangeTotal(contentRange)
            } else {
                conn.getHeaderField("Content-Length")?.toLongOrNull()
            }
            val body = object : FilterInputStream(conn.inputStream) {
                override fun read(): Int = reading(host) { super.read() }
                override fun read(b: ByteArray, off: Int, len: Int): Int = reading(host) { super.read(b, off, len) }
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            return Hop.Opened(RangeResult(body, startedAt, total, host))
        } catch (e: IOException) {
            conn.disconnect()
            throw when (e) {
                is InstallException, is HttpStatusException, is HostIOException -> e
                else -> HostIOException(conn.url.host, opening = true, e)
            }
        }
    }

    private inline fun <T> reading(host: String, read: () -> T): T = try {
        read()
    } catch (e: IOException) {
        throw HostIOException(host, opening = false, e)
    }

    /** Run [block] (blocking on [line]'s connection); a cancel meanwhile hangs it up, which ends it. */
    private suspend fun <T> disconnectOnCancel(line: Line, block: () -> T): T = coroutineScope {
        val done = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                // Not when [block] is done: the body is the caller's now.
                if (!done.get()) line.hangUp()
                throw e
            }
        }
        try {
            block()
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    private companion object {
        const val TAG = "UrlHttpFetcher"

        /** The redirects `instanceFollowRedirects` follows; 304 needs a conditional request, which we never send. */
        val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

        /** https, or http from http: never from https down to http, never another scheme. */
        fun followable(from: URL, to: URL): Boolean =
            to.protocol == "https" || (to.protocol == "http" && from.protocol == "http")

        /**
         * Per address the host resolves to (#233, Max: a standard 10–15 s): a silent drop on a
         * CDN with four addresses fails after 40 s, but the installer says "can't reach" after
         * [ModelInstaller.CONNECT_WARN_MS] while it goes on trying.
         */
        const val CONNECT_TIMEOUT_MS = 10_000

        /**
         * The stall window (#233): no bytes for this long, and the read fails ("download
         * stalled", then a retry). A trickle never trips it, however slow: it counts from the
         * last byte. 20 s is past TCP's first four retransmission waits (1 + 2 + 4 + 8 s), so a
         * connection that recovers by itself on a weak phone network gets the chance, and
         * well under the old 30 s, so the user hears soon.
         */
        const val READ_TIMEOUT_MS = 20_000

        /** The same for every phone and version: nothing about the device or the app's age. */
        const val USER_AGENT = "MarmaladeSTT"
    }
}

/**
 * [delegate], calling [connected] once a TCP connection to the host is up and before TLS starts
 * (#233). HTTP stacks connect a plain socket and hand it to
 * `createSocket(socket, host, port, autoClose)` (Android's, and the JDK's, since the unconnected
 * `createSocket()` isn't overridden here and so is refused); the overloads that connect on their
 * own call it once they return. Every socket is the delegate's, untouched. A new one per
 * connection also means an https connection is never pooled for a later request.
 */
internal class ConnectSignal(private val delegate: SSLSocketFactory, private val connected: () -> Unit) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket, host: String?, port: Int, autoClose: Boolean): Socket {
        connected()
        return delegate.createSocket(s, host, port, autoClose)
    }

    override fun createSocket(host: String?, port: Int): Socket =
        delegate.createSocket(host, port).also { connected() }

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).also { connected() }

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        delegate.createSocket(host, port).also { connected() }

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        delegate.createSocket(address, port, localAddress, localPort).also { connected() }
}

/** The first byte offset in a `Content-Range: bytes 100-299/300` header, or null. */
internal fun contentRangeStart(header: String?): Long? =
    header?.let { Regex("""bytes\s+(\d+)-""").find(it)?.groupValues?.get(1)?.toLongOrNull() }

/** The whole file's size in a `Content-Range: bytes 100-299/300` header, or null (also when it is `*`, unknown). */
internal fun contentRangeTotal(header: String?): Long? =
    header?.let { Regex("""/(\d+)\s*$""").find(it)?.groupValues?.get(1)?.toLongOrNull() }
