package app.marmalade.stt.speech

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.install.InstalledModel
import app.marmalade.stt.install.SttEngineCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How [SttEngines.create] wires each family. Nothing loads here: the loaders are native and run on device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SttEnginesTest {

    private val assets = ApplicationProvider.getApplicationContext<Application>().assets

    /** #141 (A15): OnlineSession has no early VAD, so a streaming engine must not build one per listen. */
    @Test
    fun `only the offline families build an early VAD`() {
        assertTrue(SttEngineCatalog.engines.any { it.family.streaming })
        for (d in SttEngineCatalog.engines) {
            val engine = SttEngines.create(InstalledModel(d, File("unused")), assets, language = "") as SherpaSttEngine<*>
            assertEquals(d.id, !d.family.streaming, engine.usesEarlyVad)
        }
    }
}
