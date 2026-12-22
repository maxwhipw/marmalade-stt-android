package app.marmalade.stt.ui.screen

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.LanguageSignals
import app.marmalade.stt.data.LanguageSource
import app.marmalade.stt.data.PhoneLanguages
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SpeedCalibrator
import java.io.File
import java.io.IOException
import java.text.Collator
import java.util.Locale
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The languages screen's state (#103, Max's layout C2) over a real DataStore:
 * ticking and unticking store the added and excluded languages, and a row
 * stays where it is until the screen is opened again (a new view model).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguagesViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    /** Full storage: every write throws. */
    private var failSaves = false

    private val dataStore by lazy {
        val file = stores.open(File(tmp.root, "s.preferences_pb"))
        object : DataStore<Preferences> by file {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                if (failSaves) throw IOException("No space left on device") else file.updateData(transform)
        }
    }
    private val settings by lazy { SpeechSettings(dataStore) }

    /** An English phone with Japanese second, and an English keyboard. */
    private val phone = PhoneLanguages { LanguageSignals(system = listOf("en-US", "ja-JP"), keyboards = listOf("en-US")) }
    private val store by lazy { UserLanguageStore(phone, settings) }
    private val calibrator by lazy {
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 8L shl 30
            override fun probeMs() = 300L
        }
        SpeedCalibrator(hardware, settings, ModelInstaller(ModelFilesDir { tmp.newFolder("files") }, FakeFetcher(), EngineRelease {}))
    }

    private val viewModels = ViewModelStore()
    private val viewModelJobs = mutableListOf<Job>()
    private var defaultLocale: Locale = Locale.getDefault()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Locale.setDefault(Locale.ENGLISH)
    }

    /** Cancelling is cooperative: wait for the view models' work before resetting Main (#148). */
    @After
    fun tearDown() {
        viewModels.clear()
        try {
            runBlocking { withTimeout(10_000) { viewModelJobs.joinAll() } }
        } finally {
            Dispatchers.resetMain()
            Locale.setDefault(defaultLocale)
        }
    }

    /** Opens the screen: a new view model, the phone read. */
    private suspend fun open(uiLocale: Locale = Locale.ENGLISH): LanguagesViewModel {
        val vm = LanguagesViewModel(store, calibrator, uiLocale)
        viewModels.put("languages${viewModelJobs.size}", vm)
        viewModelJobs += vm.viewModelScope.coroutineContext.job
        store.refresh()
        withTimeout(10_000) { vm.rows.first { it != null } }
        return vm
    }

    private fun LanguagesViewModel.codes() = rows.value!!.map { it.code }
    private fun LanguagesViewModel.row(code: String) = rows.value!!.single { it.code == code }

    /** Waits until the rows say [code] is [ticked]: the DataStore write lands on IO. */
    private suspend fun LanguagesViewModel.awaitTicked(code: String, ticked: Boolean) =
        withTimeout(10_000) { rows.first { list -> list?.single { it.code == code }?.ticked == ticked } }

    @Test
    fun `the user's languages first, ticked, then every other language unticked`() = runBlocking {
        val vm = open()
        assertEquals(listOf("en", "ja"), vm.codes().take(2))
        assertTrue(vm.row("en").ticked && vm.row("ja").ticked)
        assertEquals(LanguagesViewModel.pickable().size, vm.codes().size)
        assertTrue(vm.rows.value!!.drop(2).none { it.ticked })
    }

    @Test
    fun `ticking adds, unticking removes - an added language from the added set, a phone one into the excluded set`() = runBlocking {
        val vm = open()
        vm.set(vm.row("de"), true)
        vm.awaitTicked("de", true)
        assertEquals(listOf("de"), settings.current().addedLanguages)

        vm.set(vm.row("de"), false)
        vm.awaitTicked("de", false)
        assertEquals(emptyList<String>(), settings.current().addedLanguages)
        assertEquals(emptySet<String>(), settings.current().excludedLanguages)

        vm.set(vm.row("ja"), false)
        vm.awaitTicked("ja", false)
        assertEquals(setOf("ja"), settings.current().excludedLanguages)
        // Ticked again, it is back, as an added language.
        vm.set(vm.row("ja"), true)
        vm.awaitTicked("ja", true)
        assertEquals(emptySet<String>(), settings.current().excludedLanguages)
    }

    @Test
    fun `a ticked or unticked row stays where it is until the screen is opened again`() = runBlocking {
        val vm = open()
        val order = vm.codes()
        vm.set(vm.row("de"), true)
        vm.awaitTicked("de", true)
        vm.set(vm.row("ja"), false)
        vm.awaitTicked("ja", false)
        assertEquals(order, vm.codes())

        // Opened again: German joins the user's languages; Japanese stays among them, unticked.
        val again = open()
        assertEquals(listOf("en", "ja", "de"), again.codes().take(3))
        assertFalse(again.row("ja").ticked)
        assertTrue(again.row("de").ticked)
    }

    /** #301: a Greek phone gets the English UI, so the names below the user's own are English, in English order. */
    @Test
    fun `the other languages are in the UI's alphabetical order, not the phone's`() = runBlocking {
        Locale.setDefault(Locale.forLanguageTag("el-GR"))
        val names = open(uiLocale = Locale.ENGLISH).codes().drop(2).map { languageName(it, Locale.ENGLISH) }
        assertEquals(names.sortedWith(Collator.getInstance(Locale.ENGLISH)), names)
    }

    /** #301: the box stays unticked, so the screen says why. */
    @Test
    fun `a save that fails is told to the screen, once`() = runBlocking {
        val vm = open()
        assertFalse(vm.saveFailed.value)
        failSaves = true
        vm.set(vm.row("de"), true)
        withTimeout(10_000) { vm.saveFailed.first { it } }
        assertFalse(vm.row("de").ticked)
        vm.saveFailedShown()
        assertFalse(vm.saveFailed.value)
    }

    /** #244 round 7: the last-language rule lives on this screen now that setup's line is text. */
    @Test
    fun `the last ticked language, and the last an engine is for, can't be unticked`() {
        fun row(code: String, ticked: Boolean) = LanguageChoice(code, ticked, setOf(LanguageSource.PHONE))
        val rows = listOf(row("en", true), row("xh", true), row("ja", false))
        // English is the only ticked one an engine is for; isiXhosa has no engine, so it doesn't count.
        assertFalse(LanguagesViewModel.canToggle(rows, rows[0]))
        assertTrue(LanguagesViewModel.canToggle(rows, rows[1]))
        assertTrue(LanguagesViewModel.canToggle(rows, rows[2]))
        val two = listOf(row("en", true), row("ja", true))
        assertTrue(LanguagesViewModel.canToggle(two, two[0]))
        // A phone in a language no engine is for (isiXhosa alone): that one stays too, or the list is empty.
        val xhosa = listOf(row("xh", true), row("en", false))
        assertFalse(LanguagesViewModel.canToggle(xhosa, xhosa[0]))
    }
}
