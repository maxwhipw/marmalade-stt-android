package app.marmalade.stt.ui.screen

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking
import org.robolectric.shadows.ShadowLog

/**
 * [KeptBoxText] (#254): the Dictate box while the Save picker is open, read
 * back once per process (each instance here is a process), and Max's
 * conditions on it (2026-12-20): app-private, out of backups, never in logs.
 * Its deletion at the picker's result is DictateViewModelTest's and
 * DictateFileRunScreenTest's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeptBoxTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "kept-box-text.json") }
    private val text = "Zażółć gęślą jaźń, 日本語 too.\n\"Quoted\" and a second line."

    private fun keep(kept: KeptBoxText, text: String, done: FileDone?) = assertTrue(runBlocking { kept.keep(text, done) })

    @Test
    fun `the box comes back as it was written, with its card or without`() {
        keep(KeptBoxText(file), text, FileDone("interview \"take 2\".m4a", stopped = true))
        assertEquals(KeptBoxText.Box(text, FileDone("interview \"take 2\".m4a", stopped = true)), runBlocking { KeptBoxText(file).takeOnce() })

        keep(KeptBoxText(file), text, FileDone(name = null, stopped = false))
        assertEquals(KeptBoxText.Box(text, FileDone(null, stopped = false)), runBlocking { KeptBoxText(file).takeOnce() })

        keep(KeptBoxText(file), text, done = null)
        assertEquals(KeptBoxText.Box(text, null), runBlocking { KeptBoxText(file).takeOnce() })
    }

    @Test
    fun `read back once per process, and kept on disk until deleted`() {
        keep(KeptBoxText(file), text, null)
        val next = KeptBoxText(file)
        assertEquals(text, runBlocking { next.takeOnce() }?.text)
        assertNull("a second screen of the same process doesn't get it again", runBlocking { next.takeOnce() })
        assertTrue("taking it isn't deleting it", file.exists())
        next.delete()
        next.flush()
        assertFalse(file.exists())
        assertNull(runBlocking { KeptBoxText(file).takeOnce() })
    }

    @Test
    fun `a copy this process wrote is not taken back as an earlier one's`() {
        val process = KeptBoxText(file)
        assertTrue(runBlocking { process.keep(text, null) })
        assertNull(runBlocking { process.takeOnce() })
        assertTrue(file.exists())
    }

    @Test
    fun `an unreadable copy reads as none, is deleted, and its text is never logged`() {
        file.writeText("{\"version\": 1, \"text\": \"$text")
        assertNull(runBlocking { KeptBoxText(file).takeOnce() })
        assertFalse(file.exists())
        val leaks = ShadowLog.getLogs().filter { "gęślą" in it.msg.orEmpty() || "gęślą" in it.throwable?.toString().orEmpty() }
        assertTrue("logged: ${leaks.map { it.msg }}", leaks.isEmpty())
        assertTrue("the failure itself is logged, by class", ShadowLog.getLogsForTag("KeptBoxText").isNotEmpty())
    }

    @Test
    fun `an empty box or another version reads as none and is deleted`() {
        keep(KeptBoxText(file), "", null)
        assertNull(runBlocking { KeptBoxText(file).takeOnce() })
        assertFalse(file.exists())

        file.writeText("{\"version\": 2, \"text\": \"hi\", \"done\": false, \"name\": null, \"stopped\": false}")
        assertNull(runBlocking { KeptBoxText(file).takeOnce() })
        assertFalse(file.exists())
    }

    @Test
    fun `a write the process didn't finish is dropped, never the copy`() {
        keep(KeptBoxText(file), text, null)
        File(file.path + ".tmp").writeText("half a wri")
        assertEquals(text, runBlocking { KeptBoxText(file).takeOnce() }?.text)
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun `the app's copy is in its private no-backup storage, beside #222's`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        keep(KeptBoxText(context), text, null)
        val kept = File(context.noBackupFilesDir, KeptBoxText.FILE_NAME)
        assertTrue(kept.exists())
        // Inside the app's own data directory: no other app can read it (the phone's check is ls -l under run-as).
        assertTrue(kept.canonicalPath.startsWith(context.dataDir.canonicalPath + File.separator))
        KeptBoxText(context).apply { delete(); flush() }
        assertFalse(kept.exists())
    }

    @Test
    fun `nothing the app keeps is backed up or moved to a new phone`() {
        val main = File("src/main")
        val manifest = File(main, "AndroidManifest.xml").readText()
        for (attr in listOf("android:allowBackup=\"false\"", "android:fullBackupContent=\"false\"")) {
            assertTrue("manifest: $attr", attr in manifest)
        }
        assertTrue("android:dataExtractionRules=\"@xml/data_extraction_rules\"" in manifest)
        val rules = File(main, "res/xml/data_extraction_rules.xml").readText()
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertTrue("rules have <$section>", "<$section>" in rules && "</$section>" in rules)
            val body = rules.substringAfter("<$section>").substringBefore("</$section>")
            // "root" is the app's whole data directory, no_backup/ included.
            for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
                assertTrue("$section excludes $domain", "<exclude domain=\"$domain\" />" in body)
            }
            assertFalse("$section includes nothing", "<include" in body)
        }
    }

    private val exceptionLogs = setOf("TAG, \"Couldn't read the cleanup settings\", e", "TAG, \"Listening failed\", e")

    @Test
    fun `the box's text never reaches a log or stdout in the Save picker's code`() {
        // Max's condition (#254): never in logs. A source guard beside the behavioural checks above and in
        // DictateViewModelTest: no print, and every Log call in these files names only a failure's class.
        val dir = File("src/main/java/app/marmalade/stt/ui/screen")
        for (name in listOf("KeptBoxText.kt", "SaveTextFile.kt", "DictateViewModel.kt", "DictateScreen.kt")) {
            val source = File(dir, name).readText()
            assertFalse("$name prints", Regex("""\bprint(ln)?\(""").containsMatchIn(source))
            for (call in logCalls(source)) {
                for (leak in listOf("transcript", "box.", "\$text", "{text", "e.message")) {
                    assertFalse("$name logs $leak: $call", leak in call)
                }
                // A whole exception may quote what it failed on: only these two, neither about the box.
                if (call.endsWith(", e")) assertTrue("$name logs an exception: $call", call in exceptionLogs)
            }
        }
    }

    @Test
    fun `the log guard reads a Log call over several lines`() {
        val source = "x()\n        Log.w(\n            TAG,\n            \"Kept: ${'$'}{box.transcript} (${'$'}{n})\",\n        )\n    Log.i(TAG, \"one line\")"
        assertEquals(listOf("TAG, \"Kept: ${'$'}{box.transcript} (${'$'}{n})\"", "TAG, \"one line\""), logCalls(source))
    }

    /**
     * Each Log call's arguments, from "Log.x(" to its matching ")" however many lines it spans, with
     * whitespace collapsed and a trailing comma dropped. Parentheses inside its strings must pair up.
     */
    private fun logCalls(source: String): List<String> =
        Regex("""\bLog\.(v|d|i|w|e|wtf|println)\(""").findAll(source).map { m ->
            var depth = 1
            var i = m.range.last + 1
            while (depth > 0) {
                when (source[i]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                i++
            }
            source.substring(m.range.last + 1, i - 1).replace(Regex("""\s+"""), " ").trim().trimEnd(',').trim()
        }.toList()

    @Test
    fun `a write that fails keeps nothing, says so, and logs only its class`() {
        val blocker = tmp.newFile("blocker") // a file where the directory should be
        val kept = KeptBoxText(File(blocker, "kept-box-text.json"))
        assertFalse(runBlocking { kept.keep(text, null) })
        assertFalse(File(blocker, "kept-box-text.json").exists())
        assertFalse(File(blocker, "kept-box-text.json.tmp").exists())
        val leaks = ShadowLog.getLogs().filter { "gęślą" in it.msg.orEmpty() }
        assertTrue(leaks.isEmpty())
        assertTrue(ShadowLog.getLogsForTag("KeptBoxText").isNotEmpty())
    }

    @Test
    fun `a hand-over lets the next screen of the process take the copy, after the write before it`() {
        val process = KeptBoxText(file)
        keep(process, text, null)
        process.handOver()
        assertEquals(text, runBlocking { process.takeOnce() }?.text)
        assertNull("once", runBlocking { process.takeOnce() })
    }
}
