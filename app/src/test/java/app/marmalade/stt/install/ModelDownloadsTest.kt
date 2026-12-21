package app.marmalade.stt.install

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [ModelDownloads]: every start asks for the foreground service, and [ModelDownloads.running] tracks the jobs (#74);
 * a remove outlives the screen that asked (#142).
 */
class ModelDownloadsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val fetcher = FakeFetcher()
    private val url = "https://test/e/enc.onnx"

    /** A one-file engine, served by [fetcher]. */
    private fun installer(): TestInstaller {
        val bytes = Random(4).nextBytes(200_000)
        fetcher.files[url] = bytes
        return TestInstaller(ModelFilesDir { temp.root }, fetcher, EngineRelease { }).also {
            it.engines[ENGINE] = SttEngineDescriptor(
                id = ENGINE, displayName = "Test", description = 0, family = EngineFamily.WHISPER,
                languages = listOf("en"), licenseId = "MIT", licenseKey = "test",
                files = listOf(ModelFile(FileRole.ENCODER, "enc.onnx", url, sha256(bytes), bytes.size.toLong())),
            )
        }
    }

    @Test
    fun aStartKeepsTheAppAliveAndRunningEmptiesWhenItEnds() = runBlocking {
        val installer = installer()
        val gate = fetcher.blockAfter(url, 50_000)
        var keepAlives = 0
        val downloads = ModelDownloads(installer) { keepAlives++ }

        downloads.start(ENGINE)
        assertTrue("download reached the stall", gate.await(10, TimeUnit.SECONDS))
        assertEquals(setOf(ENGINE), downloads.running.value)
        downloads.start(ENGINE) // already running: no second job, no second service start
        assertEquals(1, keepAlives)

        downloads.cancel(ENGINE)
        withTimeout(10_000) { downloads.running.first { it.isEmpty() } }
        assertTrue(installer.state(ENGINE).value is InstallState.Paused)

        downloads.start(ENGINE)
        withTimeout(10_000) { downloads.running.first { it.isEmpty() } }
        assertEquals(2, keepAlives)
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
    }

    @Test
    fun aRemoveFinishesAfterTheScreenThatAskedIsGone() = runBlocking {
        val installer = installer()
        val gate = fetcher.blockAfter(url, 50_000)
        val downloads = ModelDownloads(installer) { }
        downloads.start(ENGINE)
        assertTrue("download reached the stall", gate.await(10, TimeUnit.SECONDS))

        // Remove, then Back at once: the Engines screen's scope is cancelled (#142).
        val screen = CoroutineScope(Job() + Dispatchers.Default)
        var outcome: Result<Unit>? = null
        val removing = screen.async { downloads.remove(ENGINE) { outcome = it } }.await()
        screen.cancel()

        withTimeout(10_000) { removing.join() }
        assertTrue(outcome!!.isSuccess)
        assertFalse("the partial download is gone", File(temp.root, "models/$ENGINE.partial").exists())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertEquals(emptySet<String>(), downloads.running.value)
    }

    private companion object {
        const val ENGINE = "test-engine"
    }
}
