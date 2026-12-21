package app.marmalade.stt.ui.screen

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.notices.NoticeChecker
import app.marmalade.stt.notices.NoticeFetcher
import app.marmalade.stt.notices.NoticeSettings
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [NoticesViewModel] (#190): when the check runs (the Dictate tab starting,
 * the user turning notices on; never just opening Settings), what the card
 * shows, and a stored file that no longer parses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoticesViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val settings by lazy {
        NoticeSettings(stores.open(File(tmp.root, "n.preferences_pb")))
    }
    private val requests = AtomicInteger()
    private val good = """{"format": 1, "notices": [{"id": "a", "title": {"en": "T"}, "body": {"en": "B"}}]}"""

    private val checker by lazy {
        NoticeChecker(
            settings = settings,
            fetcher = NoticeFetcher({
                requests.incrementAndGet()
                object : HttpURLConnection(URL(it)) {
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                    override fun getResponseCode() = 200
                    override fun getInputStream(): InputStream = ByteArrayInputStream(good.toByteArray())
                }
            }),
            clock = System::currentTimeMillis,
            io = Dispatchers.IO,
            featureOn = true,
        )
    }

    private val viewModels = ViewModelStore()
    private val viewModelJobs = mutableListOf<Job>()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    /** Wait for the view models' work (DataStore writes on IO) before Main is reset (#148). */
    @After
    fun tearDown() {
        viewModels.clear()
        try {
            runBlocking { withTimeout(10_000) { viewModelJobs.joinAll() } }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun viewModel(key: String = "vm"): NoticesViewModel {
        val vm = NoticesViewModel(settings, checker, ModelFilesDir { tmp.root })
        viewModels.put(key, vm)
        viewModelJobs += vm.viewModelScope.coroutineContext.job
        return vm
    }

    private suspend fun NoticesViewModel.await(predicate: (NoticesUiState) -> Boolean): NoticesUiState =
        withTimeout(10_000) { state.first { it != null && predicate(it) }!! }

    @Test
    fun aScreenThatOpensChecksOnlyWhenItStarts() = runBlocking {
        settings.setEnabled(true)
        val vm = viewModel()
        vm.await { it.enabled }
        // Created (Settings, or Dictate before ON_START): no request.
        assertEquals(0, requests.get())
        vm.onVisible().join()
        assertEquals(1, requests.get())
        assertEquals("a", vm.await { it.notice != null }.notice!!.id)
        // Started again the same day: the day's attempt is spent.
        vm.onVisible().join()
        assertEquals(1, requests.get())
    }

    @Test
    fun settingsChecksOnlyWhenTheUserTurnsNoticesOn() = runBlocking {
        settings.setEnabled(true)
        val settingsRow = viewModel("settings")
        settingsRow.await { it.enabled }
        assertEquals(0, requests.get())
        settingsRow.setEnabled(false).join()
        assertEquals(0, requests.get())
        settingsRow.setEnabled(true).join()
        assertEquals(1, requests.get())
    }

    @Test
    fun theOptInCardShowsUntilTheUserAnswers() = runBlocking {
        val vm = viewModel()
        val fresh = vm.await { true }
        assertTrue(fresh.showOptIn)
        assertFalse(fresh.enabled)
        vm.onVisible().join()
        assertEquals("off by default: no request", 0, requests.get())
        vm.setEnabled(false).join()
        val no = vm.await { !it.showOptIn }
        assertFalse(no.enabled)
        assertEquals(0, requests.get())
        vm.setEnabled(true).join()
        val yes = vm.await { it.enabled }
        assertFalse(yes.showOptIn)
        assertEquals(1, requests.get())
    }

    @Test
    fun offHidesTheNoticeAndOnShowsItAgainWithoutARequest() = runBlocking {
        val vm = viewModel()
        vm.setEnabled(true).join()
        vm.await { it.notice != null }
        assertEquals(1, requests.get())
        vm.setEnabled(false).join()
        assertNull(vm.await { !it.enabled }.notice)
        // Off only hides: the file stays, so on shows it at once, and the day's attempt is spent.
        assertEquals(good, settings.current().file)
        vm.setEnabled(true).join()
        assertEquals("a", vm.await { it.enabled && it.notice != null }.notice!!.id)
        assertEquals(1, requests.get())
    }

    @Test
    fun dismissedHidesTheNotice() = runBlocking {
        val vm = viewModel()
        vm.setEnabled(true).join()
        vm.await { it.notice != null }
        vm.dismiss("a").join()
        vm.await { it.notice == null }
        assertEquals(setOf("a"), settings.current().dismissed)
    }

    @Test
    fun aStoredFileThatNoLongerParsesIsDroppedNotCrashedOn() = runBlocking {
        settings.setEnabled(true)
        settings.setLastCheck(System.currentTimeMillis())
        // Under 64 KB and 30,000 deep: it would overflow the JSON parser's stack.
        settings.setFile("""{"format": 1, "notices": [""" + "[".repeat(30_000) + "]".repeat(30_000) + "]}")
        val vm = viewModel()
        assertNull(vm.await { it.enabled }.notice)
        withTimeout(10_000) { settings.prefs.first { it.file == null } }
        assertEquals(0, requests.get())
    }
}
