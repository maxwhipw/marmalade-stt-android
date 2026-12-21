package app.marmalade.stt.install

import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.speech.OrtTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shipped catalog is what the installer trusts blindly: a typo in a hash,
 * an unpinned `/main/` URL or a file name that escapes its directory would
 * only show up on a user's phone.
 */
class SttEngineCatalogTest {

    private val engines = SttEngineCatalog.engines

    private companion object {
        const val OUR_RELEASES = "https://github.com/maxwhipw/marmalade-stt-engines/releases/download/"
        val GRAPH_ROLES = setOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.CONV_FRONTEND)
    }

    @Test
    fun idsAreUniqueAndSafeAsDirectoryNames() {
        assertTrue(engines.isNotEmpty())
        assertEquals(engines.size, engines.map { it.id }.toSet().size)
        engines.forEach { assertTrue("bad id ${it.id}", it.id.matches(Regex("[a-z0-9][a-z0-9-]*"))) }
        assertTrue(SttEngineCatalog.default in engines)
        engines.forEach { assertEquals(it, SttEngineCatalog.byId(it.id)) }
    }

    /** An engine's file sets: its download, and the previous set older versions installed (#78) if any. */
    private fun SttEngineDescriptor.fileSets(): List<List<ModelFile>> = listOfNotNull(files, previousFiles.ifEmpty { null })

    private fun tagOf(f: ModelFile) = f.url.substringAfter(OUR_RELEASES).substringBefore('/')

    @Test
    fun everyFileIsPinnedHashedAndSized() {
        for (engine in engines) for (set in engine.fileSets()) {
            assertTrue(set.isNotEmpty())
            assertEquals(set.size, set.map { it.name }.toSet().size)
            for (f in set) {
                val where = "${engine.id}/${f.name}"
                assertTrue("$where name", f.name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")))
                assertTrue("$where sha256", f.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue("$where size", f.sizeBytes > 0)
                assertTrue("$where https", f.url.startsWith("https://"))
                assertTrue("$where not /main/", !f.url.contains("/main/"))
                // Every file is a release asset of our engines repo (#39, #75): pinned by
                // release tag, named `<engine id>-<name>`. No download goes to Hugging Face.
                assertTrue("$where is on our engines repo", f.url.startsWith(OUR_RELEASES))
                assertTrue("$where pinned tag", f.url.contains(Regex("/download/v[0-9]+/")))
                assertTrue("$where url names the file", f.url.endsWith("/${engine.id}-${f.name}"))
                // ONNX Runtime graphs: the .onnx exports, or pre-optimised ORT-format files (#78).
                if (f.role in GRAPH_ROLES) assertTrue("$where is .onnx or .ort", f.name.matches(Regex(".*\\.(onnx|ort)")))
            }
        }
    }

    /**
     * Previous files (#78) keep an older version's install running. They must
     * be a set the catalog really shipped in another release, and a name in
     * both sets must be the same file: install trusts a verified file already
     * in staging by its name and size.
     */
    @Test
    fun previousFilesAreAnotherReleaseAndShareOnlyIdenticalFiles() {
        for (engine in engines.filter { it.previousFiles.isNotEmpty() }) {
            val previous = engine.previousFiles
            assertTrue(engine.id, previous.toSet() != engine.files.toSet())
            assertTrue("${engine.id}: new files get a new tag", previous.map(::tagOf).toSet() != engine.files.map(::tagOf).toSet())
            for (p in previous) {
                val current = engine.files.firstOrNull { it.name == p.name } ?: continue
                assertEquals("${engine.id}/${p.name} sha256", p.sha256, current.sha256)
                assertEquals("${engine.id}/${p.name} size", p.sizeBytes, current.sizeBytes)
            }
        }
    }

    @Test
    fun replacingFilesKeepsTheOldSetAsPrevious() {
        val ultra = SttEngineCatalog.default
        val ort = ultra.files.map { f ->
            if (f.role == FileRole.TOKENS) f
            else f.copy(name = f.name.replace(".onnx", ".ort"), url = f.url.replace("/v1/", "/v99/").replace(".onnx", ".ort"))
        }
        val switched = with(SttEngineCatalog) { ultra.replacingFiles(ort) }
        assertEquals(ort, switched.files)
        assertEquals(ultra.files, switched.previousFiles)
        assertEquals(ultra.copy(files = ort, previousFiles = ultra.files, updateLabel = null), switched)
        // The Engines tab's offer of the new files may have its own label (#119).
        assertEquals(R.string.engine_update_parakeet_ultra, with(SttEngineCatalog) { ultra.replacingFiles(ort, R.string.engine_update_parakeet_ultra) }.updateLabel)
    }

    /**
     * One release per engine (#75), so an engine's files can change without touching
     * another's tag. Files an engine's new set keeps from its previous one, byte for
     * byte at the same URL, stay in the previous release (#119: Ultra's v15 holds only
     * the new encoder; its decoder, joiner and tokens are still v1's).
     */
    @Test
    fun eachEngineHasItsOwnRelease() {
        val tags = engines.associate { e -> e.id to e.files.filterNot { it in e.previousFiles }.map(::tagOf).toSet() }
        tags.forEach { (id, t) -> assertEquals("$id tags", 1, t.size) }
        assertEquals(engines.size, tags.values.map { it.single() }.toSet().size)
        // An engine's previous files (#78) are one release too, and no other engine's.
        val current = tags.values.map { it.single() }.toSet()
        for (engine in engines.filter { it.previousFiles.isNotEmpty() }) {
            val previous = engine.previousFiles.map(::tagOf).toSet()
            assertEquals("${engine.id} previous tags", 1, previous.size)
            assertTrue("${engine.id} previous tag is no engine's current one", previous.single() !in current)
        }
    }

    /**
     * The release gate (`tools/release/check-engine-urls.sh`, #113) checks that every
     * download in `tools/release/engine-urls.txt` is live, so no release points at a
     * draft engines release. The list must be exactly what a release build can download:
     * each engine's current files, debug-only engines left out.
     */
    @Test
    fun releaseUrlListMatchesTheCatalog() {
        val debugOnly = DebugEngines.engines.map { it.id }.toSet()
        val expected = urlLines(engines.filter { it.id !in debugOnly })
        assertEquals("tools/release/engine-urls.txt is out of date; its URL lines should be:\n$expected", expected, listedUrls("engine-urls.txt"))
    }

    /**
     * The voice-cleanup pack (#192) waits in `tools/release/pack-urls.txt`, outside the release gate, because no
     * release build can request it yet ([app.marmalade.stt.speech.CleanupPack]). Pinned both ways: none of its URLs
     * may slip into the gate's list, nor out of its own. When a release surface can request the pack, its lines
     * move to the end of engine-urls.txt and this test and [releaseUrlListMatchesTheCatalog] change with them.
     */
    @Test
    fun packUrlsWaitOutsideTheReleaseGate() {
        val expected = urlLines(CleanupModels.all)
        assertEquals("tools/release/pack-urls.txt is out of date; its URL lines should be:\n$expected", expected, listedUrls("pack-urls.txt"))
        val packUrls = CleanupModels.all.flatMap { it.files }.map { it.url }.toSet()
        val gated = listedUrls("engine-urls.txt").lines().map { it.substringBefore(' ') }
        assertTrue("pack URLs in engine-urls.txt: ${gated.filter { it in packUrls }}", gated.none { it in packUrls })
    }

    private fun urlLines(downloads: List<ModelDownload>) =
        downloads.flatMap { it.files }.joinToString("") { "${it.url} ${it.sizeBytes}\n" }

    private fun listedUrls(name: String) = File("../tools/release/$name").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.joinToString("") { "$it\n" }

    /** The roles each family's loader (SherpaBackends.kt, GraniteTranscriber.kt) looks up; a missing one would fail on device. */
    @Test
    fun everyEngineHasExactlyTheFilesItsFamilyNeeds() {
        val needs = mapOf(
            EngineFamily.WHISPER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS),
            EngineFamily.NEMO_TRANSDUCER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.TOKENS),
            EngineFamily.TRANSDUCER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.TOKENS),
            EngineFamily.NEMO_CTC to listOf(FileRole.ENCODER, FileRole.TOKENS),
            EngineFamily.CANARY to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS),
            EngineFamily.QWEN3_ASR to listOf(
                FileRole.ENCODER, FileRole.DECODER, FileRole.CONV_FRONTEND,
                FileRole.TOKENIZER_VOCAB, FileRole.TOKENIZER_MERGES, FileRole.TOKENIZER_CONFIG,
            ),
            EngineFamily.STREAMING_TRANSDUCER to
                listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.JOINER, FileRole.TOKENS),
            EngineFamily.STREAMING_PARAFORMER to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS),
            EngineFamily.GRANITE_CTC to listOf(FileRole.ENCODER, FileRole.TOKENS),
            EngineFamily.OMNILINGUAL_CTC to listOf(FileRole.ENCODER, FileRole.TOKENS),
            EngineFamily.COHERE_TRANSCRIBE to listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS),
        )
        assertEquals(EngineFamily.entries.toSet(), needs.keys)
        for (engine in engines) for (set in engine.fileSets()) {
            // External-data parts and per-language encoder graphs ride along with the encoder (#199, #208).
            val roles = set.map { it.role }.filterNot { it == FileRole.EXTERNAL_DATA || it == FileRole.LANGUAGE_ENCODER }
            assertEquals(engine.id, needs.getValue(engine.family).sorted(), roles.sorted())
        }
    }

    /** sherpa's Qwen3-ASR tokenizer is a directory holding these exact names; they are installed flat. */
    @Test
    fun qwenTokenizerFilesKeepTheirUpstreamNames() {
        for (engine in engines.filter { it.family == EngineFamily.QWEN3_ASR }) for (set in engine.fileSets()) {
            val names = set.associate { it.role to it.name }
            assertEquals("vocab.json", names[FileRole.TOKENIZER_VOCAB])
            assertEquals("merges.txt", names[FileRole.TOKENIZER_MERGES])
            assertEquals("tokenizer_config.json", names[FileRole.TOKENIZER_CONFIG])
        }
    }

    /**
     * Max's v1 lineup (2026-10-02, #45), in list order: everyday engines first, experimental last.
     * Nemotron 3.5's 560 ms export left in #37. Omnilingual ASR joined last (#184).
     * Cohere Transcribe 2.0 Nano (#202) right after Ultra; the 2B waits behind [SttEngineCatalog.OFFER_COHERE_2].
     * GigaAM v4 and Multilingual (#208), then X-ASR (#234), then kulak last (#259). Zipformer Turkish (#183) left before any release
     * (#240); Granite, retired, stays.
     */
    @Test
    fun theCatalogIsTheV1Lineup() {
        assertEquals(
            listOf(
                SttEngineCatalog.PARAKEET_ULTRA, SttEngineCatalog.COHERE_2_NANO, "parakeet-tdt-110m-en", SttEngineCatalog.PARAKEET_JA,
                "canary-180m-flash", SttEngineCatalog.CANARY_1B_V2, SttEngineCatalog.NEMOTRON_35_1120MS,
                "whisper-turbo", "granite-speech-5-470m", "qwen3-asr-0-6b",
                SttEngineCatalog.OMNILINGUAL, SttEngineCatalog.GIGAAM_V4, SttEngineCatalog.GIGAAM_MULTILINGUAL,
                SttEngineCatalog.XASR_ZH_EN, SttEngineCatalog.KULAK_TR,
            ),
            engines.map { it.id },
        )
    }

    @Test
    fun theUserLineup() {
        // Parakeet Ultra is the main engine, Parakeet 110M the small option, Parakeet-ja the Japanese
        // one (#60), Canary the tiny four-language one, Nemotron 3.5 streams Hindi, Arabic and
        // Vietnamese (#37), and Whisper turbo covers the rest. Qwen3-ASR joined them for Chinese and Korean (#50),
        // and for all 30 of its languages in #88. Canary 1B v2 joined for 25 European languages (#112), and
        // Omnilingual ASR for 13
        // languages turbo writes badly or not at all (#184), and GigaAM for Russian and eight languages of Central
        // Asia and the Caucasus (#208), and X-ASR for Chinese (#234), and kulak for Turkish where turbo doesn't fit (#259).
        assertEquals(SttEngineCatalog.PARAKEET_ULTRA, SttEngineCatalog.default.id)
        val nonDeveloper = setOf(
            SttEngineCatalog.PARAKEET_ULTRA,
            SttEngineCatalog.COHERE_2_NANO,
            "parakeet-tdt-110m-en",
            SttEngineCatalog.PARAKEET_JA,
            "canary-180m-flash",
            SttEngineCatalog.CANARY_1B_V2,
            SttEngineCatalog.NEMOTRON_35_1120MS,
            "whisper-turbo",
            SttEngineCatalog.QWEN3,
            SttEngineCatalog.OMNILINGUAL,
            SttEngineCatalog.GIGAAM_V4,
            SttEngineCatalog.GIGAAM_MULTILINGUAL,
            SttEngineCatalog.XASR_ZH_EN,
            SttEngineCatalog.KULAK_TR,
        )
        assertEquals(nonDeveloper, engines.filterNot { it.developer }.map { it.id }.toSet())
        assertEquals(
            setOf("granite-speech-5-470m"),
            engines.filter { it.developer }.map { it.id }.toSet(),
        )
        assertEquals(nonDeveloper, SttEngineCatalog.visibleTo(showDeveloper = false).map { it.id }.toSet())
        // #240: Granite is retired, so on offer nowhere, Developer engines on or off.
        assertEquals(setOf(SttEngineCatalog.GRANITE), engines.filter { it.retired }.map { it.id }.toSet())
        assertEquals(engines.filterNot { it.retired }, SttEngineCatalog.visibleTo(showDeveloper = true))
        // The recommender, the Engines tab and Settings → Recognition language skip a retired engine: tested with a
        // retired user engine (EngineRecommenderTest, EngineCardStateTest, EngineRatingsTest), as Granite is a
        // developer engine, which they skip anyway.
    }

    /** #67 (Max's v1 review): clean names, no underscores or "(English)", all distinct. */
    @Test
    fun displayNamesAreCleanAndDistinct() {
        engines.forEach { engine ->
            val name = engine.displayName
            assertTrue("$name: no underscore", '_' !in name)
            assertTrue("$name: no parenthetical", '(' !in name && ')' !in name)
            assertEquals("$name: trimmed, single spaces", name.trim().replace(Regex("\\s+"), " "), name)
        }
        assertEquals(engines.size, engines.map { it.displayName.lowercase() }.distinct().size)
        assertEquals(
            listOf(
                "Parakeet Ultra", "Cohere Transcribe 2 Nano", "Parakeet 110M", "Parakeet Japanese", "Canary 180M Flash", "Canary 1B v2",
                "Nemotron 3.5",
                "Whisper Large v3 Turbo", "Granite Speech", "Qwen3-ASR", "Omnilingual ASR", "GigaAM v4",
                "GigaAM Multilingual", "X-ASR", "kulak",
            ),
            engines.map { it.displayName },
        )
    }

    /**
     * #112: our conversion on the engines repo, with a language hint for its 25 languages; since #117 the
     * files with the cross-attention K/V in the encoder and #114's 4-bit encoder (v14, 666 MB instead of
     * v12's 1,313). v12 never shipped, so no previous files.
     */
    @Test
    fun canary1bV2IsOurConversionWithAHintForItsLanguages() {
        val c1b = SttEngineCatalog.byId(SttEngineCatalog.CANARY_1B_V2)!!
        assertEquals(EngineFamily.CANARY, c1b.family)
        assertTrue(c1b.files.all { it.url.startsWith("https://github.com/maxwhipw/marmalade-stt-engines/releases/download/v14/canary-1b-v2-") })
        assertEquals(listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS), c1b.files.map { it.role })
        assertEquals(666_206_603L, c1b.sizeBytes)
        assertTrue(c1b.previousFiles.isEmpty())
        // It can't detect the language: no auto, English until the user's language is one of its 25.
        val options = c1b.languageOptions!!
        assertEquals(EngineLanguages.EUROPEAN_25, options.codes.toSet())
        assertFalse(LanguageOptions.AUTO in options.codes)
        assertEquals("en", options.default)
        // Greek final sigma (#112, #105): the two engines whose vocabularies lack ς.
        assertEquals(setOf(c1b.id, SttEngineCatalog.PARAKEET_ULTRA), engines.filter { it.unkIsFinalSigma }.map { it.id }.toSet())
    }

    /** #117: Canary 180M downloads v13's faster files; phones holding v4's (k2-fsa's) keep running them. */
    @Test
    fun canary180mDownloadsV13AndKeepsV4Installs() {
        val c180 = SttEngineCatalog.byId("canary-180m-flash")!!
        assertTrue(c180.files.all { it.url.startsWith("https://github.com/maxwhipw/marmalade-stt-engines/releases/download/v13/canary-180m-flash-") })
        assertTrue(c180.previousFiles.all { it.url.startsWith("https://github.com/maxwhipw/marmalade-stt-engines/releases/download/v4/canary-180m-flash-") })
        // New names for the new bytes: a name both sets share must be the same file.
        assertEquals(listOf("encoder.kv.int8.onnx", "decoder.kv.int8.onnx", "tokens.txt"), c180.files.map { it.name })
        assertEquals(listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt"), c180.previousFiles.map { it.name })
    }

    /** One Nemotron 3.5 export since #37 (Max, 2026-10-02): 1120 ms, for Hindi, Arabic and Vietnamese. */
    @Test
    fun nemotron35IsThe1120msExportForHindiArabicAndVietnamese() {
        val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!
        assertEquals("Nemotron 3.5", nemotron.displayName)
        assertEquals(1120, nemotron.chunkMs)
        assertEquals(false, nemotron.developer)
        assertEquals(R.string.engine_desc_nemotron_35, nemotron.description)
        assertEquals(setOf("hi", "ar", "vi"), EngineLanguages.of(nemotron))
        assertEquals(listOf(LanguageOptions.AUTO, "ar", "hi", "vi"), nemotron.languageOptions?.codes)
        assertEquals(listOf(nemotron), engines.filter { it.displayName.startsWith("Nemotron") })
        assertEquals(nemotron, SttEngineCatalog.effective(nemotron.id, showDeveloper = false))
    }

    /**
     * #240 (Max's ruling 16): Zipformer Turkish (#183) and its never-published v16 files left the catalog
     * before any release; Turkish falls to Whisper turbo, as it was recommended all along, and since #259 to kulak
     * where turbo doesn't fit.
     */
    @Test
    fun zipformerTurkishIsGone() {
        assertNull(SttEngineCatalog.byId("zipformer-tr-streaming-640ms"))
        assertTrue(engines.none { e -> (e.files + e.previousFiles).any { "/v16/" in it.url } })
        val turkish = engines.filter { EngineLanguages.supports(it, "tr") }.map { it.id }
        assertTrue(turkish.toString(), SttEngineCatalog.WHISPER_TURBO in turkish)
        assertTrue(turkish.toString(), SttEngineCatalog.KULAK_TR in turkish)
        assertTrue(turkish.toString(), turkish.none { "zipformer" in it })
    }

    /**
     * #184 (Max's A1): Meta's Omnilingual ASR, k2-fsa's two files re-hosted on our engines repo (v17, D5),
     * pinned as the bench harness pins them. No language option; the cleanup runs in the language the user
     * speaks, with the Indic script fold, which no other engine gets.
     */
    @Test
    fun omnilingualIsAUserEngineForItsThirteenLanguages() {
        val omni = SttEngineCatalog.byId(SttEngineCatalog.OMNILINGUAL)!!
        assertEquals(EngineFamily.OMNILINGUAL_CTC, omni.family)
        assertEquals(false, omni.developer)
        assertEquals(null, omni.languageOptions)
        assertEquals(listOf("model.int8.onnx", "tokens.txt"), omni.files.map { it.name })
        assertTrue(omni.files.all { it.url.startsWith("${OUR_RELEASES}v17/omnilingual-300m-ctc-v2-") })
        assertTrue(omni.previousFiles.isEmpty())
        assertEquals(EngineLanguages.OMNILINGUAL, EngineLanguages.of(omni))
        assertEquals("Apache-2.0", omni.licenseId)
        assertEquals(listOf(SttEngineCatalog.OMNILINGUAL), engines.filter { it.foldsIndicScripts }.map { it.id })
        val prefs = SpeechPrefs(selectedEngineId = omni.id)
        assertEquals("gu", prefs.cleanupLanguageFor(omni, systemLocale = "gu-IN"))
        assertEquals("ta", prefs.copy(recognitionLanguage = "ta").cleanupLanguageFor(omni, systemLocale = "en-US"))
        assertEquals("", prefs.languageFor(omni, systemLocale = "gu-IN"))
    }

    /** #89: a developer engine runs only with Developer engines on, even as a stored recommendation. */
    @Test
    fun aDeveloperEngineNeverRunsWithDeveloperEnginesOff() {
        val granite = SttEngineCatalog.byId("granite-speech-5-470m")!! // a developer engine
        assertEquals(false, granite in SttEngineCatalog.visibleTo(showDeveloper = false))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(granite.id, showDeveloper = false))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(granite.id, showDeveloper = false, recommendedId = granite.id))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(null, showDeveloper = false, recommendedId = granite.id))
        assertEquals(granite, SttEngineCatalog.effective(null, showDeveloper = true, recommendedId = granite.id))
    }

    @Test
    fun withNothingSelectedTheRecommendedEngineRuns() {
        val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!
        assertEquals(nemotron, SttEngineCatalog.effective(null, showDeveloper = false, recommendedId = nemotron.id))
        // A hidden developer pick falls back to the recommendation too.
        assertEquals(nemotron, SttEngineCatalog.effective("granite-speech-5-470m", showDeveloper = false, recommendedId = nemotron.id))
        // The user's own visible pick wins.
        assertEquals(
            SttEngineCatalog.byId("parakeet-tdt-110m-en"),
            SttEngineCatalog.effective("parakeet-tdt-110m-en", showDeveloper = false, recommendedId = nemotron.id),
        )
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(null, showDeveloper = false, recommendedId = "gone"))
    }

    @Test
    fun effectiveEngineHidesDeveloperEnginesWhenTheToggleIsOff() {
        val dev = engines.first { it.developer }
        assertEquals(dev, SttEngineCatalog.effective(dev.id, showDeveloper = true))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(dev.id, showDeveloper = false))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective("no-such-engine", showDeveloper = true))
        assertEquals(SttEngineCatalog.default, SttEngineCatalog.effective(null, showDeveloper = true))
    }

    @Test
    fun parakeet110mIsTheSmallEnglishEngine() {
        val engine = SttEngineCatalog.byId("parakeet-tdt-110m-en")!!
        assertEquals(false, engine.developer)
        assertEquals(listOf("en"), engine.languages)
        assertEquals(null, engine.languageOptions)
    }

    /**
     * Parakeet Ultra (#25) is our own conversion, hosted on our engines repo (#39), and the
     * default (#45). Since #119 it downloads #114's calibrated 4-bit b32 encoder (release
     * v15) with v1's decoder, joiner and tokens, runs it without ORT's thread spinning, and
     * offers it to phones with v1's int8 files, which keep running until the user takes it.
     */
    @Test
    fun parakeetUltraIsTheDefaultFromOurRelease() {
        val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        assertEquals(false, ultra.developer)
        assertTrue(ultra in SttEngineCatalog.visibleTo(showDeveloper = false))
        assertEquals(EngineFamily.NEMO_TRANSDUCER, ultra.family)
        assertEquals("Parakeet Ultra", ultra.displayName)
        assertEquals(
            ModelFile(
                FileRole.ENCODER,
                "encoder.q4.onnx",
                "${OUR_RELEASES}v15/parakeet-ultra-encoder.q4.onnx",
                "e92dbb55a9620d8fac62e6cdea5e46e9aa142bc59fbdc28c26f2d34c15f11003",
                383_757_142L,
            ),
            ultra.file(FileRole.ENCODER),
        )
        for (f in ultra.files - ultra.file(FileRole.ENCODER)) assertEquals("${OUR_RELEASES}v1/parakeet-ultra-${f.name}", f.url)
        assertEquals(ultra.files - ultra.file(FileRole.ENCODER), ultra.previousFiles - ultra.previousFiles.first { it.role == FileRole.ENCODER })
        assertEquals("encoder.int8.onnx", ultra.previousFiles.first { it.role == FileRole.ENCODER }.name)
        for (f in ultra.previousFiles) assertEquals("${OUR_RELEASES}v1/parakeet-ultra-${f.name}", f.url)
        assertEquals(402_051_632L, ultra.sizeBytes)
        assertEquals(R.string.engine_update_parakeet_ultra, ultra.updateLabel)
        assertEquals(OrtTuning(spinning = false), ultra.ortTuning)
        // No other engine labels its update or has a tuning of its own.
        assertEquals(listOf(ultra), engines.filter { it.updateLabel != null || it.ortTuning != OrtTuning.DEFAULT })
    }

    @Test
    fun streamingEnginesAreTheStreamingFamilyAndOnlyTheHeavyDecodersSkipLivePartials() {
        for (engine in engines) {
            assertEquals(engine.id, engine.id !in setOf("whisper-turbo", "qwen3-asr-0-6b"), engine.livePartials)
            assertEquals(engine.id, engine.id.contains("streaming"), engine.family.streaming)
            // #201: only Cohere Transcribe 2 paces its partials (#202: the Nano released); the others keep the fixed window.
            val paced = engine.family == EngineFamily.COHERE_TRANSCRIBE
            assertEquals(engine.id, if (paced) SttEngineCatalog.COHERE_PARTIAL_BUDGET_MS else 0L, engine.partialBudgetMs)
        }
    }

    @Test
    fun languageOptionsDefaultToAutoWhereTheModelDetectsAndEnglishWhereItCannot() {
        for (engine in engines) {
            val options = engine.languageOptions ?: continue
            // ISO 639 codes: two letters, or three where there is no two-letter one (Qwen3's yue and fil, #88).
            assertTrue(engine.id, options.codes.all { it == LanguageOptions.AUTO || it.matches(Regex("[a-z]{2,3}")) })
        }
        assertEquals("en", SttEngineCatalog.byId("canary-180m-flash")!!.languageOptions!!.default)
        assertEquals(LanguageOptions.AUTO, SttEngineCatalog.byId("whisper-turbo")!!.languageOptions!!.default)
        // English-only models take no hint.
        assertEquals(null, SttEngineCatalog.byId("parakeet-tdt-110m-en")!!.languageOptions)
        assertEquals(null, SttEngineCatalog.byId("granite-speech-5-470m")!!.languageOptions)
    }

    /**
     * #234: X-ASR zh-en in the release catalog: our int8 copy of its authors' 960 ms streaming export (#206's files)
     * on engines-repo release v25 (not published until Max's yes), Apache-2.0, offered for Chinese only, no
     * language option. The cleanup runs in Chinese whatever the phone's language, as Chinese is its only one.
     */
    @Test
    fun xasrIsOurV25StreamingChineseEngine() {
        val xasr = SttEngineCatalog.byId(SttEngineCatalog.XASR_ZH_EN)!!
        assertEquals(EngineFamily.STREAMING_TRANSDUCER, xasr.family)
        assertEquals(960, xasr.chunkMs)
        assertFalse(xasr.developer)
        assertTrue(xasr.livePartials)
        assertNull(xasr.languageOptions)
        assertEquals(listOf("zh", "en"), xasr.languages)
        assertEquals(setOf("zh"), EngineLanguages.of(xasr))
        assertEquals("Apache-2.0", xasr.licenseId)
        assertEquals("x-asr-zh-en", xasr.licenseKey)
        assertTrue(xasr.files.all { it.url.startsWith("${OUR_RELEASES}v25/xasr-zh-en-int8-streaming-960ms-") })
        assertEquals(168_055_978L, xasr.sizeBytes)
        assertTrue(xasr.previousFiles.isEmpty())
        assertFalse(xasr.id in EngineRecommender.NOT_RECOMMENDED)
        // No debug candidate shadows it any more (#206's was the same files under another id).
        assertTrue(DebugEngines.engines.none { d -> d.files.any { f -> f.sha256 in xasr.files.map { it.sha256 } } })
        assertEquals("zh", SpeechPrefs(selectedEngineId = xasr.id).cleanupLanguageFor(xasr, systemLocale = "en-US"))
    }

    /**
     * #259: ufak AI's kulak in the release catalog: its own sherpa-onnx int8 TDT files (HF commit 886194bb, #245's)
     * re-hosted on engines-repo release v26 (not published until Max's yes), Apache-2.0, a NeMo transducer run per VAD
     * segment with live partials, offered for Turkish only, no language option. The cleanup runs in Turkish whatever
     * the phone's language, as Turkish is its only one.
     */
    @Test
    fun kulakIsTheV26TurkishEngine() {
        val kulak = SttEngineCatalog.byId(SttEngineCatalog.KULAK_TR)!!
        assertEquals("kulak-tdt", kulak.id)
        assertEquals(EngineFamily.NEMO_TRANSDUCER, kulak.family)
        assertNull(kulak.chunkMs)
        assertFalse(kulak.developer)
        assertTrue(kulak.livePartials)
        assertNull(kulak.languageOptions)
        assertEquals(listOf("tr"), kulak.languages)
        assertEquals(setOf("tr"), EngineLanguages.of(kulak))
        assertEquals("Apache-2.0", kulak.licenseId)
        assertEquals("ufakzeka-kulak", kulak.licenseKey)
        assertEquals(
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt").map { "${OUR_RELEASES}v26/kulak-tdt-$it" },
            kulak.files.map { it.url },
        )
        assertEquals(42_990_382L, kulak.sizeBytes)
        assertTrue(kulak.previousFiles.isEmpty())
        assertFalse(kulak.id in EngineRecommender.NOT_RECOMMENDED)
        // No debug candidate shadows it any more (#245's was the same files under the same id).
        assertTrue(DebugEngines.engines.none { d -> d.files.any { f -> f.sha256 in kulak.files.map { it.sha256 } } })
        assertEquals("tr", SpeechPrefs(selectedEngineId = kulak.id).cleanupLanguageFor(kulak, systemLocale = "en-US"))
    }

    /**
     * #208: GigaAM in the release catalog: our int8 files (#207's export, the e2e head) on engines-repo releases v22
     * and v23 (not published until Max's yes), MIT, NeMo transducers with live partials; Multilingual's encoder
     * graph and its weights in two files, every file under GitHub's 2 GiB asset limit. Both keep only 0.2 s of a
     * pause after the last word.
     */
    @Test
    fun gigaamIsOurV22AndV23Conversion() {
        val v4 = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_V4)!!
        val ml = SttEngineCatalog.byId(SttEngineCatalog.GIGAAM_MULTILINGUAL)!!
        for ((engine, tag) in listOf(v4 to "v22", ml to "v23")) {
            assertEquals(EngineFamily.NEMO_TRANSDUCER, engine.family)
            assertEquals("MIT", engine.licenseId)
            assertEquals("gigaam", engine.licenseKey)
            assertTrue(engine.livePartials)
            assertTrue(engine.trimsTrailingQuiet)
            assertFalse(engine.developer)
            for (f in engine.files) {
                assertEquals(f.name, tag, tagOf(f))
                assertTrue(f.name, f.sizeBytes in 1 until (1L shl 31))
            }
        }
        assertEquals(listOf("ru", "en"), v4.languages)
        assertEquals(21, ml.languages.size)
        assertTrue("uk" !in ml.languages)
        assertEquals(listOf("encoder.int8.weights"), ml.files.filter { it.role == FileRole.EXTERNAL_DATA }.map { it.name })
        assertTrue(v4.files.none { it.role == FileRole.EXTERNAL_DATA })
        // Multilingual's nine languages are hints, each an encoder graph, the phone's language by default (#208).
        val hints = EngineLanguages.GIGAAM_MULTILINGUAL.toList()
        assertEquals(LanguageOptions(listOf(LanguageOptions.AUTO) + hints, LanguageOptions.AUTO, lockToPhoneLanguage = true), ml.languageOptions)
        assertEquals(hints.map { "encoder.$it.int8.onnx" }, ml.files.filter { it.role == FileRole.LANGUAGE_ENCODER }.map { it.name })
        assertTrue(hints.all { it in ml.languages })
        assertNull(v4.languageOptions)
        assertTrue(engines.all { e -> e == ml || e.files.none { it.role == FileRole.LANGUAGE_ENCODER } })
        assertEquals(1_050_711L, (v4.sizeBytes + ml.sizeBytes) / 1000)
        // No other engine trims.
        assertEquals(setOf(v4, ml), engines.filter { it.trimsTrailingQuiet }.toSet())
    }

    /**
     * #202: Cohere Transcribe 2.0 Nano in the release catalog: our files on engines-repo release v24 (not
     * published until Max's yes): #230's mixed 4/8-bit encoder with #199's 8-bit decoder and tokens (#240), its
     * 14 languages with auto-detect the default, and #201's paced live partials. The all-8-bit set (v19) was
     * never published, so no install holds it and there are no previous files.
     */
    @Test
    fun cohereNanoIsOurV24ConversionWith14LanguagesOnAuto() {
        val nano = SttEngineCatalog.byId(SttEngineCatalog.COHERE_2_NANO)!!
        assertTrue(nano in engines)
        assertEquals(false, nano.developer)
        assertEquals(EngineFamily.COHERE_TRANSCRIBE, nano.family)
        assertEquals("Apache-2.0", nano.licenseId)
        assertEquals(R.string.engine_desc_cohere_2_nano, nano.description)
        assertEquals(
            listOf(
                Triple("encoder.onnx", "03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893", 267_999_222L),
                Triple("decoder.onnx", "037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6", 152_201_422L),
                Triple("tokens.txt", "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899", 207_432L),
            ),
            nano.files.map { Triple(it.name, it.sha256, it.sizeBytes) },
        )
        assertEquals(listOf(FileRole.ENCODER, FileRole.DECODER, FileRole.TOKENS), nano.files.map { it.role })
        for (f in nano.files) assertEquals("${OUR_RELEASES}v24/cohere-transcribe-2-nano-${f.name}", f.url)
        assertEquals(420_408_076L, nano.sizeBytes)
        assertEquals(emptyList<ModelFile>(), nano.previousFiles)
        assertEquals(listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh"), nano.languages)
        assertEquals(
            LanguageOptions(listOf(LanguageOptions.AUTO) + nano.languages, LanguageOptions.AUTO, lockToPhoneLanguage = true),
            nano.languageOptions,
        )
        assertEquals(true, nano.livePartials)
        assertEquals(1_000L, nano.partialBudgetMs)
        assertEquals(null, nano.minTotalMemBytes)
        assertTrue(nano.allowedOn(null))
    }

    /**
     * #202: Cohere Transcribe 2.0 (the 2B) is ready behind one switch, off until Max decides: release builds don't
     * list it, and its entry carries v20's files (each under GitHub's 2 GiB asset limit) and an 8 GB RAM gate.
     */
    @Test
    fun theCohere2bIsBehindItsSwitchWithAnEightGigabyteGate() {
        assertEquals(false, SttEngineCatalog.OFFER_COHERE_2)
        val big = SttEngineCatalog.cohere2
        assertTrue(engines.none { it.id == big.id })
        assertTrue(SttEngineCatalog.visibleTo(showDeveloper = true).none { it.id == big.id })
        assertTrue(big.id !in SpeedBudget.REFERENCE)
        assertEquals(SttEngineCatalog.COHERE_2, big.id)
        assertEquals(R.string.engine_desc_cohere_2, big.description)
        assertEquals(listOf("encoder.onnx", "encoder.onnx.data", "encoder.onnx.data1", "decoder.onnx", "tokens.txt"), big.files.map { it.name })
        for (f in big.files) {
            assertEquals("${OUR_RELEASES}v20/cohere-transcribe-2-${f.name}", f.url)
            assertTrue(f.name, f.sizeBytes in 1 until (1L shl 31))
        }
        assertEquals(2_468_206_822L, big.sizeBytes)
        // The gate: 7 GiB of reported RAM. A Pixel 6a (6 GB) reports 5.47 GiB, a Pixel 8a (8 GB) about 7.4.
        val gib = 1024L * 1024 * 1024
        assertEquals(7 * gib, big.minTotalMemBytes)
        assertEquals(false, big.allowedOn((5.47 * gib).toLong()))
        assertEquals(false, big.allowedOn(7 * gib - 1))
        assertEquals(true, big.allowedOn(7 * gib))
        assertEquals(true, big.allowedOn((7.4 * gib).toLong()))
        assertEquals(false, big.allowedOn(null))
        // Every other engine is offered on any phone.
        assertTrue(engines.all { it.minTotalMemBytes == null })
    }
}
