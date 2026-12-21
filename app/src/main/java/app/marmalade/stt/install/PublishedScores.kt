package app.marmalade.stt.install

/**
 * Published accuracy for engine and language pairs nobody measured on the
 * app's pipeline (#227 Q2, Max 2026-12-20): an untested language shows "?"
 * on the meters, but where a model card, paper or official benchmark
 * publishes a figure for that engine and language, the bars use it, mapped
 * on the same thresholds as [EngineQuality.SCORES]. The UI doesn't tell the
 * two apart; [source] keeps the citation. Only the meters read these: the
 * recommender goes by our own measurements.
 *
 * The figures come from data-curator#236 (`research/` there). Only FLEURS
 * figures go in until Max says other test sets count (the head relays it):
 * Common Voice and LibriSpeech run easier than FLEURS. PublishedScoresTest
 * checks every row carries its citation, is on FLEURS, and fills a pair
 * SCORES doesn't have.
 */
object PublishedScores {

    /**
     * One published figure: [error] in percent, a word error rate, or a
     * character error rate where [characters] (the languages written without
     * spaces); on [testSet]; from [source] (a model-card URL with its
     * revision, or a paper and table); for [checkpoint], the weights it was
     * measured on (the app ships quantized files checked lossless against them).
     */
    data class Published(
        val error: Double,
        val characters: Boolean,
        val testSet: String,
        val source: String,
        val checkpoint: String,
    )

    /** Engine id → language code → its published figure. None have arrived yet (data-curator#236). */
    val ROWS: Map<String, Map<String, Published>> = emptyMap()

    /**
     * [engineId]'s stars in [language] from its published figure, or null:
     * on [EngineQuality.stars]' scale (and near-best floor) where SCORES has
     * the language, else on the scale its metric goes by.
     */
    fun stars(engineId: String, language: String): Int? {
        val row = ROWS[engineId]?.get(language) ?: return null
        if (language in EngineQuality.SCORES) return EngineQuality.stars(language, row.error)
        return when {
            row.characters -> EngineQuality.cerStars(row.error)
            language == "en" -> EngineQuality.englishStars(row.error)
            else -> EngineQuality.fleursStars(row.error)
        }
    }
}
