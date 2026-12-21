package app.marmalade.stt.data

/** Release builds read the phone's real languages only; debug builds can fake them (`src/debug`). */
internal object FakeLanguages {
    fun signals(): LanguageSignals? = null
}
