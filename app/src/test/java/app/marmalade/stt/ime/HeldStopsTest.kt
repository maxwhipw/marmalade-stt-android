package app.marmalade.stt.ime

import android.app.Application
import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.marmalade.stt.textproc.HeldStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #249: the voice keyboard's held full stops, by field. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HeldStopsTest {

    private fun info(inputType: Int, imeOptions: Int = 0) = EditorInfo().apply {
        packageName = "app.chat"
        fieldId = 42
        this.inputType = inputType
        this.imeOptions = imeOptions
    }

    private val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE

    @Test
    fun `a chat field is kept by its app and id`() {
        assertEquals(HeldStops.Field("app.chat", 42), HeldStops.fieldOf(info(text)))
    }

    @Test
    fun `password fields and no-learning fields are private`() {
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )) {
            assertNull("$type", HeldStops.fieldOf(info(type)))
        }
        assertNull(HeldStops.fieldOf(info(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)))
    }

    @Test
    fun `a visible password field is ordinary, as for the delete key`() {
        // Ordinary fields use it to turn autocorrect off (#228's isPassword).
        val visible = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertEquals(HeldStops.Field("app.chat", 42), HeldStops.fieldOf(info(visible)))
    }

    @Test
    fun `at most a few fields are kept, the oldest going first`() {
        val stops = HeldStops()
        val stop = HeldStop.of("Hello", '.', "")
        for (i in 0..HeldStops.MAX_FIELDS) stops.set(HeldStops.Field("app", i), stop)
        assertNull(stops.get(HeldStops.Field("app", 0)))
        assertEquals(stop, stops.get(HeldStops.Field("app", HeldStops.MAX_FIELDS)))
    }

    @Test
    fun `a stop expires after an hour, and keeping another drops it`() {
        var now = 0L
        val stops = HeldStops { now }
        val stop = HeldStop.of("Hello", '.', "")
        stops.set(HeldStops.Field("app", 1), stop)
        stops.set(HeldStops.Field("app", 2), stop)
        now = HeldStops.MAX_AGE_MS
        assertEquals(stop, stops.get(HeldStops.Field("app", 1)))
        now = HeldStops.MAX_AGE_MS + 1
        stops.set(HeldStops.Field("app", 3), stop)
        assertEquals(1, stops.size)
        assertNull(stops.get(HeldStops.Field("app", 2)))
    }

    @Test
    fun `the default clock counts deep sleep`() {
        val source = java.io.File("src/main/java/app/marmalade/stt/ime/HeldStops.kt").readText()
        assertTrue(source.contains("SystemClock.elapsedRealtime()"))
        assertEquals(60 * 60_000L, HeldStops.MAX_AGE_MS)
    }
}
