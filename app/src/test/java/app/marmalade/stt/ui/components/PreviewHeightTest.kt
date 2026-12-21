package app.marmalade.stt.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewHeightTest {

    @Test
    fun `a phone in portrait shows five lines`() {
        assertEquals(5, previewLines(914.dp)) // Pixel 6/8a, default display size
        assertEquals(5, previewLines(686.dp)) // the same at the largest display size
    }

    @Test
    fun `a phone in landscape keeps three`() {
        assertEquals(3, previewLines(411.dp))
        assertEquals(3, previewLines(599.dp))
    }

    @Test
    fun `a tablet shows five either way`() {
        assertEquals(5, previewLines(600.dp))
        assertEquals(5, previewLines(800.dp))
    }
}
