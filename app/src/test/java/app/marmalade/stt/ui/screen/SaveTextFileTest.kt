package app.marmalade.stt.ui.screen

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Save as file (#222): the picker it opens, the name it offers, and the text it writes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SaveTextFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `it opens Android's Save to picker for a plain text file with the offered name`() {
        val intent = saveTextFileContract().createIntent(context, "interview.txt")
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals("interview.txt", intent.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
    }

    @Test
    fun `the offered name is the audio file's with txt in place of its ending`() {
        assertEquals("interview.txt", textFileName("interview.m4a", "Transcript"))
        assertEquals("Meeting 2026.12.18.txt", textFileName("Meeting 2026.12.18.opus", "Transcript"))
        assertEquals("voice note.txt", textFileName("voice note", "Transcript"))
        assertEquals("not an ending.with spaces.txt", textFileName("not an ending.with spaces", "Transcript"))
        assertEquals(".hidden.txt", textFileName(".hidden", "Transcript"))
        assertEquals("Transcript.txt", textFileName(null, "Transcript"))
        assertEquals("Transcript.txt", textFileName("  ", "Transcript"))
        assertEquals("a date isn't an ending", "Meeting 2026.12.18.txt", textFileName("Meeting 2026.12.18", "Transcript"))
        assertEquals("call.txt", textFileName("call.3gp", "Transcript"))
        assertEquals("no empty ending left behind", "name.txt", textFileName("name.", "Transcript"))
        assertEquals("a right-to-left mark at the end", "مقابلة.txt", textFileName("مقابلة.m4a\u200F", "Transcript"))
        assertEquals("Transcript.txt", textFileName("\u200F", "Transcript"))
    }

    @Test
    fun `saving the box's text says where, and a failure deletes only the picker's new empty document`() {
        val deleted = mutableListOf<Uri>()
        val out = File(tmp.root, "saved.txt")
        val ok = saveBoxText(context.contentResolver, Uri.fromFile(out), "Hello.", size = { 0L }, delete = { deleted += it })
        assertTrue(ok is SaveResult.Saved)
        assertEquals("Hello.", out.readText())
        assertTrue(deleted.isEmpty())

        val missing = Uri.fromFile(File(tmp.root, "no/such/dir/saved.txt"))
        assertEquals(SaveResult.Failed, saveBoxText(context.contentResolver, missing, "Hello.", size = { 0L }, delete = { deleted += it }))
        assertEquals("the picker's new, empty document goes", listOf(missing), deleted)

        val empty = Uri.fromFile(File(tmp.root, "empty.txt"))
        assertEquals("the box was empty: Android closed the app under the picker", SaveResult.Lost, saveBoxText(context.contentResolver, empty, "", size = { 0L }, delete = { deleted += it }))
        assertEquals(listOf(missing, empty), deleted)
    }

    @Test
    fun `a file the user chose to replace is never deleted when the save can't happen`() {
        val deleted = mutableListOf<Uri>()
        val notes = File(tmp.root, "notes.txt").apply { writeText("The user's own notes.") }
        val uri = Uri.fromFile(notes)
        val size = { _: Uri -> notes.length() }

        assertEquals("the box was lost", SaveResult.Lost, saveBoxText(context.contentResolver, uri, "", size = size, delete = { deleted += it }))
        assertEquals(
            "it couldn't be opened (a SecurityException), or a cloud provider's upload at close() failed",
            SaveResult.Failed,
            saveBoxText(context.contentResolver, uri, "Hello.", size = size, write = { false }, delete = { deleted += it }),
        )
        assertEquals(
            "the size is unknown",
            SaveResult.Lost,
            saveBoxText(context.contentResolver, uri, "", size = { null }, delete = { deleted += it }),
        )
        assertTrue(deleted.isEmpty())
        assertEquals("The user's own notes.", notes.readText())

        assertTrue(saveBoxText(context.contentResolver, uri, "Hello.", size = size, delete = { deleted += it }) is SaveResult.Saved)
        assertEquals("replaced whole, as the user chose", "Hello.", notes.readText())
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun `the text is written as UTF-8, replacing what was there`() {
        val out = File(tmp.root, "saved.txt").apply { writeText("an older, much longer text that must not be left at the end") }
        val text = "Zażółć gęślą jaźń. 日本語。\nSecond line."
        assertTrue(writeTextFile(context.contentResolver, Uri.fromFile(out), text))
        assertEquals(text, out.readText(Charsets.UTF_8))
    }

    @Test
    fun `a document that can't be written says so`() {
        val missing = File(tmp.root, "no/such/dir/saved.txt")
        assertFalse(writeTextFile(context.contentResolver, Uri.fromFile(missing), "text", wasEmpty = true))
    }
}
