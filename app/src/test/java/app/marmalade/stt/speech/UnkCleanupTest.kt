package app.marmalade.stt.speech

import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `<unk>` never reaches the user (#105): the engines' recorded Finals on FLEURS el, uk and ru
 * (`src/test/resources/unk/fleurs-finals.tsv`) through the app's text path, the transcriber's
 * [offlineEngineText] and then `:textproc`, as a Final and as a partial.
 */
class UnkCleanupTest {

    private data class Final(val engineId: String, val language: String, val text: String)

    private val finals: List<Final> =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("unk/fleurs-finals.tsv")) { "missing unk/fleurs-finals.tsv" }
            .bufferedReader().readLines().filterNot { it.startsWith("#") }
            .map { line -> line.split('\t').let { Final(it[0], it[1], it[2]) } }

    private fun pipeline(f: Final): TextPipeline {
        val engine = checkNotNull(SttEngineCatalog.byId(f.engineId))
        return TextPipeline(TextProcConfig(language = f.language, recognizer = engine.family.recognizer))
    }

    private fun engineText(f: Final) = offlineEngineText(f.text, checkNotNull(SttEngineCatalog.byId(f.engineId)).unkIsFinalSigma)

    @Test
    fun `no unk or leftover spacing in any Final or partial`() {
        assertEquals(167, finals.size)
        for (f in finals) {
            val p = pipeline(f)
            for (shown in listOf(p.process(engineText(f)).insert, p.cleanPartial(engineText(f)))) {
                assertFalse("${f.engineId}: $shown", "<unk>" in shown || "<|" in shown)
                assertFalse("${f.engineId}: $shown", "  " in shown || shown != shown.trim())
            }
            // A Final's spacing before punctuation is tidied too.
            assertFalse(f.text, Regex(" [,.;:!?]").containsMatchIn(p.process(engineText(f)).insert))
        }
    }

    @Test
    fun `the final sigma is restored before the cleanup strips unk`() {
        val greek = finals.filter { it.language == "el" }
        // The transcriber keeps every other <unk> for the cleanup: it doesn't strip them itself.
        assertEquals("Α<unk>ρα ως", offlineEngineText("Α<unk>ρα ω<unk>", unkIsFinalSigma = true))
        var restored = 0
        for (f in greek) {
            val sigmas = engineText(f).count { it == 'ς' }
            restored += sigmas - f.text.count { it == 'ς' }
            // Every ς the transcriber wrote reaches the user.
            assertEquals(f.text, sigmas, pipeline(f).process(engineText(f)).insert.count { it == 'ς' })
        }
        // 251 of Ultra's 253 (one of them before a second <unk>) and all 262 of Canary's are word-final.
        assertEquals(251 + 262, restored)
        // The other order, cleanup first, would leave the words without them.
        val f = greek.first { it.engineId == SttEngineCatalog.PARAKEET_ULTRA }
        val cleanedFirst = offlineEngineText(pipeline(f).cleanPartial(f.text), unkIsFinalSigma = true)
        assertTrue(cleanedFirst.count { it == 'ς' } < engineText(f).count { it == 'ς' })
    }
}
