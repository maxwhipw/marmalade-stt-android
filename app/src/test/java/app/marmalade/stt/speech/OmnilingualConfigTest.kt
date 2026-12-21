package app.marmalade.stt.speech

import app.marmalade.stt.R
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.FileRole
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.textproc.Recognizer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Omnilingual ASR's CTC family (#180): what sherpa-onnx is given, and what the rest of the app assumes. */
class OmnilingualConfigTest {

    private val omni = SttEngineDescriptor(
        id = "omni",
        displayName = "Omni",
        description = R.string.app_name,
        family = EngineFamily.OMNILINGUAL_CTC,
        languages = listOf("ta"),
        licenseId = "Apache-2.0",
        licenseKey = "omni",
        files = listOf(
            ModelFile(FileRole.ENCODER, "model.int8.onnx", "u", "0", 1),
            ModelFile(FileRole.TOKENS, "tokens.txt", "u", "0", 1),
        ),
    )

    @Test
    fun `the graph goes to sherpa's omnilingual config and nothing else`() {
        val config = offlineModelConfig(omni, { role -> "/m/${role.name}" }, "")
        assertEquals("/m/ENCODER", config.omnilingual.model)
        assertEquals("/m/TOKENS", config.tokens)
        // sherpa picks the model by which config is filled in: the others stay empty.
        assertEquals("", config.nemo.model)
        assertEquals("", config.transducer.encoder)
        assertEquals("", config.whisper.encoder)
        assertEquals("", config.modelType)
        // A language changes nothing: the CTC head takes none.
        assertEquals(config, offlineModelConfig(omni, { role -> "/m/${role.name}" }, "ta"))
    }

    @Test
    fun `no stream options, no phantom list, and Parakeet's thread scaling`() {
        assertEquals(emptyMap<String, String>(), offlineStreamOptions(EngineFamily.OMNILINGUAL_CTC, "ta", 10.0))
        assertEquals(Recognizer.OTHER, EngineFamily.OMNILINGUAL_CTC.recognizer)
        assertEquals(false, EngineFamily.OMNILINGUAL_CTC.streaming)
        for (t in 2..4) {
            assertEquals(
                SpeedBudget.threadPenalty(EngineFamily.NEMO_CTC, t),
                SpeedBudget.threadPenalty(EngineFamily.OMNILINGUAL_CTC, t),
                0.0,
            )
        }
    }
}
