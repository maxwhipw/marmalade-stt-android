package app.marmalade.stt.speech

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** [PlatformHeadsetAudio] over Robolectric's AudioManager (#246): the calls, and its listeners coming and going. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlatformHeadsetAudioTest {

    private val am = ApplicationProvider.getApplicationContext<Application>().getSystemService(AudioManager::class.java)
    private val platform = shadowOf(am)
    private val audio = PlatformHeadsetAudio(am, Handler(Looper.getMainLooper()))
    private val sco = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO).build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `lists, sets and clears the communication device`() {
        platform.setAvailableCommunicationDevices(listOf(sco))
        assertEquals(listOf(CommDevice(sco.id, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)), audio.devices)
        assertTrue(audio.setDevice(sco.id))
        assertEquals(sco.id, audio.current)
        audio.clearDevice()
        assertNull(audio.current)
        assertFalse("a device that isn't there", audio.setDevice(sco.id + 1))
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
    }

    @Test
    fun `the watch hears devices and the communication device until it's closed`() {
        var changes = 0
        val watch = audio.watch { changes++ }
        idle()
        val registered = changes // the device callback reports what's there as it registers
        platform.addAvailableCommunicationDevice(sco, true)
        idle()
        assertEquals("a headset connected", registered + 1, changes)
        platform.callOnCommunicationDeviceChangedListeners(sco)
        idle()
        assertEquals("the communication device changed", registered + 2, changes)

        watch.close()
        platform.removeAvailableCommunicationDevice(sco, true)
        platform.callOnCommunicationDeviceChangedListeners(sco)
        idle()
        assertEquals("nothing after close", registered + 2, changes)
    }

    @Test
    fun `a check runs after its delay, and not once it's closed`() {
        var ran = 0
        audio.later(HeadsetMic.CONFIRM_MS) { ran++ }
        audio.later(HeadsetMic.CONFIRM_MS) { ran += 10 }.close()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(HeadsetMic.CONFIRM_MS - 1))
        assertEquals(0, ran)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(1, ran)
    }
}
