package app.marmalade.stt.ime

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [WordDelete] for scripts written without spaces. Robolectric, for the
 * device's ICU (`android.icu`) and its dictionaries; the plain JVM has
 * neither. A plain Application: the app's own would warm up the engines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WordDeleteUnspacedTest {

    private fun press(before: String) = before.dropLast(WordDelete.length(before))

    @Test
    fun `Chinese goes one dictionary word at a time`() {
        assertEquals("我今天很", press("我今天很高兴"))
        assertEquals("我今天", press("我今天很"))
    }

    @Test
    fun `punctuation after unspaced text goes with the word before it`() {
        assertEquals("我今天很", press("我今天很高兴。"))
        assertEquals("今日はいい", press("今日はいい天気。"))
        assertEquals("「今日は", press("「今日は天気」"))
    }

    @Test
    fun `Japanese keeps the long-vowel mark with its word`() {
        assertEquals("私は", press("私はコーヒー"))
    }

    @Test
    fun `Thai goes one word at a time`() {
        assertEquals("สวัสดี", press("สวัสดีครับ"))
    }

    @Test
    fun `a zero-width space between Thai words goes with the word after it`() {
        assertEquals("สวัสดี", press("สวัสดี\u200Bครับ"))
    }

    @Test
    fun `a variation selector goes with its character`() {
        assertEquals("東京", press("東京 葛\uDB40\uDD00"))
    }

    @Test
    fun `mixed text stops where the script changes`() {
        assertEquals("東京", press("東京tokyo"))
        assertEquals("tokyo", press("tokyo東京"))
        assertEquals("I live in", press("I live in 東京"))
        assertEquals("今日は", press("今日は2024"))
    }

    @Test
    fun `a line break after unspaced text is its own press`() {
        assertEquals("你好", press("你好\n"))
        assertEquals("你好\n", press("你好\n世界"))
    }

    @Test
    fun `kana voicing marks go with their kana`() {
        // Combining (U+3099, U+309A): the decomposed kana deletes as the precomposed one does.
        assertEquals(press("今日はが"), press("今日はか\u3099"))
        assertEquals(press("今日はぱ"), press("今日はは\u309A"))
        // Spacing (U+309B, U+309C) and half-width (U+FF9E, U+FF9F): never split from the kana before them.
        for (marked in listOf("今日はか\u309B", "今日はは\u309C", "テストｶ\uFF9E", "テストﾊ\uFF9F")) {
            val left = press(marked)
            assertTrue("$marked → $left", left.length <= marked.length - 2)
        }
    }
}
