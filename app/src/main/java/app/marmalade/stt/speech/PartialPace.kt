package app.marmalade.stt.speech

/**
 * How fast one engine decodes on this phone, learnt from its own decodes, so
 * [StreamingSession] can size live partials to a time budget (#201). One per
 * engine instance ([SttEngines.create]), shared by its sessions (one at a
 * time), so a later session starts from what earlier ones measured.
 *
 * A partial decode can't be interrupted, so a Final whose segment closes
 * while one runs waits for it. A fixed window ([StreamingSession.PARTIAL_WINDOW_SAMPLES],
 * 6 s) bounds that wait for engines whose decode time hardly grows with the
 * audio's length (Whisper's fixed window) or is small (Parakeet), but Cohere
 * Transcribe's encoder is linear in length and the 2B's is 4x the Nano's. With
 * a budget, each partial decodes at most the audio this phone decodes in about
 * that time: the window shrinks on slow phones, down to [MIN_WINDOW_SAMPLES],
 * and when even that would take longer twice in a row, partials stop until a
 * decode is fast enough again (a Final, a speculative decode: every decode
 * counts).
 *
 * The pace is the latest decode's time per sample, fixed costs included,
 * from decodes of at least [MIN_MEASURED_SAMPLES]: a little pessimistic, so
 * the window errs short. Thread-safe enough for its use: written and read on
 * the session's consumer thread, and sessions don't overlap.
 */
class PartialPace {
    @Volatile
    private var msPerSample = Double.NaN

    @Volatile
    private var previousMsPerSample = Double.NaN

    /** A decode of [samples] took [decodeMs]. Short decodes are ignored: their fixed costs would dominate. */
    fun record(decodeMs: Long, samples: Int) {
        if (samples < MIN_MEASURED_SAMPLES || decodeMs <= 0) return
        previousMsPerSample = msPerSample
        msPerSample = decodeMs.toDouble() / samples
    }

    /** The audio this phone decodes in [budgetMs] at the latest pace; NaN pace (nothing measured): unbounded. */
    private fun fits(budgetMs: Long, pace: Double): Double = if (pace.isNaN()) Double.POSITIVE_INFINITY else budgetMs / pace

    /**
     * The most audio one partial may decode under [budgetMs]: what fits it at
     * the latest pace, within [MIN_WINDOW_SAMPLES]..[maxSamples].
     */
    fun windowSamples(budgetMs: Long, maxSamples: Int = StreamingSession.PARTIAL_WINDOW_SAMPLES): Int =
        fits(budgetMs, msPerSample).coerceIn(MIN_WINDOW_SAMPLES.toDouble(), maxSamples.toDouble()).toInt()

    /** Partials are off under [budgetMs]: the last two measured decodes both say [MIN_WINDOW_SAMPLES] takes longer. */
    fun tooSlow(budgetMs: Long): Boolean =
        fits(budgetMs, msPerSample) < MIN_WINDOW_SAMPLES && fits(budgetMs, previousMsPerSample) < MIN_WINDOW_SAMPLES

    /** The latest pace in ms of decode per second of audio, 0 before any (for the session's log). */
    val msPerSecond: Long get() = if (msPerSample.isNaN()) 0 else (msPerSample * MIC_SAMPLE_RATE).toLong()

    companion object {
        /** Decodes shorter than this (1.5 s) don't set the pace. */
        const val MIN_MEASURED_SAMPLES = 24_000

        /**
         * The shortest partial window (4 s). A long utterance's partials commit
         * the text up to a quiet point 2.5-0.5 s before the end
         * ([StreamingSession.PARTIAL_CUT_FROM_END]), so a shorter window would
         * commit pieces of a second or two, split mid-phrase.
         */
        const val MIN_WINDOW_SAMPLES = 64_000
    }
}
