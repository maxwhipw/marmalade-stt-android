package app.marmalade.stt.ui.onboarding

import android.app.Application
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.LanguageSignals
import app.marmalade.stt.data.LanguageSource
import app.marmalade.stt.data.OnboardingSettings
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.AndroidDocumentStore
import app.marmalade.stt.install.GrantHolds
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.ModelDownloads
import app.marmalade.stt.install.ModelFileTransfers
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SpeedCalibrator
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [OnboardingViewModel] with the real catalog, DataStore and installer over a temp `models/` dir. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OnboardingViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val store by lazy { stores.open(File(tmp.root, "s.preferences_pb")) }
    private val hardware = object : PhoneHardware {
        override fun totalMemBytes() = 8L shl 30
        override fun probeMs() = 300L
    }
    private val filesDir by lazy { tmp.newFolder("files") }

    /** The test's thread stands in for the main thread. */
    private val mainThread = Thread.currentThread()

    /** Engines whose install state was first read, so probed on disk, on the main thread. */
    private val probedOnMain = CopyOnWriteArrayList<String>()

    private val fetcher = FakeFetcher()

    /** Engines downloaded from [fetcher] as a few small files ([serveSmall]) instead of their catalog files. */
    private val small = java.util.concurrent.ConcurrentHashMap<String, SttEngineDescriptor>()

    private val installer by lazy {
        object : ModelInstaller(ModelFilesDir { filesDir }, fetcher, EngineRelease {}) {
            override fun descriptor(engineId: String): SttEngineDescriptor? {
                if (Thread.currentThread() === mainThread) probedOnMain += engineId
                return small[engineId] ?: super.descriptor(engineId)
            }
        }
    }

    /** [id] downloads as one small file per catalog file, served by [fetcher]. */
    private fun serveSmall(id: String) {
        val engine = SttEngineCatalog.byId(id)!!
        small[id] = engine.copy(
            files = engine.files.map { f ->
                val bytes = "${f.name} of $id".toByteArray()
                val url = "https://test/$id/${f.name}"
                fetcher.files[url] = bytes
                f.copy(url = url, sha256 = app.marmalade.stt.install.sha256(bytes), sizeBytes = bytes.size.toLong())
            },
        )
    }

    /** Main: its delays run on the test scheduler's clock, which only [pastTheAdvanceDelay] moves. */
    private val main = UnconfinedTestDispatcher()

    /** Past the model step's pause before it moves on (SETUP_AUTO_ADVANCE_MS), once what led to it has settled. */
    private suspend fun pastTheAdvanceDelay() {
        delay(300)
        main.scheduler.advanceTimeBy(SETUP_AUTO_ADVANCE_MS + 500)
        delay(300)
    }

    /** A guide on the model step with its engines offered: the picked engine's id. */
    private suspend fun onModelStep(vm: OnboardingViewModel): String {
        withTimeout(10_000) { vm.ready.first { it } }
        withTimeout(10_000) { vm.choices.first { it != null } }
        assertEquals(OnboardingStep.MODEL, vm.state.value.step)
        return vm.chosen.value!!
    }

    @Test
    fun aDownloadThatFinishesMovesTheGuideOnByItself() = runBlocking<Unit> {
        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.MODEL.name)))
        val id = onModelStep(vm)
        serveSmall(id)

        vm.download(id)

        withTimeout(10_000) { installer.state(id).first { it == InstallState.Installed } }
        // A moment showing it ready, then the next step.
        delay(300)
        assertEquals(OnboardingStep.MODEL, vm.state.value.step)
        withTimeout(10_000) {
            while (vm.state.value.step != OnboardingStep.KEYBOARD) {
                main.scheduler.advanceTimeBy(500)
                delay(100)
            }
        }
    }

    @Test
    fun aDownloadThatFailsStaysOnTheModelStep() = runBlocking<Unit> {
        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.MODEL.name)))
        val id = onModelStep(vm)
        serveSmall(id)
        fetcher.corrupt += small.getValue(id).files.first().url

        vm.download(id)

        withTimeout(10_000) { installer.state(id).first { it is InstallState.Failed } }
        pastTheAdvanceDelay()
        assertEquals(OnboardingStep.MODEL, vm.state.value.step)
    }

    @Test
    fun aCancelledDownloadStaysOnTheModelStep() = runBlocking<Unit> {
        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.MODEL.name)))
        val id = onModelStep(vm)
        serveSmall(id)
        val hold = fetcher.blockAfter(small.getValue(id).files.first().url, 4)
        try {
            vm.download(id)
            withTimeout(10_000) { installer.state(id).first { it is InstallState.Downloading } }
            vm.cancelDownload(id)
        } finally {
            // The held read doesn't see the cancel: let it go. Whatever the race leaves (paused, or
            // done before the cancel landed), a cancelled download never moves the guide on.
            hold.countDown()
        }
        withTimeout(10_000) { installer.state(id).first { it !is InstallState.Downloading } }
        pastTheAdvanceDelay()
        assertEquals(OnboardingStep.MODEL, vm.state.value.step)
    }

    @Test
    fun aDownloadThatFinishesAfterTheUserMovedOnLeavesTheirStepAlone() = runBlocking<Unit> {
        // Another engine installed, so Next works mid-download. Not the one setup will pick.
        val other = SttEngineCatalog.engines.last()
        install(other.id)
        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.MODEL.name)))
        val id = onModelStep(vm)
        check(id != other.id)
        withTimeout(10_000) { vm.state.first { it.anyEngineInstalled } }
        serveSmall(id)

        vm.download(id)
        vm.next()
        vm.next()
        withTimeout(10_000) { installer.state(id).first { it == InstallState.Installed } }
        pastTheAdvanceDelay()

        assertEquals(OnboardingStep.MIC_KEY, vm.state.value.step)
    }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    /** Cleared after each test. */
    private val viewModels = ViewModelStore()

    /** Each view model's scope, waited for before Main is reset. */
    private val viewModelJobs = mutableListOf<Job>()

    /**
     * Cancelling is cooperative: a view model coroutine busy on an IO thread (a
     * file probe, a DataStore write) ends only when that work returns, and then
     * resumes on Main to finish. Resetting Main meanwhile throws "Dispatchers.Main
     * is used concurrently with setting it" (#148), so wait for them first.
     */
    @After
    fun tearDown() {
        viewModels.clear()
        try {
            runBlocking { withTimeout(10_000) { viewModelJobs.joinAll() } }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** The last [viewModel]'s "Languages you speak": the languages screen's changes go through it. */
    private lateinit var userLanguages: UserLanguageStore

    /** The languages screen's untick or tick of [code] (LanguagesViewModel.set). */
    private suspend fun setOnLanguagesScreen(code: String, ticked: Boolean) =
        userLanguages.set(LanguageChoice(code, ticked = !ticked, sources = setOf(LanguageSource.PHONE)), ticked, keepLast = true)

    private fun viewModel(
        savedState: SavedStateHandle = SavedStateHandle(),
        languages: LanguageSignals = LanguageSignals(system = listOf(Locale.getDefault().toLanguageTag())),
        speechStore: DataStore<Preferences> = store,
    ): OnboardingViewModel {
        val speech = SpeechSettings(speechStore)
        val downloads = ModelDownloads(installer) {}
        val vm = OnboardingViewModel(
            ApplicationProvider.getApplicationContext(),
            installer,
            downloads,
            OnboardingSettings(store),
            SpeedCalibrator(hardware, speech, installer) { languages },
            speech,
            AppearanceSettings(store),
            savedState,
            AndroidDocumentStore(ApplicationProvider.getApplicationContext()).let { ModelFileTransfers(it, installer, downloads, GrantHolds(it, tmp.newFile())) },
            UserLanguageStore({ languages }, speech).also { userLanguages = it },
        )
        viewModels.put("onboarding", vm)
        viewModelJobs += vm.viewModelScope.coroutineContext.job
        return vm
    }

    /** [id]'s current files in `models/<id>/` as the installer leaves them: each at its size, named by the record. */
    private fun install(id: String) {
        val files = SttEngineCatalog.byId(id)!!.files
        val dir = File(filesDir, "models/$id").apply { mkdirs() }
        for (f in files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ".install.json").writeText(files.joinToString(",\n", "{\n", "\n}\n") { "  \"${it.name}\": \"${it.sha256}\"" })
    }

    @Test
    fun openingTheGuideProbesNoFilesOnTheMainThread() = runBlocking {
        val vm = viewModel()

        // F12 (#142): the first read of each engine's state stats its files and may finish a swap.
        withTimeout(10_000) { vm.ready.first { it } }
        withTimeout(10_000) { vm.choices.first { it != null } }

        assertEquals(emptyList<String>(), probedOnMain)
    }

    @Test
    fun aGuideRestoredPastTheModelStepStaysThereWhenAnEngineIsInstalled() = runBlocking {
        install(SttEngineCatalog.engines.first().id)

        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.KEYBOARD.name)))

        withTimeout(10_000) { vm.ready.first { it } }
        assertTrue(vm.state.value.anyEngineInstalled)
        assertEquals(OnboardingStep.KEYBOARD, vm.state.value.step)
    }

    @Test
    fun aGuideRestoredPastTheModelStepGoesBackToItWithNoEngine() = runBlocking {
        val vm = viewModel(SavedStateHandle(mapOf(KEY_STEP to OnboardingStep.KEYBOARD.name)))

        withTimeout(10_000) { vm.ready.first { it } }
        assertEquals(OnboardingStep.MODEL, vm.state.value.step)
    }

    @Test
    fun aResumedGuideStaysPastTheModelStepWhenAnEngineIsInstalled() = runBlocking {
        install(SttEngineCatalog.engines.first().id)
        OnboardingSettings(store).setStep(OnboardingStep.KEYBOARD.name)

        val vm = viewModel()

        withTimeout(10_000) { vm.ready.first { it } }
        assertEquals(OnboardingStep.KEYBOARD, vm.state.value.step)
    }

    /** Card R: the chips' ticked codes once loaded. */
    private suspend fun OnboardingViewModel.ticked(): List<String> =
        withTimeout(10_000) { setupLanguages.first { it != null } }!!

    @Test
    fun aPhoneWhoseOwnLanguageHasNoEngineStartsOnTheNextListedOne() = runBlocking {
        // #244: the phone's language list starts with a language no engine is for.
        val vm = viewModel(languages = LanguageSignals(system = listOf("xx", "de-DE", "en-US")))

        val choices = withTimeout(10_000) { vm.choices.first { it != null } }!!
        assertEquals("de", EngineLanguages.normalize(choices.language))
        assertEquals(listOf("de", "en"), vm.ticked())
        // Nothing is stored as the user's choice: Auto stands for the list.
        assertEquals(SpeechPrefs.AUTO, SpeechSettings(store).current().recognitionLanguage)
        assertEquals(listOf("de-DE", "en-US"), SpeechSettings(store).current().autoLanguages)
    }

    /** Max's card R: a Greek + English phone preselects both and gets an engine that does both well. */
    @Test
    fun aGreekAndEnglishPhoneHasBothTickedAndAnEngineForBoth() = runBlocking {
        val vm = viewModel(languages = LanguageSignals(system = listOf("el-GR", "en-US")))

        val choices = withTimeout(10_000) { vm.choices.first { it != null } }!!
        assertEquals(listOf("el", "en"), vm.ticked())
        assertEquals(listOf("el", "en"), choices.languages)
        assertTrue(choices.servesAll)
        for (code in listOf("el", "en")) assertTrue(code, EngineLanguages.supports(choices.recommended.engine, code))
        assertEquals(choices.recommended.engine.id, vm.chosen.value)
        assertEquals(SpeechPrefs.AUTO, SpeechSettings(store).current().recognitionLanguage)
    }

    @Test
    fun aLanguageUntickedOnTheLanguagesScreenOffersEnginesForTheRestAndSticksAcrossARestart() = runBlocking {
        val signals = LanguageSignals(system = listOf("en-US", "ja-JP"))
        val vm = viewModel(languages = signals)
        withTimeout(10_000) { vm.choices.first { it != null } }
        assertEquals(listOf("en", "ja"), vm.ticked())

        setOnLanguagesScreen("en", ticked = false)

        val choices = withTimeout(10_000) { vm.choices.first { it != null && EngineLanguages.normalize(it.language) == "ja" } }!!
        assertTrue(choices.all.all { EngineLanguages.supports(it, "ja") })
        assertEquals(choices.recommended.engine.id, withTimeout(10_000) { vm.chosen.first { it == choices.recommended.engine.id } })
        assertEquals(listOf("ja"), vm.ticked())
        // The user's choice, not a Recognition language: Auto stands for Japanese now.
        assertEquals(SpeechPrefs.AUTO, SpeechSettings(store).current().recognitionLanguage)
        assertEquals(listOf("ja-JP"), SpeechSettings(store).current().autoLanguages)
        // The last language can't be unticked.
        setOnLanguagesScreen("ja", ticked = false)
        assertEquals(listOf("ja"), vm.ticked())

        // The guide opened again (a new view model, as after process death; the store's file round trip is
        // UserLanguageStoreTest's): English stays off.
        viewModels.clear()
        val again = viewModel(languages = signals)
        assertEquals(listOf("ja"), again.ticked())
        val restored = withTimeout(10_000) { again.choices.first { it != null } }!!
        assertEquals("ja", EngineLanguages.normalize(restored.language))
    }

    /**
     * #244 review: Chinese on an English phone that also lists Taiwanese
     * Chinese is asked for by its tag, zh-TW, both in the stored recommendation
     * (SpeedCalibrator) and in the step's other engines (the setupChoices tag).
     * X-ASR, which writes Simplified characters only, is offered by neither.
     */
    @Test
    fun chineseNextToATaiwanesePhoneLanguageGetsNoSimplifiedOnlyEngine() = runBlocking {
        val vm = viewModel(languages = LanguageSignals(system = listOf("en-US", "zh-TW")))
        withTimeout(10_000) { vm.choices.first { it != null } }

        setOnLanguagesScreen("en", ticked = false)

        val choices = withTimeout(10_000) { vm.choices.first { it != null && EngineLanguages.normalize(it.language) == "zh" } }!!
        assertEquals(listOf("zh-TW"), SpeechSettings(store).current().autoLanguages)
        assertFalse(choices.all.map { it.id }.toString(), SttEngineCatalog.XASR_ZH_EN in choices.all.map { it.id })
        // The premise: asked for plain Chinese, X-ASR is the recommendation.
        assertEquals(SttEngineCatalog.XASR_ZH_EN, SpeechPrefs(recognitionLanguage = "zh").recommendation(8L shl 30, "en-US").engine.id)
    }

    /** Max's card H: a Hong Kong phone means Cantonese; Chinese is one tap away on the languages screen. */
    @Test
    fun aHongKongPhoneStartsOnCantoneseWithChineseOneTapAway() = runBlocking {
        val vm = viewModel(languages = LanguageSignals(system = listOf("zh-HK")))

        val choices = withTimeout(10_000) { vm.choices.first { it != null } }!!
        assertEquals("yue", EngineLanguages.normalize(choices.language))
        assertEquals(listOf("yue"), vm.ticked())

        setOnLanguagesScreen("zh", ticked = true)

        assertEquals(listOf("yue", "zh"), withTimeout(10_000) { vm.setupLanguages.first { it?.size == 2 } })
        // What Auto stands for follows (written after the list, so waited for).
        assertEquals(listOf("yue", "zh-HK"), withTimeout(10_000) { SpeechSettings(store).prefs.first { it.autoLanguages.size == 2 } }.autoLanguages)
    }

    /** #244 review round 3: an import that fails doesn't count as started, so it can't push aside a download started before it. */
    @Test
    fun aFailedImportDoesntCountAsStartedHere() = runBlocking {
        val savedState = SavedStateHandle()
        val vm = viewModel(savedState = savedState)
        withTimeout(10_000) { vm.choices.first { it != null } }
        val engine = SttEngineCatalog.PARAKEET_110M

        // A document no provider serves: the import runs, then fails.
        vm.fileActions(engine, null).onImportFiles(listOf(Uri.parse("content://app.marmalade.test.nothing/missing.onnx")))

        withTimeout(10_000) { vm.transferOutcomes.first { engine in it } }
        withTimeout(10_000) { vm.transfers.first { engine !in it } }
        withTimeout(10_000) { while (savedState.get<String>(KEY_STARTED) != null) delay(10) }
        assertNull(savedState.get<String>(KEY_STARTED))
    }

    @Test
    fun aReloadThatCantSaveKeepsTheEnginesShownAndSaysSo() = runBlocking {
        var failWrites = false
        // Reads work; once failing, every write fails, as on a full disk.
        val failing = object : DataStore<Preferences> {
            override val data = store.data
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                if (failWrites) throw IOException("disk full") else store.updateData(transform)
        }
        val vm = viewModel(languages = LanguageSignals(system = listOf("en-US", "ja-JP")), speechStore = failing)
        val shown = withTimeout(10_000) { vm.choices.first { it != null } }

        failWrites = true
        vm.retryEngines()

        withTimeout(10_000) { vm.message.first { it == R.string.setup_language_failed } }
        assertEquals(shown, withTimeout(10_000) { vm.choices.first { it != null } })
        assertEquals(listOf("en", "ja"), vm.ticked())
    }

    private companion object {
        /** OnboardingViewModel's saved-state key for the step. */
        const val KEY_STEP = "onboarding_step"

        /** Its key for the engine whose download or import the guide started last. */
        const val KEY_STARTED = "setup_started_engine"
    }
}
