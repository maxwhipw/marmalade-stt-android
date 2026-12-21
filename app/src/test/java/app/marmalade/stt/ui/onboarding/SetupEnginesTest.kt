package app.marmalade.stt.ui.onboarding

import app.marmalade.stt.R
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.install.EngineRecommender.Recommendation
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineCatalog
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetupEnginesTest {

    private val parakeet = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
    private val small = checkNotNull(SttEngineCatalog.byId("parakeet-tdt-110m-en"))

    private fun rec(reason: Reason, language: String = "en", covered: Boolean = true) =
        Recommendation(parakeet, reason, language, covered)

    // --- The line of why ---------------------------------------------------------

    @Test
    fun `best fit names the phone's language`() {
        assertEquals(
            StringWithArgs(R.string.onboarding_recommend_best_fit, listOf("English")),
            recommendationText(rec(Reason.BEST_FIT), Locale.ENGLISH),
        )
    }

    @Test
    fun `a lighter engine says it suits the phone, without a language`() {
        assertEquals(
            StringWithArgs(R.string.onboarding_recommend_lighter),
            recommendationText(rec(Reason.LIGHTER_FOR_PHONE, "de"), Locale.ENGLISH),
        )
    }

    @Test
    fun `may be slow and low memory name the language`() {
        assertEquals(
            StringWithArgs(R.string.onboarding_recommend_may_be_slow, listOf("Japanese")),
            recommendationText(rec(Reason.MAY_BE_SLOW, "ja"), Locale.ENGLISH),
        )
        assertEquals(
            StringWithArgs(R.string.onboarding_recommend_low_memory, listOf("Thai")),
            recommendationText(rec(Reason.LOW_MEMORY, "th"), Locale.ENGLISH),
        )
    }

    @Test
    fun `an uncovered language says so and that the engine is for English, whatever the reason`() {
        for (reason in Reason.entries) {
            assertEquals(
                StringWithArgs(R.string.onboarding_recommend_uncovered, listOf("Zulu", "English")),
                recommendationText(rec(reason, "zu", covered = false), Locale.ENGLISH),
            )
        }
    }

    @Test
    fun `language names are in the user's own language, as written mid-sentence`() {
        assertEquals(listOf("Französisch"), recommendationText(rec(Reason.BEST_FIT, "fr"), Locale.GERMAN).args)
        // #51: French writes language names in lower case inside a sentence.
        assertEquals(listOf("français"), recommendationText(rec(Reason.BEST_FIT, "fr"), Locale.FRENCH).args)
    }

    /** #244, Max's card R: the line for several languages names them all, or says the engine is for the main one. */
    @Test
    fun `with several languages the line says the engine is good at each, or which one it is for`() {
        fun several(reason: Reason, servesAll: Boolean = true) =
            SetupChoices(rec(reason, "el-GR"), lighter = null, others = emptyList(), languages = listOf("el", "en"), servesAll = servesAll)
        assertEquals(
            StringWithArgs(R.string.setup_recommend_all, listOf("Greek, English")),
            setupRecommendationText(several(Reason.BEST_FIT), Locale.ENGLISH, ", "),
        )
        assertEquals(
            StringWithArgs(R.string.onboarding_recommend_low_memory, listOf("Greek, English")),
            setupRecommendationText(several(Reason.LOW_MEMORY), Locale.ENGLISH, ", "),
        )
        assertEquals(
            StringWithArgs(R.string.setup_recommend_not_all, listOf("Greek")),
            setupRecommendationText(several(Reason.BEST_FIT, servesAll = false), Locale.ENGLISH, ", "),
        )
        // One language: the line as before.
        val one = SetupChoices(rec(Reason.BEST_FIT, "de"), lighter = null, others = emptyList())
        assertEquals(recommendationText(one.recommended, Locale.ENGLISH), setupRecommendationText(one, Locale.ENGLISH, ", "))
    }

    // --- Selecting on install ------------------------------------------------------

    @Test
    fun `finished installing fires on the change to Installed, not for an engine installed already`() = runTest {
        val downloading = InstallState.Downloading(1L, 10L, "model.onnx")
        assertEquals(
            1,
            finishedInstalling(flowOf(InstallState.NotInstalled, downloading, downloading, InstallState.Installed)).toList().size,
        )
        assertEquals(0, finishedInstalling(flowOf(InstallState.Installed)).toList().size)
        assertEquals(0, finishedInstalling(flowOf(InstallState.Installed, InstallState.NotInstalled)).toList().size)
        assertEquals(0, finishedInstalling(flowOf(InstallState.NotInstalled, downloading)).toList().size)
    }

    private class FakeInstaller {
        val flows = mutableMapOf<String, MutableStateFlow<InstallState>>()
        fun state(id: String): StateFlow<InstallState> = flows.getOrPut(id) { MutableStateFlow(InstallState.NotInstalled) }
        fun set(id: String, state: InstallState) {
            (state(id) as MutableStateFlow).value = state
        }
    }

    private val canary = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.CANARY_180M))

    /** Ultra recommended, 110M the lighter option, Canary under Other engines. */
    private fun ultraChoices() = SetupChoices(rec(Reason.BEST_FIT), lighter = small, others = listOf(canary))

    private fun TestScope.engines(
        installer: FakeInstaller,
        selected: MutableList<String> = mutableListOf(),
        activeInstalled: () -> Boolean = { true },
        initialPick: String? = null,
        picks: MutableList<String> = mutableListOf(),
        failures: MutableList<IOException> = mutableListOf(),
        initialStarted: String? = null,
        finished: MutableList<String> = mutableListOf(),
        load: suspend () -> SetupChoices = { ultraChoices() },
    ) = SetupEngines(
        scope = backgroundScope,
        load = load,
        installState = installer::state,
        select = { selected += it },
        activeInstalled = { activeInstalled() },
        initialPick = initialPick,
        onPick = { picks += it },
        onLoadFailed = { failures += it },
        initialStarted = initialStarted,
        onStartedInstalled = { finished += it },
    )

    /** The engine that would run is the last one selected: installed once it is. */
    private fun FakeInstaller.lastSelectedInstalled(selected: List<String>): () -> Boolean =
        { selected.lastOrNull()?.let { state(it).value == InstallState.Installed } ?: false }

    private val downloading = InstallState.Downloading(1L, 10L, "model.onnx")

    @Test
    fun `checking, then the recommended engine picked, and it is selected once installed`() = runTest {
        val installer = FakeInstaller()
        val answer = CompletableDeferred<SetupChoices>()
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected) { answer.await() }

        assertNull(engines.choices.value)
        assertNull(engines.chosen.value)
        assertEquals(InstallState.NotInstalled, engines.state.value)

        answer.complete(ultraChoices())
        testScheduler.runCurrent()
        assertEquals(ultraChoices(), engines.choices.value)
        assertEquals(parakeet.id, engines.chosen.value)

        engines.started(parakeet.id)
        installer.set(parakeet.id, downloading)
        testScheduler.runCurrent()
        assertEquals(downloading, engines.state.value)
        assertTrue(engines.downloading.value)
        assertEquals(emptyList<String>(), selected)

        installer.set(parakeet.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(InstallState.Installed, engines.state.value)
        assertFalse(engines.downloading.value)
        assertEquals(listOf(parakeet.id), selected)
    }

    /** The model step moves on when the engine started there is installed (#244 round 7), never after a cancel. */
    @Test
    fun `the engine started here finishing is reported, a cancelled one or another engine isn't`() = runTest {
        val installer = FakeInstaller()
        val finished = mutableListOf<String>()
        val engines = engines(installer, finished = finished)
        testScheduler.runCurrent()

        engines.started(parakeet.id)
        installer.set(parakeet.id, downloading)
        engines.abandoned(parakeet.id)
        installer.set(parakeet.id, InstallState.Installed)
        // Canary finishing without having been started here (the Engines tab's download) isn't either.
        installer.set(canary.id, downloading)
        installer.set(canary.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(emptyList<String>(), finished)

        engines.started(small.id)
        installer.set(small.id, downloading)
        testScheduler.runCurrent()
        installer.set(small.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(listOf(small.id), finished)
    }

    /** Ultra started, then after a language change 110M picked and started: 110M is the one in use, whichever ends first. */
    private fun TestScope.bigThenSmall(smallFinishesFirst: Boolean): List<String> {
        val installer = FakeInstaller()
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected, activeInstalled = installer.lastSelectedInstalled(selected))
        testScheduler.runCurrent()
        engines.started(parakeet.id)
        installer.set(parakeet.id, downloading)
        engines.reload()
        testScheduler.runCurrent()
        engines.choose(small.id)
        engines.started(small.id)
        installer.set(small.id, downloading)
        testScheduler.runCurrent()
        val order = if (smallFinishesFirst) listOf(small.id, parakeet.id) else listOf(parakeet.id, small.id)
        for (id in order) {
            installer.set(id, InstallState.Installed)
            testScheduler.runCurrent()
        }
        return selected
    }

    @Test
    fun `the big download ending first is used until the picked small one ends`() = runTest {
        assertEquals(listOf(parakeet.id, small.id), bigThenSmall(smallFinishesFirst = false))
    }

    @Test
    fun `a big download ending after the picked small one doesn't take over`() = runTest {
        assertEquals(listOf(small.id), bigThenSmall(smallFinishesFirst = true))
    }

    @Test
    fun `a download started here is selected when it ends, though another card was tapped to look`() = runTest {
        val installer = FakeInstaller()
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected)
        testScheduler.runCurrent()
        engines.started(parakeet.id)
        installer.set(parakeet.id, downloading)
        engines.choose(small.id)
        testScheduler.runCurrent()
        installer.set(parakeet.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(listOf(parakeet.id), selected)
    }

    @Test
    fun `an import that gave up doesn't take the place of the download started before it`() = runTest {
        val installer = FakeInstaller()
        val selected = mutableListOf<String>()
        val saved = mutableListOf<String?>()
        val engines = SetupEngines(
            scope = backgroundScope,
            load = { ultraChoices() },
            installState = installer::state,
            select = { selected += it },
            onStarted = { saved += it },
        )
        testScheduler.runCurrent()
        engines.started(parakeet.id)
        installer.set(parakeet.id, downloading)
        engines.choose(small.id)
        engines.started(small.id)
        // Its import failed or was cancelled.
        engines.abandoned(small.id)
        testScheduler.runCurrent()
        installer.set(parakeet.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(listOf(parakeet.id), selected)
        assertEquals(listOf(parakeet.id, small.id, parakeet.id), saved)
    }

    @Test
    fun `the download started here is still the one selected after the process was killed`() = runTest {
        val installer = FakeInstaller()
        installer.set(parakeet.id, downloading)
        val selected = mutableListOf<String>()
        engines(installer, selected, initialStarted = parakeet.id)
        testScheduler.runCurrent()
        installer.set(parakeet.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(listOf(parakeet.id), selected)
    }

    @Test
    fun `a first load that fails says so and can be tried again`() = runTest {
        val failures = mutableListOf<IOException>()
        var fail = true
        val engines = engines(FakeInstaller(), failures = failures) { if (fail) throw IOException("disk full") else ultraChoices() }
        testScheduler.runCurrent()
        assertNull(engines.choices.value)
        assertTrue(engines.loadFailed.value)
        // The step says so itself (Try again): no snackbar on top.
        assertEquals(0, failures.size)
        fail = false
        engines.reload()
        assertFalse(engines.loadFailed.value)
        testScheduler.runCurrent()
        assertEquals(ultraChoices(), engines.choices.value)
        assertFalse(engines.loadFailed.value)
    }

    @Test
    fun `a download started on the Engines tab isn't selected by a guide opened meanwhile`() = runTest {
        val installer = FakeInstaller()
        installer.set(small.id, downloading)
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected)
        testScheduler.runCurrent()
        assertEquals(small.id, engines.chosen.value)
        installer.set(small.id, InstallState.Installed)
        testScheduler.runCurrent()
        // An installed engine runs already: the user picks it on the Engines tab if they want it.
        assertEquals(emptyList<String>(), selected)
    }

    @Test
    fun `with nothing installed to run, any offered engine that finishes is selected`() = runTest {
        val installer = FakeInstaller()
        val selected = mutableListOf<String>()
        engines(installer, selected, activeInstalled = installer.lastSelectedInstalled(selected))
        testScheduler.runCurrent()
        installer.set(canary.id, InstallState.Installed)
        testScheduler.runCurrent()
        assertEquals(listOf(canary.id), selected)
    }

    @Test
    fun `an engine not offered can't be picked`() = runTest {
        val engines = engines(FakeInstaller())
        testScheduler.runCurrent()
        engines.choose(SttEngineCatalog.WHISPER_TURBO)
        assertEquals(parakeet.id, engines.chosen.value)
    }

    @Test
    fun `a guide opened again picks the engine on its way, else one installed, else the recommended one`() = runTest {
        val installer = FakeInstaller()
        installer.set(small.id, InstallState.Installed)
        installer.set(canary.id, InstallState.Paused(5L, 10L))
        val engines = engines(installer)
        testScheduler.runCurrent()
        assertEquals(canary.id, engines.chosen.value)

        installer.set(canary.id, InstallState.NotInstalled)
        engines.reload()
        testScheduler.runCurrent()
        assertEquals(small.id, engines.chosen.value)
    }

    @Test
    fun `an offered engine installed already isn't selected over the user's choice`() = runTest {
        val installer = FakeInstaller()
        installer.set(parakeet.id, InstallState.Installed)
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected)
        testScheduler.runCurrent()
        assertEquals(InstallState.Installed, engines.state.value)
        assertEquals(emptyList<String>(), selected)
    }

    @Test
    fun `a guide opened again after its download finished selects it when nothing installed runs`() = runTest {
        val installer = FakeInstaller()
        installer.set(small.id, InstallState.Installed)
        val selected = mutableListOf<String>()
        val engines = engines(installer, selected, activeInstalled = { false })
        testScheduler.runCurrent()
        assertEquals(small.id, engines.chosen.value)
        assertEquals(listOf(small.id), selected)
    }

    @Test
    fun `the user's pick stays across a reload while it is still offered, and is kept for a new activity`() = runTest {
        val installer = FakeInstaller()
        val picks = mutableListOf<String>()
        val engines = engines(installer, picks = picks)
        testScheduler.runCurrent()
        engines.choose(small.id)
        assertEquals(listOf(small.id), picks)
        // A language added on the languages screen: same main language, same engines.
        engines.reload()
        testScheduler.runCurrent()
        assertEquals(small.id, engines.chosen.value)

        val again = engines(installer, initialPick = small.id)
        testScheduler.runCurrent()
        assertEquals(small.id, again.chosen.value)
    }

    @Test
    fun `a reload that can't save keeps the engines shown and says so`() = runTest {
        val installer = FakeInstaller()
        val failures = mutableListOf<IOException>()
        var fail = false
        val engines = engines(installer, failures = failures) { if (fail) throw IOException("disk full") else ultraChoices() }
        testScheduler.runCurrent()
        fail = true
        engines.reload()
        testScheduler.runCurrent()
        assertEquals(ultraChoices(), engines.choices.value)
        assertEquals(1, failures.size)
        // Engines are shown: no Try again.
        assertFalse(engines.loadFailed.value)
    }

    @Test
    fun `reload runs its step, shows checking, then the new engines with the recommended one picked`() = runTest {
        val installer = FakeInstaller()
        var language = "en"
        val german = SetupChoices(rec(Reason.BEST_FIT, "de"), lighter = null, others = listOf(canary))
        val gate = CompletableDeferred<Unit>()
        val engines = engines(installer) { if (language == "en") ultraChoices() else german }
        testScheduler.runCurrent()
        engines.choose(small.id)

        engines.reload {
            gate.await()
            language = "de"
        }
        testScheduler.runCurrent()
        assertNull(engines.choices.value)
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(german, engines.choices.value)
        assertEquals(parakeet.id, engines.chosen.value)
    }
}
