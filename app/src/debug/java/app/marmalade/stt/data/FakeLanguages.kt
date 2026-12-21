package app.marmalade.stt.data

import java.io.IOException

/**
 * The phone's languages, as the setup guide reads them (#103, #244). Debug
 * builds can fake them to show a persona's screens on the emulator:
 * `adb shell setprop debug.marmalade.languages "app=fr;system=en-US,ja-JP;keyboards=en-US,iw_IL"`
 * (each part optional, tags comma-separated); an empty value gives the real
 * ones back. Release builds never fake them (`src/release`).
 */
internal object FakeLanguages {

    private const val FAKE_PROP = "debug.marmalade.languages"

    fun signals(): LanguageSignals? = fake()?.let(::parse)

    internal fun parse(spec: String): LanguageSignals {
        val parts = spec.split(';').associate { it.substringBefore('=').trim() to tags(it.substringAfter('=', "")) }
        return LanguageSignals(
            app = parts["app"].orEmpty(),
            system = parts["system"].orEmpty(),
            keyboards = parts["keyboards"].orEmpty(),
        )
    }

    private fun tags(list: String) = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun fake(): String? = try {
        ProcessBuilder("getprop", FAKE_PROP).start().inputStream.bufferedReader().use { it.readText().trim() }
            .ifEmpty { null }
    } catch (e: IOException) {
        null
    }
}
