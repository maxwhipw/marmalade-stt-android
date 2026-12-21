package app.marmalade.stt.ui.screen

import app.marmalade.stt.R
import app.marmalade.stt.install.DownloadTrouble
import app.marmalade.stt.install.InstallFailure
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.NetworkProblem
import app.marmalade.stt.install.NetworkProblem.Kind
import app.marmalade.stt.ui.isolate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #215: which sentence a network failure gets, with the host it names, and when Import files is offered. */
class NetworkFailureTextTest {

    private fun text(problem: NetworkProblem?) = networkFailureText(problem)

    @Test
    fun eachUnreachableKindNamesTheHost() {
        val expected = mapOf(
            Kind.NOT_FOUND to R.string.engine_failure_host_not_found,
            Kind.REFUSED to R.string.engine_failure_host_refused,
            Kind.NO_ANSWER to R.string.engine_failure_host_no_answer,
            Kind.SECURE to R.string.engine_failure_host_secure,
            Kind.WRONG_FILE to R.string.engine_failure_host_wrong_file,
        )
        for ((kind, res) in expected) {
            val (id, args) = text(NetworkProblem(kind, CDN))
            assertEquals("$kind", res, id)
            assertArrayEquals("$kind", arrayOf<Any>(isolate(CDN)), args)
        }
    }

    @Test
    fun anHttpErrorNamesTheHostAndTheStatus() {
        val (id, args) = text(NetworkProblem(Kind.HTTP_ERROR, CDN, 403))
        assertEquals(R.string.engine_failure_host_http, id)
        assertArrayEquals(arrayOf<Any>(isolate(CDN), 403), args)
    }

    @Test
    fun anInterruptionOrAnUnknownHostKeepsThePlainSentence() {
        for (problem in listOf(null, NetworkProblem(Kind.INTERRUPTED, CDN), NetworkProblem(Kind.NOT_FOUND), NetworkProblem(Kind.HTTP_ERROR, CDN))) {
            val (id, args) = text(problem)
            assertEquals("$problem", R.string.engine_failure_network, id)
            assertEquals(0, args.size)
        }
    }

    @Test
    fun importIsOfferedOnlyForAnUnreachableHostOnAScreenWithImport() {
        val blocked = InstallState.Failed("net", InstallFailure.NETWORK, network = NetworkProblem(Kind.NOT_FOUND, CDN))
        assertTrue(showsImportHint(blocked, importHere = true))
        assertFalse("the Engines list has no Import files", showsImportHint(blocked, importHere = false))
        for (kind in listOf(Kind.NOT_FOUND, Kind.REFUSED, Kind.NO_ANSWER, Kind.SECURE)) {
            assertTrue("$kind", showsImportHint(blocked.copy(network = NetworkProblem(kind, CDN)), importHere = true))
        }
        for (kind in listOf(Kind.HTTP_ERROR, Kind.WRONG_FILE, Kind.INTERRUPTED)) {
            assertFalse("$kind", showsImportHint(blocked.copy(network = NetworkProblem(kind, CDN, 503)), importHere = true))
        }
        assertFalse(showsImportHint(blocked.copy(network = null), importHere = true))
        assertFalse(showsImportHint(InstallState.Paused(1L, 2L), importHere = true))
    }

    @Test
    fun aStuckDownloadSaysWhyWhileItKeepsTrying() {
        // #233: the status line, the notification's too.
        assertEquals(R.string.engine_status_downloading, downloadingStatusRes(null))
        assertEquals(R.string.engine_status_unreachable, downloadingStatusRes(DownloadTrouble.Unreachable(null)))
        assertEquals(R.string.engine_status_stalled, downloadingStatusRes(DownloadTrouble.Stalled))
        // A stall was connected: the plain sentence, no host to blame, no Import.
        assertEquals(R.string.engine_failure_network, text(NetworkProblem(Kind.STALLED, CDN)).first)

        // Still trying to reach a blocked host: Import files is offered, as for the failure.
        val stuck = InstallState.Downloading(0L, 2L, "enc.onnx", DownloadTrouble.Unreachable(NetworkProblem(Kind.REFUSED, CDN)))
        assertTrue(showsImportHint(stuck, importHere = true))
        assertFalse(showsImportHint(stuck, importHere = false))
        assertFalse("nothing failed yet", showsImportHint(stuck.copy(trouble = DownloadTrouble.Unreachable(null)), importHere = true))
        assertFalse(showsImportHint(stuck.copy(trouble = DownloadTrouble.Stalled), importHere = true))
        assertFalse(showsImportHint(stuck.copy(trouble = null), importHere = true))
    }

    private companion object {
        const val CDN = "release-assets.githubusercontent.com"
    }
}
