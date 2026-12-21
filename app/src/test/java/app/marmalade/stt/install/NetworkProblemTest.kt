package app.marmalade.stt.install

import app.marmalade.stt.install.NetworkProblem.Kind
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [networkProblem] on each failure class (#215). The exception texts are Android's, as #216
 * logged them on the emulator (docs/RESEARCH-distribution-global.md).
 */
class NetworkProblemTest {

    /** How the installer hands it over: an attempt's [InstallException] around the fetcher's error. */
    private fun opening(host: String, cause: IOException) =
        networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, HostIOException(host, opening = true, cause)))

    @Test
    fun anUnresolvedHostIsNotFound() {
        val problem = opening(CDN, UnknownHostException("Unable to resolve host \"$CDN\": No address associated with hostname"))
        assertEquals(NetworkProblem(Kind.NOT_FOUND, CDN), problem)
        assertTrue(problem.unreachable)
    }

    @Test
    fun aConnectToABlocklistsNullAnswerIsNotFound() {
        // Bracketed as API 35 prints IPv6; older releases print it bare ("/:::443").
        for (address in listOf("[::]", "0.0.0.0", "127.0.0.1", "[::1]", "::", "::1")) {
            val e = ConnectException("Failed to connect to $CDN/$address:443")
            assertEquals(address, NetworkProblem(Kind.NOT_FOUND, CDN), opening(CDN, e))
        }
        // Wrapped, as Android's stack throws it, with the errno below.
        val wrapped = ConnectException("Failed to connect to $CDN/[::]:443").apply { initCause(IOException("ECONNREFUSED")) }
        assertEquals(Kind.NOT_FOUND, opening(CDN, wrapped).kind)
    }

    @Test
    fun aRefusedConnectToARealAddressIsRefused() {
        // A firewall app: github.com itself fails, at its real address.
        val problem = opening("github.com", ConnectException("Failed to connect to github.com/140.82.121.4:443"))
        assertEquals(NetworkProblem(Kind.REFUSED, "github.com"), problem)
        assertTrue(problem.unreachable)
        // Addresses that only start like a null one.
        for (address in listOf("0.0.0.01", "::ffff:8c52:7904", "[::ffff:8c52:7904]", "::12")) {
            assertEquals(address, Kind.REFUSED, opening(CDN, ConnectException("Failed to connect to $CDN/$address:443")).kind)
        }
    }

    @Test
    fun aResetOrNoRouteBeforeTheAnswerIsRefused() {
        assertEquals(Kind.REFUSED, opening(CDN, SocketException("Connection reset")).kind)
        assertEquals(Kind.REFUSED, opening(CDN, NoRouteToHostException("No route to host")).kind)
    }

    @Test
    fun aConnectTimeoutIsNoAnswer() {
        // A silent drop: each of the CDN's addresses times out.
        val e = SocketTimeoutException("failed to connect to $CDN/185.199.109.133 (port 443) from /10.0.2.16 (port 41234) after 15000ms")
        val problem = opening(CDN, e)
        assertEquals(NetworkProblem(Kind.NO_ANSWER, CDN), problem)
        assertTrue(problem.unreachable)
    }

    @Test
    fun aFailedHandshakeIsSecure() {
        val problem = opening(CDN, SSLHandshakeException("Chain validation failed"))
        assertEquals(NetworkProblem(Kind.SECURE, CDN), problem)
        assertTrue(problem.unreachable)
    }

    @Test
    fun noBytesForTheStallWindowWhileReadingIsStalled() {
        // #233: the read timeout, counted from the last byte.
        val problem = networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, HostIOException(CDN, opening = false, SocketTimeoutException("Read timed out"))))
        assertEquals(NetworkProblem(Kind.STALLED, CDN), problem)
        assertFalse("it was reached", problem.unreachable)
    }

    @Test
    fun anErrorWhileReadingTheBodyIsInterrupted() {
        for (cause in listOf(SocketException("Connection reset"), UnknownHostException())) {
            val problem = networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, HostIOException(CDN, opening = false, cause)))
            assertEquals("$cause", NetworkProblem(Kind.INTERRUPTED, CDN), problem)
            assertFalse(problem.unreachable)
        }
    }

    @Test
    fun anOtherErrorWhileOpeningIsInterrupted() {
        assertEquals(NetworkProblem(Kind.INTERRUPTED, CDN), opening(CDN, EOFException("unexpected end of stream")))
    }

    @Test
    fun anErrorStatusIsAnHttpError() {
        val problem = networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, HttpStatusException(403, CDN)))
        assertEquals(NetworkProblem(Kind.HTTP_ERROR, CDN, 403), problem)
        assertFalse("the host answered", problem.unreachable)
    }

    @Test
    fun aWrongSizedAnswerIsTheWrongFile() {
        val problem = networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, WrongFileException("portal.example", 47L)))
        assertEquals(NetworkProblem(Kind.WRONG_FILE, "portal.example"), problem)
        assertFalse(problem.unreachable)
    }

    @Test
    fun withoutAHostItIsAPlainInterruption() {
        // A body that ended early (no cause), or a fetcher that names no host.
        assertEquals(NetworkProblem(Kind.INTERRUPTED), networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE)))
        val bare = networkProblem(InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, UnknownHostException(CDN)))
        assertEquals(NetworkProblem(Kind.INTERRUPTED), bare)
        assertFalse(bare.unreachable)
        assertFalse(NetworkProblem(Kind.NOT_FOUND).unreachable)
    }

    private companion object {
        const val CDN = "release-assets.githubusercontent.com"
    }
}
