package app.marmalade.stt.install

/** Release builds know no debug-only engines (see `src/debug`'s DebugEngines, #110). */
internal object DebugEngines {
    val engines: List<SttEngineDescriptor> = emptyList()
    val listed: List<SttEngineDescriptor> = emptyList()
}
