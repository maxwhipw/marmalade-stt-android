package app.marmalade.stt.install

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.security.KeyStore
import java.security.Provider
import java.security.Security
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [ConnectSignal] over real TLS on loopback (#233): the "connected" signal comes once TCP is up,
 * and wrapping the connection's own factory leaves every certificate check in force: a trusted
 * certificate works, an untrusted one and a hostname mismatch fail. The certificates are made by
 * the JDK's keytool for each run, so no key is kept in the repo.
 */
class ConnectSignalTlsTest {

    private val servers = mutableListOf<ServerSocket>()

    @After
    fun tearDown() = servers.forEach { it.close() }

    /** A TLS server on loopback with [keys]' certificate, answering every request with "abc". */
    private fun tlsServer(keys: KeyStore): Int {
        val kmf = KeyManagerFactory.getInstance("SunX509", JSSE).apply { init(keys, PASS) }
        val ctx = SSLContext.getInstance("TLS", JSSE).apply { init(kmf.keyManagers, null, null) }
        val server = ctx.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress())
        serve(server) { socket ->
            (socket as SSLSocket).startHandshake()
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            while (input.readLine()?.isNotEmpty() == true) Unit
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nabc".toByteArray())
            socket.getOutputStream().flush()
        }
        return server.localPort
    }

    /** Takes the TCP connection and never speaks TLS: a stalled handshake. */
    private fun silentServer(): Int {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        serve(server) { socket -> while (socket.getInputStream().read() != -1) Unit }
        return server.localPort
    }

    private fun serve(server: ServerSocket, handle: (Socket) -> Unit) {
        servers += server
        Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                Thread {
                    try {
                        socket.use(handle)
                    } catch (_: IOException) {
                        // The client gave up on it: what some tests want.
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    /** A client factory that trusts [cert]'s certificate and nothing else; null: the JDK's own trust store. */
    private fun trusting(cert: KeyStore?): SSLSocketFactory {
        val trust = cert?.let {
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setCertificateEntry("test", it.getCertificate(ALIAS))
            }
        }
        val tmf = TrustManagerFactory.getInstance("PKIX", JSSE).apply { init(trust) }
        return SSLContext.getInstance("TLS", JSSE).apply { init(null, tmf.trustManagers, null) }.socketFactory
    }

    private class Fetch(val connections: List<HttpsURLConnection>, val connected: Int, val result: Result<RangeResult>)

    /** [UrlHttpFetcher] on `https://127.0.0.1:<port>/f`; [trust] becomes the connection's own factory. */
    private fun fetch(port: Int, trust: SSLSocketFactory, readTimeoutMs: Int = 5_000): Fetch {
        val connections = mutableListOf<HttpsURLConnection>()
        val connected = AtomicInteger()
        val fetcher = UrlHttpFetcher(readTimeoutMs) { u ->
            (URL(u).openConnection() as HttpsURLConnection).also { c ->
                c.sslSocketFactory = trust
                connections += c
            }
        }
        val result = runCatching {
            runBlocking { fetcher.openRange("https://127.0.0.1:$port/f", 0L, onConnected = { connected.incrementAndGet() }) }
        }
        return Fetch(connections, connected.get(), result)
    }

    /** Refused while opening, nothing read: an SSL error ([NetworkProblem.Kind.SECURE]), or [orAlso]. */
    private fun assertRefused(f: Fetch, orAlso: (Throwable) -> Boolean = { false }) {
        val e = checkNotNull(f.result.exceptionOrNull()) { "the connection should have been refused" }
        assertTrue("$e", e is HostIOException && e.opening)
        val chain = generateSequence(e) { it.cause }.toList()
        if (chain.none { it is SSLException }) {
            assertTrue("an SSL error below: $e", chain.any(orAlso))
        } else {
            assertEquals(NetworkProblem.Kind.SECURE, networkProblem(e).kind)
        }
    }

    @Test
    fun aTrustedCertificateWorksThroughTheSignal() {
        val port = tlsServer(localhost)
        val trust = trusting(localhost)
        val f = fetch(port, trust)

        val body = f.result.getOrThrow()
        assertEquals("abc", body.stream.readBytes().decodeToString())
        body.stream.close()
        assertEquals("TCP up once", 1, f.connected)
        val factory = f.connections.single().sslSocketFactory
        assertTrue("this connection's own factory, wrapped: $factory", factory is ConnectSignal)
    }

    @Test
    fun anUntrustedCertificateStillFails() {
        // The JDK's own trust store has never seen this self-signed certificate.
        val f = fetch(tlsServer(localhost), trusting(null))
        assertRefused(f)
        // TCP was up, so the connection signal came; the refusal is SECURE, which the installer
        // retries a few times and then fails with its own message, never "can't reach" (#233, D).
        assertEquals(1, f.connected)
        assertFalse("not kept trying", networkProblem(f.result.exceptionOrNull()!!).keepsTrying)
    }

    @Test
    fun aHostnameMismatchStillFails() {
        // Trusted, but issued to another.example, not 127.0.0.1. The JDK refuses it in the
        // handshake, or after it when the default HostnameVerifier isn't its own ("HTTPS hostname
        // wrong"); Android's HTTP stack checks the name itself (SSLPeerUnverifiedException).
        assertRefused(fetch(tlsServer(otherHost), trusting(otherHost))) { "hostname wrong" in it.message.orEmpty() }
    }

    @Test
    fun aStalledHandshakeFailsAfterTheReadTimeoutAndNamesTheHost() {
        val started = System.nanoTime()
        val f = fetch(silentServer(), trusting(localhost), readTimeoutMs = 500)
        val tookMs = (System.nanoTime() - started) / 1_000_000

        val e = f.result.exceptionOrNull()
        assertTrue("$e", e is HostIOException && e.opening && e.host == "127.0.0.1")
        assertTrue("$e", generateSequence(e) { it.cause }.any { it is SocketTimeoutException })
        assertEquals(1, f.connected)
        // NO_ANSWER: "can't reach" naming the host, and kept trying.
        assertTrue(networkProblem(e!!).keepsTrying)
        assertTrue("the read timeout, not the connect timeout: $tookMs ms", tookMs < 5_000)
    }

    /** A delegate that records which overload ran and hands back its own socket. */
    private class Recording : SSLSocketFactory() {
        val sockets = mutableListOf<Socket>()
        private fun made(): Socket = Socket().also { sockets += it }
        override fun getDefaultCipherSuites() = arrayOf("D")
        override fun getSupportedCipherSuites() = arrayOf("S")
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean) = made()
        override fun createSocket(host: String?, port: Int) = made()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = made()
        override fun createSocket(host: InetAddress?, port: Int) = made()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = made()
    }

    @Test
    fun everyConnectingOverloadSignalsAndReturnsTheDelegatesOwnSocket() {
        // Android's SSLSocketFactory has exactly these five plus the unconnected createSocket().
        val delegate = Recording()
        var connected = 0
        val signal = ConnectSignal(delegate) { connected++ }
        val loopback = InetAddress.getLoopbackAddress()
        val made = listOf(
            signal.createSocket(Socket(), "h", 443, true),
            signal.createSocket("h", 443),
            signal.createSocket("h", 443, loopback, 0),
            signal.createSocket(loopback, 443),
            signal.createSocket(loopback, 443, loopback, 0),
        )
        assertEquals(5, connected)
        made.zip(delegate.sockets).forEach { (ours, theirs) -> assertSame("untouched", theirs, ours) }
        assertEquals("D", signal.defaultCipherSuites.single())
        assertEquals("S", signal.supportedCipherSuites.single())
        // Unconnected sockets are refused, so an HTTP stack connects a plain one and layers TLS on
        // it through the signalling overload (the JDK's HttpsClient does exactly this).
        try {
            signal.createSocket()
            fail("unconnected sockets should be refused")
        } catch (e: SocketException) {
            assertTrue(e.cause is UnsupportedOperationException)
        }
        assertEquals(5, connected)
    }

    companion object {
        /** The JDK's own TLS, by name, whatever is first among the providers. */
        private const val JSSE = "SunJSSE"

        /** Conscrypt, if a Robolectric test before this class put it among the providers, and where. */
        private var conscrypt: Pair<Provider, Int>? = null

        /**
         * Robolectric puts Conscrypt first among the JVM's security providers, and leaves it there
         * for the tests after it in the same JVM. The JDK's TLS can't start then: its EC groups
         * ask the first provider, and Conscrypt refuses one ("unhandled field class
         * java.security.spec.ECFieldF2m", gate g1270). So it steps aside for this class.
         */
        @BeforeClass
        @JvmStatic
        fun jdkProvidersOnly() {
            val providers = Security.getProviders()
            val at = providers.indexOfFirst { it.name == "Conscrypt" }
            if (at >= 0) {
                conscrypt = providers[at] to at + 1
                Security.removeProvider("Conscrypt")
            }
        }

        @AfterClass
        @JvmStatic
        fun conscryptBack() {
            conscrypt?.let { (provider, position) -> Security.insertProviderAt(provider, position) }
            conscrypt = null
        }
        private const val ALIAS = "k"
        private val PASS = "test-only".toCharArray()

        @get:ClassRule
        @JvmStatic
        val certs = TemporaryFolder()

        /** A self-signed key pair for [san], made by the JDK's keytool. */
        private fun keys(name: String, san: String): KeyStore {
            val file = File(certs.root, "$name.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val p = ProcessBuilder(
                keytool, "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
                "-validity", "2", "-dname", "CN=$name", "-ext", "SAN=$san",
                "-keystore", file.path, "-storetype", "PKCS12", "-storepass", String(PASS), "-keypass", String(PASS),
            ).redirectErrorStream(true).start()
            val out = p.inputStream.readBytes().decodeToString()
            check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "keytool: $out" }
            return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS) } }
        }

        private val localhost by lazy { keys("localhost", "ip:127.0.0.1,dns:localhost") }
        private val otherHost by lazy { keys("other", "dns:another.example") }
    }
}
