package app.marmalade.stt.data

import androidx.datastore.core.DataStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The real DataStore over a temp file, reopened as after a process restart (#11). */
class OnboardingSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val file: File by lazy { File(tmp.root, "settings.preferences_pb") }

    /** A new DataStore on the same file, as after a process restart. */
    private fun reopen(): OnboardingSettings = OnboardingSettings(stores.open(file))

    @Test
    fun `a first launch has no step to resume`() = runBlocking {
        val settings = reopen()
        assertFalse(settings.done.first())
        assertNull(settings.resumeStep.first())
    }

    @Test
    fun `an unfinished guide's step survives a restart`() = runBlocking {
        reopen().setStep("MODEL")
        assertEquals("MODEL", reopen().resumeStep.first())
    }

    @Test
    fun `a finished guide resumes nowhere`() = runBlocking {
        val settings = reopen()
        settings.setStep("DONE")
        settings.setDone()
        val restarted = reopen()
        assertTrue(restarted.done.first())
        assertNull(restarted.resumeStep.first())
    }
}
