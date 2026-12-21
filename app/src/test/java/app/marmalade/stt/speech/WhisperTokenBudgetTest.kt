package app.marmalade.stt.speech

import app.marmalade.stt.install.EngineFamily
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whisper's per-language token budget (#54, sherpa patch 0005). */
class WhisperTokenBudgetTest {

    @Test
    fun `the measured languages get a budget, every other language keeps Whisper's 224`() {
        assertEquals(52, whisperMaxNewTokens("en", 7.0))
        assertEquals(79, whisperMaxNewTokens("ja", 6.86))
        assertEquals(250, whisperMaxNewTokens("hi", 12.0))
        assertEquals(274, whisperMaxNewTokens("ta", 12.0))
        assertEquals(374, whisperMaxNewTokens("gu", 7.0))
        for (language in listOf("", "zh", "ko", "de", "ar", "bn", "ne")) assertNull(language, whisperMaxNewTokens(language, 7.0))
    }

    @Test
    fun `a budget never passes what Whisper's decoder holds`() {
        assertEquals(WHISPER_MAX_TOKENS, whisperMaxNewTokens("ta", 25.0))
        assertEquals(WHISPER_MAX_TOKENS, whisperMaxNewTokens("hi", 28.6))
    }

    @Test
    fun `the budget covers the densest Finals measured, with slack`() {
        // Most tokens a second of any Final through the app's session: English 4.8, Japanese 8.1, Hindi 17.2,
        // and #108's.
        val densest = mapOf(
            "en" to 4.8, "ja" to 8.1, "hi" to 17.2,
            "ta" to 19.4, "hy" to 20.4, "kn" to 25.6, "te" to 31.6, "mr" to 15.7, "gu" to 46.6, "th" to 14.7,
        )
        assertEquals(densest.keys, WHISPER_TOKEN_BUDGETS.keys)
        for ((language, rate) in densest) {
            for (seconds in listOf(0.5, 1.0, 3.0, 10.0, 20.0).filter { ceil(rate * it) + 5 <= WHISPER_MAX_TOKENS }) {
                assertTrue("$language $seconds s", whisperMaxNewTokens(language, seconds)!! >= ceil(rate * seconds) + 5)
            }
        }
    }

    @Test
    fun `Hindi's decodes are capped where its budget reaches what the decoder holds, Tamil's aren't`() {
        val hindi = UtteranceCap.maxDecodeSamples(EngineFamily.WHISPER, "hi").toDouble() / MIC_SAMPLE_RATE
        assertTrue(ceil(20 * hindi) + 10 <= WHISPER_MAX_TOKENS)
        assertEquals(UtteranceCap.MAX_DECODE_SAMPLES, UtteranceCap.maxDecodeSamples(EngineFamily.WHISPER, "ta"))
    }

    @Test
    fun `each Whisper decode's stream gets the budget as max_new_tokens, and the loop guard`() {
        val guard = "loop_guard" to WHISPER_LOOP_GUARD
        assertEquals(mapOf(guard, "max_new_tokens" to "70"), offlineStreamOptions(EngineFamily.WHISPER, "en", 10.0))
        assertEquals(mapOf(guard, "max_new_tokens" to "210"), offlineStreamOptions(EngineFamily.WHISPER, "hi", 10.0))
        assertEquals(mapOf(guard, "max_new_tokens" to "230"), offlineStreamOptions(EngineFamily.WHISPER, "ta", 10.0))
        assertEquals(mapOf(guard), offlineStreamOptions(EngineFamily.WHISPER, "zh", 10.0))
        assertEquals(mapOf(guard), offlineStreamOptions(EngineFamily.WHISPER, "he", 10.0))
        assertEquals(mapOf(guard), offlineStreamOptions(EngineFamily.WHISPER, "", 10.0))
    }

    /** #127: on auto-detect the budget is the spoken language's, and only ever raises Whisper's 224. */
    @Test
    fun `on auto-detect the spoken language's budget applies where it passes 224`() {
        assertEquals(274, whisperMaxNewTokens("", 12.0, budgetLanguage = "ta"))
        assertEquals(374, whisperMaxNewTokens("", 7.0, budgetLanguage = "gu"))
        assertEquals(WHISPER_MAX_TOKENS, whisperMaxNewTokens("", 25.0, budgetLanguage = "th"))
        // Below 224 Whisper keeps its own: detection may hear another language than the spoken one.
        assertNull(whisperMaxNewTokens("", 9.0, budgetLanguage = "ta")) // 208
        assertNull(whisperMaxNewTokens("", 10.0, budgetLanguage = "en"))
        assertNull(whisperMaxNewTokens("", 12.0, budgetLanguage = "de"))
        assertNull(whisperMaxNewTokens("", 12.0))
        // A hint's budget is the hint's, also where it cuts below 224.
        assertEquals(82, whisperMaxNewTokens("en", 12.0, budgetLanguage = "ta"))
        assertEquals(mapOf("loop_guard" to WHISPER_LOOP_GUARD, "max_new_tokens" to "274"),
            offlineStreamOptions(EngineFamily.WHISPER, "", 12.0, budgetLanguage = "ta"))
    }

    @Test
    fun `a budget matters on auto-detect only where it can pass 224`() {
        for (language in listOf("hi", "ja", "ta", "hy", "kn", "te", "mr", "gu", "th")) assertTrue(language, whisperBudgetRaises(language))
        for (language in listOf("en", "de", "fa", "")) assertFalse(language, whisperBudgetRaises(language))
    }

    @Test
    fun `on auto-detect Hindi speakers' decodes get Hindi's cap`() {
        assertEquals(21 * MIC_SAMPLE_RATE, UtteranceCap.maxDecodeSamples(EngineFamily.WHISPER, "", budgetLanguage = "hi"))
        assertEquals(UtteranceCap.MAX_DECODE_SAMPLES, UtteranceCap.maxDecodeSamples(EngineFamily.WHISPER, "", "ta"))
        assertEquals(UtteranceCap.MAX_DECODE_SAMPLES, UtteranceCap.maxDecodeSamples(EngineFamily.WHISPER, "en", "hi"))
        assertEquals(UtteranceCap.MAX_DECODE_SAMPLES, UtteranceCap.maxDecodeSamples(EngineFamily.QWEN3_ASR, "", "hi"))
    }

    @Test
    fun `a restart is trimmed only from a decode the loop guard stopped`() {
        val ja = "昆虫学者はこの昆虫群について昆虫という名称を正式な意味で使用しています。"
        assertEquals(ja, whisperText(ja + "昆虫学者は", WHISPER_LOOP_STOPPED))
        // A pause or the decode cap after the first word of a new sentence (#77 review).
        assertEquals("I need milk. I", whisperText("I need milk. I", ""))
        assertEquals(ja + "昆虫学者は", whisperText(ja + "昆虫学者は", ""))
    }
}
