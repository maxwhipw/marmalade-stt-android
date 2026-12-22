package app.marmalade.stt.ui.screen

import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.CorruptProblem
import app.marmalade.stt.install.InstallFailure
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.screen.EngineAction.CANCEL
import app.marmalade.stt.ui.screen.EngineAction.DOWNLOAD
import app.marmalade.stt.ui.screen.EngineAction.DOWNLOAD_AGAIN
import app.marmalade.stt.ui.screen.EngineAction.REMOVE
import app.marmalade.stt.ui.screen.EngineAction.REMOVE_DOWNLOAD
import app.marmalade.stt.ui.screen.EngineAction.RESUME
import app.marmalade.stt.ui.screen.EngineAction.RETRY
import app.marmalade.stt.ui.screen.EngineAction.UPDATE
import app.marmalade.stt.ui.screen.EngineSelection.NONE
import app.marmalade.stt.ui.screen.EngineSelection.SELECTABLE
import app.marmalade.stt.ui.screen.EngineSelection.SELECTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineCardStateTest {

    private val default = SttEngineCatalog.default
    private val canary = SttEngineCatalog.byId("canary-180m-flash")!!
    private val c1b = SttEngineCatalog.byId(SttEngineCatalog.CANARY_1B_V2)!! // 1.92 since #117 (3.97 before): within a Pixel 8a's 4.46 (#112)
    private val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!
    private val turbo = SttEngineCatalog.byId("whisper-turbo")!!
    private val installed = InstallState.Installed

    @Test
    fun `an engine that isn't installed shows its install actions, no radio`() {
        val prefs = SpeechPrefs()
        assertEquals(EngineCardUi(NONE, listOf(DOWNLOAD)), engineCardUi(canary, InstallState.NotInstalled, prefs))
        assertEquals(EngineCardUi(NONE, listOf(CANCEL)), engineCardUi(canary, InstallState.Downloading(1L, 10L, "x"), prefs))
        assertEquals(EngineCardUi(NONE, listOf(REMOVE_DOWNLOAD, RESUME)), engineCardUi(canary, InstallState.Paused(1L, 10L), prefs))
        assertEquals(
            EngineCardUi(NONE, listOf(RETRY)),
            engineCardUi(canary, InstallState.Failed("net", InstallFailure.NETWORK), prefs),
        )
        // The active engine too: it can't run without its files.
        assertEquals(EngineCardUi(NONE, listOf(DOWNLOAD)), engineCardUi(default, InstallState.NotInstalled, prefs))
    }

    @Test
    fun `a damaged model can be downloaded again or removed from the card`() {
        val corrupt = InstallState.Corrupt(CorruptProblem.MISSING, "x")
        assertEquals(EngineCardUi(NONE, listOf(REMOVE, DOWNLOAD_AGAIN)), engineCardUi(canary, corrupt, SpeechPrefs()))
        // Even the active one: it can't be picked while damaged.
        assertEquals(EngineCardUi(NONE, listOf(REMOVE, DOWNLOAD_AGAIN)), engineCardUi(default, corrupt, SpeechPrefs()))
    }

    @Test
    fun `an installed engine is selected when in use, else one tap picks it`() {
        val onCanary = SpeechPrefs(selectedEngineId = canary.id)
        assertEquals(EngineCardUi(SELECTED, listOf(REMOVE)), engineCardUi(canary, installed, onCanary))
        assertEquals(EngineCardUi(SELECTABLE, listOf(REMOVE)), engineCardUi(default, installed, onCanary))
        // Nothing picked and nothing recommended: the default runs.
        assertEquals(EngineCardUi(SELECTED, listOf(REMOVE)), engineCardUi(default, installed, SpeechPrefs()))
        // Nothing picked: the recommended engine runs.
        assertEquals(
            EngineCardUi(SELECTED, listOf(REMOVE)),
            engineCardUi(turbo, installed, SpeechPrefs(recommendedEngineId = turbo.id)),
        )
    }

    @Test
    fun `no radio until the settings are read, or for an engine that can't be picked`() {
        assertEquals(EngineCardUi(NONE, listOf(REMOVE)), engineCardUi(canary, installed, prefs = null))
        // A hidden developer engine: picking it would be ignored.
        assertEquals(EngineCardUi(NONE, listOf(REMOVE)), engineCardUi(granite, installed, SpeechPrefs()))
    }

    private val p110 = SttEngineCatalog.byId("parakeet-tdt-110m-en")!!
    private val pja = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_JA)!!
    private val granite = SttEngineCatalog.byId("granite-speech-5-470m")!! // a developer engine
    private val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!! // over a Pixel 8a's budget: Other engines
    // Omnilingual ASR (#184): 2.88 Parakeet Ultras, within a Pixel 8a's 4.46 and 0.7 x a Pixel's 3.12, not half a Pixel's 2.23.
    private val omni = SttEngineCatalog.byId(SttEngineCatalog.OMNILINGUAL)!!
    // Cohere Transcribe 2.0 Nano (#202): 1.02 Parakeet Ultras (#240), within every budget here.
    private val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
    private val gigaamV4 = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_V4)!! // 0.45 Ultras (#208)
    private val gigaamMl = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_MULTILINGUAL)!! // 1.55
    private val xasr = SttEngineCatalog.byId(SttEngineCatalog.XASR_ZH_EN)!! // 0.94 (#234)
    private val kulak = SttEngineCatalog.byId(SttEngineCatalog.KULAK_TR)!! // 0.22 (#259)

    /** A phone [factor]× a Pixel 8a, from its probe time. */
    private fun phone(factor: Double) = SpeechPrefs(deviceProbeMs = (SpeedBudget.PROBE_REFERENCE_MS / factor).toLong())

    @Test
    fun `a Pixel 8a gets the user engines as cards and turbo under Other engines`() {
        // The budget is 3.57 Parakeet Ultras; with the 1.25 band Nemotron 3.5 (2.86), Omnilingual (2.88) and GigaAM
        // Multilingual (1.55) fit, turbo (9.79) doesn't.
        assertEquals(
            EngineGroups(main = listOf(default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr, kulak), other = listOf(turbo) + qwen),
            engineGroups(SpeechPrefs(), emptySet()),
        )
        // The recommended engine leads (on a Hindi phone: where it writes none of the user's languages its badge
        // isn't shown, #264).
        assertEquals(
            listOf(nemotron, default, nano, p110, pja, canary, c1b, omni, gigaamV4, gigaamMl, xasr, kulak),
            engineGroups(SpeechPrefs(recommendedEngineId = nemotron.id), emptySet(), systemLocale = "hi-IN").main,
        )
    }

    @Test
    fun `a Hebrew phone gets turbo first, as the only engine for Hebrew, and the English pick after it (#264)`() {
        val he = SpeechPrefs(recommendedEngineId = default.id, deviceTotalMemBytes = 8L shl 30)
        val groups = engineGroups(he, emptySet(), systemLocale = "he-IL")
        assertEquals(turbo, groups.main.first())
        assertTrue(default in groups.main)
        assertFalse(turbo in groups.other)
        // Ultra's badge doesn't show: it doesn't write Hebrew, and turbo does.
        assertNull(shownRecommendation(he, "he-IL"))
        assertEquals(EngineFact.SlowOnly(listOf("he")), slowOnlyFact(turbo, he, "he-IL"))
        // Hebrew and English on Auto: the English pick keeps its badge and leads; turbo, the only Hebrew engine, is a card.
        val heEn = he.copy(autoLanguages = listOf("he-IL", "en-US"), recommendedEngineId = nano.id)
        val both = engineGroups(heEn, emptySet(), systemLocale = "he-IL")
        assertEquals(nano, both.main.first())
        assertTrue(turbo in both.main)
        assertEquals(nano.id, shownRecommendation(heEn, "he-IL"))
        // An English phone: turbo stays under Other engines, as before.
        assertTrue(turbo in engineGroups(SpeechPrefs(recommendedEngineId = default.id), emptySet(), systemLocale = "en-US").other)
    }

    @Test
    fun `a slow phone has Nemotron under Other engines when it is over the budget`() {
        // 0.4 x a Pixel, 1.43 x 1.25 = 1.79: Nemotron (2.86) and Canary 1B v2 (1.92) are over;
        // Canary (0.86 since #117) and GigaAM Multilingual (1.55) aren't.
        assertEquals(
            EngineGroups(main = listOf(default, nano, p110, pja, canary, gigaamV4, gigaamMl, xasr, kulak), other = listOf(c1b, nemotron, turbo) + qwen + omni),
            engineGroups(phone(0.4), emptySet()),
        )
        // Half a Pixel (2.23) fits #117's Canary 1B v2 (1.92), not Omnilingual (2.88).
        assertEquals(listOf(default, nano, p110, pja, canary, c1b, gigaamV4, gigaamMl, xasr, kulak), engineGroups(phone(0.5), emptySet()).main)
        // At 0.7 x a Pixel (3.12) Nemotron and Omnilingual fit and get a card too.
        assertEquals(listOf(default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr, kulak), engineGroups(phone(0.7), emptySet()).main)
    }

    @Test
    fun `an install of Canary 180M's v4 files is priced on them (#117)`() {
        // 0.4 x a Pixel (1.79): #117's files (0.86) get a card, v4's (1.92) don't, so an install of
        // them is under Other engines, where it can be updated or removed.
        val slow = phone(0.4)
        assertEquals(true, canary in engineGroups(slow, setOf(canary.id)).main)
        val onV4 = engineGroups(slow.copy(previousFilesEngineIds = setOf(canary.id)), setOf(canary.id))
        assertEquals(false, canary in onV4.main)
        assertEquals(true, canary in onV4.other)
    }

    @Test
    fun `an engine that fell behind on this phone moves under Other engines`() {
        val groups = engineGroups(SpeechPrefs(tooSlowEngineIds = setOf(p110.id, nemotron.id)), emptySet())
        assertEquals(EngineGroups(main = listOf(default, nano, pja, canary, c1b, omni, gigaamV4, gigaamMl, xasr, kulak), other = listOf(p110, nemotron, turbo) + qwen), groups)
    }

    @Test
    fun `installed engines left out of the cards are under Other engines, so they can be removed`() {
        val groups = engineGroups(SpeechPrefs(), setOf(granite.id, default.id))
        assertEquals(listOf(default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr, kulak), groups.main)
        // Developer engines after the rest.
        assertEquals(listOf(turbo) + qwen + granite, groups.other)
    }

    @Test
    fun `the engine in use and the recommended one always get a card`() {
        // Turbo in use, though over the budget.
        assertEquals(
            listOf(default, nano, p110, pja, canary, c1b, nemotron, turbo, omni, gigaamV4, gigaamMl, xasr, kulak),
            engineGroups(SpeechPrefs(selectedEngineId = turbo.id), emptySet()).main,
        )
        // A developer engine recommended for the phone (as Qwen3 was before #37) leads, however slow (Granite,
        // retired since #240, is listed only where installed).
        val recommendedGranite = SpeechPrefs(recommendedEngineId = granite.id)
        assertEquals(
            listOf(granite, default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr, kulak),
            engineGroups(recommendedGranite, setOf(granite.id)).main,
        )
    }

    @Test
    fun `a Pixel 8a speaking Japanese is recommended Cohere Nano alone, one speaking Hindi Nemotron 3_5 (#202)`() {
        val eightGb = 8L * 1024 * 1024 * 1024
        fun recommended(language: String): SpeechPrefs {
            val pixel = SpeechPrefs(recognitionLanguage = language, deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS)
            return pixel.copy(recommendedEngineId = pixel.recommendation(eightGb).engine.id)
        }
        // Japanese (#202): the Nano is the one card; every other engine waits under Other engines, catalog order.
        val japanese = recommended("ja")
        assertEquals(nano.id, japanese.recommendedEngineId)
        assertEquals(
            EngineGroups(main = listOf(nano), other = listOf(default, p110, pja, canary, c1b, nemotron, turbo, qwen, omni, gigaamV4, gigaamMl, xasr, kulak)),
            engineGroups(japanese, emptySet()),
        )
        assertEquals(nano, japanese.activeEngine)
        // Hindi: Nemotron 3.5 leads, turbo stays under Other engines; the Nano is a card like the others.
        val hindi = recommended("hi")
        assertEquals(nemotron.id, hindi.recommendedEngineId)
        assertEquals(EngineGroups(main = listOf(nemotron, default, nano, p110, pja, canary, c1b, omni, gigaamV4, gigaamMl, xasr, kulak), other = listOf(turbo) + qwen), engineGroups(hindi, emptySet()))
        // Chinese (#234): X-ASR is the one card, as the Nano was; on a Taiwanese phone (Traditional characters) the Nano.
        val chinese = recommended("zh-CN")
        assertEquals(xasr.id, chinese.recommendedEngineId)
        assertEquals(
            EngineGroups(main = listOf(xasr), other = listOf(default, nano, p110, pja, canary, c1b, nemotron, turbo, qwen, omni, gigaamV4, gigaamMl, kulak)),
            engineGroups(chinese, emptySet()),
        )
        assertEquals(nano.id, recommended("zh-TW").recommendedEngineId)
        // Turkish (#259): turbo is over a Pixel 8a's budget, so kulak leads like any recommendation (not the one
        // card), turbo stays under Other engines.
        val turkish = recommended("tr")
        assertEquals(kulak.id, turkish.recommendedEngineId)
        assertEquals(
            EngineGroups(main = listOf(kulak, default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr), other = listOf(turbo) + qwen),
            engineGroups(turkish, emptySet()),
        )
    }

    /**
     * #202: an English phone that ran Parakeet Ultra before the Nano was recommended keeps Ultra in use (the
     * upgrade pins it, [SpeechPrefs.engineToPin]): the Nano's card leads with its Recommended badge and download,
     * Ultra's card follows, in use; everything else is under Other engines, installed ones included.
     */
    @Test
    fun `with Cohere Nano recommended, the engine in use keeps its card and the rest move under Other engines (#202)`() {
        val upgraded = SpeechPrefs(selectedEngineId = default.id, recommendedEngineId = nano.id)
        assertEquals(
            EngineGroups(main = listOf(nano, default), other = listOf(p110, pja, canary, c1b, nemotron, turbo, qwen, omni, gigaamV4, gigaamMl, xasr, kulak)),
            engineGroups(upgraded, setOf(default.id, turbo.id)),
        )
        assertEquals(listOf(EngineBadge.RECOMMENDED), engineBadges(nano, upgraded.recommendedEngineId, showDeveloper = false))
        assertEquals(EngineCardUi(NONE, listOf(DOWNLOAD)), engineCardUi(nano, InstallState.NotInstalled, upgraded))
        assertEquals(EngineCardUi(SELECTED, listOf(REMOVE)), engineCardUi(default, installed, upgraded))
        // Developer engines on: they join Other engines, last (Granite, retired, only where installed: #240).
        assertEquals(granite, engineGroups(upgraded.copy(developerEngines = true), setOf(granite.id)).other.last())
        // A slow phone: the same two cards, whatever their speed.
        assertEquals(listOf(nano, default), engineGroups(upgraded.copy(deviceProbeMs = (SpeedBudget.PROBE_REFERENCE_MS / 0.25).toLong()), emptySet()).main)
        // The engine in use is the Nano itself: one card.
        assertEquals(listOf(nano), engineGroups(upgraded.copy(selectedEngineId = nano.id), emptySet()).main)
    }

    /**
     * #202: an engine with a RAM gate (Cohere Transcribe 2's 2B, behind [SttEngineCatalog.OFFER_COHERE_2]) is
     * listed only on phones that pass it, and nowhere while the phone's RAM isn't known; once installed it stays
     * listed, so it can be removed.
     */
    @Test
    fun `an engine with a RAM gate is listed only on phones that pass it (#202)`() {
        val big = SttEngineCatalog.cohere2
        val catalog = SttEngineCatalog.engines + big
        val gib = 1024L * 1024 * 1024
        fun listed(prefs: SpeechPrefs, installedIds: Set<String> = emptySet()) =
            engineGroups(prefs, installedIds, catalog).let { it.main + it.other }
        val sixGb = SpeechPrefs(deviceTotalMemBytes = (5.47 * gib).toLong())
        val eightGb = SpeechPrefs(deviceTotalMemBytes = (7.4 * gib).toLong())
        assertEquals(false, big in listed(SpeechPrefs()))
        assertEquals(false, big in listed(sixGb))
        assertEquals(true, big in listed(eightGb))
        assertEquals(true, big in listed(sixGb, setOf(big.id)))
    }

    /**
     * #240 (Max's ruling 16): Granite Speech is retired. A phone without it never sees it, Developer engines on or
     * off, so it is never downloaded again. A phone that has it keeps it listed (under Other engines), and with
     * Developer engines on (the only way it was ever installed) it is selected or one tap picks it, as before.
     */
    @Test
    fun `a retired engine is listed only where installed, and works there as before (#240)`() {
        assertEquals(true, granite.retired)
        val devOn = SpeechPrefs(developerEngines = true)
        for (prefs in listOf(SpeechPrefs(), devOn)) {
            val groups = engineGroups(prefs, emptySet())
            assertEquals(false, granite in groups.main + groups.other)
        }
        // Installed, Developer engines on: under Other engines, pickable, and selected when in use.
        assertEquals(true, granite in engineGroups(devOn, setOf(granite.id)).other)
        assertEquals(EngineCardUi(SELECTABLE, listOf(REMOVE)), engineCardUi(granite, installed, devOn))
        val onGranite = devOn.copy(selectedEngineId = granite.id)
        assertEquals(granite, onGranite.activeEngine)
        assertEquals(EngineCardUi(SELECTED, listOf(REMOVE)), engineCardUi(granite, installed, onGranite))
        // In use: a card, as the engine in use always gets.
        assertEquals(true, granite in engineGroups(onGranite, setOf(granite.id)).main)
        // Installed, Developer engines off: still listed, so its files can be removed; it doesn't run (as for any
        // developer engine, #89).
        assertEquals(true, granite in engineGroups(SpeechPrefs(), setOf(granite.id)).other)
        assertEquals(EngineCardUi(NONE, listOf(REMOVE)), engineCardUi(granite, installed, SpeechPrefs()))
    }

    /**
     * #240: a phone with half of Granite's files can still finish them (head's call): the download's state lists it
     * ([onPhone]) and its card offers what any engine's does there. The same when it is the engine in use with no
     * files at all.
     */
    @Test
    fun `a half-downloaded retired engine can still be finished (#240)`() {
        val devOn = SpeechPrefs(developerEngines = true)
        val half = listOf(
            InstallState.Paused(1L, 10L) to listOf(REMOVE_DOWNLOAD, RESUME),
            InstallState.Failed("net", InstallFailure.NETWORK, bytesOnDisk = 1L) to listOf(REMOVE_DOWNLOAD, RETRY),
            InstallState.Failed("net", InstallFailure.NETWORK) to listOf(RETRY),
            InstallState.Corrupt(CorruptProblem.MISSING, "x") to listOf(REMOVE, DOWNLOAD_AGAIN),
            InstallState.Downloading(1L, 10L, "model.onnx") to listOf(CANCEL),
        )
        for ((state, actions) in half) for (prefs in listOf(SpeechPrefs(), devOn)) {
            val ids = onPhone(mapOf(granite.id to state, default.id to InstallState.NotInstalled))
            assertEquals(setOf(granite.id), ids)
            assertEquals("$state", true, granite in engineGroups(prefs, ids).other)
            assertEquals("$state", EngineCardUi(NONE, actions), engineCardUi(granite, state, prefs))
        }
        // In use but not on the phone (its files deleted outside the app): its card, offering the download.
        val onGranite = devOn.copy(selectedEngineId = granite.id)
        assertEquals(true, granite in engineGroups(onGranite, onPhone(mapOf(granite.id to InstallState.NotInstalled))).main)
        assertEquals(EngineCardUi(NONE, listOf(DOWNLOAD)), engineCardUi(granite, InstallState.NotInstalled, onGranite))
    }

    /**
     * #240: the Engines tab skips a retired engine that isn't on the phone. Granite, the one retired engine, is a
     * developer engine, which the tab hides anyway, so this retires a user engine: GigaAM v4.
     */
    @Test
    fun `a retired user engine is listed only where it is on the phone (#240)`() {
        val retired = gigaamV4.copy(retired = true)
        val catalog = SttEngineCatalog.engines.map { if (it.id == gigaamV4.id) retired else it }
        fun listed(installedIds: Set<String>) = engineGroups(phone(1.0), installedIds, catalog).let { it.main + it.other }
        assertEquals(true, gigaamV4 in engineGroups(phone(1.0), emptySet()).let { it.main + it.other }) // not retired: listed
        assertEquals(false, retired in listed(emptySet()))
        assertEquals(true, retired in listed(setOf(retired.id)))
    }

    /** #240: removing a retired engine says it can't be downloaded again; any other engine's says it can. */
    @Test
    fun `the remove dialog of a retired engine says it can't be downloaded again (#240)`() {
        assertEquals(R.string.engine_remove_confirm_body_retired, removeConfirmBody(granite))
        assertEquals(R.string.engine_remove_confirm_body_retired, removeConfirmBody(gigaamV4.copy(retired = true)))
        for (engine in SttEngineCatalog.engines.filterNot { it.retired }) {
            assertEquals(engine.id, R.string.engine_remove_confirm_body, removeConfirmBody(engine))
        }
    }

    /**
     * #252: Remove download asks first only where it can't be undone, a retired engine's
     * download with nothing installed beside it; every other engine's goes in one tap.
     */
    @Test
    fun `Remove download asks first only for a retired engine's unfinished download (#252)`() {
        val paused = InstallState.Paused(bytesOnDisk = 200_000_000L, totalBytes = 552_431_841L)
        val failed = InstallState.Failed(reason = "timeout", failure = InstallFailure.NETWORK, bytesOnDisk = 1_000L)
        for (state in listOf(paused, failed)) {
            assertTrue("$state", removeDownloadConfirms(granite, state))
            assertTrue("$state", removeDownloadConfirms(gigaamV4.copy(retired = true), state))
            for (engine in SttEngineCatalog.engines.filterNot { it.retired }) {
                assertFalse("${engine.id} $state", removeDownloadConfirms(engine, state))
            }
        }
        // Installed: the download is an update's (#119), and the engine stays with its files.
        assertFalse(removeDownloadConfirms(granite, installed))
        assertEquals(200_000_000L, downloadedBytes(paused))
        assertEquals(1_000L, downloadedBytes(failed))
    }

    @Test
    fun `with developer engines on, every other engine is under Other engines, developer engines last`() {
        val groups = engineGroups(SpeechPrefs(developerEngines = true), emptySet())
        assertEquals(listOf(default, nano, p110, pja, canary, c1b, nemotron, omni, gigaamV4, gigaamMl, xasr, kulak), groups.main)
        // Granite is retired (#240): not listed unless installed.
        assertEquals((SttEngineCatalog.engines.filterNot { it.retired } - groups.main.toSet()).toSet(), groups.other.toSet())
        // Turbo isn't a developer engine: it comes before them.
        assertEquals(turbo, groups.other.first())
        assertEquals(groups.other.sortedBy { it.developer }, groups.other)
    }

    @Test
    fun `a card says when its engine doesn't transcribe the spoken language`() {
        // Japanese system language, Parakeet in use, Whisper turbo recommended (#37).
        val prefs = SpeechPrefs(selectedEngineId = default.id, recommendedEngineId = turbo.id)
        assertEquals(LanguageNote("ja", turbo), languageNote(default, prefs, "ja-JP"))
        // Other cards only say it, without the suggestion; Nemotron 3.5 has no Japanese since #37.
        assertEquals(LanguageNote("ja", null), languageNote(p110, prefs, "ja-JP"))
        assertEquals(LanguageNote("ja", null), languageNote(nemotron, prefs, "ja-JP"))
        assertNull(languageNote(turbo, prefs, "ja-JP"))
        // A chosen recognition language beats the system's.
        assertNull(languageNote(default, prefs.copy(recognitionLanguage = "de"), "ja-JP"))
        assertEquals(LanguageNote("ko", turbo), languageNote(default, prefs.copy(recognitionLanguage = "ko"), "en-US"))
        // Hindi: Nemotron 3.5 recommended, and its card has no note.
        val hindi = SpeechPrefs(selectedEngineId = default.id, recommendedEngineId = nemotron.id, recognitionLanguage = "hi")
        assertEquals(LanguageNote("hi", nemotron), languageNote(default, hindi, "en-US"))
        assertNull(languageNote(nemotron, hindi, "en-US"))
        // No suggestion when the recommended engine lacks it too.
        assertEquals(
            LanguageNote("ja", null),
            languageNote(default, SpeechPrefs(selectedEngineId = default.id, recommendedEngineId = p110.id), "ja-JP"),
        )
    }

    @Test
    fun `an engine that can't detect the language asks for one while Recognition language is Auto`() {
        val canaryLanguages = listOf("en", "es", "de", "fr")
        // Auto on a Japanese phone: Canary would fall back to English, so it asks for a language.
        assertEquals(LanguageNote("ja", null, canaryLanguages), languageNote(canary, SpeechPrefs(), "ja-JP"))
        // Even when no engine covers the system language: Canary would still run in the wrong one.
        assertEquals(LanguageNote("zu", null, canaryLanguages), languageNote(canary, SpeechPrefs(), "zu-ZA"))
        // Auto on a German phone: Canary takes the system language.
        assertNull(languageNote(canary, SpeechPrefs(), "de-DE"))
        // A chosen language it has: fine; one it lacks: the usual note.
        assertNull(languageNote(canary, SpeechPrefs(recognitionLanguage = "fr"), "ja-JP"))
        assertEquals(LanguageNote("ko", null), languageNote(canary, SpeechPrefs(recognitionLanguage = "ko"), "en-US"))
        // Its developer language override set: it runs in German, so it doesn't ask; Japanese
        // still isn't one of its languages, so the usual note stays.
        val germanCanary = SpeechPrefs(developerEngines = true, engineLanguages = mapOf(canary.id to "de"))
        assertEquals("de", germanCanary.languageFor(canary, "ja-JP"))
        assertEquals(LanguageNote("ja", null), languageNote(canary, germanCanary, "ja-JP"))
        assertNull(languageNote(canary, germanCanary, "zu-ZA"))
        // The override applies only with Developer engines on.
        assertEquals(LanguageNote("ja", null, canaryLanguages), languageNote(canary, germanCanary.copy(developerEngines = false), "ja-JP"))
        // Canary 1B v2 chooses among the user's languages it has (#316): choosing one would turn that off.
        val several = SpeechPrefs(autoLanguages = listOf("tr-TR", "da-DK", "en-US"))
        assertEquals(LanguageNote("tr", null), languageNote(c1b, several, "tr-TR"))
        assertEquals("tr", languageNote(canary, several, "tr-TR")?.language)
        assertEquals(canaryLanguages, languageNote(canary, several, "tr-TR")?.choices)
        // Engines that detect the language never ask.
        assertNull(languageNote(turbo, SpeechPrefs(), "ja-JP"))
        assertEquals(LanguageNote("ja", null), languageNote(p110, SpeechPrefs(), "ja-JP"))
    }

    @Test
    fun `no language note when nothing listed transcribes the language, or before the settings are read`() {
        // Zulu: no engine at all.
        assertNull(languageNote(default, SpeechPrefs(), "zu-ZA"))
        // Thai: Whisper turbo, a user engine since #45, has it; on the engine in use it names turbo when recommended.
        assertEquals(LanguageNote("th", null), languageNote(default, SpeechPrefs(), "th-TH"))
        assertEquals(LanguageNote("th", turbo), languageNote(default, SpeechPrefs(selectedEngineId = default.id, recommendedEngineId = turbo.id), "th-TH"))
        assertNull(languageNote(default, null, "ja-JP"))
    }

    @Test
    fun `quality rates in the Recognition language, which beats the UI locale (#76)`() {
        val japanese = SpeechPrefs(recognitionLanguage = "ja")
        assertEquals("ja", ratingLanguage(japanese, "en-US"))
        val parakeetJa = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_JA)!!
        assertEquals(Accuracy.Rated(4), engineAccuracy(parakeetJa, ratingLanguage(japanese, "en-US")))
        // The meters rate in that one language (#227).
        assertEquals(listOf("ja"), ratingLanguages(japanese, "en-US"))
        // Turbo on that English phone: its Japanese bars, not its English ones.
        assertEquals(Accuracy.Rated(4), engineAccuracy(turbo, ratingLanguage(japanese, "en-US")))
        assertEquals("zh", ratingLanguage(SpeechPrefs(recognitionLanguage = "zh"), "de-DE"))
    }

    @Test
    fun `on Auto, or before the settings are read, quality rates in the UI locale`() {
        assertEquals("en", ratingLanguage(SpeechPrefs(), "en-US"))
        assertEquals("de", ratingLanguage(SpeechPrefs(recognitionLanguage = SpeechPrefs.AUTO), "de-AT"))
        assertEquals("he", ratingLanguage(null, "iw-IL"))
        assertEquals(Accuracy.Rated(5), engineAccuracy(turbo, ratingLanguage(SpeechPrefs(), "de-DE"))) // 4.1
    }

    /** #227: on Auto with two or more languages, every one of them, main first; else the one. */
    @Test
    fun `accuracy rates in each of the user's languages on Auto`() {
        val greekEnglish = SpeechPrefs(autoLanguages = listOf("el-GR", "en-GB"))
        assertEquals(listOf("el", "en"), ratingLanguages(greekEnglish, "el-GR"))
        // A chosen Recognition language is the one the engine is told: just it.
        assertEquals(listOf("en"), ratingLanguages(greekEnglish.copy(recognitionLanguage = "en"), "el-GR"))
        // One language on the list, or none written yet: the rating language.
        assertEquals(listOf("el"), ratingLanguages(SpeechPrefs(autoLanguages = listOf("el-GR")), "en-US"))
        assertEquals(listOf("de"), ratingLanguages(SpeechPrefs(), "de-AT"))
        assertEquals(listOf("he"), ratingLanguages(null, "iw-IL"))
        // Two regions of one language are one line.
        assertEquals(listOf("en"), ratingLanguages(SpeechPrefs(autoLanguages = listOf("en-GB", "en-US")), "en-GB"))
    }

    /** #227: the user's other languages an engine doesn't write get "Doesn't transcribe X", as they get no meter. */
    @Test
    fun `other languages the engine doesn't write are listed, when some engine does`() {
        val small = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M)!!
        val prefs = SpeechPrefs(autoLanguages = listOf("en-GB", "el-GR", "zu-ZA"))
        // Greek: other engines write it. Zulu: none does, so no card says so.
        assertEquals(listOf("el"), missingLanguages(small, prefs, "en-GB"))
        assertEquals(emptyList<String>(), missingLanguages(turbo, prefs, "en-GB"))
        assertEquals(emptyList<String>(), missingLanguages(small, null, "en-GB"))
    }

    /** #119: the card of an install of previous files keeps its radio while an update is offered or runs. */
    @Test
    fun `an update keeps the radio row and swaps only the buttons`() {
        val prefs = SpeechPrefs()
        val inUse = engineCardUi(default, installed, prefs)
        assertEquals(EngineCardUi(inUse.selection, listOf(REMOVE, UPDATE)), engineCardUi(default, installed, prefs, InstallState.NotInstalled))
        assertEquals(EngineCardUi(inUse.selection, listOf(CANCEL)), engineCardUi(default, installed, prefs, InstallState.Downloading(1L, 2L, "x")))
        assertEquals(EngineCardUi(inUse.selection, listOf(REMOVE_DOWNLOAD, RESUME)), engineCardUi(default, installed, prefs, InstallState.Paused(1L, 2L)))
        val failed = InstallState.Failed("net", InstallFailure.NETWORK, bytesOnDisk = 1L)
        assertEquals(EngineCardUi(inUse.selection, listOf(REMOVE_DOWNLOAD, RETRY)), engineCardUi(default, installed, prefs, failed))
        assertEquals(SELECTED, inUse.selection)
    }

    /** #205: Settings → Recognition language says when the engine in use can't be told the language. */
    @Test
    fun `the language setting note names an engine that works the language out itself`() {
        val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        val onUltra = SpeechPrefs(selectedEngineId = ultra.id, recommendedEngineId = nano.id)
        // Polish phone: the recommended Nano listens for Polish.
        assertEquals(LanguageSettingNote(ultra, "pl", nano), languageSettingNote(onUltra, "pl-PL"))
        // A chosen language counts the same.
        assertEquals(LanguageSettingNote(ultra, "de", nano), languageSettingNote(onUltra.copy(recognitionLanguage = "de"), "pl-PL"))
        // The recommendation can't be told Czech: no pointer.
        assertEquals(LanguageSettingNote(ultra, "cs", null), languageSettingNote(onUltra, "cs-CZ"))
        // Detect automatically was the user's choice: nothing to point to.
        assertEquals(
            LanguageSettingNote(ultra, "pl", null),
            languageSettingNote(onUltra.copy(recognitionLanguage = SpeechPrefs.DETECT), "pl-PL"),
        )
        // Omnilingual takes no language either.
        val omni = SttEngineCatalog.byId(SttEngineCatalog.OMNILINGUAL)!!
        assertEquals(omni, languageSettingNote(SpeechPrefs(selectedEngineId = omni.id), "am-ET")?.engine)
    }

    @Test
    fun `no language setting note on engines that take the language or have only one`() {
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        assertNull(languageSettingNote(SpeechPrefs(selectedEngineId = nano.id), "pl-PL"))
        assertNull(languageSettingNote(SpeechPrefs(selectedEngineId = turbo.id), "pl-PL"))
        assertNull(languageSettingNote(SpeechPrefs(selectedEngineId = canary.id), "de-DE"))
        assertNull(languageSettingNote(SpeechPrefs(selectedEngineId = "parakeet-tdt-110m-en"), "pl-PL"))
    }
}
