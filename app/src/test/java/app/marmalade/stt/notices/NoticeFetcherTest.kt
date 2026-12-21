package app.marmalade.stt.notices

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [NoticeFetcher] over a fake connection (no sockets): the bare request, and every failure as a result. */
class NoticeFetcherTest {

    private class FakeConnection(
        private val code: Int = 200,
        private val body: ByteArray = """{"format": 1, "notices": []}""".toByteArray(),
        private val headers: Map<String, String> = emptyMap(),
        private val fail: Exception? = null,
        private val stream: InputStream = ByteArrayInputStream(body),
    ) : HttpURLConnection(URL(NoticeFetcher.URL_V1)) {
        val sent = mutableMapOf<String, String>()
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) {
            sent[key] = value
        }
        override fun getResponseCode(): Int {
            fail?.let { throw it }
            return code
        }
        override fun getHeaderField(name: String?): String? = headers[name]
        override fun getInputStream(): InputStream = stream
    }

    private fun fetch(conn: FakeConnection, now: () -> Long = System::nanoTime): FetchResult {
        var url: String? = null
        val result = NoticeFetcher({ url = it; conn }, now).fetch()
        assertEquals(NoticeFetcher.URL_V1, url)
        assertTrue("always hangs up", conn.disconnected)
        return result
    }

    @Test
    fun aBareGetOfTheFixedUrl() {
        val conn = FakeConnection()
        assertEquals(FetchResult.Ok("""{"format": 1, "notices": []}"""), fetch(conn))
        assertEquals("GET", conn.requestMethod)
        // The User-Agent names no version and no phone; the only other header asks for the bytes unzipped.
        assertEquals(mapOf("User-Agent" to "MarmaladeSTT", "Accept-Encoding" to "identity"), conn.sent)
        assertFalse(conn.instanceFollowRedirects)
        assertFalse(conn.useCaches)
        assertEquals(10_000, conn.connectTimeout)
        assertEquals(10_000, conn.readTimeout)
        assertEquals("https://raw.githubusercontent.com/maxwhipw/marmalade-stt-android/main/notices/v1.json", NoticeFetcher.URL_V1)
    }

    @Test
    fun goneWhenTheServerHasNoFile() {
        assertEquals(FetchResult.Gone, fetch(FakeConnection(404)))
        assertEquals(FetchResult.Gone, fetch(FakeConnection(410)))
    }

    @Test
    fun anyOtherStatusFails() {
        // A redirect isn't followed: the file's host is the only one the check talks to.
        for (code in listOf(201, 204, 206, 301, 302, 304, 401, 403, 429, 500, 503)) {
            assertEquals("HTTP $code", FetchResult.Failed, fetch(FakeConnection(code)))
        }
    }

    @Test
    fun aNetworkErrorFails() {
        for (e in listOf(UnknownHostException("x"), SSLHandshakeException("x"), IOException("x"), IllegalStateException("x"), SecurityException("x"))) {
            assertEquals(e.toString(), FetchResult.Failed, fetch(FakeConnection(fail = e)))
        }
    }

    @Test
    fun aFileOverTheLimitIsGone() {
        assertEquals(FetchResult.Gone, fetch(FakeConnection(body = ByteArray(NoticeFile.MAX_BYTES + 1) { ' '.code.toByte() })))
        assertTrue(fetch(FakeConnection(body = ByteArray(NoticeFile.MAX_BYTES) { ' '.code.toByte() })) is FetchResult.Ok)
        // Refused before reading on its stated length.
        assertEquals(FetchResult.Gone, fetch(FakeConnection(headers = mapOf("Content-Length" to "${NoticeFile.MAX_BYTES + 1}"))))
    }

    @Test
    fun aSlowDripFailsAtTheDeadline() {
        var t = 0L
        // Every read takes 6 s of (fake) time: past the 20 s budget on the fourth.
        val clock = { t.also { t += 6_000_000_000L } }
        val drip = object : InputStream() {
            override fun read() = ' '.code
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(' '.code.toByte(), off, off + 16)
                return 16
            }
        }
        assertEquals(FetchResult.Failed, fetch(FakeConnection(stream = drip), clock))
    }
}
