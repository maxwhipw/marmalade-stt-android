package app.marmalade.stt.textproc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail

/**
 * #249 (GitHub #34): "Remove trailing period". Each utterance is a Final committed as the keyboard and
 * Dictate do, carrying [TextEdit.held] from one to the next.
 */
class TrailingPeriodTest {
    private val on = TextProcConfig(removeTrailingPeriod = true)

    /** [utterances] committed in order onto [before], as one session, each with the last edit's held stop. */
    private fun dictate(
        utterances: List<String>,
        config: TextProcConfig = on,
        before: String = "",
        held: HeldStop? = null,
    ): Pair<String, HeldStop?> {
        val pipeline = TextPipeline(config)
        var dictated = 0 // one listening session, begun after [before] (#164)
        return utterances.fold(before to held) { (text, h), u ->
            val edit = pipeline.process(u, before = text, held = h, dictated = dictated)
            dictated = edit.dictatedAfter(dictated)
            edit.applyTo(text) to edit.held
        }
    }

    private fun check(vararg cases: Triple<String, List<String>, String>, config: TextProcConfig = on) {
        val failures = cases.mapNotNull { (name, utterances, expected) ->
            val actual = dictate(utterances, config).first
            if (actual == expected) null else "$name: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private fun c(name: String, expected: String, vararg utterances: String) = Triple(name, utterances.toList(), expected)

    @Test fun `the issue's examples`() = check(
        c("one sentence", "Hello, how are you doing", "Hello, how are you doing."),
        c("only the last stop", "Hello. I'll be there soon", "Hello. I'll be there soon."),
        c("a question keeps its mark", "How are you?", "How are you?"),
    )

    @Test fun `off by default`() {
        assertEquals(false, TextProcConfig().removeTrailingPeriod)
        check(
            c("off", "Hello. I'll be there soon.", "Hello.", "I'll be there soon."),
            config = TextProcConfig(),
        )
    }

    @Test fun `the stop goes back when more text follows`() = check(
        c("two Finals", "Hello. I'll be there soon", "Hello.", "I'll be there soon."),
        c("three Finals", "One. Two. Three", "One.", "Two.", "Three."),
        c("an engine that wrote no stop joins as with the switch off", "I went to the store and bought milk",
            "I went to the store", "and bought milk."),
        c("a question after", "Hello. How are you?", "Hello.", "How are you?"),
        c("a capital after the restored stop", "Hello. Then we go", "Hello.", "then we go."),
        c("a stop inside a closing quote", "He said \"hello.\" Then he left", "He said \"hello.\"", "Then he left."),
        c("a bracket", "(See below.) Next", "(See below.)", "Next."),
        c("scratch that takes the sentence and the held stop", "Hello", "Hello.", "Goodbye. Scratch that."),
        c("scratch that of a separate utterance takes the stop back off", "Hello", "Hello.", "Goodbye.", "Scratch that."),
        c("after a question too", "Hello", "Hello.", "How are you?", "Scratch that."),
        c("with fillers between", "Hello", "Hello.", "Goodbye.", "Um.", "Scratch that."),
        c("with fillers after a question", "Hello", "Hello.", "How are you?", "Um.", "Scratch that."),
        c("only one utterance back: an older stop stays", "A.", "A.", "B.", "C.", "Scratch that.", "Scratch that."),
        c("a scratch that keeps the restored stop shown", "Hello. Bye", "Hello.", "Goodbye. Scratch that bye."),
        c("a new line keeps the restored stop, as with the switch off", "Hello.\nWorld", "Hello.", "New line.", "World."),
        c("a filler-only Final keeps the stop held", "Hello. World", "Hello.", "Um.", "World."),
    )

    @Test fun `a new line keeps the restored stop in other scripts too`() {
        // A snippet of only a line break is a new line in any language (#99).
        val hi = on.copy(language = "hi", snippets = listOf(Snippet("नई पंक्ति", "\n")))
        assertEquals("नमस्ते।\nआप कैसे हैं", dictate(listOf("नमस्ते।", "नई पंक्ति", "आप कैसे हैं।"), hi).first)
        val ja = on.copy(language = "ja", snippets = listOf(Snippet("改行", "\n")))
        assertEquals("今日は晴れ。\n明日も", dictate(listOf("今日は晴れ", "改行", "明日も"), ja).first)
    }

    @Test fun `a space typed after the text keeps the held stop, which goes back before it`() {
        val (text, held) = dictate(listOf("Hello."))
        val edit = TextPipeline(on).process("how are you?", before = "$text ", held = held)
        assertEquals("Hello. How are you?", edit.applyTo("$text "))
        assertEquals(TextEdit(1, ". How are you?", null, earlier = 2), edit.copy(held = null)) // the stop and the typed space
    }

    @Test fun `an utterance that adds nothing after a typed space keeps holding the stop`() {
        val (text, held) = dictate(listOf("Hello."))
        val pipeline = TextPipeline(on)
        assertEquals(TextEdit(0, "", held), pipeline.process("Um.", before = "$text ", held = held))
        // A "scratch that" goes back to the typed space, which isn't the session's (#164), and the stop stays held.
        assertEquals(TextEdit(0, "", held), pipeline.process("World. Scratch that.", before = "$text ", held = held))
        // The next words still get it.
        assertEquals("Hello. Bye", dictate(listOf("Um.", "bye."), before = "$text ", held = held).first)
    }

    @Test fun `a line break typed after the text loses the held stop`() {
        val (text, held) = dictate(listOf("Hello."))
        // Putting it back would delete the line break and write it again: rich web editors mishandle that (#228).
        for (typed in listOf("\n", "\n\n", "\n ")) {
            val edit = TextPipeline(on).process("World.", before = "$text$typed", held = held)
            assertEquals(TextEdit(0, "World"), edit.copy(held = null), typed)
        }
    }

    @Test fun `not at the end, nothing comes off and nothing goes back`() {
        val (text, held) = dictate(listOf("Hello."))
        // The cursor back after "Hello", with " world" typed after it.
        assertEquals(TextEdit(0, " Next."), TextPipeline(on).process("Next.", before = text, held = held, atEnd = false))
    }

    @Test fun `an audio file's text keeps its final stop, and a held one goes back`() {
        assertEquals(TextEdit(0, "From the file."), TextPipeline(on).process("From the file.", keepFinalStop = true))
        val (text, held) = dictate(listOf("Hello."))
        val edit = TextPipeline(on).process("from the file.", before = text, held = held, keepFinalStop = true)
        assertEquals("Hello. From the file.", edit.applyTo(text))
    }

    @Test fun `spoken period is the user's and stays`() = check(
        c("at the end", "Hello.", "Hello period"),
        c("then more", "Hello. World", "Hello period", "world."),
        c("scratched back to", "Hello.", "Hello period", "goodbye. Scratch that."),
        config = on.copy(spokenPunctuation = true),
    )

    @Test fun `scratch that in a new session leaves the last one's text and its held stop alone (#164)`() {
        val (text, held) = dictate(listOf("Hello."))
        for (said in listOf(listOf("Scratch that."), listOf("Goodbye. Scratch that."), listOf("Goodbye.", "Scratch that.", "Scratch that."))) {
            val (after, stillHeld) = dictate(said, before = text, held = held)
            assertEquals("Hello", after, "$said")
            assertEquals("Hello. Bye", dictate(listOf("bye."), before = after, held = stillHeld).first, "$said")
        }
        // Two Finals, and more scratches than there are sentences: an old stop, once back, stays (as above), and so
        // does the closing quote after it.
        for ((first, left) in listOf("Hello." to "Hello.", "\"Hello.\"" to "\"Hello.\"")) {
            val (old, stop) = dictate(listOf(first))
            val again = listOf("Goodbye.", "Really?") + List(4) { "Scratch that." }
            assertEquals(left, dictate(again, before = old, held = stop).first)
        }
        // The session's own stop goes back inside its text, and all of it goes.
        assertEquals("", dictate(listOf("Hello.", "Scratch that.")).first)
    }

    @Test fun `a snippet's own stop stays`() = check(
        c("snippet at the end", "Thanks. Best regards.", "Thanks. Signature."),
        config = on.copy(snippets = listOf(Snippet("signature", "Best regards."))),
    )

    @Test fun `dots that aren't a full stop stay`() = check(
        c("etc", "Apples, pears, etc.", "Apples, pears, etc."),
        c("letter abbreviation", "We moved to the U.S.", "We moved to the U.S."),
        c("a.m.", "See you at 9 a.m.", "See you at 9 a.m."),
        c("decimal mid-text, stop at the end", "Pi is 3.14", "Pi is 3.14."),
        c("a URL", "Go to example.com", "Go to example.com."),
        c("a URL without a stop", "Go to example.com", "Go to example.com"),
        c("three dots", "Well...", "Well..."),
        c("an ellipsis", "Well…", "Well…"),
        c("exclamation", "Wow!", "Wow!"),
        c("internal punctuation", "Yes, no; maybe: fine", "Yes, no; maybe: fine."),
        c("a word ending like an abbreviation", "Two items", "Two items."),
        c("another", "That was the first", "That was the first."),
        c("titles by case: ms", "It took 20 ms", "It took 20 ms."),
        c("MS", "She has MS", "She has MS."),
        c("a title", "Ask Dr.", "Ask Dr."),
        c("Ph.D.", "She has a Ph.D.", "She has a Ph.D."),
        c("No. is the word", "No", "No."),
        c("Co. too", "Call the co", "Call the co."),
    )

    @Test fun `each script's full stop`() {
        for ((language, text, expected) in listOf(
            Triple("zh", "你好。", "你好"),
            Triple("hi", "नमस्ते।", "नमस्ते"),
            Triple("my", "မင်္ဂလာပါ။", "မင်္ဂလာပါ"),
            Triple("am", "ሰላም ነው።", "ሰላም ነው"),
            Triple("ur", "شکریہ۔", "شکریہ"),
            Triple("km", "សួស្តី។", "សួស្តី"),
            Triple("hy", "Բարեւ։", "Բարեւ"),
            Triple("zh", "你好．", "你好"),
            Triple("ja", "そうですね。。。", "そうですね。。。"),
        )) {
            assertEquals(expected, dictate(listOf(text), on.copy(language = language)).first, language)
        }
        // Japanese: the 。 the cleanup adds comes off, and goes back with no space.
        assertEquals("今日はいい天気。明日も", dictate(listOf("今日は いい天気", "明日も"), on.copy(language = "ja")).first)
        assertEquals("नमस्ते। आप कैसे हैं", dictate(listOf("नमस्ते।", "आप कैसे हैं।"), on.copy(language = "hi")).first)
    }

    @Test fun `a stop already in the text is the user's`() {
        assertEquals("Hello. World", dictate(listOf("world."), before = "Hello.").first)
        assertEquals("Hello.", dictate(listOf("Goodbye.", "Scratch that."), before = "Hello.").first)
    }

    @Test fun `text after the cursor keeps the stop`() {
        val edit = TextPipeline(on).process("Hi there.", atEnd = false)
        assertEquals(TextEdit(0, "Hi there."), edit)
    }

    @Test fun `the held stop needs the text unchanged`() {
        val (text, held) = dictate(listOf("Hello."))
        assertEquals("Hello", text)
        // The user typed after it: no stop goes back.
        assertEquals("Hello there I'll go", dictate(listOf("I'll go."), before = "$text there", held = held).first)
        // Same text: it does.
        assertEquals("Hello. I'll go", dictate(listOf("I'll go."), before = text, held = held).first)
        // A short text must match whole: another field that only ends the same way doesn't get it.
        assertEquals("Oh Hello I'll go", dictate(listOf("I'll go."), before = "Oh Hello", held = held).first)
        // A long text matches by its tail, as a keyboard reads the last 1000 characters.
        val long = (1..200).joinToString(" ") { "w$it" } + " Hello."
        val (longText, longHeld) = dictate(listOf(long))
        assertEquals(
            longText.takeLast(500) + ". Next",
            dictate(listOf("Next."), before = longText.takeLast(500), held = longHeld).first,
        )
    }

    @Test fun `an empty Final passes the held stop on`() {
        val (text, held) = dictate(listOf("Hello."))
        val edit = TextPipeline(on).process("", before = text, held = held)
        assertEquals(TextEdit(0, "", held), edit)
        // Stale: nothing held.
        assertEquals(TextEdit.NONE, TextPipeline(on).process("", before = "Other", held = held))
    }

    @Test fun `switched off mid-text, the held stop still goes back`() {
        val (text, held) = dictate(listOf("Hello."))
        assertEquals("Hello. World.", dictate(listOf("world."), TextProcConfig(), before = text, held = held).first)
    }

    @Test fun `a partial shows the stop back and its own stop off`() {
        val (text, held) = dictate(listOf("Hello."))
        val edit = TextPipeline(on).process("I'll be there.", before = text, partial = true, held = held)
        assertEquals(TextEdit(0, ". I'll be there", edit.held, earlier = 1), edit)
    }

    @Test fun `the edit holds no stop when the text ends otherwise`() {
        assertNull(TextPipeline(on).process("How are you?").held)
        // One that put a stop back says where, with none held.
        val (text, held) = dictate(listOf("Hello."))
        val edit = TextPipeline(on).process("How are you?", before = text, held = held)
        assertEquals(". How are you?", edit.insert)
        assertEquals(null, edit.held?.mark)
        assertEquals("How are you?".length + 2, edit.held?.restoredFromEnd)
        assertNull(TextPipeline(on).process("Hello. New line.").held)
        assertEquals('.', TextPipeline(on).process("Hello.").held?.mark)
    }
}
