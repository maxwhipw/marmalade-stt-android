package app.marmalade.stt.debug

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.speech.CleanupPack
import app.marmalade.stt.speech.NoiseReduction
import app.marmalade.stt.speech.PlatformEffects
import app.marmalade.stt.speech.SpeedKnobs
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #169's live-mic knobs: DF3 and the platform noise suppressor / echo canceller, each switchable. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DebugKnobsTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun clear() {
        DebugKnobs.file(context).delete()
        DebugKnobs.apply(context)
    }

    @Test
    fun withoutKnobsEveryPlatformEffectIsOnAndNoiseReductionOff() {
        DebugKnobs.apply(context)
        assertTrue(PlatformEffects.noiseSuppressor)
        assertTrue(PlatformEffects.echoCanceler)
        assertNull(NoiseReduction.modelFile)
    }

    @Test
    fun knobsTurnPlatformEffectsOffAndPointNoiseReductionAtTheModel() {
        DebugKnobs.write(context, "noiseReduction=df3_stream.onnx, platformNs=false,platformAec=false")
        assertFalse(PlatformEffects.noiseSuppressor)
        assertFalse(PlatformEffects.echoCanceler)
        assertEquals(File(context.filesDir, "df3_stream.onnx"), NoiseReduction.modelFile)

        // Each is its own switch: the next write replaces the whole set.
        DebugKnobs.write(context, "platformAec=false,threads=2")
        assertTrue(PlatformEffects.noiseSuppressor)
        assertFalse(PlatformEffects.echoCanceler)
        assertNull(NoiseReduction.modelFile)
        assertEquals(2, SpeedKnobs.threads)
    }

    /** #192: the knob that asks for the installed voice-cleanup pack; absent, nothing asks (as in release). */
    @Test
    fun cleanupPackKnobAsksForTheInstalledPack() {
        DebugKnobs.apply(context)
        assertFalse(CleanupPack.requested)
        DebugKnobs.write(context, "cleanupPack=true,noiseReduction=df3_stream.onnx")
        assertTrue(CleanupPack.requested)
        assertEquals("a model's own knob still overrides it", File(context.filesDir, "df3_stream.onnx"), NoiseReduction.modelFile)
        DebugKnobs.write(context, "platformAec=false")
        assertFalse(CleanupPack.requested)
    }
}
