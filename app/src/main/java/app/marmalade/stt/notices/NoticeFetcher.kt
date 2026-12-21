package app.marmalade.stt.notices

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** What one fetch of the notices file came to. */
sealed interface FetchResult {
    /** HTTP 200 with a body of at most [NoticeFile.MAX_BYTES]. */
    data class Ok(val text: String) : FetchResult

    /** The server answered, but with no usable file: 404/410, or a body over the limit. */
    data object Gone : FetchResult

    /** No answer worth acting on: offline, DNS, TLS, a timeout, any other status. */
    data object Failed : FetchResult
}

/**
 * Fetches the notices file (#190): one bare GET of a fixed URL. No query, no
 * cookies, no cache, no redirects (the file's host is the only one ever
 * contacted), and a User-Agent without a version, as the model downloads
 * send (UrlHttpFetcher). Nothing here logs or throws: every failure is a
 * [FetchResult].
 *
 * [connect] is a seam so tests can hand in a fake connection.
 */
class NoticeFetcher internal constructor(
    private val connect: (String) -> HttpURLConnection,
    private val now: () -> Long = System::nanoTime,
) {
    constructor() : this({ url -> URL(url).openConnection() as HttpURLConnection })

    /** Blocks for at most about [TOTAL_MS] (plus a connect); call it off the main thread. */
    fun fetch(url: String = URL_V1): FetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = connect(url).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                // The size limit is on the file's own bytes, not a gzip of them.
                setRequestProperty("Accept-Encoding", "identity")
            }
            when (conn.responseCode) {
                200 -> read(conn)
                404, 410 -> FetchResult.Gone
                else -> FetchResult.Failed
            }
        } catch (e: Exception) { // IOException, and whatever else a broken network stack throws
            FetchResult.Failed
        } finally {
            conn?.disconnect()
        }
    }

    private fun read(conn: HttpURLConnection): FetchResult {
        if (conn.getHeaderField("Content-Length")?.toLongOrNull()?.let { it > NoticeFile.MAX_BYTES } == true) {
            return FetchResult.Gone
        }
        val deadline = now() + TOTAL_MS * 1_000_000L
        val out = ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > NoticeFile.MAX_BYTES) return FetchResult.Gone
                // A server dripping bytes under the read timeout must not hold the check open.
                if (now() > deadline) return FetchResult.Failed
            }
        }
        return FetchResult.Ok(out.toString(Charsets.UTF_8.name()))
    }

    companion object {
        /** The STT app's file on the public repo's main branch (the TTS app has its own). */
        const val URL_V1 = "https://raw.githubusercontent.com/maxwhipw/marmalade-stt-android/main/notices/v1.json"

        /** The model downloads' User-Agent: nothing about the phone or the app's version. */
        const val USER_AGENT = "MarmaladeSTT"

        const val TIMEOUT_MS = 10_000

        /** The longest a body may take to arrive. */
        const val TOTAL_MS = 20_000L
    }
}
