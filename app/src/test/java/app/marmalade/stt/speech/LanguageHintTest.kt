package app.marmalade.stt.speech

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The language hints must reach each model in the form it reads. */
class LanguageHintTest {
    /** Qwen3-ASR takes names, not codes: a code without a name would silently fall back to auto. */
    @Test
    fun everyQwenLanguageOptionHasAName() {
        val qwen3 = SttEngineCatalog.engines.filter { it.family == EngineFamily.QWEN3_ASR }
        assertTrue(qwen3.isNotEmpty())
        for (engine in qwen3) {
            for (code in engine.languageOptions!!.codes - LanguageOptions.AUTO) {
                assertTrue("${engine.id}: $code", code in QWEN3_LANGUAGE_NAMES)
            }
        }
        // One name for each of its 30 languages (#88), and only those.
        assertEquals(EngineLanguages.QWEN3, QWEN3_LANGUAGE_NAMES.keys)
    }

    /**
     * sherpa-onnx v1.13.8's Whisper language codes (offline-whisper-model-config.cc,
     * GetAllWhisperLanguageCodes). Its decoder exits the process on any other code.
     */
    @Test
    fun everyWhisperLanguageOptionIsAWhisperCode() {
        val whisperCodes = setOf(
            "hi", "cy", "oc", "so", "fr", "az", "eu", "ba", "no", "as", "nl", "bn", "es", "ml", "km", "mk", "sq",
            "mt", "et", "ms", "tr", "bg", "ps", "br", "ht", "tt", "tk", "la", "de", "ur", "ro", "fa", "uk", "mg",
            "lo", "sr", "yo", "id", "da", "pt", "nn", "sn", "sa", "sd", "gl", "ja", "pl", "ru", "ko", "ne", "kn",
            "zh", "be", "ca", "el", "it", "hu", "lt", "ta", "is", "jw", "fi", "bo", "sv", "mi", "hr", "bs", "yi",
            "sk", "lv", "af", "vi", "ha", "mn", "cs", "sl", "pa", "su", "ka", "ln", "lb", "sw", "en", "tl", "hy",
            "te", "he", "my", "haw", "fo", "kk", "si", "tg", "th", "ar", "am", "mr", "uz", "gu",
        )
        val whisper = SttEngineCatalog.engines.filter { it.family == EngineFamily.WHISPER && it.languageOptions != null }
        assertTrue(whisper.isNotEmpty())
        for (engine in whisper) {
            for (code in engine.languageOptions!!.codes - LanguageOptions.AUTO) {
                val sent = WHISPER_LANGUAGE_CODES[code] ?: code
                assertTrue("${engine.id}: $code -> $sent", sent in whisperCodes)
            }
            // Detecting among the user's languages (#247) names any language it is offered for, hint or not.
            for (code in EngineLanguages.of(engine)) {
                val sent = languageSetOption(engine, listOf(code))
                assertTrue("${engine.id}: $code -> $sent", sent in whisperCodes)
            }
        }
    }

    @get:Rule
    val dir = TemporaryFolder()

    /**
     * #208: GigaAM Multilingual hears a hint through its encoder graph for that language
     * (`encoder.<code>.int8.onnx`); on auto-detect, and in a language without one, through the
     * auto-slot `encoder.int8.onnx`. Checked on [OfflineLoadPlan.of]'s recognizer config, which
     * `load` builds the recognizer from. Every hint has its graph.
     */
    @Test
    fun gigaamMultilingualRunsTheEncoderGraphOfItsHint() {
        val ml = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_MULTILINGUAL)!!
        val modelDir = dir.root
        ml.files.forEach { File(modelDir, it.name).createNewFile() }
        fun encoder(language: String) =
            File(OfflineLoadPlan.of(ml, modelDir, language, 1, OrtTuning.DEFAULT).config.modelConfig.transducer.encoder).name
        val hints = ml.languageOptions!!.codes - LanguageOptions.AUTO
        assertEquals(hints.map { "encoder.$it.int8.onnx" }, hints.map(::encoder))
        assertEquals("encoder.kk.int8.onnx", encoder(SpeechPrefs().languageFor(ml, "kk-KZ")))
        assertEquals("encoder.int8.onnx", encoder(LanguageOptions.AUTO))
        assertEquals("encoder.int8.onnx", encoder("pl"))
        // The decoder and joiner don't change with the hint.
        val config = OfflineLoadPlan.of(ml, modelDir, "kk", 1, OrtTuning.DEFAULT).config.modelConfig.transducer
        assertEquals("decoder.int8.onnx" to "joiner.int8.onnx", File(config.decoder).name to File(config.joiner).name)
        // Other engines have no such graphs.
        assertNull(languageEncoder(SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_V4)!!, "ru"))
    }

    /**
     * #173: Indonesian reaches Whisper turbo as "id", whether the user chose it or a caller's
     * EXTRA_LANGUAGE asked for it. Without the hint turbo detects, and took Indonesian for
     * Icelandic in background speech (#172).
     */
    @Test
    fun indonesianReachesTurboAsItsHint() {
        val turbo = SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO)!!
        fun sent(prefs: SpeechPrefs) =
            offlineModelConfig(turbo, { role -> "/models/${turbo.id}/${role.name}" }, prefs.languageFor(turbo, "en-US")).whisper.language
        assertEquals("id", sent(SpeechPrefs(recognitionLanguage = "id")))
        assertEquals("id", sent(SpeechPrefs().forRequestLanguage("id-ID")))
        // On Auto too, for someone who speaks only Indonesian (#247).
        assertEquals("id", offlineModelConfig(turbo, { "/m/${it.name}" }, SpeechPrefs().languageFor(turbo, "id-ID")).whisper.language)
    }

    /**
     * Nemotron 3.5's prompt_dictionary keys, for the hint codes, as read from
     * the 2026-06-11 export's encoder metadata (the keys for its 28
     * languages; re-read 2026-09-27 for #27). "ja", "zh" and "vi" are not keys.
     */
    @Test
    fun everyNemotronLanguageOptionIsAPromptKey() {
        val promptKeys = setOf(
            "en", "es", "fr", "it", "pt", "nl", "de", "tr", "ru", "ar", "hi", "ja-JP", "ko", "vi-VN", "uk", "pl",
            "sv", "cs", "nb", "da", "bg", "fi", "hr", "sk", "zh-CN", "hu", "ro", "et",
        )
        for (engine in SttEngineCatalog.engines.filter { it.family == EngineFamily.STREAMING_TRANSDUCER }) {
            for (code in (engine.languageOptions?.codes ?: emptyList()) - LanguageOptions.AUTO) {
                val key = NEMOTRON_LANGUAGE_KEYS[code] ?: code
                assertTrue("${engine.id}: $code -> $key", key in promptKeys)
            }
        }
    }
}
