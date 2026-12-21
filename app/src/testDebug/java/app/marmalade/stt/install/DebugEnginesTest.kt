package app.marmalade.stt.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Debug-only candidates (#110): reachable by id for the installer and the bench, listed nowhere. */
class DebugEnginesTest {

    @Test
    fun debugEnginesAreFoundByIdButListedNowhere() {
        for (d in DebugEngines.engines) {
            assertEquals(d, SttEngineCatalog.byId(d.id))
            assertTrue(d !in SttEngineCatalog.engines)
            assertTrue(d !in SttEngineCatalog.visibleTo(showDeveloper = true))
        }
        assertEquals(DebugEngines.engines.size, DebugEngines.engines.map { it.id }.toSet().size)
        // Listed only in a -PlistDebugEngines build, which unit tests never are.
        assertEquals(emptyList<SttEngineDescriptor>(), DebugEngines.listed)
        // No id clash with a shipped engine, which byId would shadow.
        assertTrue(DebugEngines.engines.none { d -> SttEngineCatalog.engines.any { it.id == d.id } })
    }

    @Test
    fun everyCandidateHasItsFamilysFilesHashedAndSized() = DebugEngines.engines.filter {
        (it.family == EngineFamily.NEMO_TRANSDUCER || it.family == EngineFamily.CANARY)
    }.forEach { d ->
        // A NeMo transducer from the Parakeet family, or a 4-bit Canary 1B v2 (#114).
        val base = SttEngineCatalog.byId(if (d.family == EngineFamily.CANARY) SttEngineCatalog.CANARY_1B_V2 else SttEngineCatalog.PARAKEET_ULTRA)!!
        assertEquals(base.family, d.family)
        assertEquals(base.files.map { it.role }.sorted(), d.files.map { it.role }.sorted())
        for (f in d.files) {
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(f.name, f.sizeBytes > 0)
            assertTrue(f.name, f.url.endsWith("/${d.id}-${f.name}"))
        }
        // The base engine's vocabulary, unchanged.
        assertEquals(base.file(FileRole.TOKENS).sha256, d.file(FileRole.TOKENS).sha256)
    }

    /** #206: the Chinese candidates left (X-ASR shipped, #234), each in its family's file layout, with the chunk its streaming export was made for. */
    @Test
    fun chineseCandidatesHaveTheirFamilysFilesHashedAndSized() {
        val expected = mapOf(
            DebugEngines.PARAFORMER_ZH to (EngineFamily.STREAMING_PARAFORMER to 600),
            DebugEngines.AUDEN_ZH_EN to (EngineFamily.TRANSDUCER to null),
        )
        val roles = mapOf(
            EngineFamily.STREAMING_PARAFORMER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS),
            EngineFamily.TRANSDUCER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.TOKENS),
        )
        for ((id, familyAndChunk) in expected) {
            val d = SttEngineCatalog.byId(id)!!
            assertEquals(id, familyAndChunk.first, d.family)
            assertEquals(id, familyAndChunk.second, d.chunkMs)
            assertEquals(id, d.family.streaming, d.chunkMs != null)
            assertEquals(id, roles.getValue(d.family).sorted(), d.files.map { it.role }.sorted())
            assertEquals(listOf("zh", "en"), d.languages)
            for (f in d.files) {
                assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue(f.name, f.sizeBytes > 0)
                assertTrue(f.name, f.url.endsWith("/${d.id}-${f.name}"))
            }
        }
    }

    /** #245: the small Turkish candidate left (kulak shipped, #259) in its family's file layout, with its streaming export's chunk. */
    @Test
    fun turkishCandidatesHaveTheirFamilysFilesHashedAndSized() {
        val expected = mapOf(
            DebugEngines.MIHU_TR to (EngineFamily.STREAMING_TRANSDUCER to 320),
        )
        for ((id, familyAndChunk) in expected) {
            val d = SttEngineCatalog.byId(id)!!
            assertEquals(id, familyAndChunk.first, d.family)
            assertEquals(id, familyAndChunk.second, d.chunkMs)
            assertEquals(id, listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.TOKENS).sorted(), d.files.map { it.role }.sorted())
            assertEquals(listOf("tr"), d.languages)
            for (f in d.files) {
                assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue(f.name, f.sizeBytes > 0)
                // An unpublished tag: nothing downloads mihu's files (its licence is Max's call).
                assertTrue(f.name, f.url.endsWith("/unpublished/${d.id}-${f.name}"))
            }
        }
    }

    /**
     * #199: Cohere Transcribe 2's engines, files pinned and each under GitHub's 2 GiB asset limit: the Nano released
     * (#202), the 2B a candidate here while [SttEngineCatalog.OFFER_COHERE_2] is off, and its 4-bit build (#230; the Nano's
     * 4/8-bit encoder shipped, #240).
     */
    @Test
    fun cohereEnginesAreEncoderDecoderTokensWithAutoDetect() {
        val ids = listOf(SttEngineCatalog.COHERE_2_NANO, SttEngineCatalog.COHERE_2, DebugEngines.COHERE_2_Q4)
        assertEquals(!SttEngineCatalog.OFFER_COHERE_2, DebugEngines.engines.any { it.id == SttEngineCatalog.COHERE_2 })
        val tokens = mutableSetOf<String>()
        for (id in ids) {
            val d = SttEngineCatalog.byId(id)!!
            assertEquals(EngineFamily.COHERE_TRANSCRIBE, d.family)
            // #201: live partials, sized to this phone's pace.
            assertEquals(true, d.livePartials)
            assertEquals(SttEngineCatalog.COHERE_PARTIAL_BUDGET_MS, d.partialBudgetMs)
            assertEquals(listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS), d.files.map { it.role }.filter { it != FileRole.EXTERNAL_DATA })
            assertEquals(listOf("encoder.onnx", "decoder.onnx", "tokens.txt"), listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS).map { d.file(it).name })
            for (f in d.files) {
                assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue(f.name, f.sizeBytes in 1 until (1L shl 31))
                assertTrue(f.name, f.url.endsWith("/${d.id}-${f.name}"))
            }
            // ONNX Runtime opens the external data by the names the graph records: encoder.onnx.data, .data1, ...
            d.files.filter { it.role == FileRole.EXTERNAL_DATA }.forEachIndexed { i, f ->
                assertEquals("encoder.onnx.data" + (if (i == 0) "" else "$i"), f.name)
            }
            val options = d.languageOptions!!
            assertEquals(LanguageOptions.AUTO, options.default)
            assertEquals(listOf(LanguageOptions.AUTO) + d.languages, options.codes)
            assertEquals(14, d.languages.size)
            tokens += d.file(FileRole.TOKENS).sha256
        }
        // One vocabulary for both sizes.
        assertEquals(1, tokens.size)
        assertEquals(2, SttEngineCatalog.byId(SttEngineCatalog.COHERE_2)!!.files.count { it.role == FileRole.EXTERNAL_DATA })
        // The 4-bit build fits where the 2B's int8 files don't: no RAM gate of its own.
        assertEquals(null, SttEngineCatalog.byId(DebugEngines.COHERE_2_Q4)!!.minTotalMemBytes)
    }
}
