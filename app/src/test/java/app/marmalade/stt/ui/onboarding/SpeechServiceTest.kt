package app.marmalade.stt.ui.onboarding

import app.marmalade.stt.recognizer.MarmaladeRecognitionService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechServiceTest {

    private val pkg = "app.marmalade.stt"
    private val cls = "app.marmalade.stt.recognizer.MarmaladeRecognitionService"

    @Test
    fun `our service is recognized in long and short form`() {
        assertTrue(SpeechService.isOurs("$pkg/$cls", pkg, cls))
        assertTrue(SpeechService.isOurs("$pkg/.recognizer.MarmaladeRecognitionService", pkg, cls))
        // The debug build: its package differs from the class's.
        assertTrue(SpeechService.isOurs("$pkg.debug/$cls", "$pkg.debug", cls))
    }

    @Test
    fun `anything else is not ours`() {
        assertFalse(SpeechService.isOurs(null, pkg, cls))
        assertFalse(SpeechService.isOurs("", pkg, cls))
        assertFalse(SpeechService.isOurs("com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService", pkg, cls))
        assertFalse(SpeechService.isOurs("$pkg.debug/$cls", pkg, cls)) // our other build
        assertFalse(SpeechService.isOurs(pkg, pkg, cls))
    }

    @Test
    fun `the adb command names the running build's package and our service class`() {
        assertEquals(
            "adb shell settings put secure voice_recognition_service $pkg/$cls",
            SpeechService.adbCommand(pkg, MarmaladeRecognitionService::class.java.name),
        )
        assertEquals(
            "adb shell settings put secure voice_recognition_service $pkg.debug/$cls",
            SpeechService.adbCommand("$pkg.debug", cls),
        )
        // What it sets reads back as ours.
        val value = SpeechService.adbCommand("$pkg.debug", cls).substringAfterLast(' ')
        assertTrue(SpeechService.isOurs(value, "$pkg.debug", cls))
    }
}
