package app.marmalade.stt.speech

import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.data.forEngine
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.textproc.Recognizer
import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextProcConfig
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePipelineTest {

    private class FakeSettings(initial: TextProcConfig) : TextProcSettings {
        override val config = MutableStateFlow(initial)
        override suspend fun setRemoveFillers(on: Boolean) = Unit
        override suspend fun setSpokenCommands(on: Boolean) = Unit
        override suspend fun setSpokenPunctuation(on: Boolean) = Unit
        override suspend fun setNumbersAsDigits(on: Boolean) = Unit
        override suspend fun setCapitalizeSentences(on: Boolean) = Unit
        override suspend fun setRemoveTrailingPeriod(on: Boolean) = Unit
        override suspend fun setReplacements(rules: List<Replacement>) = Unit
        override suspend fun setSnippets(snippets: List<Snippet>) = Unit
    }

    /** #302: a settings file that can't be read. The keyboard's scope has no handler: an uncaught error ends the process. */
    @Test
    fun `cleans up with the defaults when the settings can't be read`() = runTest(UnconfinedTestDispatcher()) {
        val unreadable = object : TextProcSettings by FakeSettings(TextProcConfig()) {
            override val config: Flow<TextProcConfig> = flow { throw IOException("the settings file can't be read") }
        }
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob() + CoroutineExceptionHandler { _, e -> uncaught += e })
        val live = LivePipeline(scope, unreadable)
        assertEquals(emptyList<Throwable>(), uncaught)
        assertEquals("Hello, 25 cats.", live.get().process("um, hello, twenty five cats.").insert)
        scope.cancel()
    }

    @Test
    fun `rebuilds the pipeline when the settings change`() = runTest(UnconfinedTestDispatcher()) {
        val settings = FakeSettings(TextProcConfig())
        val live = LivePipeline(backgroundScope, settings)
        assertEquals("Teh cat.", live.get().process("teh cat.").insert)

        settings.config.value = TextProcConfig(replacements = listOf(Replacement("teh", "the")))
        assertEquals("The cat.", live.get().process("teh cat.").insert)
    }

    @Test
    fun `a request routed to another engine is cleaned with that engine's rules`() = runTest(UnconfinedTestDispatcher()) {
        val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!
        // The settings' config, with Ultra the active engine (DataStoreTextProcSettings).
        val settings = FakeSettings(TextProcConfig(replacements = listOf(Replacement("teh", "the"))).forEngine(ultra, "en"))
        val live = LivePipeline(backgroundScope, settings)
        assertTrue(live.get().process("안녕하세요<|endoftext|>").insert.contains("<|"))

        // An app asked for Korean, which Qwen3 runs (#139): its chat token goes, its phantom is judged.
        val korean = live.get(qwen, "ko")
        assertEquals("ko", korean.config.language)
        assertEquals(Recognizer.QWEN3, korean.config.recognizer)
        assertEquals(qwen.lowerCaseLatin, korean.config.lowerCaseLatin)
        assertEquals(settings.config.value.replacements, korean.config.replacements)
        assertEquals("안녕하세요", korean.process("안녕하세요<|endoftext|>").insert)
        assertEquals("", korean.process("시스템", nearSilent = true).insert)
        assertSame(korean, live.get(qwen, "ko"))

        // The active engine in the settings' language is the settings' own pipeline.
        assertSame(live.get(), live.get(ultra, "en"))
        val german = live.get(ultra, "de")
        assertEquals("Er sagt the.", german.process("Er sagt teh.").insert)
        assertEquals("Sagt the.", live.get().process("Er sagt teh.").insert)
        // #319: English first, but the engine may write German too.
        assertEquals("Er sagt the.", live.get(ultra, "en", otherLanguages = setOf("de")).process("Er sagt teh.").insert)
    }

    @Test
    fun `without personal text a request gets no snippets and no dictionary`() = runTest(UnconfinedTestDispatcher()) {
        val p110 = SttEngineCatalog.byId("parakeet-tdt-110m-en")!!
        val settings = FakeSettings(
            TextProcConfig(
                snippets = listOf(Snippet("my email", "max@example.com")),
                replacements = listOf(Replacement("teh", "the")),
            ).forEngine(p110, "en"),
        )
        val live = LivePipeline(backgroundScope, settings)
        assertEquals("max@example.com", live.get(p110, "en").process("My email.").insert)
        // #139: another app's own audio, which needs no mic permission.
        val plain = live.get(p110, "en", personal = false)
        assertEquals("My email.", plain.process("My email.").insert)
        assertEquals("Teh cat.", plain.process("teh cat.").insert)
        // The generic cleanup still runs.
        assertEquals("Hello, 25 cats.", plain.process("um, hello, twenty five cats.").insert)
    }
}
