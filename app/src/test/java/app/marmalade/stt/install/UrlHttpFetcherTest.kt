package app.marmalade.stt.install

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** [UrlHttpFetcher]'s status/header mapping, over a fake connection (no sockets). */
class UrlHttpFetcherTest {

    private open class FakeConnection(
        private val code: Int,
        private val headers: Map<String, String> = emptyMap(),
        url: String = "https://example.invalid/model.onnx",
    ) : HttpURLConnection(URL(url)) {
        @Volatile var disconnected = false
        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?): String? = headers[name]
        override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3))
    }

    private fun fetch(conn: FakeConnection, fromBytes: Long): RangeResult = runBlocking {
        UrlHttpFetcher { conn }.openRange("https://example.invalid/model.onnx", fromBytes)
    }

    /** connect() blocks, as on a stalled network, until something disconnects (10 s at most). */
    private class StalledConnection : FakeConnection(200) {
        val connecting = CountDownLatch(1)
        private val hungUp = CountDownLatch(1)
        override fun connect() {
            connecting.countDown()
            if (!hungUp.await(10, TimeUnit.SECONDS)) return
            throw SocketException("Socket closed")
        }
        override fun disconnect() {
            super.disconnect()
            hungUp.countDown()
        }
    }

    @Test
    fun notFoundAndGoneAreNotAvailable() {
        for (code in listOf(404, 410)) {
            val conn = FakeConnection(code)
            try {
                fetch(conn, 0L)
                fail("HTTP $code should throw")
            } catch (e: InstallException) {
                assertEquals(InstallFailure.NOT_AVAILABLE, e.failure)
                assertFalse("no URL in the message", e.message!!.contains("http"))
            }
            assertTrue(conn.disconnected)
        }
    }

    @Test
    fun otherErrorsCarryTheirStatus() {
        for (code in listOf(401, 403, 408, 416, 429, 500, 503)) {
            try {
                fetch(FakeConnection(code), 0L)
                fail("HTTP $code should throw")
            } catch (e: HttpStatusException) {
                assertEquals(code, e.code)
            }
        }
    }

    /** The CDN a release URL redirects to, which [fail]s: thrown by connect(), or by the body's reads when null. */
    private class CdnConnection(cdn: String, private val fail: IOException?, code: Int = 200) :
        FakeConnection(code, url = "https://$cdn/signed/model.onnx") {
        override fun connect() {
            fail?.let { throw it }
        }
        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = throw SocketTimeoutException("Read timed out")
        }
    }

    /** github.example's 302 to [cdn]'s URL, then [cdn]. */
    private fun fetchVia(cdn: CdnConnection): RangeResult = runBlocking {
        UrlHttpFetcher { u ->
            if (u == cdn.url.toString()) cdn else FakeConnection(302, mapOf("Location" to cdn.url.toString()), u)
        }.openRange("https://github.example/asset", 0L)
    }

    @Test
    fun aFailureAfterARedirectNamesTheHostItHappenedOn() {
        val cause = UnknownHostException("Unable to resolve host \"cdn.example\"")
        val conn = CdnConnection("cdn.example", cause)
        try {
            fetchVia(conn)
            fail("should throw")
        } catch (e: HostIOException) {
            assertEquals("cdn.example", e.host)
            assertTrue(e.opening)
            assertSame(cause, e.cause)
        }
        assertTrue(conn.disconnected)
    }

    @Test
    fun aFailedReadNamesTheHostTheBodyCameFrom() {
        val result = fetchVia(CdnConnection("cdn.example", fail = null))
        assertEquals("cdn.example", result.host)
        for (read in listOf<(InputStream) -> Unit>({ it.read() }, { it.read(ByteArray(8)) }, { it.read(ByteArray(8), 0, 8) })) {
            try {
                read(result.stream)
                fail("should throw")
            } catch (e: HostIOException) {
                assertEquals("cdn.example", e.host)
                assertFalse(e.opening)
                assertTrue(e.cause is SocketTimeoutException)
            }
        }
        result.stream.close()
    }

    @Test
    fun anErrorStatusNamesTheHostThatAnswered() {
        try {
            fetchVia(CdnConnection("cdn.example", fail = null, code = 403))
            fail("should throw")
        } catch (e: HttpStatusException) {
            assertEquals(403, e.code)
            assertEquals("cdn.example", e.host)
        }
    }

    @Test
    fun onlyTimeoutsRateLimitsAndServerErrorsAreRetryable() {
        for (code in listOf(408, 429, 500, 502, 503)) assertTrue("$code", HttpStatusException(code).retryable)
        for (code in listOf(400, 401, 403, 416, 451)) assertFalse("$code", HttpStatusException(code).retryable)
    }

    @Test
    fun theStatedFileSizeComesFromContentLengthOrTheContentRangeTotal() {
        assertEquals(300L, fetch(FakeConnection(200, mapOf("Content-Length" to "300")), 0L).totalBytes)
        assertEquals(300L, fetch(FakeConnection(206, mapOf("Content-Range" to "bytes 100-299/300", "Content-Length" to "200")), 100L).totalBytes)
        assertNull(fetch(FakeConnection(200), 0L).totalBytes)
        assertNull(fetch(FakeConnection(206, mapOf("Content-Range" to "bytes 100-299/*")), 100L).totalBytes)
    }

    @Test
    fun aHonouredRangeStartsWhereContentRangeSays() {
        val conn = FakeConnection(206, mapOf("Content-Range" to "bytes 100-299/300"))

        val result = fetch(conn, 100L)

        assertEquals(100L, result.startedAtBytes)
        assertEquals("bytes=100-", conn.getRequestProperty("Range"))
        assertEquals("identity", conn.getRequestProperty("Accept-Encoding"))
        assertFalse("redirects are followed one hop at a time (#233)", conn.instanceFollowRedirects)
        result.stream.close()
        assertTrue("closing the body disconnects", conn.disconnected)
    }

    @Test
    fun theUserAgentNamesTheAppAndNothingAboutThePhone() {
        val conn = FakeConnection(200)
        fetch(conn, 0L)
        // Android's default names the phone model and its build (#142).
        assertEquals("MarmaladeSTT", conn.getRequestProperty("User-Agent"))
    }

    @Test
    fun aCancelWhileConnectingHangsUp() = runBlocking {
        val conn = StalledConnection()
        val call = CoroutineScope(Dispatchers.IO).async { UrlHttpFetcher { conn }.openRange("https://example.invalid/model.onnx", 0L) }
        assertTrue(conn.connecting.await(10, TimeUnit.SECONDS))

        val started = System.nanoTime()
        call.cancelAndJoin()
        val tookMs = (System.nanoTime() - started) / 1_000_000

        assertTrue("disconnected", conn.disconnected)
        assertTrue("cancel took $tookMs ms", tookMs < 1_000)
    }

    @Test
    fun aConnectionThatOpenedStaysOpenForTheCaller() {
        val conn = FakeConnection(200)
        val result = fetch(conn, 0L)
        assertFalse(conn.disconnected)
        result.stream.close()
        assertTrue(conn.disconnected)
    }

    @Test
    fun a206WithoutContentRangeIsTakenAtItsWord() {
        assertEquals(100L, fetch(FakeConnection(206), 100L).startedAtBytes)
    }

    @Test
    fun anIgnoredRangeStartsAtZero() {
        assertEquals(0L, fetch(FakeConnection(200), 100L).startedAtBytes)
    }

    @Test
    fun aFreshDownloadSendsNoRange() {
        val conn = FakeConnection(200)
        assertEquals(0L, fetch(conn, 0L).startedAtBytes)
        assertNull(conn.getRequestProperty("Range"))
    }

    /** One fake connection per URL asked for, in order; [hops] records them. */
    private class Hops(private val answers: Map<String, Pair<Int, Map<String, String>>>) {
        val hops = mutableListOf<FakeConnection>()
        var redirects = 0
        fun fetch(url: String, fromBytes: Long = 0L): RangeResult = runBlocking {
            UrlHttpFetcher { u ->
                val (code, headers) = answers.getValue(u)
                FakeConnection(code, headers, u).also { hops += it }
            }.openRange(url, fromBytes) { redirects++ }
        }
    }

    private fun redirect(to: String) = 302 to mapOf("Location" to to)

    @Test
    fun itFollowsRedirectsItselfWithTheSameHeadersOnEveryHop() {
        val net = Hops(
            mapOf(
                "https://github.example/asset" to redirect("https://cdn.example/signed?sig=1"),
                "https://cdn.example/signed?sig=1" to (206 to mapOf("Content-Range" to "bytes 100-299/300")),
            ),
        )
        val result = net.fetch("https://github.example/asset", fromBytes = 100L)

        assertEquals(100L, result.startedAtBytes)
        assertEquals("cdn.example", result.host)
        assertEquals("the next host's wait starts again (#233)", 1, net.redirects)
        assertEquals(2, net.hops.size)
        for (hop in net.hops) {
            assertFalse("followed here, one host at a time", hop.instanceFollowRedirects)
            assertEquals("the resume survives the 302", "bytes=100-", hop.getRequestProperty("Range"))
            assertEquals("MarmaladeSTT", hop.getRequestProperty("User-Agent"))
            assertEquals("identity", hop.getRequestProperty("Accept-Encoding"))
        }
        assertTrue("the redirect's connection is closed", net.hops[0].disconnected)
    }

    @Test
    fun aRelativeLocationStaysOnTheHost() {
        val net = Hops(
            mapOf(
                "https://github.example/asset" to (307 to mapOf("Location" to "/signed?sig=1")),
                "https://github.example/signed?sig=1" to (200 to mapOf("Content-Length" to "3")),
            ),
        )
        assertEquals(3L, net.fetch("https://github.example/asset").totalBytes)
    }

    @Test
    fun pastFiveRedirectsItFailsNamingTheLastHost() {
        // hop0 → hop1 → … each on its own host; the sixth redirect isn't followed.
        val answers = (0..6).associate { "https://hop$it.example/f" to redirect("https://hop${it + 1}.example/f") }
        val net = Hops(answers)
        try {
            net.fetch("https://hop0.example/f")
            fail("a redirect loop should fail")
        } catch (e: HttpStatusException) {
            assertEquals(302, e.code)
            assertEquals("hop5.example", e.host)
            assertFalse("not worth retrying", e.retryable)
        }
        assertEquals(MAX_REDIRECTS + 1, net.hops.size)
        assertEquals(MAX_REDIRECTS, net.redirects)
        assertTrue(net.hops.all { it.disconnected })
    }

    @Test
    fun itNeverFollowsHttpsDownToHttpOrToAnotherScheme() {
        for (to in listOf("http://cdn.example/signed", "ftp://cdn.example/signed", "file:///data/data/x", "foo://cdn.example/x", "https://[bad")) {
            val net = Hops(mapOf("https://github.example/asset" to redirect(to)))
            try {
                net.fetch("https://github.example/asset")
                fail("followed $to")
            } catch (e: HttpStatusException) {
                assertEquals(to, 302, e.code)
                assertEquals(to, "github.example", e.host)
            }
            assertEquals(to, 1, net.hops.size)
            assertEquals(to, 0, net.redirects)
        }
    }

    @Test
    fun httpToHttpIsFollowedForLocalServers() {
        val net = Hops(
            mapOf(
                "http://127.0.0.1/asset" to redirect("http://127.0.0.1/signed"),
                "http://127.0.0.1/signed" to (200 to emptyMap()),
            ),
        )
        net.fetch("http://127.0.0.1/asset")
        assertEquals(2, net.hops.size)
    }

    @Test
    fun aCancelDuringARedirectStartsNoFurtherHop() = runBlocking {
        val answering = CountDownLatch(1)
        val answer = CountDownLatch(1)
        // github.example's 302 comes only after the cancel.
        val first = object : FakeConnection(302, mapOf("Location" to "https://cdn.example/signed")) {
            override fun getResponseCode(): Int {
                answering.countDown()
                answer.await(10, TimeUnit.SECONDS)
                return super.getResponseCode()
            }
        }
        val opened = mutableListOf<FakeConnection>()
        var redirects = 0
        val call = CoroutineScope(Dispatchers.IO).async {
            UrlHttpFetcher { u -> (if (u == "https://github.example/asset") first else FakeConnection(200, url = u)).also { opened += it } }
                .openRange("https://github.example/asset", 0L) { redirects++ }
        }
        assertTrue(answering.await(10, TimeUnit.SECONDS))
        call.cancel()
        // The cancel hangs up on its own coroutine: wait for it, then let the 302 come.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!first.disconnected && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("the cancel hung up the open hop", first.disconnected)
        answer.countDown()
        try {
            call.await()
            fail("cancelled")
        } catch (_: kotlinx.coroutines.CancellationException) {
            // As it should.
        }
        // await() returned, so the blocked hop has finished: the call can't end before its block.
        assertEquals("the next host's wait isn't started", 0, redirects)
        assertTrue("the hop after the cancel is hung up, or never opened", opened.drop(1).all { it.disconnected })
    }

    @Test
    fun aRedirectWithoutALocationIsAnError() {
        val net = Hops(mapOf("https://github.example/asset" to (302 to emptyMap())))
        try {
            net.fetch("https://github.example/asset")
            fail("no Location")
        } catch (e: HttpStatusException) {
            assertEquals(302, e.code)
        }
    }

    @Test
    fun contentRangeParsing() {
        assertEquals(5L, contentRangeStart("bytes 5-9/10"))
        assertNull(contentRangeStart("bytes */10"))
        assertNull(contentRangeStart(null))
        assertEquals(10L, contentRangeTotal("bytes 5-9/10"))
        assertEquals(10L, contentRangeTotal("bytes */10"))
        assertNull(contentRangeTotal("bytes 5-9/*"))
        assertNull(contentRangeTotal(null))
    }
}
