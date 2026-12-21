package app.marmalade.stt.speech

import app.marmalade.stt.install.CleanupModel
import app.marmalade.stt.install.CleanupModels
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.FileRole
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.TestInstaller
import app.marmalade.stt.install.sha256
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * #192: the voice-cleanup pack reaches the capture path only when something asks ([CleanupPack]), and then from
 * its install, with the debug knobs still on top. Release behaviour (nothing asks) stays today's: no request, no
 * disk access, no thread, every model off.
 */
class CleanupPackTest {
    private lateinit var tmp: File

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("pack").toFile()
    }

    @After
    fun tearDown() {
        CleanupPack.requested = false
        CleanupPack.pointAt { null }
        NoiseReduction.modelFile = null
        VoiceIsolation.modelDir = null
        SpeakerCheck.modelFile = null
        VoiceEnrolment.dir = null
        tmp.deleteRecursively()
    }

    private val noRelease = EngineRelease { }

    @Test
    fun `while nothing asks for the pack, nothing touches the disk or the network, and no thread starts`() = runTest {
        var diskAsked = 0
        val fetcher = FakeFetcher()
        val installer = ModelInstaller(ModelFilesDir { diskAsked++; error("the disk was touched") }, fetcher, noRelease)
        val threadsBefore = Thread.getAllStackTraces().keys.map { it.name }.toSet()

        val pack = CleanupPack(installer)
        assertFalse(CleanupPack.requested)
        pack.useIfRequested()

        assertEquals(0, diskAsked)
        assertTrue(fetcher.requests.isEmpty())
        val started = Thread.getAllStackTraces().keys.map { it.name }.toSet() - threadsBefore
        assertTrue("no model loader started: $started", started.none { it in setOf("NoiseReduction", "VoiceIsolation", "SpeakerCheck") })
        // Every model stays off, so every hop is today's audio; and no voice store is opened (#189's T4 provider).
        VoiceEnrolment.dir = { error("the voice store was opened") }
        assertNull(NoiseReduction.modelFile)
        assertNull(VoiceIsolation.modelDir)
        assertNull(SpeakerCheck.modelFile)
        for (language in listOf("en", "es", "", null)) assertFalse("$language", NoiseReduction.forSession(language))
        assertFalse(VoiceIsolation.forSession("en", true, 1.0))
        assertFalse(NoiseReduction.ready())
        assertFalse(VoiceIsolation.ready())
        assertNull(VoiceIsolation.isolatorOrNull())
        assertNull(VoiceEnrolment.ownerCheckOrNull())
        VoiceEnrolment.prefetch()
        assertFalse(VoiceEnrolment.knownStored())
        assertNull(VoiceIsolation.modelId())
        assertNull(SpeakerCheck.modelId())
    }

    /** A pack install as [ModelInstaller] leaves it: each file at its catalog size (sparse) and the install record. */
    private fun fakeInstall(filesDir: File, m: CleanupModel): File {
        val dir = File(File(filesDir, ModelInstaller.MODELS_DIR), m.id).apply { mkdirs() }
        for (f in m.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        val entries = m.files.joinToString(",\n") { "    \"${it.name}\": \"${it.sha256}\"" }
        File(dir, ModelInstaller.RECORD_FILE).writeText("{\n  \"files\": {\n$entries\n  }\n}\n")
        return dir
    }

    @Test
    fun `once asked, each model reads its install, named by the catalog's verified hashes, and a knob still wins`() = runTest {
        val filesDir = File(tmp, "files")
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), noRelease)
        val pack = CleanupPack(installer)
        CleanupPack.requested = true

        // Asked, but nothing installed: every model stays off.
        pack.useIfRequested()
        assertNull(NoiseReduction.modelFile)
        assertNull(VoiceIsolation.modelDir)
        assertNull(SpeakerCheck.modelFile)

        val df3 = CleanupModels.byId(CleanupModels.NOISE_REDUCTION)!!
        val x7 = CleanupModels.byId(CleanupModels.VOICE_ISOLATION)!!
        val cam = CleanupModels.byId(CleanupModels.SPEAKER_CHECK)!!
        val df3Dir = fakeInstall(filesDir, df3)
        val x7Dir = fakeInstall(filesDir, x7)
        assertEquals(2, pack.useInstalled())
        assertEquals(File(df3Dir, "df3_stream.onnx"), NoiseReduction.modelFile)
        assertEquals(x7Dir, VoiceIsolation.modelDir)
        assertTrue(VoiceIsolation.hasModel())
        assertEquals(x7.files.joinToString("+") { it.sha256 }, VoiceIsolation.modelId())
        assertNull("CAM++ not installed yet", SpeakerCheck.modelFile)
        assertTrue(NoiseReduction.forSession("en"))
        assertTrue(VoiceIsolation.forSession("en", true, 1.0))

        val camDir = fakeInstall(filesDir, cam)
        pack.useIfRequested()
        assertEquals(File(camDir, cam.files.single().name), SpeakerCheck.modelFile)
        assertEquals(cam.files.single().sha256, SpeakerCheck.modelId())

        // A debug knob's folder wins, with its files' own hashes; cleared, the install is back.
        val knob = File(tmp, "x7-knob").apply { mkdirs() }
        val enroll = File(knob, VoiceIsolation.ENROLL_FILE).apply { writeBytes(Random(1).nextBytes(300)) }
        val chunk = File(knob, VoiceIsolation.CHUNK_FILE).apply { writeBytes(Random(2).nextBytes(400)) }
        VoiceIsolation.modelDir = knob
        assertEquals(knob, VoiceIsolation.modelDir)
        assertEquals("${sha256(enroll.readBytes())}+${sha256(chunk.readBytes())}", VoiceIsolation.modelId())
        VoiceIsolation.modelDir = null
        assertEquals(x7Dir, VoiceIsolation.modelDir)

        // A damaged install (a file cut short) is no install; no longer asked, nothing is used.
        RandomAccessFile(File(x7Dir, VoiceIsolation.CHUNK_FILE), "rw").use { it.setLength(10) }
        assertEquals(2, pack.useInstalled())
        assertNull(VoiceIsolation.modelDir)
        CleanupPack.requested = false
        CleanupPack.pointAt { null }
        assertNull(NoiseReduction.modelFile)
        assertNull(SpeakerCheck.modelFile)

        // Uninstalled: the models stop reading the install before its files go, so no id names a deleted file.
        assertEquals(2, pack.useInstalled())
        assertTrue(pack.uninstall().isSuccess)
        assertNull(NoiseReduction.modelFile)
        assertNull(SpeakerCheck.modelFile)
        assertNull(SpeakerCheck.modelId())
        assertFalse(df3Dir.exists() || x7Dir.exists() || camDir.exists())
        assertEquals(0, pack.useInstalled())
    }

    /**
     * Round 1: deleting files a load is reading can abort it in native code (#142), so an uninstall waits while a
     * pack model is loading. A load holds its [SharedModel] lock; here a thread holds x7's the same way.
     */
    @Test
    fun `uninstall waits while a pack model is loading, then deletes it`() = runTest {
        val filesDir = File(tmp, "files")
        // The manager's swapIfIdle for a pack id (SpeechEngineManager): the pack's own check, nothing else.
        val asManager = object : EngineRelease {
            override fun release(engineId: String) = Unit
            override fun swapIfIdle(engineId: String, swap: () -> Unit) = CleanupPack.swapIfNotLoading(engineId, swap)!!
        }
        val installer = TestInstaller(ModelFilesDir { filesDir }, FakeFetcher(), asManager)
        val dirs = CleanupModels.all.map { fakeInstall(filesDir, it) }
        val x7Dir = dirs[1]
        val pack = CleanupPack(installer)
        assertEquals(3, pack.useInstalled())

        val loading = CountDownLatch(1)
        val loadDone = CountDownLatch(1)
        val loader = thread(name = "x7-load") { VoiceIsolation.ifNotLoading { loading.countDown(); loadDone.await(10, TimeUnit.SECONDS) } }
        try {
            assertTrue(loading.await(10, TimeUnit.SECONDS))
            var deletedWhileLoading = false
            installer.onSwapWait = {
                deletedWhileLoading = deletedWhileLoading || !File(x7Dir, VoiceIsolation.ENROLL_FILE).exists()
                if (installer.swapWaits.size == 2) {
                    loadDone.countDown()
                    loader.join(10_000) // the load has finished before the installer looks again
                }
            }
            assertTrue(pack.uninstall().isSuccess)
            assertFalse("x7's files stayed while it loaded", deletedWhileLoading)
            assertEquals(List(2) { ModelInstaller.SWAP_WAIT_MS }, installer.swapWaits)
            assertTrue(dirs.none { it.exists() })
        } finally {
            loadDone.countDown()
            loader.join(10_000)
        }
    }

    @Test
    fun `a pack model's swap runs at once when it isn't loading, and an engine id is not the pack's`() {
        for (m in CleanupModels.all) {
            var ran = false
            assertEquals(m.id, true, CleanupPack.swapIfNotLoading(m.id) { ran = true })
            assertTrue(m.id, ran)
        }
        assertNull(CleanupPack.swapIfNotLoading("parakeet-tdt-110m-en") { error("not the pack's") })
    }

    @Test
    fun `download fetches the pack in order from its catalog URLs, then uses it`() = runTest {
        val filesDir = File(tmp, "files")
        val fetcher = FakeFetcher()
        val installer = TestInstaller(ModelFilesDir { filesDir }, fetcher, noRelease)
        // The real ids and names, with small stand-in bytes at stand-in URLs.
        for ((i, m) in CleanupModels.all.withIndex()) {
            installer.cleanups[m.id] = m.copy(
                files = m.files.mapIndexed { j, f ->
                    val bytes = Random(10 * i + j).nextBytes(1_000 + j)
                    val url = "https://test/${m.id}/${f.name}"
                    fetcher.files[url] = bytes
                    ModelFile(f.role, f.name, url, sha256(bytes), bytes.size.toLong())
                },
            )
        }
        assertTrue(CleanupPack(installer).download().isSuccess)
        assertEquals(
            CleanupModels.all.flatMap { m -> m.files.map { "https://test/${m.id}/${it.name}" } },
            fetcher.requests.map { it.first },
        )
        assertEquals(File(filesDir, "models/${CleanupModels.NOISE_REDUCTION}/df3_stream.onnx"), NoiseReduction.modelFile)
        assertEquals(File(filesDir, "models/${CleanupModels.VOICE_ISOLATION}"), VoiceIsolation.modelDir)
        assertTrue(SpeakerCheck.modelFile!!.isFile)

        // A model that fails stops the download there; what was installed is used.
        tearDown()
        tmp.mkdirs()
        val failing = TestInstaller(ModelFilesDir { File(tmp, "files2") }, FakeFetcher().apply { files.putAll(fetcher.files) }, noRelease)
        failing.cleanups.putAll(installer.cleanups)
        val x7 = failing.cleanups.getValue(CleanupModels.VOICE_ISOLATION) as CleanupModel
        failing.cleanups[CleanupModels.VOICE_ISOLATION] = x7.copy(files = x7.files.map { it.copy(url = it.url + "-missing") })
        assertTrue(CleanupPack(failing).download().isFailure)
        assertTrue(NoiseReduction.modelFile!!.isFile)
        assertNull(VoiceIsolation.modelDir)
        assertNull("not reached", SpeakerCheck.modelFile)
        assertEquals(FileRole.DENOISER, CleanupModels.all.first().files.single().role)
    }
}
