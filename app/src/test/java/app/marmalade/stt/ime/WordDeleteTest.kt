package app.marmalade.stt.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [WordDelete]'s word boundaries for spaced scripts; Chinese, Japanese and
 * Thai need ICU's dictionaries, so they are in [WordDeleteUnspacedTest].
 */
class WordDeleteTest {

    /** The text left after one press. */
    private fun press(before: String) = before.dropLast(WordDelete.length(before))

    @Test
    fun `a word goes with the space before it`() {
        assertEquals("Hello", press("Hello world"))
        assertEquals("", press("Hello"))
        assertEquals("", press(""))
    }

    @Test
    fun `spaces after the word go too`() {
        assertEquals("Hello", press("Hello world "))
        assertEquals("Hello", press("Hello world  \t"))
        assertEquals("Hello", press("Hello world "))
    }

    @Test
    fun `punctuation stays with its word`() {
        assertEquals("Hello,", press("Hello, world."))
        assertEquals("", press("Hello,"))
        assertEquals("She said", press("She said \"yes!\""))
        assertEquals("It's", press("It's well-known"))
        assertEquals("Go to", press("Go to https://example.org/a?b=c"))
    }

    @Test
    fun `punctuation on its own is a word`() {
        assertEquals("Wait", press("Wait —"))
        assertEquals("Wait", press("Wait ..."))
    }

    @Test
    fun `an emoji goes whole`() {
        assertEquals("Nice", press("Nice 👍🏽"))
        assertEquals("Love", press("Love 👨‍👩‍👧"))
        assertEquals("Great", press("Great 🎉🎉"))
        assertEquals("", press("great👍"))
        // Never half a surrogate pair.
        assertEquals("a", press("a 😀 "))
    }

    @Test
    fun `right-to-left text deletes the word before the cursor in reading order`() {
        assertEquals("שלום", press("שלום עולם"))
        assertEquals("مرحبا", press("مرحبا بالعالم."))
        assertEquals("مرحبا،", press("مرحبا، كيف"))
    }

    @Test
    fun `combining marks go with their letter`() {
        assertEquals("Je vais au", press("Je vais au cafe\u0301"))
        assertEquals("", press("e\u0301"))
        assertEquals("नमस्ते", press("नमस्ते दुनिया"))
    }

    @Test
    fun `a zero-width space counts as a space`() {
        assertEquals("one", press("one\u200Btwo"))
    }

    @Test
    fun `Korean is spaced like Latin`() {
        assertEquals("안녕하세요", press("안녕하세요 세계"))
    }

    @Test
    fun `a line break is a press of its own`() {
        assertEquals("First line", press("First line\n"))
        assertEquals("First line", press("First line\r\n"))
        assertEquals("First line\n", press("First line\nsecond"))
        assertEquals("First line\n", press("First line\n  second"))
        assertEquals("First line\n", press("First line\n   "))
        assertEquals("First line", press("First line "))
    }

    @Test
    fun `only spaces before the cursor go`() {
        assertEquals("", press("   "))
    }

    @Test
    fun `a line separator is a line break`() {
        assertEquals("one", press("one\u2028"))
        assertEquals("one\u2028", press("one\u2028two"))
    }
}
