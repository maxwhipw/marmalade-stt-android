package app.marmalade.stt.speech

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.InstalledModel
import app.marmalade.stt.install.SttEngineCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The tuning [SpeechEngineManager] loads the active engine with (#47): ONNX
 * Runtime's arena off only on a phone the engine fits only that way, from the
 * live RAM, and the installed files' own tuning (#119) unless Settings →
 * Developer picks one ([SpeechEngineManager.tuningFor], which the manager and
 * the A/B benchmark both call).
 */
class SpeechEngineManagerTuningTest {

    private val gib = 1L shl 30
    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
    private val dir = File("unused")

    /** Ultra's 4-bit files, as a fresh install has them. */
    private val ultraQ4 = InstalledModel(ultra, dir)

    /** Ultra's int8 files from before #119, as the installer returns an install of them. */
    private val ultraInt8 = InstalledModel(ultra.copy(files = ultra.previousFiles, ortTuning = OrtTuning.DEFAULT), dir, previousFormat = true)

    private fun tuning(model: InstalledModel, ram: Long?, prefs: SpeechPrefs = SpeechPrefs()) =
        SpeechEngineManager.tuningFor(prefs.ortTuningOverride, model, ram)

    @Test
    fun `Parakeet Ultra's 4-bit files run without spinning, its int8 files as before`() {
        assertEquals(OrtTuning(spinning = false), tuning(ultraQ4, (7.5 * gib).toLong()))
        assertEquals(OrtTuning.DEFAULT, tuning(ultraInt8, (7.5 * gib).toLong()))
    }

    @Test
    fun `a 3 GB phone loads Parakeet Ultra without the arena, a 4 GB one with it`() {
        assertEquals(false, tuning(ultraQ4, (2.8 * gib).toLong()).arena)
        assertNull(tuning(ultraQ4, (3.6 * gib).toLong()).arena)
        assertNull(tuning(ultraQ4, null).arena) // RAM unreadable: ORT's default
    }

    @Test
    fun `the int8 files keep their own memory, lean on a 4 GB phone`() {
        assertEquals(false, tuning(ultraInt8, (3.6 * gib).toLong()).arena)
        assertNull(tuning(ultraInt8, (5.5 * gib).toLong()).arena)
    }

    @Test
    fun `engines without a lean mode keep the arena however small the phone`() {
        val nemotron = InstalledModel(SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!, dir)
        assertNull(tuning(nemotron, gib).arena)
    }

    @Test
    fun `a 6 GB phone loads Whisper turbo without the arena, an 8 GB one with it (#58)`() {
        val turbo = InstalledModel(SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO)!!, dir)
        assertEquals(false, tuning(turbo, (5.5 * gib).toLong()).arena)
        assertNull(tuning(turbo, (7.4 * gib).toLong()).arena)
    }

    @Test
    fun `the rest of a developer tuning is kept`() {
        val pinned = SpeechPrefs(developerEngines = true, ortTuningId = OrtTuning(pin = true).id)
        assertEquals(OrtTuning(pin = true, arena = false), tuning(ultraQ4, (2.8 * gib).toLong(), pinned))
        assertEquals(OrtTuning(pin = true, arena = false), tuning(ultraInt8, (3.6 * gib).toLong(), pinned))
    }
}
