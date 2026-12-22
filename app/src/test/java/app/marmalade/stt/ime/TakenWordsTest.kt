package app.marmalade.stt.ime

import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TakenWords] on events shaped as the sessions send them: in Pause and Smart
 * Turn a partial is the utterance in progress; in Tap to stop it is the kept
 * utterances, then the one in progress ([SttEvent.Partial.utterance]), and an
 * utterance's end sends the kept ones alone.
 */
class TakenWordsTest {

    /** A partial of the kept texts plus the utterance in progress, as OnlineSession and StreamingSession build it. */
    private fun partial(kept: List<String>, utterance: String) =
        SttEvent.Partial((kept + utterance).filter { it.isNotEmpty() }.joinToString(" "), utterance = utterance)

    private fun final(text: String) = SttEvent.Final(text, nearSilent = false)

    private fun TakenWords.text(event: SttEvent): String = when (val e = strip(event)) {
        is SttEvent.Partial -> e.text
        is SttEvent.Final -> e.text
        else -> error("not a text event: $e")
    }

    @Test
    fun `nothing taken leaves every event as it is`() {
        val taken = TakenWords()
        val p = SttEvent.Partial("Hello there")
        val f = final("Hello there.")
        assertSame(p, taken.strip(p))
        assertSame(f, taken.strip(f))
        assertFalse(taken.any)
    }

    @Test
    fun `Pause - the taken start of the utterance comes off its later partials and its Final, then the next is whole`() {
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("Hello, how are you"))
        taken.tookPartial()
        assertTrue(taken.any)
        assertEquals("I'm fine", taken.text(SttEvent.Partial("Hello, how are you? I'm fine")))
        val f = SttEvent.Final("Hello, how are you? I'm fine, thanks.", nearSilent = true, silent = true)
        assertEquals(SttEvent.Final("I'm fine, thanks.", nearSilent = true, silent = true), taken.strip(f))
        assertFalse(taken.any)
        assertEquals("See you", taken.text(SttEvent.Partial("See you")))
    }

    @Test
    fun `Tap stop - the kept utterances and the taken one come off, later utterances stay`() {
        val taken = TakenWords()
        taken.strip(partial(listOf("Hello there."), "How are"))
        taken.tookPartial()
        // The utterance in progress goes on, then ends and is kept.
        assertEquals("you", taken.text(partial(listOf("Hello there."), "How are you")))
        assertEquals("you?", taken.text(partial(listOf("Hello there.", "How are you?"), "")))
        assertEquals("you? See you", taken.text(partial(listOf("Hello there.", "How are you?"), "See you")))
        assertEquals("you? See you.", taken.text(final("Hello there. How are you? See you.")))
    }

    @Test
    fun `Tap stop - a phantom on screen at the Send, dropped later, takes no real words (#158)`() {
        val taken = TakenWords()
        taken.strip(partial(listOf("Hello there"), "Thank you."))
        taken.tookPartial()
        // The utterance ends and is dropped as a phantom: the kept texts don't grow.
        assertEquals("", taken.text(partial(listOf("Hello there"), "")))
        assertEquals("See you", taken.text(partial(listOf("Hello there"), "See you")))
        assertEquals("See you.", taken.text(final("Hello there See you.")))
    }

    @Test
    fun `Tap stop - Done right after the Send, the flushed utterance comes off the Final`() {
        val taken = TakenWords()
        taken.strip(partial(listOf("One."), "Two three"))
        taken.tookPartial()
        assertEquals("four.", taken.text(final("One. Two three four.")))
    }

    @Test
    fun `a merged revision loses no word (want to - wanna)`() {
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("I want to"))
        taken.tookPartial()
        assertEquals("go home", taken.text(SttEvent.Partial("I wanna go home")))
        assertEquals("go home.", taken.text(final("I wanna go home.")))
    }

    @Test
    fun `a split revision loses no word (wanna - want to)`() {
        val taken = TakenWords()
        taken.strip(partial(listOf("Okay."), "I wanna"))
        taken.tookPartial()
        assertEquals("to go", taken.text(partial(listOf("Okay."), "I want to go")))
        assertEquals("to go.", taken.text(partial(listOf("Okay.", "I want to go."), "")))
    }

    @Test
    fun `a Final with no words beyond the taken ones is empty`() {
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("Hello, how are you"))
        taken.tookPartial()
        assertEquals("", taken.text(final("Hello, how're you?")))
    }

    @Test
    fun `a second Send takes everything shown so far`() {
        val taken = TakenWords()
        taken.strip(partial(emptyList(), "One two"))
        taken.tookPartial()
        assertEquals("three", taken.text(partial(emptyList(), "One two three")))
        taken.tookPartial()
        assertEquals("four", taken.text(partial(emptyList(), "One two three four")))
        assertEquals("four five.", taken.text(final("One two three four five.")))
    }

    @Test
    fun `no speech, an error or a new session forget the taken words`() {
        listOf(SttEvent.NoSpeech, SttEvent.Error(SttErrorKind.MIC, "gone")).forEach { end ->
            val taken = TakenWords()
            taken.strip(SttEvent.Partial("One two"))
            taken.tookPartial()
            taken.strip(end)
            assertFalse(taken.any)
            assertEquals("One two three", taken.text(SttEvent.Partial("One two three")))
        }
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("One two"))
        taken.tookPartial()
        taken.reset()
        assertFalse(taken.any)
        // Nothing shown since the reset: taking it takes nothing.
        taken.tookPartial()
        assertFalse(taken.any)
    }

    @Test
    fun `other events pass through`() {
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("One two"))
        taken.tookPartial()
        assertSame(SttEvent.SpeechEnded, taken.strip(SttEvent.SpeechEnded))
        assertTrue(taken.any)
    }

    /** Languages written without spaces: the whole utterance is one "word" (#288). */
    @Test
    fun `Pause - without spaces, only the taken characters come off`() {
        listOf(
            Triple("今天", "今天很高兴见到你", "很高兴见到你"),
            Triple("今日は", "今日はとても楽しかったです。", "とても楽しかったです。"),
            Triple("สวัสดี", "สวัสดีครับวันนี้", "ครับวันนี้"),
            // Punctuation goes with the character before it; the engine may add it later.
            Triple("今天", "今天，很高兴见到你。", "很高兴见到你。"),
            Triple("今天。", "今天很高兴见到你。", "很高兴见到你。"),
            // A re-decode changed a character.
            Triple("我想去", "我像去公园", "公园"),
            // Mixed scripts keep the session's own spacing.
            Triple("我用", "我用 iPhone 打电话", "iPhone 打电话"),
            Triple("我用iPhone", "我用iPhone打电话", "打电话"),
            // Outside the 16-bit range: two different characters, one code point each.
            Triple("𠮷野", "𠮷野家へ行く", "家へ行く"),
            Triple("ｶﾞ", "ｶﾞｽです", "ｽです"),
        ).forEach { (shown, later, rest) ->
            val taken = TakenWords()
            taken.strip(SttEvent.Partial(shown))
            taken.tookPartial()
            assertEquals(SttEvent.Partial(rest), taken.strip(SttEvent.Partial(later)))
            assertEquals(rest, taken.text(final(later)))
        }
    }

    @Test
    fun `without spaces, a changed end comes back rather than being lost`() {
        val taken = TakenWords()
        taken.strip(SttEvent.Partial("今天"))
        taken.tookPartial()
        assertEquals("日はとても", taken.text(SttEvent.Partial("今日はとても")))
        assertEquals("十分好", TakenWords().run {
            strip(SttEvent.Partial("是"))
            tookPartial()
            text(SttEvent.Partial("十分好"))
        })
    }

    @Test
    fun `Tap stop - without spaces, the kept utterances and the taken one come off, later ones stay`() {
        val taken = TakenWords()
        taken.strip(partial(listOf("你好。"), "今天"))
        taken.tookPartial()
        assertEquals(SttEvent.Partial("很高兴", utterance = "很高兴"), taken.strip(partial(listOf("你好。"), "今天很高兴")))
        assertEquals("很高兴。", taken.text(partial(listOf("你好。", "今天很高兴。"), "")))
        assertEquals("很高兴。 再见", taken.text(partial(listOf("你好。", "今天很高兴。"), "再见")))
        assertEquals("很高兴。 再见。", taken.text(final("你好。 今天很高兴。 再见。")))
    }

    @Test
    fun `the cut matches words, case and punctuation aside, and keeps a word when unsure`() {
        fun cut(taken: String, text: String) = TakenWords.cut(taken.split(" "), text.split(" "))
        assertEquals(4, cut("Hello, how are you", "hello how are you? I'm fine"))
        assertEquals(0, cut("Hello", "Goodbye now"))
        assertEquals(2, cut("I want to", "I wanna go home"))
        assertEquals(2, cut("I wanna", "I want to go"))
        assertEquals(2, cut("one two three", "one two"))
    }
}
