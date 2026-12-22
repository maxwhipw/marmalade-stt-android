package app.marmalade.stt.ui.screen

import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.PhoneLanguages
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.AndroidDocumentStore
import app.marmalade.stt.install.GrantHolds
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelDownloads
import app.marmalade.stt.install.ModelFileTransfers
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SpeedCalibrator
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [EnginesViewModel] with the real catalog, DataStore and installer over a temp `models/` dir. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnginesViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val store by lazy { stores.open(File(tmp.root, "s.preferences_pb")) }
    private val settings by lazy { SpeechSettings(store) }
    private val hardware = object : PhoneHardware {
        override fun totalMemBytes() = 8L shl 30
        override fun probeMs() = 300L
    }

    /** The test's thread stands in for the main thread. */
    private val mainThread = Thread.currentThread()

    /** Engines whose install state was first read, so probed on disk, on the main thread. */
    private val probedOnMain = CopyOnWriteArrayList<String>()

    private val filesDir by lazy { tmp.newFolder("files") }

    private val installer by lazy {
        object : ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {}) {
            override fun descriptor(engineId: String): SttEngineDescriptor? {
                if (Thread.currentThread() === mainThread) probedOnMain += engineId
                return super.descriptor(engineId)
            }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    /** Cleared after each test. */
    private val viewModels = ViewModelStore()

    /** Each view model's scope, waited for before Main is reset. */
    private val viewModelJobs = mutableListOf<Job>()

    /** Cancelling is cooperative: wait for the view models' IO work before resetting Main (#148). */
    @After
    fun tearDown() {
        viewModels.clear()
        try {
            runBlocking { withTimeout(10_000) { viewModelJobs.joinAll() } }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun viewModel(): EnginesViewModel {
        val downloads = ModelDownloads(installer) {}
        val vm = EnginesViewModel(
            installer,
            downloads,
            settings,
            SpeedCalibrator(hardware, settings, installer),
            AndroidDocumentStore(ContextWrapper(null)).let { ModelFileTransfers(it, installer, downloads, GrantHolds(it, tmp.newFile())) },
            UserLanguageStore(PhoneLanguages.DEFAULT_LOCALE, settings),
        )
        viewModels.put("engines", vm)
        viewModelJobs += vm.viewModelScope.coroutineContext.job
        return vm
    }

    /** [engineIds] as finished downloads: files of the right sizes and the install record. */
    private fun install(vararg engineIds: String) {
        for (id in engineIds) {
            val engine = SttEngineCatalog.byId(id)!!
            val dir = File(filesDir, "${ModelInstaller.MODELS_DIR}/$id").apply { mkdirs() }
            for (f in engine.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
            File(dir, ModelInstaller.RECORD_FILE).writeText(
                engine.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
            )
        }
    }

    /** Removes [engineId] on the Engines tab; what runs afterwards, once the choice is saved. */
    private suspend fun runsAfterRemoving(engineId: String, expected: String): String {
        viewModel().remove(engineId)
        val prefs = withTimeoutOrNull(5_000) {
            settings.prefs.first { it.activeEngine.id == expected && installer.installedModel(engineId) == null }
        }
        return (prefs ?: settings.current()).activeEngine.id
    }

    @Test
    fun openingTheTabProbesNoFilesOnTheMainThread() = runBlocking {
        val vm = viewModel()

        // F12 (#142): the first read of each engine's state stats its files and may finish a swap.
        val states = withTimeout(10_000) { vm.states.first { it.isNotEmpty() } }
        withTimeout(10_000) { vm.engines.first { it.main.isNotEmpty() || it.other.isNotEmpty() } }

        assertEquals(SttEngineCatalog.engines.map { it.id }.toSet(), states.keys)
        assertEquals(states, withTimeout(10_000) { vm.shownStates.first { it != null } })
        assertEquals(emptyList<String>(), probedOnMain)
    }

    /** #293 (a): nothing picked, so the recommended engine runs; without it, the other one on the phone does. */
    @Test
    fun `removing the recommended engine in use runs another installed one`() = runBlocking {
        install(nano, p110m)
        settings.setRecommendedEngine(nano)

        assertEquals(p110m, runsAfterRemoving(nano, expected = p110m))
    }

    /** #293 (b): an update recommends an engine that isn't downloaded; trying a third one and removing it. */
    @Test
    fun `removing the picked engine runs an installed one, not the recommended one that isn't there`() = runBlocking {
        install(ultra, canary)
        settings.setRecommendedEngine(nano)
        settings.setSelectedEngine(canary)

        assertEquals(ultra, runsAfterRemoving(canary, expected = ultra))
    }

    private companion object {
        val nano = SttEngineCatalog.COHERE_2_NANO
        val ultra = SttEngineCatalog.PARAKEET_ULTRA
        val p110m = SttEngineCatalog.PARAKEET_110M
        val canary = SttEngineCatalog.CANARY_180M
    }
}
