package app.marmalade.stt.notices

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the notices check can run from (#190), read from the sources: only
 * the app's own screens (the Dictate tab and Settings), never the voice
 * keyboard, the speech popup, the RecognitionService or a background job.
 * Dictation stays offline.
 */
class NoticesReachSourceTest {

    private val sources = listOf("src/main/java", "src/debug/java")
        .flatMap { File(it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }

    /** The files whose code (comment lines left out) matches [pattern], as paths under the package root. */
    private fun users(pattern: Regex) = sources.filter { f -> pattern.containsMatchIn(code(f)) }
        .map { it.invariantSeparatorsPath.substringAfter("java/app/marmalade/stt/") }.sorted()

    private fun code(f: File) = f.readLines()
        .filterNot { it.trimStart().let { l -> l.startsWith("//") || l.startsWith("*") || l.startsWith("/*") } }
        .joinToString("\n")

    @Test
    fun theSourcesAreThere() {
        assertTrue(sources.size > 100)
    }

    @Test
    fun onlyTheViewModelRunsTheCheck() {
        assertEquals(
            listOf("notices/NoticeChecker.kt", "ui/screen/NoticesViewModel.kt"),
            users(Regex("""\bNoticeChecker\b""")),
        )
        assertEquals(listOf("notices/NoticeChecker.kt"), users(Regex("""\bNoticeFetcher\(""")))
    }

    @Test
    fun onlyTheAppsOwnScreensShowIt() {
        assertEquals(
            listOf("ui/screen/DictateScreen.kt", "ui/screen/NoticeCards.kt", "ui/screen/SettingsScreen.kt"),
            users(Regex("""\b(NoticesSlot|NoticesSettingRow|NoticesViewModel)\(""")).filter { it != "ui/screen/NoticesViewModel.kt" },
        )
        // Both behind the debug flag until Max has seen the captures.
        for (screen in listOf("DictateScreen.kt", "SettingsScreen.kt")) {
            val text = File("src/main/java/app/marmalade/stt/ui/screen/$screen").readText()
            assertTrue(screen, Regex("""if \(BuildConfig\.NOTICES_UI\b[^\n]*\) Notices(Slot|SettingRow)\(\)""").containsMatchIn(text))
        }
    }

    @Test
    fun noServiceOrKeyboardCodeTouchesNotices() {
        val offline = listOf("ime/", "recognizer/", "speech/", "install/", "benchmark/")
        val hits = users(Regex("""app\.marmalade\.stt\.notices|\bNotice(Checker|Fetcher|Settings)\b"""))
            .filter { path -> offline.any { path.startsWith(it) } }
        assertEquals(emptyList<String>(), hits)
        // Debug code may seed the stored state for captures (NoticesSeedActivity), never fetch.
        assertEquals(emptyList<String>(), users(Regex("""\bNotice(Checker|Fetcher)\b""")).filter { it.startsWith("debug/") })
    }

    @Test
    fun noBackgroundJob() {
        assertFalse("WorkManager", File("gradle.lockfile").readText().contains("androidx.work:"))
        assertEquals(emptyList<String>(), users(Regex("""AlarmManager|JobScheduler|WorkManager""")))
    }
}
