package app.marmalade.stt.install

import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Why a download got no further, and which host it was talking to (#215), so the message can
 * name the host a blocklist or firewall stopped. [networkProblem] reads it off the exception
 * chain of an [InstallFailure.NETWORK].
 *
 * What #216 saw on the emulator for each block (docs/RESEARCH-distribution-global.md):
 * NXDOMAIN → [Kind.NOT_FOUND]; a DNS answer of `0.0.0.0` / `::` → a connect to it that is
 * refused, also [Kind.NOT_FOUND]; a firewall app → a refused connect to github.com itself,
 * [Kind.REFUSED]; a silent drop → a connect timeout on the CDN, [Kind.NO_ANSWER].
 *
 * Pure: it looks at one attempt's exception, so the installer can ask it after any attempt, not
 * just the last one (a "still trying" state would ask it after the first failed one).
 */
data class NetworkProblem(val kind: Kind, val host: String? = null, val httpCode: Int? = null) {
    enum class Kind {
        /** The host name didn't resolve, or resolved to a blocklist's null address. */
        NOT_FOUND,

        /** The connection was refused, reset or had no route before an answer: a firewall (app) or the network. */
        REFUSED,

        /** No answer in time (connect or header timeout): packets silently dropped, or a dead network. */
        NO_ANSWER,

        /** The TLS handshake failed: a wrong clock, or a network that intercepts TLS. */
        SECURE,

        /** The server answered with an error status ([httpCode]). */
        HTTP_ERROR,

        /** The answer wasn't the file: the wrong size, a captive portal's login page (#74). */
        WRONG_FILE,

        /** Connected, then no bytes came for the stall window (a read timeout, #233). */
        STALLED,

        /** The connection dropped after the answer started, or for no cause we can tell. */
        INTERRUPTED,
    }

    /** The host couldn't be reached at all: what a blocklist, a firewall or a filtering network does. */
    val unreachable: Boolean
        get() = host != null && kind in UNREACHABLE

    /**
     * A blocked or unreachable host, worth trying again for as long as the download runs (#233):
     * not [Kind.SECURE], a TLS failure (a wrong clock, a network that intercepts TLS), which a
     * retry rarely fixes. That one gets the few short retries and its own message.
     */
    val keepsTrying: Boolean
        get() = unreachable && kind != Kind.SECURE

    private companion object {
        val UNREACHABLE = setOf(Kind.NOT_FOUND, Kind.REFUSED, Kind.NO_ANSWER, Kind.SECURE)
    }
}

/**
 * An I/O error talking to [host], the host the request had reached (after redirects): while
 * [opening] (connecting, the TLS handshake, waiting for the headers) or reading the body.
 * [UrlHttpFetcher] wraps every connection error in one.
 */
class HostIOException(val host: String, val opening: Boolean, cause: IOException) :
    IOException("${if (opening) "opening" else "reading"} $host: $cause", cause)

/** [host] answered, but not with the file: [statedBytes] is the size it stated. */
class WrongFileException(val host: String?, statedBytes: Long?) :
    IOException("${host ?: "The server"} stated $statedBytes bytes")

/**
 * A connect to a blocklist's null answer, as Android words it ("Failed to connect to
 * cdn.example/[::]:443", or `0.0.0.0`, `127.x.x.x`, `[::1]`; older releases print IPv6
 * without the brackets, `cdn.example/:::443`). Nothing listens on 443 there, so the connect
 * is refused at once.
 */
private val NULL_ADDRESS = Regex("""/(0\.0\.0\.0|127\.\d{1,3}\.\d{1,3}\.\d{1,3}|\[::1?]|::1?)(:\d+)?(\s|$|\))""")

/** What went wrong in [t], a failed download attempt (see [NetworkProblem]). */
fun networkProblem(t: Throwable): NetworkProblem {
    val chain = generateSequence(t) { it.cause?.takeIf { c -> c !== it } }.take(MAX_CAUSES).toList()
    chain.firstNotNullOfOrNull { it as? HttpStatusException }
        ?.let { return NetworkProblem(NetworkProblem.Kind.HTTP_ERROR, it.host, it.code) }
    chain.firstNotNullOfOrNull { it as? WrongFileException }
        ?.let { return NetworkProblem(NetworkProblem.Kind.WRONG_FILE, it.host) }
    val at = chain.firstNotNullOfOrNull { it as? HostIOException }
        ?: return NetworkProblem(NetworkProblem.Kind.INTERRUPTED)
    val below = chain.dropWhile { it !== at }.drop(1)
    if (!at.opening) {
        val kind = if (below.any { it is SocketTimeoutException }) NetworkProblem.Kind.STALLED else NetworkProblem.Kind.INTERRUPTED
        return NetworkProblem(kind, at.host)
    }
    val kind = when {
        below.any { it is UnknownHostException } -> NetworkProblem.Kind.NOT_FOUND
        below.any { it is ConnectException && NULL_ADDRESS.containsMatchIn(it.message.orEmpty()) } ->
            NetworkProblem.Kind.NOT_FOUND
        below.any { it is SocketTimeoutException } -> NetworkProblem.Kind.NO_ANSWER
        below.any { it is SSLException } -> NetworkProblem.Kind.SECURE
        // ConnectException, a reset, no route to the host.
        below.any { it is SocketException } -> NetworkProblem.Kind.REFUSED
        else -> NetworkProblem.Kind.INTERRUPTED
    }
    return NetworkProblem(kind, at.host)
}

private const val MAX_CAUSES = 16
