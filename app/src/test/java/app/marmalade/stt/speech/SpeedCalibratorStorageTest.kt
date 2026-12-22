package app.marmalade.stt.speech

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #302: on full storage every settings write throws an [IOException]. The calibrator's jobs run in
 * its own scope, in the process that also hosts the keyboard: one that lets it out kills the
 * process, and at start-up does so again at every start.
 */
class SpeedCalibratorStorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    /** Reads as the real store; every write fails, as on full storage. */
    private class FullStorage(private val real: DataStore<Preferences>) : DataStore<Preferences> by real {
        val writes = CopyOnWriteArrayList<Unit>()
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            writes += Unit
            throw IOException("write failed: ENOSPC (No space left on device)")
        }
    }

    private val hardware = object : PhoneHardware {
        override fun totalMemBytes() = 8L shl 30
        override fun probeMs() = 200L
    }
    private val store by lazy { FullStorage(stores.open(File(tmp.root, "s.preferences_pb"))) }
    private val filesDir by lazy { tmp.newFolder("files") }
    private val calibrator by lazy {
        SpeedCalibrator(hardware, SpeechSettings(store), ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {}))
    }

    /** The job ends normally: one that failed would have thrown past the scope, which has no handler, and killed the process. */
    private fun assertNoCrash(job: Job) = runBlocking {
        withTimeout(10_000) { job.join() }
        assertTrue("no settings write was tried", store.writes.isNotEmpty())
        assertFalse("the write's exception got out", job.isCancelled)
    }

    @Test
    fun `recommending again on full storage doesn't crash the process`() = assertNoCrash(calibrator.recommendAgain())

    @Test
    fun `measuring for the Engines tab on full storage doesn't crash the process`() = assertNoCrash(calibrator.ensureMeasured())

    @Test
    fun `measuring again on full storage reports a failure instead of crashing the process`() {
        val results = CopyOnWriteArrayList<Double?>()
        assertNoCrash(calibrator.remeasure { results += it })
        assertEquals(listOf<Double?>(null), results.toList())
    }
}
