package app.marmalade.stt.install

import app.marmalade.stt.speech.OrtTuning
import app.marmalade.stt.speech.modelFilePaths
import app.marmalade.stt.ui.screen.DownloadOutcome
import app.marmalade.stt.ui.screen.downloadOutcomes
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * JVM tests for [ModelInstaller] against an in-memory [FakeFetcher] (no
 * sockets). Synthetic engines are served through [TestInstaller]'s catalog
 * seam, so every public entry point runs exactly as in production.
 */
class ModelInstallerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var fetcher: FakeFetcher
    private val released = mutableListOf<String>()
    private var onRelease: (String) -> Unit = {}

    /** How many more times the engine answers "busy" to [EngineRelease.swapIfIdle] (#119), and what it checks then. */
    private var busyFor = 0
    private var whileBusy: () -> Unit = {}
    private lateinit var installer: TestInstaller

    private val encoder = Random(1).nextBytes(300_000)
    private val decoder = Random(2).nextBytes(500_000)
    private val tokens = Random(3).nextBytes(20_000)
    private lateinit var engine: SttEngineDescriptor

    private val models get() = File(filesDir, "models")
    private val finalDir get() = File(models, ENGINE)
    private val staging get() = File(models, "$ENGINE.partial")

    @Before
    fun setUp() {
        filesDir = temp.newFolder("files")
        fetcher = FakeFetcher()
        engine = engine(encoder, decoder, tokens)
        installer = newInstaller()
    }

    private fun newInstaller() = TestInstaller(
        ModelFilesDir { filesDir },
        fetcher,
        object : EngineRelease {
            override fun release(engineId: String) {
                onRelease(engineId)
                released += engineId
            }

            override fun swapIfIdle(engineId: String, swap: () -> Unit): Boolean {
                if (busyFor == 0) return super.swapIfIdle(engineId, swap)
                busyFor--
                whileBusy()
                return false
            }
        },
    ).also { it.engines[ENGINE] = engine }

    /** A three-file WHISPER-shaped engine; registers the bytes with [fetcher]. */
    private fun engine(enc: ByteArray, dec: ByteArray, tok: ByteArray): SttEngineDescriptor {
        val files = listOf(
            Triple(FileRole.ENCODER, "enc.onnx", enc),
            Triple(FileRole.DECODER, "dec.onnx", dec),
            Triple(FileRole.TOKENS, "tokens.txt", tok),
        ).map { (role, name, bytes) ->
            val url = "https://test/$ENGINE/${sha256(bytes)}/$name"
            fetcher.files[url] = bytes
            ModelFile(role, name, url, sha256(bytes), bytes.size.toLong())
        }
        return SttEngineDescriptor(
            id = ENGINE, displayName = "Test", description = 0, family = EngineFamily.WHISPER,
            languages = listOf("en"), licenseId = "MIT", licenseKey = "test", files = files,
        )
    }

    private fun url(role: FileRole) = engine.file(role).url

    /** [OTHER]: [engine]'s bytes at URLs of its own, so its requests can be told apart. */
    private fun otherEngine(): SttEngineDescriptor {
        val files = engine.files.map { f ->
            f.copy(url = f.url.replace("/$ENGINE/", "/$OTHER/")).also { fetcher.files[it.url] = fetcher.files.getValue(f.url) }
        }
        return engine.copy(id = OTHER, files = files).also { installer.engines[OTHER] = it }
    }

    private fun assertInstalledCorrectly() {
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertFalse("staging is gone", staging.exists())
        val model = installer.installedModel(ENGINE)!!
        assertArrayEquals(encoder, model.path(FileRole.ENCODER).readBytes())
        assertArrayEquals(decoder, model.path(FileRole.DECODER).readBytes())
        assertArrayEquals(tokens, model.path(FileRole.TOKENS).readBytes())
    }

    // -- models that left the catalog (#44, #45) ---------------------------

    @Test
    fun removeUnknownModelsDeletesWhatLeftTheCatalogAndKeepsCatalogEngines() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        // Engines cut in #45, installed or half-downloaded, and the Smart Turn download from before #44.
        val gone = listOf("distil-small-en", "parakeet-tdt-0-6b-v3", "smart-turn-v3").map { id ->
            File(models, id).apply { mkdirs(); File(this, "encoder.int8.onnx").writeBytes(Random(4).nextBytes(1_000)) }
        }
        val partial = File(models, "parakeet-tdt-0-6b-v2.partial").apply { mkdirs() }
        File(partial, "encoder.int8.onnx.part").writeBytes(Random(5).nextBytes(500))
        // A catalog engine's own partial download is left alone (invariant 2).
        val keptStaging = File(models, "$OTHER.partial").apply { mkdirs() }
        installer.engines[OTHER] = engine.copy(id = OTHER)

        assertEquals(
            setOf("distil-small-en", "parakeet-tdt-0-6b-v3", "smart-turn-v3", "parakeet-tdt-0-6b-v2"),
            installer.removeUnknownModels().toSet(),
        )

        gone.forEach { assertFalse("$it is gone", it.exists()) }
        assertFalse(partial.exists())
        assertTrue(keptStaging.exists())
        assertInstalledCorrectly()
        // Nothing left to remove.
        assertEquals(emptyList<String>(), installer.removeUnknownModels())
    }

    // -- voice-cleanup models (#192) -------------------------------------------

    @Test
    fun aCleanupModelInstallsLikeAnEngineButIsNoEngine() = runTest {
        val bytes = Random(40).nextBytes(70_000)
        val url = "https://test/$CLEANUP/df3.onnx"
        fetcher.files[url] = bytes
        installer.cleanups[CLEANUP] = CleanupModel(
            CLEANUP,
            listOf(ModelFile(FileRole.DENOISER, "df3.onnx", url, sha256(bytes), bytes.size.toLong())),
            licenseKey = "deepfilternet3",
        )
        val dir = File(models, CLEANUP)
        assertNull("nothing asked yet: not installed", installer.installedDir(CLEANUP))
        assertTrue(fetcher.requests.isEmpty())

        // A file that doesn't match its hash is never installed.
        fetcher.corrupt += url
        assertEquals(InstallFailure.CHECKSUM, (installer.install(CLEANUP).exceptionOrNull() as InstallException).failure)
        assertNull(installer.installedDir(CLEANUP))
        fetcher.corrupt -= url

        assertTrue(installer.install(CLEANUP).isSuccess)
        assertEquals(InstallState.Installed, installer.state(CLEANUP).value)
        assertEquals(dir, installer.installedDir(CLEANUP))
        assertArrayEquals(bytes, File(dir, "df3.onnx").readBytes())
        assertNull("not an engine: the speech layer never builds one from it", installer.installedModel(CLEANUP))
        assertEquals(InstallState.Installed, installer.verify(CLEANUP, deep = true))

        // Kept at startup, like every catalog entry; so are the real pack's ids.
        val real = CleanupModels.all.map { File(models, it.id).apply { mkdirs() } }
        assertEquals(emptyList<String>(), installer.removeUnknownModels())
        assertTrue(dir.isDirectory && real.all { it.isDirectory })

        // A file cut short reads as not installed; an uninstall removes it all.
        File(dir, "df3.onnx").writeBytes(bytes.copyOf(100))
        assertNull(installer.installedDir(CLEANUP))
        assertTrue(installer.uninstall(CLEANUP).isSuccess)
        assertFalse(dir.exists())
        assertEquals(listOf(CLEANUP), released.distinct().filter { it == CLEANUP })
    }

    @Test
    fun theRealPackIsKnownToTheInstallerAndNotInstalledOnAFreshPhone() {
        for (m in CleanupModels.all) {
            assertNull(m.id, installer.installedDir(m.id))
            assertEquals(m.id, InstallState.NotInstalled, installer.state(m.id).value)
        }
        assertNull(installer.installedDir("no-such-model"))
    }

    @Test
    fun removeUnknownModelsCopesWithNoModelsDirectory() = runTest {
        assertFalse(models.exists())
        assertEquals(emptyList<String>(), installer.removeUnknownModels())
    }

    // -- happy path --------------------------------------------------------

    @Test
    fun installsEveryFileAndRenamesStagingIntoPlace() = runTest {
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)

        assertTrue(installer.install(ENGINE).isSuccess)

        assertInstalledCorrectly()
        assertEquals(finalDir, installer.installedModel(ENGINE)!!.dir)
        assertEquals(File(finalDir, "dec.onnx"), installer.installedModel(ENGINE)!!.path(FileRole.DECODER))
        val record = File(finalDir, ".install.json").readText()
        engine.files.forEach { assertTrue(record.contains("\"${it.name}\": \"${it.sha256}\"")) }
        assertEquals(engine.files.map { it.url to 0L }, fetcher.requests)
        // Already installed: a second install is a no-op without the network.
        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(3, fetcher.requests.size)
    }

    // -- resume ------------------------------------------------------------

    @Test
    fun aDroppedConnectionKeepsThePartialAndTheRetryResumesWithRange() = runTest {
        fetcher.failAfter[url(FileRole.DECODER)] = 100_000

        val result = installer.install(ENGINE)

        // The network stayed down: the automatic retries ran out, every one a resume.
        assertEquals(ModelInstaller.NETWORK_RETRY_DELAYS_MS.toList(), installer.retryDelays)
        assertEquals(
            listOf(url(FileRole.DECODER) to 0L) + List(4) { url(FileRole.DECODER) to 100_000L },
            fetcher.requests.filter { it.first == url(FileRole.DECODER) },
        )

        assertEquals(InstallFailure.NETWORK, (result.exceptionOrNull() as InstallException).failure)
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.NETWORK, failed.failure)
        assertEquals(encoder.size + 100_000L, failed.bytesOnDisk)
        assertTrue(File(staging, "enc.onnx").isFile)
        assertEquals(100_000L, File(staging, "dec.onnx.part").length())
        assertFalse(finalDir.exists())

        fetcher.offline = false
        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)

        // The verified encoder isn't fetched again; the decoder resumes.
        assertEquals(listOf(url(FileRole.DECODER) to 100_000L, url(FileRole.TOKENS) to 0L), fetcher.requests)
        assertInstalledCorrectly()
    }

    @Test
    fun aDropIsRetriedAutomaticallyAndResumes() = runTest {
        fetcher.failAfter[url(FileRole.DECODER)] = 100_000
        fetcher.offlineAfterDrop = false

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(listOf(ModelInstaller.NETWORK_RETRY_DELAYS_MS.first()), installer.retryDelays)
        assertEquals(
            listOf(url(FileRole.DECODER) to 0L, url(FileRole.DECODER) to 100_000L),
            fetcher.requests.filter { it.first == url(FileRole.DECODER) },
        )
        assertInstalledCorrectly()
    }

    @Test
    fun dropsWithProgressInBetweenNeverRunOutOfRetries() = runTest {
        // A flaky link: every connection drops after 40 kB, far more drops than retries.
        fetcher.dropEvery = 40_000

        assertTrue(installer.install(ENGINE).isSuccess)

        assertTrue(installer.retryDelays.size > ModelInstaller.NETWORK_RETRY_DELAYS_MS.size)
        assertTrue("each drop made progress", installer.retryDelays.all { it == ModelInstaller.NETWORK_RETRY_DELAYS_MS.first() })
        assertInstalledCorrectly()
    }

    // -- stuck downloads (#233) ----------------------------------------------

    private val refused get() = HostIOException(CDN, opening = true, java.net.ConnectException("Failed to connect to $CDN/185.199.108.133:443"))
    private val connectTimeout get() = HostIOException(CDN, opening = true, java.net.SocketTimeoutException("failed to connect to $CDN after 10000ms"))

    @Test
    fun aRefusedConnectSaysCantReachNamingTheHostAndKeepsTryingPastTheBoundedRetries() = runTest {
        repeat(8) { fetcher.openFailures += refused }
        val seen = mutableListOf<InstallState>()
        installer.onRetryDelay = { seen += installer.state(ENGINE).value }

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals("every refusal retried, past the 4 bounded ones", 8, installer.retryDelays.size)
        assertEquals(ModelInstaller.STUCK_RETRY_DELAYS_MS.toList() + List(3) { ModelInstaller.STUCK_RETRY_DELAYS_MS.last() }, installer.retryDelays)
        val trouble = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.REFUSED, CDN))
        assertTrue(seen.toString(), seen.all { it is InstallState.Downloading && it.trouble == trouble })
        assertInstalledCorrectly()
    }

    @Test
    fun aHostThatTookTheConnectionButAnswersSlowlyIsNeverCantReach() = runTest {
        // A slow link (#233): TCP is up, TLS and the answer take three times the wait.
        installer.connectWarn = 500
        val stall = fetcher.stallOpen(connected = true)
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
        assertTrue(stall.opening.await(10, TimeUnit.SECONDS))

        Thread.sleep(1_500)
        assertNull("slow, not unreachable", (installer.state(ENGINE).value as InstallState.Downloading).trouble)

        stall.release.countDown()
        assertTrue(install.await().isSuccess)
        assertInstalledCorrectly()
    }

    /** The first state matching [p], within 5 s (real time: the install runs on Dispatchers.IO). */
    private suspend fun awaitState(p: (InstallState) -> Boolean): InstallState =
        withContext(Dispatchers.Default) { withTimeout(5_000) { installer.state(ENGINE).first(p) } }

    private fun troubleOf(s: InstallState) = (s as? InstallState.Downloading)?.trouble

    @Test
    fun theConnectionClearsCantReachAtOnceBeforeAnyByte() = runTest {
        // Rule A (#233): an 11 s SYN on a slow link, then a slow TLS handshake.
        installer.connectWarn = 100
        installer.answerWarn = 60_000
        val stall = fetcher.stallOpen(connectLater = true)
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }

        assertEquals(DownloadTrouble.Unreachable(null), troubleOf(awaitState { troubleOf(it) != null }))
        stall.connectNow.countDown()
        // Connected: cleared at once, though no byte has come yet.
        val cleared = awaitState { it is InstallState.Downloading && it.trouble == null }
        assertEquals(0L, (cleared as InstallState.Downloading).bytesDone)

        stall.release.countDown()
        assertTrue(install.await().isSuccess)
        assertInstalledCorrectly()
    }

    @Test
    fun aConnectedHostThatNeverAnswersIsCantReachNamingIt() = runTest {
        // Rule B (#233): TCP up, then nothing (a filter that drops the TLS handshake by its name).
        // A long A wait, so only B can fire however late the fake reports the connection.
        installer.connectWarn = 60_000
        installer.answerWarn = 300
        val stall = fetcher.stallOpen(connected = true)
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
        assertTrue(stall.opening.await(10, TimeUnit.SECONDS))

        val warned = troubleOf(awaitState { troubleOf(it) != null })
        val named = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, "test"))
        assertEquals(named, warned)
        assertTrue("with the Import hint", named.problem!!.unreachable)

        // The answer comes after all: the warning goes with it.
        stall.release.countDown()
        assertTrue(install.await().isSuccess)
        assertInstalledCorrectly()
    }

    /** Every state the install shows while [block] runs, collected on another thread. */
    private suspend fun statesDuring(block: suspend () -> Unit): List<InstallState> {
        val states = java.util.concurrent.CopyOnWriteArrayList<InstallState>()
        val watch = CoroutineScope(Dispatchers.Default).launch { installer.state(ENGINE).collect { states += it } }
        try {
            block()
        } finally {
            watch.cancelAndJoin()
        }
        return states
    }

    /** The STUCK announcements TalkBack would make over [states] (#68, #233). */
    private fun stuckAnnouncements(states: List<InstallState>) = states.zipWithNext().count { (a, b) ->
        downloadOutcomes(mapOf(ENGINE to a), mapOf(ENGINE to b)).any { it.second == DownloadOutcome.STUCK }
    }

    /**
     * The warning naming [host] shows as one unbroken run, from the failed attempt that named it
     * to the answer that ends it: never cleared or unnamed by a retry's connect or github.com's
     * 302 in between (no flapping back to "Downloading" each cycle), and announced once.
     */
    private fun assertNamedWarningHolds(states: List<InstallState>, host: String) {
        val named = states.map { (troubleOf(it) as? DownloadTrouble.Unreachable)?.problem?.host == host }
        val first = named.indexOf(true)
        assertTrue("never named $host: $states", first >= 0)
        assertTrue("flapped: $states", (first..named.lastIndexOf(true)).all { named[it] })
        assertEquals("one announcement: $states", 1, stuckAnnouncements(states))
    }

    @Test
    fun aSilentCdnStaysNamedThroughEachRetrysConnectAndRedirect() = runTest {
        // GitHub answers its 302 every time; the CDN takes no connection (#216's France case).
        installer.connectWarn = 100
        repeat(2) {
            fetcher.preludes += { connected, redirected ->
                connected(GITHUB)
                redirected(GITHUB)
                Thread.sleep(400) // the CDN's connect, never up; A warns meanwhile
            }
            fetcher.openFailures += connectTimeout
        }

        val states = statesDuring { assertTrue(installer.install(ENGINE).isSuccess) }

        assertEquals(2, installer.retryDelays.size)
        assertNamedWarningHolds(states, CDN)
        assertInstalledCorrectly()
    }

    /**
     * github.com named by a failed attempt, then answering the retry's 302 as [answeredAs]: the
     * warning goes at the 302 itself, before the CDN's file answers (#252). Without the host
     * check in [OpenWatch.answered] it would hold until the file's headers.
     */
    private suspend fun assertA302EndsTheWarningNamingItsHost(answeredAs: String) {
        installer.connectWarn = 60_000
        fetcher.openFailures += HostIOException(GITHUB, opening = true, java.net.SocketTimeoutException("failed to connect to $GITHUB"))
        val troubles = java.util.concurrent.CopyOnWriteArrayList<DownloadTrouble?>()
        fetcher.preludes += { _, _ -> } // the failing attempt
        fetcher.preludes += { connected, redirected ->
            connected(GITHUB)
            troubles += troubleOf(installer.state(ENGINE).value)
            redirected(answeredAs)
            troubles += troubleOf(installer.state(ENGINE).value)
        }

        assertTrue(installer.install(ENGINE).isSuccess)

        val named = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, GITHUB))
        assertEquals("named through the connect, gone at the 302", listOf(named, null), troubles.toList())
        assertInstalledCorrectly()
    }

    @Test
    fun aNamedHostsRedirectEndsItsWarningAtOnce() = runTest { assertA302EndsTheWarningNamingItsHost(GITHUB) }

    @Test
    fun aNamedHostsRedirectEndsItsWarningWhateverTheCaseOfItsName() = runTest { assertA302EndsTheWarningNamingItsHost("GitHub.com") }

    @Test
    fun aCdnThatConnectsThenSaysNothingStaysNamedThroughEachRetry() = runTest {
        // A filter that drops the CDN's handshake by its name: TCP up, then silence, then a read timeout.
        installer.connectWarn = 60_000
        installer.answerWarn = 150
        repeat(2) {
            fetcher.preludes += { connected, redirected ->
                connected(GITHUB)
                redirected(GITHUB)
                connected(CDN)
                Thread.sleep(500) // B warns, naming the CDN
            }
            fetcher.openFailures += HostIOException(CDN, opening = true, java.net.SocketTimeoutException("Read timed out"))
        }

        val states = statesDuring { assertTrue(installer.install(ENGINE).isSuccess) }

        assertEquals(2, installer.retryDelays.size)
        assertNamedWarningHolds(states, CDN)
        assertInstalledCorrectly()
    }

    @Test
    fun anotherAddressOfTheSameHopKeepsTheAnswerWait() = runTest {
        // OkHttp's route recovery: a connect signal for each address it tries. B times from the first.
        installer.connectWarn = 60_000
        installer.answerWarn = 300
        fetcher.preludes += { connected, _ ->
            repeat(30) {
                connected("test")
                Thread.sleep(100)
            }
        }
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }

        val named = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, "test"))
        assertEquals(named, troubleOf(awaitState { troubleOf(it) != null }))
        assertTrue(install.await().isSuccess)
        assertInstalledCorrectly()
    }

    @Test
    fun eachRedirectHopWaitsForItsOwnConnectionThenItsOwnAnswer() = runTest {
        // github.com connects and redirects at once; the CDN connects, then a slow TLS handshake.
        installer.connectWarn = 300
        installer.answerWarn = 600
        fetcher.preludes += { connected, redirected ->
            connected(GITHUB)
            redirected(GITHUB)
            connected(CDN)
            Thread.sleep(1_500)
        }

        val states = statesDuring {
            val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
            val named = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, CDN))
            assertEquals("B, for the CDN", named, troubleOf(awaitState { troubleOf(it) != null }))
            assertTrue(install.await().isSuccess)
        }

        assertTrue("the CDN's connection ended A's wait: $states", states.none { troubleOf(it) == DownloadTrouble.Unreachable(null) })
        assertInstalledCorrectly()
    }

    @Test
    fun aTlsFailureGetsTheShortRetriesAndItsOwnMessageNotAnHourOfStillTrying() = runTest {
        // Rule D (#233): a wrong clock or an intercepting network; a retry rarely fixes it.
        val tls = { HostIOException(CDN, opening = true, javax.net.ssl.SSLHandshakeException("Chain validation failed")) }
        repeat(ModelInstaller.NETWORK_RETRY_DELAYS_MS.size + 1) { fetcher.openFailures += tls() }
        val seen = mutableListOf<InstallState>()
        installer.onRetryDelay = { seen += installer.state(ENGINE).value }

        val result = installer.install(ENGINE)

        assertTrue(result.isFailure)
        assertEquals(ModelInstaller.NETWORK_RETRY_DELAYS_MS.toList(), installer.retryDelays)
        assertTrue("no \"still trying\": $seen", seen.all { troubleOf(it) == null })
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(NetworkProblem(NetworkProblem.Kind.SECURE, CDN), failed.network)
    }

    @Test
    fun aSilentDropSaysCantReachBeforeTheAttemptFailsThenClearsWhenBytesFlow() = runTest {
        installer.connectWarn = 100
        val stall = fetcher.stallOpen()
        fetcher.openFailures += connectTimeout
        val seen = mutableListOf<InstallState>()
        installer.onRetryDelay = { seen += installer.state(ENGINE).value }
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
        assertTrue(stall.opening.await(10, TimeUnit.SECONDS))

        // Still connecting, nothing failed yet: "can't reach", no host to name.
        val warned = withContext(Dispatchers.Default) {
            withTimeout(5_000) { installer.state(ENGINE).first { (it as? InstallState.Downloading)?.trouble != null } }
        }
        assertEquals(DownloadTrouble.Unreachable(null), (warned as InstallState.Downloading).trouble)

        // The connect times out (on every address): the host is named, and it tries again.
        stall.release.countDown()
        assertTrue(install.await().isSuccess)
        assertEquals(listOf<InstallState>(InstallState.Downloading(0L, engine.sizeBytes, "enc.onnx", DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, CDN)))), seen)
        assertInstalledCorrectly()
    }

    @Test
    fun aReconnectThatHangsAfterAStallSaysCantReach() = runTest {
        installer.connectWarn = 100
        fetcher.failAfter[url(FileRole.ENCODER)] = 1_000
        fetcher.offlineAfterDrop = false
        fetcher.failure = HostIOException(CDN, opening = false, java.net.SocketTimeoutException("Read timed out"))
        val stall = java.util.concurrent.atomic.AtomicReference<FakeFetcher.OpenStall?>()
        installer.onRetryDelay = { stall.compareAndSet(null, fetcher.stallOpen()) }
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }

        val stalled = withContext(Dispatchers.Default) {
            withTimeout(5_000) { installer.state(ENGINE).first { (it as? InstallState.Downloading)?.trouble != null } }
        }
        assertEquals(DownloadTrouble.Stalled, (stalled as InstallState.Downloading).trouble)
        // The retry's connect hangs: that is "can't reach" now, not the stall.
        val unreachable = withContext(Dispatchers.Default) {
            withTimeout(5_000) { installer.state(ENGINE).first { (it as? InstallState.Downloading)?.trouble is DownloadTrouble.Unreachable } }
        }
        assertEquals(DownloadTrouble.Unreachable(null), (unreachable as InstallState.Downloading).trouble)

        stall.get()!!.release.countDown()
        assertTrue(install.await().isSuccess)
        assertInstalledCorrectly()
    }

    @Test
    fun theTroubleClearsWithTheFirstBytes() = runTest {
        fetcher.openFailures += refused
        val states = java.util.concurrent.CopyOnWriteArrayList<InstallState>()
        val watch = CoroutineScope(Dispatchers.Default).launch { installer.state(ENGINE).collect { states += it } }
        // The stuck state lasts only until the (unwaited) retry: let the collector see it first.
        installer.onRetryDelay = {
            withContext(Dispatchers.Default) {
                withTimeout(5_000) { while (states.none { (it as? InstallState.Downloading)?.trouble != null }) kotlinx.coroutines.delay(5) }
            }
        }

        assertTrue(installer.install(ENGINE).isSuccess)
        watch.cancelAndJoin()

        val stuckAt = states.indexOfFirst { (it as? InstallState.Downloading)?.trouble != null }
        assertTrue(states.toString(), stuckAt >= 0)
        val next = states.drop(stuckAt + 1).first()
        assertTrue("the next state is plain progress: $next", next is InstallState.Downloading && next.trouble == null)
    }

    @Test
    fun anAnswerFromTheServerClearsCantReach() = runTest {
        fetcher.openFailures += refused
        fetcher.openFailures += InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, HttpStatusException(503, CDN))
        val seen = mutableListOf<InstallState>()
        installer.onRetryDelay = { seen += installer.state(ENGINE).value }

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(2, seen.size)
        assertTrue(seen[0].toString(), (seen[0] as InstallState.Downloading).trouble is DownloadTrouble.Unreachable)
        assertNull("a 503 is an answer: not \"can't reach\"", (seen[1] as InstallState.Downloading).trouble)
    }

    @Test
    fun aStuckDownloadGivesUpAfterAnHourWithoutABytes() = runTest {
        repeat(1_000) { fetcher.openFailures += refused }

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.NETWORK, (result.exceptionOrNull() as InstallException).failure)
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(NetworkProblem(NetworkProblem.Kind.REFUSED, CDN), failed.network)
        assertTrue("an hour of pauses: ${installer.clockMs}", installer.clockMs >= ModelInstaller.NO_BYTES_GIVE_UP_MS)
        assertTrue("and not much more", installer.clockMs < ModelInstaller.NO_BYTES_GIVE_UP_MS + ModelInstaller.STUCK_RETRY_DELAYS_MS.last())
    }

    @Test
    fun theHourCountsFromTheLastByteNotFromTheStart() = runTest {
        // Stuck at the start; two hours pass (virtual) before the encoder's bytes flow; then the
        // decoder's first connect is refused. Counted from the start it would give up there.
        fetcher.openFailures += refused
        fetcher.openFailuresAt[url(FileRole.DECODER)] = refused
        installer.onRetryDelay = { if (installer.retryDelays.size == 1) installer.clockMs = 2 * ModelInstaller.NO_BYTES_GIVE_UP_MS }

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(2, installer.retryDelays.size)
        assertInstalledCorrectly()
    }

    @Test
    fun cancellingDuringARetryPauseLeavesItPaused() = runTest {
        fetcher.failAfter[url(FileRole.DECODER)] = 100_000
        val pausing = CountDownLatch(1)
        installer.onRetryDelay = {
            pausing.countDown()
            awaitCancellation()
        }
        val job = CoroutineScope(Dispatchers.Default).launch { installer.install(ENGINE) }
        assertTrue("reached the retry pause", pausing.await(10, TimeUnit.SECONDS))

        job.cancelAndJoin()

        assertEquals(InstallState.Paused(encoder.size + 100_000L, engine.sizeBytes), installer.state(ENGINE).value)
    }

    @Test
    fun aPartialDownloadSurvivesAProcessRestartAsPaused() = runTest {
        fetcher.failAfter[url(FileRole.DECODER)] = 123_456
        installer.install(ENGINE)

        // A new process: a fresh installer over the same files dir.
        installer = newInstaller()
        fetcher.offline = false

        val total = engine.sizeBytes
        assertEquals(InstallState.Paused(encoder.size + 123_456L, total), installer.state(ENGINE).value)
        assertNull(installer.installedModel(ENGINE))
        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(url(FileRole.DECODER) to 123_456L, fetcher.requests.first())
        assertInstalledCorrectly()
    }

    @Test
    fun aServerIgnoringRangeRestartsThatFileFromZero() = runTest {
        fetcher.failAfter[url(FileRole.ENCODER)] = 50_000
        installer.install(ENGINE)
        fetcher.offline = false
        fetcher.ignoreRange = true
        fetcher.requests.clear()

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(url(FileRole.ENCODER) to 50_000L, fetcher.requests.first())
        assertInstalledCorrectly()
    }

    @Test
    fun aFullyDownloadedPartIsHashedWithoutTheNetwork() = runTest {
        // Process died after the last byte but before the rename.
        staging.mkdirs()
        File(staging, "enc.onnx.part").writeBytes(encoder)

        assertTrue(installer.install(ENGINE).isSuccess)

        assertFalse(fetcher.requests.any { it.first == url(FileRole.ENCODER) })
        assertInstalledCorrectly()
    }

    // -- checksum ----------------------------------------------------------

    @Test
    fun aChecksumMismatchDeletesThatPartAndFails() = runTest {
        fetcher.corrupt += url(FileRole.DECODER)

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.CHECKSUM, (result.exceptionOrNull() as InstallException).failure)
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.CHECKSUM, failed.failure)
        assertEquals(encoder.size.toLong(), failed.bytesOnDisk)
        assertFalse(File(staging, "dec.onnx.part").exists())
        assertFalse(File(staging, "dec.onnx").exists())
        assertFalse(finalDir.exists())
        assertNull(installer.installedModel(ENGINE))
    }

    // -- cancel ------------------------------------------------------------

    @Test
    fun cancellingMidDownloadPausesAndKeepsTheBytes() = runTest {
        val gate = fetcher.blockAfter(url(FileRole.DECODER), 70_000)
        val job = CoroutineScope(Dispatchers.Default).launch { installer.install(ENGINE) }
        assertTrue("download reached the stall", gate.await(10, TimeUnit.SECONDS))

        // The stream stalls in read(); cancelling must end it without waiting
        // for a timeout (the fake stalls up to 30 s unless the stream is closed).
        val started = System.nanoTime()
        job.cancelAndJoin()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("cancel took $tookMs ms", tookMs < 5_000)

        assertEquals(
            InstallState.Paused(encoder.size + 70_000L, engine.sizeBytes),
            installer.state(ENGINE).value,
        )
        assertEquals(70_000L, File(staging, "dec.onnx.part").length())
        assertFalse(finalDir.exists())

        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(url(FileRole.DECODER) to 70_000L, fetcher.requests.first())
        assertInstalledCorrectly()
    }

    @Test
    fun cancellingWhileTheConnectionOpensReturnsAtOnce() = runTest {
        val stall = fetcher.stallOpen()
        val job = CoroutineScope(Dispatchers.Default).launch { installer.install(ENGINE) }
        assertTrue("the connection is opening", stall.opening.await(10, TimeUnit.SECONDS))

        // connect() and the headers block through a cancel (#142): Cancel and Remove mustn't wait for them.
        val started = System.nanoTime()
        job.cancelAndJoin()
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("cancel took $tookMs ms", tookMs < 1_000)
        assertEquals(InstallState.Paused(0L, engine.sizeBytes), installer.state(ENGINE).value)

        // The connection that opens after all is closed, not leaked.
        stall.release.countDown()
        assertTrue("the late connection was closed", stall.closed.await(10, TimeUnit.SECONDS))
        assertTrue(installer.install(ENGINE).isSuccess)
        assertInstalledCorrectly()
    }

    @Test
    fun aProbeDuringADownloadLeavesTheProgressAlone() = runTest {
        val gate = fetcher.blockAfter(url(FileRole.DECODER), 1_000)
        val install = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
        assertTrue(gate.await(10, TimeUnit.SECONDS))

        val probed = installer.verify(ENGINE)

        assertTrue("probe reports the live download, got $probed", probed is InstallState.Downloading)
        assertTrue(installer.state(ENGINE).value is InstallState.Downloading)
        install.cancelAndJoin()
    }

    // -- a power loss (#302) ---------------------------------------------------

    @Test
    fun everyNewFileAndTheRecordAreOnTheDiskBeforeTheOldFilesGo() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val old = encoder
        val new = Random(20).nextBytes(310_000)
        installer.engines[ENGINE] = engine(new, decoder, tokens).copy(previousFiles = engine.files)
        installer = newInstaller().also { it.engines[ENGINE] = installer.engines.getValue(ENGINE) }
        installer.onSync = { file ->
            assertTrue("$file isn't renamed or swapped in before it is synced", file.isFile)
            assertArrayEquals("the working files are still there", old, File(finalDir, "enc.onnx").readBytes())
        }

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(listOf("enc.onnx.part", "dec.onnx.part", "tokens.txt.part", ModelInstaller.RECORD_FILE), installer.synced.toList())
        assertArrayEquals(new, File(finalDir, "enc.onnx").readBytes())
    }

    // -- hostile servers (#136: the same rules for GitHub and every mirror) ---

    @Test
    fun aBodyLongerThanTheFileStopsAtItsSizeAndKeepsNothing() = runTest {
        fetcher.overlong[url(FileRole.DECODER)] = 5_000_000
        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.CHECKSUM, (result.exceptionOrNull() as InstallException).failure)
        assertFalse("nothing past the size is kept", File(staging, "dec.onnx.part").exists())
        assertFalse(File(staging, "dec.onnx").exists())
        assertFalse(finalDir.exists())
        // Only the encoder, verified before the decoder, stays for a retry.
        assertEquals(encoder.size.toLong(), staging.walk().filter { it.isFile }.sumOf { it.length() })
    }

    @Test
    fun aReplyWithoutASizeIsRefusedBeforeThePartialIsTouched() = runTest {
        val part = File(staging, "dec.onnx.part").apply { parentFile!!.mkdirs(); writeBytes(decoder.copyOf(40_000)) }
        val kept = part.readBytes()
        fetcher.noLength += url(FileRole.DECODER)

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.NETWORK, (result.exceptionOrNull() as InstallException).failure)
        assertArrayEquals(kept, part.readBytes())
        assertFalse(finalDir.exists())
    }

    // -- update / uninstall ------------------------------------------------

    @Test
    fun aFailedUpdateLeavesTheOldInstallUntouchedAndReleaseComesBeforeTheSwap() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val oldRecord = File(finalDir, ".install.json").readText()

        // The catalog ships a new decoder: the old install no longer matches.
        val newDecoder = Random(9).nextBytes(400_000)
        engine = engine(encoder, newDecoder, tokens)
        installer = newInstaller()
        assertTrue(installer.state(ENGINE).value is InstallState.Corrupt)

        fetcher.failAfter[url(FileRole.DECODER)] = 10_000
        assertTrue(installer.install(ENGINE).isFailure)
        fetcher.offline = false

        assertArrayEquals(decoder, File(finalDir, "dec.onnx").readBytes())
        assertEquals(oldRecord, File(finalDir, ".install.json").readText())
        assertTrue("nothing was replaced, so nothing was released", released.isEmpty())

        var decoderAtRelease: ByteArray? = null
        onRelease = { decoderAtRelease = File(finalDir, "dec.onnx").readBytes() }
        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(listOf(ENGINE), released)
        assertArrayEquals("released while the old files were still in place", decoder, decoderAtRelease)
        assertArrayEquals(newDecoder, installer.installedModel(ENGINE)!!.path(FileRole.DECODER).readBytes())
    }

    @Test
    fun uninstallReleasesThenDeletesEverything() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        staging.mkdirs()
        File(staging, "enc.onnx.part").writeBytes(ByteArray(10))

        assertTrue(installer.uninstall(ENGINE).isSuccess)

        assertEquals(listOf(ENGINE), released)
        assertFalse(finalDir.exists())
        assertFalse(staging.exists())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
    }

    @Test
    fun uninstallWaitsWhileTheEngineIsBusy() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        busyFor = 2
        // A load or a session is reading the files (#142): they stay until it ends.
        whileBusy = { assertTrue(File(finalDir, "enc.onnx").isFile) }

        assertTrue(installer.uninstall(ENGINE).isSuccess)

        assertEquals(List(2) { ModelInstaller.SWAP_WAIT_MS }, installer.swapWaits)
        assertEquals(listOf(ENGINE), released)
        assertFalse(finalDir.exists())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
    }

    @Test
    fun discardDownloadDeletesOnlyThePartial() = runTest {
        fetcher.failAfter[url(FileRole.ENCODER)] = 1_000
        installer.install(ENGINE)

        assertTrue(installer.discardDownload(ENGINE).isSuccess)

        assertFalse(staging.exists())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
    }

    @Test
    fun unknownEnginesAreRejected() = runTest {
        assertTrue(installer.install("../../etc").isFailure)
        assertTrue(installer.uninstall("../../etc").isFailure)
        assertEquals(InstallState.NotInstalled, installer.state("nope").value)
        assertNull(installer.installedModel("nope"))
        assertTrue(fetcher.requests.isEmpty())
    }

    // -- probe / verify ----------------------------------------------------

    @Test
    fun aMissingFileIsCorrupt() = runTest {
        installer.install(ENGINE)
        File(finalDir, "tokens.txt").delete()

        assertTrue(installer.verify(ENGINE) is InstallState.Corrupt)
        assertTrue(newInstaller().state(ENGINE).value is InstallState.Corrupt)
        assertNull(installer.installedModel(ENGINE))
    }

    @Test
    fun aFileOfTheWrongSizeIsCorrupt() = runTest {
        installer.install(ENGINE)
        File(finalDir, "enc.onnx").appendBytes(byteArrayOf(0))

        assertTrue(installer.verify(ENGINE) is InstallState.Corrupt)
        assertNull(installer.installedModel(ENGINE))
    }

    @Test
    fun anInstallRecordThatDoesNotMatchTheCatalogIsCorrupt() = runTest {
        installer.install(ENGINE)
        val record = File(finalDir, ".install.json")
        record.writeText(record.readText().replace(engine.file(FileRole.TOKENS).sha256, "0".repeat(64)))

        assertTrue(installer.verify(ENGINE) is InstallState.Corrupt)

        record.delete()
        assertTrue(installer.verify(ENGINE) is InstallState.Corrupt)
    }

    @Test
    fun onlyADeepVerifyCatchesASameSizeFlippedByte() = runTest {
        installer.install(ENGINE)
        val file = File(finalDir, "dec.onnx")
        val bytes = file.readBytes().also { it[250_000] = (it[250_000] + 1).toByte() }
        file.writeBytes(bytes)

        assertEquals(InstallState.Installed, installer.verify(ENGINE))
        val deep = installer.verify(ENGINE, deep = true)
        assertTrue(deep is InstallState.Corrupt)
        assertEquals(deep, installer.state(ENGINE).value)
    }

    // -- previous files: a format change keeps old installs (#78) ------------

    private val encoderOrt = Random(11).nextBytes(310_000)
    private val decoderOrt = Random(12).nextBytes(490_000)

    /**
     * [engine] (enc.onnx, dec.onnx, tokens.txt) after the catalog switched it
     * to .ort graphs under a new tag, the same tokens.txt kept.
     */
    private fun switchedToOrt(): SttEngineDescriptor {
        val ort = listOf(
            Triple(FileRole.ENCODER, "enc.ort", encoderOrt),
            Triple(FileRole.DECODER, "dec.ort", decoderOrt),
        ).map { (role, name, bytes) ->
            val url = "https://test/v9/$ENGINE/$name"
            fetcher.files[url] = bytes
            ModelFile(role, name, url, sha256(bytes), bytes.size.toLong())
        } + engine.file(FileRole.TOKENS)
        return with(SttEngineCatalog) { engine.replacingFiles(ort) }
    }

    /** Install the .onnx set, then start a new process whose catalog has the .ort set. */
    private suspend fun installOldThenSwitch(): SttEngineDescriptor {
        assertTrue(installer.install(ENGINE).isSuccess)
        val onnx = engine
        engine = switchedToOrt()
        installer = newInstaller()
        fetcher.requests.clear()
        return onnx
    }

    @Test
    fun anInstallOfThePreviousFilesStaysInstalledAndLoadsThem() = runTest {
        val onnx = installOldThenSwitch()

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        val model = installer.installedModel(ENGINE)!!
        assertTrue(model.previousFormat)
        assertEquals(onnx.files, model.descriptor.files)
        assertEquals(onnx.sizeBytes, model.descriptor.sizeBytes)
        assertEquals(File(finalDir, "enc.onnx"), model.path(FileRole.ENCODER))
        assertArrayEquals(decoder, model.path(FileRole.DECODER).readBytes())
        assertEquals(
            mapOf(
                FileRole.ENCODER to File(finalDir, "enc.onnx"),
                FileRole.DECODER to File(finalDir, "dec.onnx"),
                FileRole.TOKENS to File(finalDir, "tokens.txt"),
            ),
            modelFilePaths(model.descriptor, model.dir),
        )
        // Nothing is downloaded behind the user's back; the Engines tab offers the update (#119).
        assertEquals(InstallState.NotInstalled, installer.update(ENGINE).value)
        assertTrue(fetcher.requests.isEmpty())
        assertEquals(InstallState.Installed, installer.verify(ENGINE))
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
    }

    @Test
    fun aDeepVerifyHashesThePreviousFiles() = runTest {
        installOldThenSwitch()
        val file = File(finalDir, "enc.onnx")
        file.writeBytes(file.readBytes().also { it[1_000] = (it[1_000] + 1).toByte() })

        assertEquals(InstallState.Installed, installer.verify(ENGINE))
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "enc.onnx"), installer.verify(ENGINE, deep = true))
    }

    @Test
    fun theCurrentFilesInstallAndLoadAsUsual() = runTest {
        engine = switchedToOrt()
        installer = newInstaller()

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(engine.files.map { it.url to 0L }, fetcher.requests)
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        val model = installer.installedModel(ENGINE)!!
        assertFalse(model.previousFormat)
        assertEquals(engine, model.descriptor)
        assertArrayEquals(encoderOrt, model.path(FileRole.ENCODER).readBytes())
        assertEquals(setOf("enc.ort", "dec.ort", "tokens.txt", ".install.json"), finalDir.list()!!.toSet())
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
    }

    @Test
    fun aRecordMatchingNeitherSetIsOutdated() = runTest {
        installOldThenSwitch()
        val record = File(finalDir, ".install.json")
        val onnxRecord = record.readText()
        val outdated = InstallState.Corrupt(CorruptProblem.OUTDATED)

        // Half one set, half the other.
        record.writeText(onnxRecord.replace("\"enc.onnx\": \"${sha256(encoder)}\"", "\"enc.ort\": \"${sha256(encoderOrt)}\""))
        assertEquals(outdated, installer.verify(ENGINE))
        assertNull(installer.installedModel(ENGINE))
        // The previous set less a file.
        record.writeText(onnxRecord.replace(Regex(""",\s*"tokens\.txt": "[0-9a-f]+""""), ""))
        assertEquals(outdated, installer.verify(ENGINE))
        // Garbled.
        record.writeText("{ \"files\": { not json")
        assertEquals(outdated, installer.verify(ENGINE))
        assertNull(installer.installedModel(ENGINE))
        // The right record over a damaged file set is judged against that set.
        record.writeText(onnxRecord)
        File(finalDir, "dec.onnx").delete()
        assertEquals(InstallState.Corrupt(CorruptProblem.MISSING, "dec.onnx"), installer.verify(ENGINE))
        assertNull(installer.installedModel(ENGINE))
    }

    @Test
    fun anEngineWithoutPreviousFilesNeverMatchesAnEmptyRecord() = runTest {
        installer.install(ENGINE)
        File(finalDir, ".install.json").writeText("{\n  \"files\": {\n  }\n}\n")

        assertEquals(InstallState.Corrupt(CorruptProblem.OUTDATED), installer.verify(ENGINE))
    }

    @Test
    fun anInstallDeletesAPartialDownloadOfThePreviousFiles() = runTest {
        // Half way through the .onnx download when the app updated.
        fetcher.failAfter[url(FileRole.DECODER)] = 100_000
        assertTrue(installer.install(ENGINE).isFailure)
        fetcher.offline = false
        assertTrue(File(staging, "enc.onnx").isFile)
        assertTrue(File(staging, "dec.onnx.part").isFile)
        File(staging, "tokens.txt.part").writeBytes(tokens.copyOf(5_000)) // shared with the new set: kept
        engine = switchedToOrt()
        installer = newInstaller()
        fetcher.requests.clear()

        // Only the current set's bytes count as a partial download.
        assertEquals(InstallState.Paused(5_000L, engine.sizeBytes), installer.state(ENGINE).value)
        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(
            listOf(url(FileRole.ENCODER) to 0L, url(FileRole.DECODER) to 0L, url(FileRole.TOKENS) to 5_000L),
            fetcher.requests,
        )
        assertFalse(staging.exists())
        assertEquals(setOf("enc.ort", "dec.ort", "tokens.txt", ".install.json"), finalDir.list()!!.toSet())
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
    }

    @Test
    fun uninstallRemovesThePreviousFilesAndAReinstallGetsTheCurrentOnes() = runTest {
        installOldThenSwitch()

        assertTrue(installer.uninstall(ENGINE).isSuccess)

        assertEquals(listOf(ENGINE), released)
        assertFalse(finalDir.exists())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertNull(installer.installedModel(ENGINE))

        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(engine.files.map { it.url to 0L }, fetcher.requests)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(decoderOrt, installer.installedModel(ENGINE)!!.path(FileRole.DECODER).readBytes())
    }

    // -- an update of the previous files (#119: Ultra's int8 → 4-bit encoder) --

    private val encoderQ4 = Random(13).nextBytes(180_000)

    /**
     * [engine] after the catalog replaced its encoder with a smaller one under a
     * new tag, with its own label for the update; the decoder and tokens stay.
     */
    private fun updatedEncoder(): SttEngineDescriptor {
        val url = "https://test/v15/$ENGINE/enc.q4.onnx"
        fetcher.files[url] = encoderQ4
        val q4 = ModelFile(FileRole.ENCODER, "enc.q4.onnx", url, sha256(encoderQ4), encoderQ4.size.toLong())
        return with(SttEngineCatalog) {
            engine.replacingFiles(listOf(q4) + engine.files.drop(1), updateLabel = UPDATE_LABEL)
        }
    }

    /** Install the old set, then start a new process whose catalog offers the update. */
    private suspend fun installOldThenOfferUpdate(): SttEngineDescriptor {
        assertTrue(installer.install(ENGINE).isSuccess)
        val old = engine
        engine = updatedEncoder().copy(ortTuning = OrtTuning(spinning = false))
        installer = newInstaller()
        fetcher.requests.clear()
        return old
    }

    @Test
    fun anOldInstallKeepsRunningAndIsOfferedTheUpdate() = runTest {
        val old = installOldThenOfferUpdate()

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallState.NotInstalled, installer.update(ENGINE).value)
        assertEquals(InstallState.Installed, installer.activity(ENGINE).first())
        val model = installer.installedModel(ENGINE)!!
        assertTrue(model.previousFormat)
        assertEquals(old.files, model.descriptor.files)
        assertArrayEquals(encoder, model.path(FileRole.ENCODER).readBytes())
        // The old files run as they always did, not with the new files' tuning.
        assertEquals(OrtTuning.DEFAULT, model.descriptor.ortTuning)
        // Probes never download it.
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
        assertEquals(InstallState.NotInstalled, installer.update(ENGINE).value)
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun theUpdateReplacesTheFilesAndDeletesTheOldOnes() = runTest {
        installOldThenOfferUpdate()
        val gate = fetcher.blockAfter(engine.file(FileRole.ENCODER).url, 50_000)
        val job = CoroutineScope(Dispatchers.Default).async { installer.install(ENGINE) }
        assertTrue(gate.await(10, TimeUnit.SECONDS))

        // Mid-download the old files still run: Installed, with the progress on the update.
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertTrue(installer.update(ENGINE).value is InstallState.Downloading)
        assertTrue(installer.activity(ENGINE).first() is InstallState.Downloading)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
        assertTrue(released.isEmpty())
        job.cancelAndJoin()
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallState.Paused(50_000L, engine.sizeBytes), installer.update(ENGINE).value)

        // Resumed, as the card's Resume does: the whole new set downloads, then the dirs swap.
        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(engine.files.map { it.url to if (it.role == FileRole.ENCODER) 50_000L else 0L }, fetcher.requests)
        assertEquals(listOf(ENGINE), released) // the old engine freed before its files went
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertNull(installer.update(ENGINE).value)
        assertFalse(staging.exists())
        assertEquals(setOf("enc.q4.onnx", "dec.onnx", "tokens.txt", ".install.json"), finalDir.list()!!.toSet())
        val model = installer.installedModel(ENGINE)!!
        assertFalse(model.previousFormat)
        assertEquals(engine, model.descriptor)
        assertEquals(OrtTuning(spinning = false), model.descriptor.ortTuning)
        assertArrayEquals(encoderQ4, model.path(FileRole.ENCODER).readBytes())
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
        // Done: nothing more to download.
        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun aFailedUpdateKeepsTheOldFilesAndResumesAfterARestart() = runTest {
        installOldThenOfferUpdate()
        fetcher.failAfter[engine.file(FileRole.ENCODER).url] = 60_000

        assertTrue(installer.install(ENGINE).isFailure)

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        val failed = installer.update(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.NETWORK, failed.failure)
        assertEquals(60_000L, failed.bytesOnDisk)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(encoder, File(finalDir, "enc.onnx").readBytes())

        // A new process: still the old files, the update paused with its bytes.
        fetcher.offline = false
        installer = newInstaller()
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallState.Paused(60_000L, engine.sizeBytes), installer.update(ENGINE).value)
        assertTrue(installer.install(ENGINE).isSuccess)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
        assertFalse(File(finalDir, "enc.onnx").exists())
    }

    @Test
    fun damagedPreviousFilesDownloadAgainAsABrokenInstallNotAsAnUpdate() = runTest {
        installOldThenOfferUpdate()
        val file = File(finalDir, "enc.onnx")
        file.writeBytes(file.readBytes().also { it[1_000] = (it[1_000] + 1).toByte() })
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "enc.onnx"), installer.verify(ENGINE, deep = true))
        fetcher.failAfter[engine.file(FileRole.ENCODER).url] = 60_000

        assertTrue(installer.install(ENGINE).isFailure)

        // The failure shows where the card looks for a broken install's download: the state.
        assertTrue(installer.state(ENGINE).value is InstallState.Failed)
        fetcher.offline = false
        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertNull(installer.update(ENGINE).value)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
    }

    @Test
    fun aSwapThatFailsHalfWayIsNoLongerShownAsInstalled() = runTest {
        installOldThenOfferUpdate()
        // The staged files vanish between releasing the engine and the rename.
        onRelease = { staging.deleteRecursively() }

        assertTrue(installer.install(ENGINE).isFailure)

        assertFalse(finalDir.exists())
        assertNull(installer.installedModel(ENGINE))
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertNull(installer.update(ENGINE).value)
    }

    @Test
    fun aChecksumFailureDuringAnUpdateKeepsTheOldFilesRunning() = runTest {
        installOldThenOfferUpdate()
        fetcher.corrupt += engine.file(FileRole.ENCODER).url

        assertTrue(installer.install(ENGINE).isFailure)

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallFailure.CHECKSUM, (installer.update(ENGINE).value as InstallState.Failed).failure)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(encoder, File(finalDir, "enc.onnx").readBytes())
        assertTrue(released.isEmpty())
    }

    @Test
    fun noSpaceForAnUpdateKeepsTheOldFilesRunning() = runTest {
        installOldThenOfferUpdate()
        installer.usableSpace = engine.sizeBytes + ModelInstaller.FREE_SPACE_MARGIN_BYTES - 1

        assertTrue(installer.install(ENGINE).isFailure)

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallFailure.NO_SPACE, (installer.update(ENGINE).value as InstallState.Failed).failure)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(encoder, File(finalDir, "enc.onnx").readBytes())
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun theSwapWaitsWhileTheEngineIsBusy() = runTest {
        installOldThenOfferUpdate()
        busyFor = 3
        // While a session runs, the old files stay and the new ones wait, verified, in staging.
        whileBusy = {
            assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
            assertEquals(InstallState.Downloading(engine.sizeBytes, engine.sizeBytes, "tokens.txt"), installer.update(ENGINE).value)
        }

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(List(3) { ModelInstaller.SWAP_WAIT_MS }, installer.swapWaits)
        assertEquals(listOf(ENGINE), released)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
    }

    @Test
    fun aFirstInstallNeverWaitsForTheEngine() = runTest {
        busyFor = 3

        assertTrue(installer.install(ENGINE).isSuccess)

        assertTrue(installer.swapWaits.isEmpty())
    }

    @Test
    fun aSwapCutShortByAProcessDeathIsFinishedAtTheNextProbe() = runTest {
        installOldThenOfferUpdate()
        assertTrue(installer.install(ENGINE).isSuccess)
        // The process died after deleting the old files, before the rename: the verified set, record
        // written, in staging and no final dir.
        assertTrue(finalDir.renameTo(staging))
        installer = newInstaller()

        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertNull(installer.update(ENGINE).value)
        assertFalse(staging.exists())
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(encoderQ4, installer.installedModel(ENGINE)!!.path(FileRole.ENCODER).readBytes())
    }

    @Test
    fun aSwapCutShortHalfWayThroughTheDeleteIsFinishedForTheKeyboardToo() = runTest {
        installOldThenOfferUpdate()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertTrue(finalDir.renameTo(staging))
        // What a part-way delete of the old dir left: one old file, no record.
        File(finalDir, "dec.onnx").apply { parentFile!!.mkdirs() }.writeBytes(decoder)
        installer = newInstaller()

        // The keyboard and the recognizer ask installedModel first, before any state flow.
        val model = installer.installedModel(ENGINE)!!
        assertFalse(model.previousFormat)
        assertEquals(setOf("enc.q4.onnx", "dec.onnx", "tokens.txt", ".install.json"), finalDir.list()!!.toSet())
        assertArrayEquals(encoderQ4, model.path(FileRole.ENCODER).readBytes())
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
    }

    @Test
    fun theSwapRepairNeverDeletesAnInstallThatJustSwappedItselfIn() = runTest {
        installOldThenOfferUpdate()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertTrue(finalDir.renameTo(staging))
        installer = newInstaller()
        // The repair saw a complete staged set and no final dir; before it takes the lock, the
        // installer (which held it) renames staging in and lets go.
        installer.onSwapRepairCheckpoint = {
            installer.onSwapRepairCheckpoint = {}
            assertTrue(staging.renameTo(finalDir))
        }

        val model = installer.installedModel(ENGINE)!!

        assertFalse(model.previousFormat)
        assertArrayEquals(encoderQ4, model.path(FileRole.ENCODER).readBytes())
        assertEquals(setOf("enc.q4.onnx", "dec.onnx", "tokens.txt", ".install.json"), finalDir.list()!!.toSet())
        assertFalse(staging.exists())
    }

    @Test
    fun aStagedSetWithoutItsRecordIsStillAPausedDownload() = runTest {
        installOldThenOfferUpdate()
        fetcher.failAfter[engine.file(FileRole.DECODER).url] = 100_000
        assertTrue(installer.install(ENGINE).isFailure)
        assertTrue(finalDir.deleteRecursively())
        installer = newInstaller()

        assertTrue(installer.state(ENGINE).value is InstallState.Paused)
        assertNull(installer.installedModel(ENGINE))
        assertTrue(staging.exists())
    }

    @Test
    fun removingAnUpdateDownloadOffersItAgainAndUninstallEndsTheOffer() = runTest {
        installOldThenOfferUpdate()
        fetcher.failAfter[engine.file(FileRole.ENCODER).url] = 60_000
        installer.install(ENGINE)
        fetcher.offline = false

        assertTrue(installer.discardDownload(ENGINE).isSuccess)
        assertFalse(staging.exists())
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallState.NotInstalled, installer.update(ENGINE).value)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)

        assertTrue(installer.uninstall(ENGINE).isSuccess)
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertNull(installer.update(ENGINE).value)
        // A fresh install is the current files, with no update to offer.
        assertTrue(installer.install(ENGINE).isSuccess)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
        assertNull(installer.update(ENGINE).value)
    }

    // -- space / availability ----------------------------------------------

    @Test
    fun notEnoughFreeSpaceFailsBeforeFetchingAByte() = runTest {
        installer.usableSpace = engine.sizeBytes + ModelInstaller.FREE_SPACE_MARGIN_BYTES - 1

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.NO_SPACE, (result.exceptionOrNull() as InstallException).failure)
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.NO_SPACE, failed.failure)
        assertEquals("one byte short", 1L, failed.bytesToFree)
        assertTrue(fetcher.requests.isEmpty())

        installer.usableSpace = engine.sizeBytes + ModelInstaller.FREE_SPACE_MARGIN_BYTES
        assertTrue(installer.install(ENGINE).isSuccess)
    }

    @Test
    fun aResumeOnlyNeedsRoomForTheRest() = runTest {
        fetcher.failAfter[url(FileRole.ENCODER)] = 100_000
        installer.install(ENGINE)
        fetcher.offline = false
        installer.usableSpace = engine.sizeBytes - 100_000 + ModelInstaller.FREE_SPACE_MARGIN_BYTES

        assertTrue(installer.install(ENGINE).isSuccess)
    }

    @Test
    fun aFullDiskMidDownloadKeepsThePartialForARetry() = runTest {
        fetcher.failAfter[url(FileRole.DECODER)] = 1_000
        fetcher.failure = IOException("write failed: ENOSPC (No space left on device)")

        installer.install(ENGINE)

        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.NO_SPACE, failed.failure)
        assertTrue("a full disk isn't retried", installer.retryDelays.isEmpty())
        assertEquals(encoder.size + 1_000L, failed.bytesOnDisk)
        assertFalse(failed.reason.contains("ENOSPC"))
        assertEquals(1_000L, File(staging, "dec.onnx.part").length())

        // Space freed: the retry continues where it stopped.
        fetcher.offline = false
        fetcher.requests.clear()
        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(url(FileRole.DECODER) to 1_000L, fetcher.requests.first())
        assertInstalledCorrectly()
    }

    @Test
    fun tooLittleSpaceToResumeKeepsThePartial() = runTest {
        fetcher.failAfter[url(FileRole.ENCODER)] = 100_000
        installer.install(ENGINE)
        fetcher.offline = false
        installer.usableSpace = engine.sizeBytes - 100_000 + ModelInstaller.FREE_SPACE_MARGIN_BYTES - 1

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.NO_SPACE, (result.exceptionOrNull() as InstallException).failure)
        assertEquals(InstallState.Failed(NO_SPACE_MESSAGE, InstallFailure.NO_SPACE, 100_000L, bytesToFree = 1L), installer.state(ENGINE).value)
        assertEquals(100_000L, File(staging, "enc.onnx.part").length())

        installer.usableSpace = engine.sizeBytes - 100_000 + ModelInstaller.FREE_SPACE_MARGIN_BYTES
        assertTrue(installer.install(ENGINE).isSuccess)
        assertInstalledCorrectly()
    }

    @Test
    fun aSecondDownloadCountsTheRestOfOneAlreadyRunning() = runTest {
        // Room for both downloads, less one byte. The fake's figure doesn't shrink as bytes land, so
        // it's set to what the disk would show once the first download has written its 50 000.
        val gate = fetcher.blockAfter(url(FileRole.ENCODER), 50_000)
        val other = otherEngine()
        installer.usableSpace = 2 * engine.sizeBytes + ModelInstaller.FREE_SPACE_MARGIN_BYTES - 1 - 50_000
        val first = CoroutineScope(Dispatchers.Default).launch { installer.install(ENGINE) }
        try {
            assertTrue("download reached the stall", gate.await(10, TimeUnit.SECONDS))

            val result = installer.install(OTHER)

            assertEquals(InstallFailure.NO_SPACE, (result.exceptionOrNull() as InstallException).failure)
            assertEquals(1L, (installer.state(OTHER).value as InstallState.Failed).bytesToFree)
            assertTrue(fetcher.requests.none { it.first in other.files.map(ModelFile::url) })
        } finally {
            first.cancelAndJoin()
        }

        // With the first one paused, its rest is no longer counted.
        assertTrue(installer.install(OTHER).isSuccess)
    }

    @Test
    fun aSecondDownloadStartsWhenThereIsRoomForBoth() = runTest {
        val gate = fetcher.blockAfter(url(FileRole.ENCODER), 50_000)
        otherEngine()
        installer.usableSpace = 2 * engine.sizeBytes + ModelInstaller.FREE_SPACE_MARGIN_BYTES - 50_000
        val first = CoroutineScope(Dispatchers.Default).launch { installer.install(ENGINE) }
        try {
            assertTrue("download reached the stall", gate.await(10, TimeUnit.SECONDS))
            assertTrue(installer.install(OTHER).isSuccess)
        } finally {
            first.cancelAndJoin()
        }
    }

    @Test
    fun aMissingFileOnTheServerFailsAsNotAvailable() = runTest {
        fetcher.files.remove(url(FileRole.TOKENS))

        val result = installer.install(ENGINE)

        assertEquals(InstallFailure.NOT_AVAILABLE, (result.exceptionOrNull() as InstallException).failure)
        val failed = installer.state(ENGINE).value as InstallState.Failed
        assertEquals(InstallFailure.NOT_AVAILABLE, failed.failure)
        assertEquals((encoder.size + decoder.size).toLong(), failed.bytesOnDisk)
    }

    private companion object {
        const val ENGINE = "test-engine"
        const val OTHER = "other-engine"
        const val CLEANUP = "test-cleanup"
        const val UPDATE_LABEL = 119

        /** A GitHub release asset's CDN host, as a redirect reaches it (#215). */
        const val CDN = "release-assets.githubusercontent.com"
        const val GITHUB = "github.com"
    }
}

/** [ModelInstaller] with a synthetic catalog and a fake free-space figure. */
internal class TestInstaller(
    filesDir: ModelFilesDir,
    fetcher: HttpFetcher,
    release: EngineRelease,
) : ModelInstaller(filesDir, fetcher, release) {
    val engines = mutableMapOf<String, SttEngineDescriptor>()
    var usableSpace: Long = Long.MAX_VALUE

    /**
     * The automatic retries' pauses, recorded instead of waited out. Cancellable as `delay` is
     * (#255): a cancelled download throws here instead of opening the file once more. A cancel
     * closes a stalled stream, whose read fails as a dropped connection; without the check that
     * retry raced the cancel to the fetcher and sometimes counted as a second request.
     */
    val retryDelays = mutableListOf<Long>()
    var onRetryDelay: suspend () -> Unit = {}

    override fun descriptor(engineId: String): SttEngineDescriptor? = engines[engineId]

    /** Cleanup models (#192) by id, in place of the real pack's; the real ones otherwise. */
    val cleanups = mutableMapOf<String, ModelDownload>()
    override fun cleanupModel(id: String): ModelDownload? = cleanups[id] ?: super.cleanupModel(id)
    override fun usableSpaceBytes(dir: File): Long = usableSpace

    /** The files synced to the disk (#302), by name, in order; [onSync] runs before each. */
    val synced = java.util.Collections.synchronizedList(mutableListOf<String>())
    var onSync: (File) -> Unit = {}
    override fun syncToDisk(file: File) {
        onSync(file)
        super.syncToDisk(file)
        synced += file.name
    }
    override suspend fun networkRetryDelay(millis: Long) {
        currentCoroutineContext().ensureActive()
        retryDelays += millis
        clockMs += millis
        onRetryDelay()
        currentCoroutineContext().ensureActive()
    }

    /** A virtual clock for the no-bytes ceiling (#233): it moves only by the retry pauses. */
    @Volatile var clockMs = 0L
    override fun nowMs(): Long = clockMs

    /** When an unconnected attempt says "can't reach" (#233). */
    var connectWarn = ModelInstaller.CONNECT_WARN_MS
    override val connectWarnMs: Long get() = connectWarn

    /** When a connected host that hasn't answered is "can't reach" (#233). */
    var answerWarn = ModelInstaller.ANSWER_WARN_MS
    override val answerWarnMs: Long get() = answerWarn

    /** Runs between the swap repair's first look and its lock (#119). */
    var onSwapRepairCheckpoint: () -> Unit = {}
    override fun swapRepairCheckpoint() = onSwapRepairCheckpoint()

    /** An update's waits for an idle engine (#119), recorded instead of waited out; cancellable as `delay` is (#255). */
    val swapWaits = mutableListOf<Long>()
    var onSwapWait: () -> Unit = {}
    override suspend fun swapWait(millis: Long) {
        currentCoroutineContext().ensureActive()
        swapWaits += millis
        onSwapWait()
        currentCoroutineContext().ensureActive()
    }
}

/**
 * In-memory [HttpFetcher]. Unregistered URLs are 404 (NOT_AVAILABLE). Honours
 * Range unless [ignoreRange]; can fail a URL's next body after N bytes
 * ([failAfter], one-shot; the network then stays down, [offline], until the
 * test brings it back, unless [offlineAfterDrop] is off), drop every body
 * after [dropEvery] bytes, serve wrong bytes ([corrupt]) or stall after N
 * bytes until the stream is closed ([blockAfter]).
 */
internal class FakeFetcher : HttpFetcher {
    val files = mutableMapOf<String, ByteArray>()
    val requests = mutableListOf<Pair<String, Long>>()
    var ignoreRange = false
    val failAfter = mutableMapOf<String, Int>()
    var failure = IOException("connection reset")
    var offline = false
    var offlineAfterDrop = true
    var dropEvery: Int? = null
    val corrupt = mutableSetOf<String>()

    /** URLs whose body runs this many junk bytes past the file while stating the file's own size (#136). */
    val overlong = mutableMapOf<String, Int>()

    /** URLs answered without a size, as a chunked reply is. */
    val noLength = mutableSetOf<String>()

    /** Thrown by the next opens, one each, before anything is served: a refused or timed-out connect (#233). */
    val openFailures = java.util.concurrent.ConcurrentLinkedQueue<IOException>()

    /** Thrown by the next open of a URL (one-shot). */
    val openFailuresAt = java.util.concurrent.ConcurrentHashMap<String, IOException>()
    private val stalls = mutableMapOf<String, Pair<Int, CountDownLatch>>()
    private var openStall: OpenStall? = null

    /**
     * Run by the next opens, one each, before the answer (#233): what the network does first, on
     * the fetcher's thread, with its connect and redirect callbacks. A connect signal twice for
     * one hop, as OkHttp's route recovery gives, or a redirect with a connection on each hop.
     */
    val preludes = java.util.concurrent.ConcurrentLinkedQueue<(connected: (String) -> Unit, redirected: (String) -> Unit) -> Unit>()

    /** Stall [url]'s next body after [bytes]; the returned latch opens when it stalls. */
    fun blockAfter(url: String, bytes: Int): CountDownLatch =
        CountDownLatch(1).also { stalls[url] = bytes to it }

    /**
     * The next [openRange] blocks, deaf to cancellation, as `connect()` and
     * the response headers do on a stalled network, until [OpenStall.release]
     * opens (10 s at most). [OpenStall.opening] opens when it blocks,
     * [OpenStall.closed] when the stream it then returns is closed. [connected]:
     * the TCP connection is up first, so only TLS or the answer is slow (#233);
     * [connectLater]: it comes when [OpenStall.connectNow] opens.
     */
    fun stallOpen(connected: Boolean = false, connectLater: Boolean = false): OpenStall =
        OpenStall(connected, connectLater).also { synchronized(this) { openStall = it } }

    class OpenStall(val connected: Boolean, val connectLater: Boolean) {
        val connectNow = CountDownLatch(1)
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
    }

    override suspend fun openRange(url: String, fromBytes: Long, onConnected: (String) -> Unit, onRedirect: (String) -> Unit): RangeResult {
        preludes.poll()?.invoke(onConnected, onRedirect)
        val stall = synchronized(this) { openStall.also { openStall = null } } ?: return open(url, fromBytes)
        val host = java.net.URI(url).host
        if (stall.connected) onConnected(host)
        stall.opening.countDown()
        if (stall.connectLater) {
            stall.connectNow.await(10, TimeUnit.SECONDS)
            onConnected(host)
        }
        stall.release.await(10, TimeUnit.SECONDS)
        val result = open(url, fromBytes)
        return result.copy(
            stream = object : FilterInputStream(result.stream) {
                override fun close() {
                    super.close()
                    stall.closed.countDown()
                }
            },
        )
    }

    @Synchronized
    private fun open(url: String, fromBytes: Long): RangeResult {
        requests += url to fromBytes
        openFailures.poll()?.let { throw it }
        openFailuresAt.remove(url)?.let { throw it }
        if (offline) throw IOException("network is unreachable")
        val payload = files[url]
            ?: throw InstallException(InstallFailure.NOT_AVAILABLE, NOT_AVAILABLE_MESSAGE)
        val body = if (url in corrupt) payload.copyOf().also { it[0] = (it[0] + 1).toByte() } else payload
        val start = if (ignoreRange) 0 else fromBytes.toInt()
        val total = if (url in noLength) null else body.size.toLong()
        overlong[url]?.let { extra ->
            val longer = body + Random(7).nextBytes(extra)
            return RangeResult(ByteArrayInputStream(longer, start, longer.size - start), start.toLong(), total)
        }
        val stream: InputStream = ByteArrayInputStream(body, start, body.size - start)
        failAfter.remove(url)?.let {
            return RangeResult(
                Truncated(stream, it) {
                    if (offlineAfterDrop) offline = true
                    throw failure
                },
                start.toLong(),
                total,
            )
        }
        dropEvery?.let { n ->
            if (body.size - start > n) return RangeResult(Truncated(stream, n) { throw IOException("connection reset") }, start.toLong(), total)
        }
        stalls.remove(url)?.let { (n, reached) ->
            val closed = CountDownLatch(1)
            val stalling = object : Truncated(stream, n, {
                reached.countDown()
                closed.await(30, TimeUnit.SECONDS)
                throw IOException("stream closed")
            }) {
                override fun close() = closed.countDown()
            }
            return RangeResult(stalling, start.toLong(), total)
        }
        return RangeResult(stream, start.toLong(), total)
    }
}

/** Serves [limit] bytes of [inner], then calls [atLimit] (which must throw) on every read. */
internal open class Truncated(
    private val inner: InputStream,
    private val limit: Int,
    private val atLimit: () -> Nothing,
) : InputStream() {
    private var served = 0

    override fun read(): Int = throw UnsupportedOperationException()

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (served >= limit) atLimit()
        val n = inner.read(b, off, minOf(len, limit - served))
        if (n > 0) served += n
        return n
    }
}

internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
