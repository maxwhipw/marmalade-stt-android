package app.marmalade.stt.transcribe

import android.app.Application
import app.marmalade.stt.speech.SttEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [KeptFileText] (#222): an unseen run's text, written whole and read back as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeptFileTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "kept.json") }

    @Test
    fun `a run comes back as it was written, finished`() {
        val run = FileRun(
            id = 7,
            name = "interview \"take 2\".m4a",
            running = true,
            decodedMs = 61_000,
            durationMs = 62_500,
            finals = listOf(
                SttEvent.Final("Zażółć gęślą jaźń, 日本語 too.", nearSilent = false),
                SttEvent.Final("", nearSilent = true, endWord = true, silent = true),
            ),
            notice = FileNotice.CUT_SHORT,
            cancelled = true,
        )
        KeptFileText(file).write(run)
        assertEquals(run.copy(id = 0, running = false), KeptFileText(file).read())
    }

    @Test
    fun `no name, no length and no notice come back as none`() {
        val run = FileRun(id = 1, name = null, running = false, finals = listOf(SttEvent.Final("Hi.", nearSilent = false)))
        KeptFileText(file).write(run)
        assertEquals(run.copy(id = 0), KeptFileText(file).read())
    }

    @Test
    fun `nothing kept reads as none`() {
        assertNull(KeptFileText(file).read())
    }

    @Test
    fun `an unreadable copy reads as none and is deleted`() {
        file.writeText("{\"version\": 1, \"finals\": [")
        assertNull(KeptFileText(file).read())
        assertFalse(file.exists())
        file.writeText("{\"version\": 99, \"finals\": []}")
        assertNull("a newer format than this app knows", KeptFileText(file).read())
        assertFalse(file.exists())
    }

    @Test
    fun `delete removes it, and a rewrite replaces it whole`() {
        val kept = KeptFileText(file)
        kept.write(FileRun(id = 1, name = "a.m4a", running = false, finals = listOf(SttEvent.Final("One.", nearSilent = false))))
        kept.write(FileRun(id = 2, name = "b.m4a", running = false, finals = listOf(SttEvent.Final("Two.", nearSilent = false))))
        assertEquals("b.m4a", kept.read()?.name)
        assertFalse("no temp file left", File(file.path + ".tmp").exists())
        kept.delete()
        assertFalse(file.exists())
        assertNull(kept.read())
    }

    @Test
    fun `a write the process didn't finish is deleted when the copy is read`() {
        val tmp = File(file.path + ".tmp").apply { writeText("{\"version\": 1, \"fin") }
        assertNull("only a half-written copy: nothing kept", KeptFileText(file).read())
        assertFalse(tmp.exists())

        KeptFileText(file).write(FileRun(id = 1, name = "a.m4a", running = false, finals = listOf(SttEvent.Final("One.", nearSilent = false))))
        tmp.writeText("{\"version\": 1, \"fin")
        assertEquals("the copy beside it is read as written", "a.m4a", KeptFileText(file).read()?.name)
        assertFalse(tmp.exists())
    }
}
