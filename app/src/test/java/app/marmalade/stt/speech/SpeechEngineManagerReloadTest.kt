package app.marmalade.stt.speech

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.UnreadableStore
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #119: an update swaps an engine's files on disk; the manager must not keep
 * serving the engine it built from the old ones. Nothing loads here (no
 * native code): the files are empty stand-ins at the catalog's sizes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SpeechEngineManagerReloadTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!

    private fun place(dir: File, files: List<ModelFile>) {
        dir.deleteRecursively()
        dir.mkdirs()
        for (f in files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
    }

    private val filesDir by lazy { tmp.newFolder("files") }
    private val dir get() = File(filesDir, "${ModelInstaller.MODELS_DIR}/${ultra.id}")

    private fun manager(
        settings: SpeechSettings = SpeechSettings(
            stores.open(File(tmp.root, "s.preferences_pb")),
        ),
    ): SpeechEngineManager {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 8L shl 30
            override fun probeMs() = error("not measured here")
        }
        return SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware)
    }

    @Test
    fun `the engine is rebuilt when an update swapped its files`() {
        val manager = manager()

        // The int8 files from before the update.
        place(dir, ultra.previousFiles)
        val old = manager.engineOrNull()!!
        assertEquals(ultra.previousFiles, old.descriptor.files)
        assertSame(old, manager.engineOrNull())

        // The update's swap, done without the manager (as after a process death and the probe's repair).
        place(dir, ultra.files)
        val new = manager.engineOrNull()!!
        assertNotSame(old, new)
        assertEquals(ultra.files, new.descriptor.files)
        assertSame(new, manager.engineOrNull())

        // Through the manager: an idle engine is released and the swap runs; the next one is built on the new files.
        place(dir, ultra.previousFiles)
        val again = manager.engineOrNull()!!
        assertTrue(manager.swapIfIdle(ultra.id) { place(dir, ultra.files) })
        val swapped = manager.engineOrNull()!!
        assertNotSame(again, swapped)
        assertEquals(ultra.files, swapped.descriptor.files)
    }

    /**
     * #119: a session that took the engine but hasn't claimed it yet (the user's own, waiting for another
     * app's session to give way) keeps the swap off its files until it ends.
     */
    @Test
    fun `a session holding the engine keeps the swap waiting until it ends`() {
        val manager = manager()
        place(dir, ultra.previousFiles)
        val taken = manager.takeActiveForSession()!!
        assertFalse(taken.busy) // not loading, not claimed: only the hand-out counts

        var swapped = false
        assertFalse(manager.swapIfIdle(ultra.id) { swapped = true })
        assertFalse(swapped)
        assertEquals(ultra.previousFiles, manager.engineOrNull()!!.descriptor.files)

        manager.endSession(taken)
        assertTrue(manager.swapIfIdle(ultra.id) { swapped = true })
        assertTrue(swapped)
    }

    /** #302: the A/B benchmark loads engines the manager doesn't know of; their files wait for its release too. */
    @Test
    fun `a benchmark's load keeps the swap waiting until its model is released`() {
        val manager = manager()
        fun swaps() = manager.swapIfIdle(ultra.id) {}
        class Take : TakeTranscriber {
            var released = false
            override fun utterances(take: FloatArray, preGain: FloatArray) = listOf(take)
            override fun transcribeUtterance(utterance: FloatArray) = "hello"
            override fun release() {
                assertFalse("not before the model is freed", swaps())
                released = true
            }
        }
        val model = Take()
        val held = loadHolding(manager.holdFiles(ultra.id)) {
            assertFalse("not while it loads", swaps())
            assertTrue("another engine's files may go", manager.swapIfIdle(SttEngineCatalog.WHISPER_TURBO) {})
            model
        }
        assertEquals(listOf("hello"), held.transcribeUtterances(FloatArray(1)))
        assertFalse(swaps())
        held.release()
        assertTrue(model.released)
        assertTrue(swaps())

        // A load that fails holds nothing.
        assertTrue(runCatching { loadHolding(manager.holdFiles(ultra.id)) { error("damaged") } }.isFailure)
        assertTrue(swaps())
    }

    /**
     * #141 (F5): the app's start runs warmUp unguarded, in the keyboard's and the recognition service's
     * process too; unreadable settings must not take those down.
     */
    @Test
    fun `warmUp with unreadable settings doesn't throw`() = runBlocking {
        manager(SpeechSettings(UnreadableStore())).warmUp()
    }
}
