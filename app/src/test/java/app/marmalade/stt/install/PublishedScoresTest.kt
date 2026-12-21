package app.marmalade.stt.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #227 Q2: published figures fill "?" pairs only, each with its citation, FLEURS only until Max says otherwise. */
class PublishedScoresTest {

    @Test
    fun `every published row is cited, on FLEURS, and fills a pair we never measured`() {
        for ((engineId, rows) in PublishedScores.ROWS) {
            val engine = SttEngineCatalog.byId(engineId)
            assertTrue("$engineId isn't in the catalog", engine != null)
            for ((language, row) in rows) {
                val what = "$engineId $language"
                // English stars are on the mean of four test sets (EngineQuality.englishStars), not FLEURS alone.
                assertTrue("$what: no English rows", language != "en")
                assertTrue("$what: offered there", EngineLanguages.supports(engine!!, language))
                assertNull("$what: we measured it, so ours counts", EngineQuality.error(engineId, language))
                assertTrue("$what: the source (URL with revision, or paper and table)", row.source.isNotBlank())
                assertTrue("$what: the checkpoint it was measured on", row.checkpoint.isNotBlank())
                assertEquals("$what: FLEURS only until Max says other sets count", "FLEURS", row.testSet)
                assertTrue("$what: an error rate in percent", row.error in 0.0..100.0)
                EngineQuality.SCORES[language]?.let { scores ->
                    assertEquals("$what: the same metric as our rows there", scores.characters, row.characters)
                }
            }
        }
    }

    @Test
    fun `an engine nobody published for has no stars from here`() {
        assertNull(PublishedScores.stars(SttEngineCatalog.WHISPER_TURBO, "ca"))
    }
}
