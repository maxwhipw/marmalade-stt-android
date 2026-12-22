package app.marmalade.stt.install

import android.app.Application
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * #302: once [ModelDownloadService] has left the foreground, its watcher posts no ongoing notification, and a start
 * with nothing left to download doesn't stay. The real service and downloads run here, over an in-memory server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ModelDownloadServiceNotificationTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val fetcher = FakeFetcher()

    /** Unconfined: a collector runs on the thread that sets the state, which it may hold there. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var installer: TestInstaller
    private lateinit var downloads: ModelDownloads
    private lateinit var controller: ServiceController<ModelDownloadService>
    private val service get() = controller.get()

    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Before
    fun start() {
        val filesDir = temp.newFolder("files")
        installer = TestInstaller(ModelFilesDir { filesDir }, fetcher, EngineRelease { })
        for (id in listOf(ONE, TWO)) installer.engines[id] = engine(id)
        downloads = ModelDownloads(installer) {}
        controller = Robolectric.buildService(ModelDownloadService::class.java)
        ReflectionHelpers.setField(Class.forName("app.marmalade.stt.install.Hilt_ModelDownloadService"), service, "injected", true)
        service.downloads = downloads
        service.installer = installer
        controller.create()
    }

    @After
    fun stop() {
        scope.cancel()
        downloads.cancelAll()
        controller.destroy()
    }

    private fun engine(id: String): SttEngineDescriptor {
        val bytes = Random(1).nextBytes(100_000)
        val url = "https://test/$id-enc.onnx"
        fetcher.files[url] = bytes
        return SttEngineDescriptor(
            id = id, displayName = "Test $id", description = 0, family = EngineFamily.WHISPER, languages = listOf("en"),
            licenseId = "MIT", licenseKey = "test", files = listOf(ModelFile(FileRole.ENCODER, "enc.onnx", url, sha256(bytes), bytes.size.toLong())),
        )
    }

    private fun idleUntil(what: String, check: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!check()) {
            assertTrue("timed out waiting until $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `after the time limit the paused download posts no notification`() {
        val stalled = fetcher.blockAfter(installer.engines.getValue(ONE).files.single().url, 1_000)
        downloads.start(ONE)
        assertTrue(stalled.await(10, TimeUnit.SECONDS))
        service.onStartCommand(null, 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, notifications.size)

        // Held where the download has said Paused and hasn't ended: the service isn't destroyed yet either.
        val paused = CountDownLatch(1)
        val end = CountDownLatch(1)
        scope.launch {
            installer.state(ONE).first { it is InstallState.Paused }
            paused.countDown()
            end.await(10, TimeUnit.SECONDS)
        }
        try {
            service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            assertTrue(paused.await(10, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(emptyList<Any>(), notifications)
        } finally {
            end.countDown()
        }
        idleUntil("the download is over") { downloads.running.value.isEmpty() }
        assertEquals(emptyList<Any>(), notifications)
    }

    @Test
    fun `a start that finds every download over leaves the foreground, the second one too`() {
        // Two engines started together; both have ended before the service's first onStartCommand.
        service.onStartCommand(null, 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the first start left", emptyList<Any>(), notifications)
        service.onStartCommand(null, 0, 2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the second one too", emptyList<Any>(), notifications)
    }

    @Test
    fun `a later download is watched again`() {
        service.onStartCommand(null, 0, 1) // nothing to do: it leaves
        shadowOf(Looper.getMainLooper()).idle()

        val stalled = fetcher.blockAfter(installer.engines.getValue(TWO).files.single().url, 1_000)
        downloads.start(TWO)
        assertTrue(stalled.await(10, TimeUnit.SECONDS))
        service.onStartCommand(null, 0, 2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, notifications.size)

        downloads.cancel(TWO)
        idleUntil("the download is over") { downloads.running.value.isEmpty() }
        assertEquals(emptyList<Any>(), notifications)
    }

    private companion object {
        const val ONE = "test-one"
        const val TWO = "test-two"
    }
}
