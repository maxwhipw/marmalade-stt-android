package app.marmalade.stt.ui.screen

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.CorruptProblem
import app.marmalade.stt.install.InstallFailure
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.screen.EngineBadge.DEVELOPER
import app.marmalade.stt.ui.screen.EngineBadge.RECOMMENDED
import app.marmalade.stt.ui.screen.EngineBadge.STREAMING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineBadgesTest {

    private val default = SttEngineCatalog.default
    /** A developer engine. */
    private val granite = SttEngineCatalog.byId("granite-speech-5-470m")!!
    private val turbo = SttEngineCatalog.byId("whisper-turbo")!!
    private val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!

    @Test
    fun `badges follow the descriptor and the recommended engine`() {
        assertEquals(emptyList<EngineBadge>(), engineBadges(default, recommendedId = null, showDeveloper = false))
        assertEquals(listOf(RECOMMENDED), engineBadges(default, recommendedId = default.id, showDeveloper = false))
        assertEquals(emptyList<EngineBadge>(), engineBadges(default, recommendedId = turbo.id, showDeveloper = false))
        assertEquals(emptyList<EngineBadge>(), engineBadges(turbo, recommendedId = null, showDeveloper = false))
        assertEquals(listOf(DEVELOPER), engineBadges(granite, recommendedId = default.id, showDeveloper = false))
        assertEquals(listOf(DEVELOPER), engineBadges(granite, recommendedId = null, showDeveloper = true))
        assertEquals(listOf(STREAMING), engineBadges(nemotron, recommendedId = null, showDeveloper = false))
        // A developer engine recommended for the phone (as Qwen3 was before #37).
        assertEquals(listOf(RECOMMENDED, DEVELOPER), engineBadges(granite, recommendedId = granite.id, showDeveloper = false))
    }

    @Test
    fun `the active engine is in use whatever its install state`() {
        val prefs = SpeechPrefs(selectedEngineId = turbo.id, developerEngines = true)
        assertEquals(EngineUse.IN_USE, engineUse(turbo, InstallState.Installed, prefs))
        assertEquals(EngineUse.IN_USE, engineUse(turbo, InstallState.Corrupt(CorruptProblem.MISSING, "x"), prefs))
        assertEquals(EngineUse.IN_USE, engineUse(default, InstallState.NotInstalled, SpeechPrefs()))
    }

    @Test
    fun `an installed visible engine can be picked, anything else can't`() {
        val shown = SpeechPrefs(developerEngines = true)
        assertEquals(EngineUse.AVAILABLE, engineUse(granite, InstallState.Installed, shown))
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.NotInstalled, shown))
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.Paused(1L, 10L), shown))
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.Downloading(1L, 10L, "x"), shown))
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.Failed("net", InstallFailure.NETWORK), shown))
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.Corrupt(CorruptProblem.MISSING, "x"), shown))
        // Hidden developer engine: picking it would be ignored, so it isn't offered.
        assertEquals(EngineUse.UNAVAILABLE, engineUse(granite, InstallState.Installed, SpeechPrefs()))
        // Back to the default from a developer engine.
        val onGranite = SpeechPrefs(selectedEngineId = granite.id, developerEngines = true)
        assertEquals(EngineUse.AVAILABLE, engineUse(default, InstallState.Installed, onGranite))
        // A user engine runs when picked, so it can be.
        assertEquals(EngineUse.AVAILABLE, engineUse(nemotron, InstallState.Installed, SpeechPrefs()))
    }

    /** The choice after removing [removed] with [installed] left on the phone. */
    private fun after(removed: String, prefs: SpeechPrefs, vararg installed: String, languages: List<String> = listOf("en-US")) =
        selectionAfterRemoving(removed, prefs, languages) { it in installed }

    @Test
    fun `with nothing else installed, removing the picked engine selects the recommended one or the default`() {
        val onGranite = SpeechPrefs(selectedEngineId = granite.id, developerEngines = true)
        assertEquals(default.id, after(granite.id, onGranite))
        // Hidden but still selected: reset too, so showing developer engines
        // again doesn't bring back an engine with no files.
        assertEquals(default.id, after(granite.id, onGranite.copy(developerEngines = false)))
        // The default itself leaves the choice alone, and so does an engine that only ran because nothing was picked.
        assertNull(after(default.id, SpeechPrefs(selectedEngineId = default.id)))
        assertNull(after(default.id, SpeechPrefs()))
        // With a recommendation, the choice falls back to it...
        assertEquals(nemotron.id, after(granite.id, onGranite.copy(recommendedEngineId = nemotron.id)))
        // ...unless the recommended engine is the one removed.
        assertEquals(default.id, after(nemotron.id, SpeechPrefs(selectedEngineId = nemotron.id, recommendedEngineId = nemotron.id)))
    }

    @Test
    fun `removing an engine that isn't in use leaves the choice alone`() {
        val onGranite = SpeechPrefs(selectedEngineId = granite.id, developerEngines = true)
        assertNull(after(turbo.id, onGranite, granite.id, default.id))
        assertNull(after(granite.id, SpeechPrefs(), default.id))
    }

    /** #293: an installed engine runs next, never one that isn't there. */
    @Test
    fun `removing the engine in use goes on with an installed one`() {
        val nano = SttEngineCatalog.COHERE_2_NANO
        val p110m = SttEngineCatalog.PARAKEET_110M
        val canary = SttEngineCatalog.CANARY_180M
        val onCanary = SpeechPrefs(selectedEngineId = canary, recommendedEngineId = nano)
        // The recommended engine first, if it is there.
        assertEquals(nano, after(canary, onCanary, nano, default.id))
        // Else the best installed one for the language.
        assertEquals(default.id, after(canary, onCanary, p110m, default.id))
        assertEquals(p110m, after(canary, onCanary, p110m))
        // Nothing was picked: the recommended engine ran, and is the one removed.
        assertEquals(p110m, after(nano, SpeechPrefs(recommendedEngineId = nano), p110m))
        // No recommendation yet: the default ran.
        assertEquals(p110m, after(default.id, SpeechPrefs(), p110m))
    }

    @Test
    fun `the engine that goes on is for the user's languages`() {
        val nano = SttEngineCatalog.COHERE_2_NANO
        val p110m = SttEngineCatalog.PARAKEET_110M
        val onNano = SpeechPrefs(selectedEngineId = nano, recommendedEngineId = nano)
        assertEquals(nemotron.id, after(nano, onNano, default.id, nemotron.id, languages = listOf("hi-IN")))
        // Parakeet 110M hears English only: with German too, Whisper turbo, which hears both.
        assertEquals(p110m, after(nano, onNano, p110m, turbo.id, languages = listOf("en-US")))
        assertEquals(turbo.id, after(nano, onNano, p110m, turbo.id, languages = listOf("en-US", "de-DE")))
        // Nothing for the main language: the next one's.
        assertEquals(p110m, after(nano, onNano, p110m, languages = listOf("ja-JP", "en-US")))
        // Traditional characters: not X-ASR while another Chinese engine is there.
        val xasr = SttEngineCatalog.XASR_ZH_EN
        assertEquals(SttEngineCatalog.QWEN3, after(nano, onNano, xasr, SttEngineCatalog.QWEN3, languages = listOf("zh-TW")))
        // For none of them: still better than no engine.
        assertEquals(p110m, after(nano, onNano, p110m, languages = listOf("ja-JP")))
    }

    @Test
    fun `a developer engine that may not run doesn't go on`() {
        val onTurbo = SpeechPrefs(selectedEngineId = turbo.id)
        assertEquals(default.id, after(turbo.id, onTurbo, granite.id))
        assertEquals(granite.id, after(turbo.id, onTurbo.copy(developerEngines = true), granite.id))
    }
}
