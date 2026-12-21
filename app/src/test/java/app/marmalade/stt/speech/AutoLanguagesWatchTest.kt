package app.marmalade.stt.speech

import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SpeedBudget
import java.io.File
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #244 card R: the stored recommendation follows what Auto stands for ([SpeedCalibrator.watchAutoLanguages]). */
class AutoLanguagesWatchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val settings by lazy { SpeechSettings(stores.open(File(tmp.root, "s.preferences_pb"))) }
    private val hardware = object : PhoneHardware {
        override fun totalMemBytes() = 8L shl 30
        override fun probeMs() = error("never measures here")
    }
    private val filesDir by lazy { tmp.newFolder("files") }
    private val calibrator by lazy { SpeedCalibrator(hardware, settings, ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})) }

    private suspend fun recommended(id: String) = withTimeout(10_000) { settings.prefs.first { it.recommendedEngineId == id } }

    @Test
    fun `a change to Auto's languages recommends again, once the phone was measured`() = runBlocking {
        settings.setDeviceTotalMem(8L shl 30)
        val watch = calibrator.watchAutoLanguages()
        // Not measured yet: setup measures and recommends; the watch leaves it.
        settings.setAutoLanguages(listOf("ja-JP"))
        delay(300)
        assertNull(settings.current().recommendedEngineId)

        settings.setDeviceProbe(SpeedBudget.PROBE_REFERENCE_MS, 4)
        settings.setAutoLanguages(listOf("ru-RU"))
        val russian = settings.current().recommendation(8L shl 30).engine.id
        recommended(russian)
        settings.setAutoLanguages(listOf("de-DE", "en-US"))
        val both = settings.current().recommendation(8L shl 30).engine.id
        // The premise: German + English gets another engine than Russian (GigaAM v4, Russian only).
        assertNotEquals(russian, both)
        assertEquals(both, recommended(both).recommendedEngineId)
        watch.cancelAndJoin()
    }
}
