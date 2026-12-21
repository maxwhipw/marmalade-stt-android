package app.marmalade.stt.speech

import app.marmalade.stt.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #169: the platform noise suppressor stays off a mic opened for DeepFilterNet3, and only a debug build
 * can leave it or the echo canceller off otherwise.
 */
class PlatformEffectsTest {

    @After
    fun restore() {
        PlatformEffects.noiseSuppressor = true
        PlatformEffects.echoCanceler = true
    }

    @Test
    fun releaseBuildsKeepEveryPlatformEffectOn() {
        PlatformEffects.noiseSuppressor = false
        PlatformEffects.echoCanceler = false
        // Runs in both unit-test variants: debug turns them off, release ignores it.
        assertEquals(!BuildConfig.DEBUG, PlatformEffects.noiseSuppressor)
        assertEquals(!BuildConfig.DEBUG, PlatformEffects.echoCanceler)
    }

    @Test
    fun theNoiseSuppressorIsAttachedOnlyWithoutDf3() {
        assertTrue(PlatformEffects.noiseSuppressorFor(platformNs = true))
        assertFalse(PlatformEffects.noiseSuppressorFor(platformNs = false))
        PlatformEffects.noiseSuppressor = false
        assertEquals(!BuildConfig.DEBUG, PlatformEffects.noiseSuppressorFor(platformNs = true))
        assertFalse(PlatformEffects.noiseSuppressorFor(platformNs = false))
    }
}
