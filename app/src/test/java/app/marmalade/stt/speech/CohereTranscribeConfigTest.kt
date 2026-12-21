package app.marmalade.stt.speech

import app.marmalade.stt.R
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.FileRole
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.textproc.Recognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** Cohere Transcribe 2's family (#199, sherpa patch 0013): what sherpa-onnx is given, and what the rest of the app assumes. */
class CohereTranscribeConfigTest {

    private val cohere = SttEngineDescriptor(
        id = "cohere",
        displayName = "Cohere",
        description = R.string.app_name,
        family = EngineFamily.COHERE_TRANSCRIBE,
        languages = listOf("en", "de"),
        licenseId = "Apache-2.0",
        licenseKey = "cohere",
        files = listOf(
            ModelFile(FileRole.ENCODER, "encoder.onnx", "u", "0", 1),
            ModelFile(FileRole.EXTERNAL_DATA, "encoder.onnx.data", "u", "0", 1),
            ModelFile(FileRole.DECODER, "decoder.onnx", "u", "0", 1),
            ModelFile(FileRole.TOKENS, "tokens.txt", "u", "0", 1),
        ),
    )

    @Test
    fun `encoder, decoder and tokens go to sherpa's Cohere config, the language as given`() {
        val config = offlineModelConfig(cohere, { role -> "/m/${role.name}" }, "de")
        assertEquals("/m/ENCODER", config.cohereTranscribe.encoder)
        assertEquals("/m/DECODER", config.cohereTranscribe.decoder)
        assertEquals("/m/TOKENS", config.tokens)
        assertEquals("de", config.cohereTranscribe.language)
        // sherpa picks the model by which config is filled in: the others stay empty.
        assertEquals("", config.whisper.encoder)
        assertEquals("", config.canary.encoder)
        assertEquals("", config.transducer.encoder)
        assertEquals("", config.modelType)
        // "" is auto-detect for v2 (patch 0013), passed on as it is.
        assertEquals("", offlineModelConfig(cohere, { role -> "/m/${role.name}" }, "").cohereTranscribe.language)
    }

    @Test
    fun `the external weights must be installed but are nobody's lookup`() {
        val dir = Files.createTempDirectory("cohere").toFile()
        try {
            listOf("encoder.onnx", "decoder.onnx", "tokens.txt").forEach { File(dir, it).writeText("x") }
            assertThrows(FileNotFoundException::class.java) { modelFilePaths(cohere, dir) }
            File(dir, "encoder.onnx.data").writeText("x")
            assertEquals(File(dir, "encoder.onnx.data"), modelFilePaths(cohere, dir)[FileRole.EXTERNAL_DATA])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `every external-data part is checked, not only the last one`() {
        val split = cohere.copy(
            files = cohere.files + ModelFile(FileRole.EXTERNAL_DATA, "encoder.onnx.data1", "u", "0", 1),
        )
        val dir = Files.createTempDirectory("cohere").toFile()
        try {
            listOf("encoder.onnx", "encoder.onnx.data1", "decoder.onnx", "tokens.txt").forEach { File(dir, it).writeText("x") }
            val e = assertThrows(FileNotFoundException::class.java) { modelFilePaths(split, dir) }
            assertEquals(true, e.message!!.contains(": encoder.onnx.data (in "))
            File(dir, "encoder.onnx.data").writeText("x")
            modelFilePaths(split, dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** #209: patch 0013's stream option, on every decode (Finals and live partials go through the same transcribe). */
    @Test
    fun `the stream option is clean mode by default, verbatim only when asked`() {
        assertEquals(mapOf("transcript_mode" to "clean"), offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "de", 10.0))
        assertEquals(mapOf("transcript_mode" to "clean"), offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "", 1.0))
        assertEquals(
            mapOf("transcript_mode" to "verbatim"),
            offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "en", 10.0, cohereVerbatim = true),
        )
        // Other families take no such option, whatever the flag.
        assertEquals(emptyMap<String, String>(), offlineStreamOptions(EngineFamily.NEMO_TRANSDUCER, "en", 10.0, cohereVerbatim = true))
        assertEquals(emptyMap<String, String>(), offlineStreamOptions(EngineFamily.CANARY, "en", 10.0, cohereVerbatim = false))
    }

    @Test
    fun `no phantom list, and Parakeet's thread scaling`() {
        assertEquals(Recognizer.OTHER, EngineFamily.COHERE_TRANSCRIBE.recognizer)
        assertEquals(false, EngineFamily.COHERE_TRANSCRIBE.streaming)
        for (t in 2..4) {
            assertEquals(
                SpeedBudget.threadPenalty(EngineFamily.NEMO_TRANSDUCER, t),
                SpeedBudget.threadPenalty(EngineFamily.COHERE_TRANSCRIBE, t),
                0.0,
            )
        }
    }
}
