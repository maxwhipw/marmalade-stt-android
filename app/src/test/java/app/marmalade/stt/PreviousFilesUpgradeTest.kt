package app.marmalade.stt

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SpeedCalibrator
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #117: a phone that installed Canary 180M Flash's v4 files before the faster ones (v13) is priced on
 * v4's files until it takes #119's update, and a too-slow flag raised on them goes with them. The real
 * catalog, DataStore, `models/` directory, installer and [SpeedCalibrator.watchPreviousFiles], with
 * only the phone's RAM faked.
 */
class PreviousFilesUpgradeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val store by lazy { stores.open(File(tmp.root, "s.preferences_pb")) }
    private val settings by lazy { SpeechSettings(store) }
    private val filesDir by lazy { tmp.newFolder("files") }
    private val installer by lazy { ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {}) }
    private val hardware = object : PhoneHardware {
        override fun totalMemBytes() = 8L shl 30
        override fun probeMs() = error("never measures here")
    }
    private val calibrator by lazy { SpeedCalibrator(hardware, settings, installer) }

    private val canary = checkNotNull(SttEngineCatalog.byId("canary-180m-flash"))

    /** [files] in `models/<id>/` as the installer leaves them: each at its size, named by the install record. */
    private fun install(id: String, files: List<ModelFile>) {
        val dir = File(filesDir, "models/$id")
        dir.deleteRecursively()
        dir.mkdirs()
        for (f in files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ".install.json").writeText(files.joinToString(",\n", "{\n", "\n}\n") { "  \"${it.name}\": \"${it.sha256}\"" })
    }

    private suspend fun previousFiles(expected: Set<String>) = withTimeout(10_000) {
        settings.prefs.first { it.previousFilesEngineIds == expected }
    }

    @Test
    fun `v4's files are priced as v4 until the update, which also drops their too-slow flag`() = runBlocking {
        install(canary.id, canary.previousFiles)
        assertTrue(installer.installedModel(canary.id)!!.previousFormat)
        // #119's Update offer shows on its card.
        assertEquals(InstallState.NotInstalled, installer.update(canary.id).value)
        settings.setRecognitionLanguage("es")
        settings.setDeviceProbe(SpeedBudget.PROBE_REFERENCE_MS, 4)
        settings.addTooSlowEngine(canary.id)
        settings.addTooSlowEngine("parakeet-tdt-110m-en")

        val watch = calibrator.watchPreviousFiles()
        var prefs = previousFiles(setOf(canary.id))
        assertEquals(1.92, prefs.engineCosts.getValue(canary.id).relativeCost, 1e-9)
        assertEquals(setOf(canary.id, "parakeet-tdt-110m-en"), prefs.tooSlowEngineIds)

        // #119's update swaps in the current files; the probe that follows publishes it.
        install(canary.id, canary.files)
        installer.verify(canary.id)
        assertNull(installer.update(canary.id).value)
        prefs = previousFiles(emptySet())
        assertEquals(0.86, prefs.engineCosts.getValue(canary.id).relativeCost, 1e-9)
        // Only the engine that left its previous files loses its flag.
        assertEquals(setOf("parakeet-tdt-110m-en"), prefs.tooSlowEngineIds)
        watch.cancelAndJoin()
    }

    @Test
    fun `the first launch after the upgrade recommends on v4's files, so it never pins Canary (#117)`() = runBlocking {
        install(canary.id, canary.previousFiles)
        settings.setRecognitionLanguage("es")
        // A phone at 0.3x a Pixel 8a where Parakeet Ultra fell behind: v13's files fit its budget, v4's don't.
        settings.setDeviceProbe((SpeedBudget.PROBE_REFERENCE_MS / 0.3).toLong(), SpeedBudget.REFERENCE_THREADS)
        settings.addTooSlowEngine(SttEngineCatalog.PARAKEET_ULTRA)
        // And Cohere Transcribe 2.0 Nano, which would lead for Spanish wherever it fits (#202).
        settings.addTooSlowEngine(SttEngineCatalog.COHERE_2_NANO)
        val mem = hardware.totalMemBytes()
        val onCurrent = settings.current().recommendation(mem, "es-ES").engine.id
        val onV4 = settings.current().copy(previousFilesEngineIds = setOf(canary.id)).recommendation(mem, "es-ES").engine.id
        // The case the order is for: priced as v13, Canary would be recommended and run.
        assertEquals(canary.id, onCurrent)
        assertNotEquals(canary.id, onV4)
        // Upgraded: nothing selected, and the recommendation from before (Ultra, since removed) under older rules.
        store.edit {
            it[stringPreferencesKey("recommended_engine")] = onV4
            it[stringPreferencesKey("recommendation_rules")] = "4+qwen3"
        }
        assertTrue(settings.current().recommendationOutdated)

        cleanUpRemovedEngines(installer, settings, calibrator)?.join()
        val prefs = settings.current()
        assertEquals(setOf(canary.id), prefs.previousFilesEngineIds)
        assertEquals(onV4, prefs.recommendedEngineId)
        assertFalse(prefs.recommendationOutdated)
        // Canary never ran, so nothing was pinned.
        assertNull(prefs.selectedEngineId)
    }

    @Test
    fun `nothing on previous files changes nothing, and no flag is dropped`() = runBlocking {
        install(canary.id, canary.files)
        settings.addTooSlowEngine(canary.id)
        assertEquals(false, calibrator.syncPreviousFiles(emptySet()))
        val prefs = settings.current()
        assertEquals(emptySet<String>(), prefs.previousFilesEngineIds)
        assertEquals(setOf(canary.id), prefs.tooSlowEngineIds)
        assertEquals(0.86, prefs.engineCosts.getValue(canary.id).relativeCost, 1e-9)
    }

    @Test
    fun `removing the previous files also drops the flag, since a new install gets the current files`() = runBlocking {
        settings.addTooSlowEngine(canary.id)
        assertTrue(calibrator.syncPreviousFiles(setOf(canary.id)))
        assertEquals(setOf(canary.id), settings.current().tooSlowEngineIds)
        assertTrue(calibrator.syncPreviousFiles(emptySet()))
        assertEquals(emptySet<String>(), settings.current().tooSlowEngineIds)
    }
}
