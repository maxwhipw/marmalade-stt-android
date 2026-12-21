package app.marmalade.stt.speech

import android.media.AudioDeviceInfo
import android.media.AudioManager
import app.marmalade.stt.speech.FakeHeadsetAudio.Companion.BLE
import app.marmalade.stt.speech.FakeHeadsetAudio.Companion.EARPIECE
import app.marmalade.stt.speech.FakeHeadsetAudio.Companion.SCO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** [HeadsetMic]: the voice keyboard's Bluetooth key and the route around its mic (#246, GitHub #41). */
class HeadsetMicTest {

    private class Mic : MicCapture {
        var closed = false
        override val hops = kotlinx.coroutines.flow.emptyFlow<FloatArray>()
        override fun close() {
            closed = true
        }
    }

    private val audio = FakeHeadsetAudio()
    private val headset = HeadsetMic(audio)

    private fun connect(vararg d: CommDevice) {
        audio.devices = audio.devices + d
        audio.changed()
    }

    private fun disconnect(d: CommDevice) {
        audio.devices = audio.devices - d
        if (audio.current == d.id) audio.current = null
        audio.changed()
    }

    /** The panel shown, the stored choice read, a headset connected. */
    private fun shown(want: Boolean) {
        audio.devices += SCO
        headset.want(want)
        headset.watching()
    }

    @Test
    fun `no key without a device that offers a mic, and none while the panel is away`() {
        headset.want(false)
        val watch = headset.watching()
        assertEquals(HeadsetKey.HIDDEN, headset.state.value.key)
        // Music-only Bluetooth (A2DP) isn't a communication device; a BLE speaker has no mic.
        connect(CommDevice(30, AudioDeviceInfo.TYPE_BLE_SPEAKER))
        assertEquals(HeadsetKey.HIDDEN, headset.state.value.key)
        connect(SCO)
        assertEquals(HeadsetKey.OFF, headset.state.value.key)
        watch.close()
        watch.close()
        assertEquals(HeadsetKey.HIDDEN, headset.state.value.key)
        assertEquals(0, audio.watching)
    }

    @Test
    fun `no key until the remembered choice is read, so it never flashes off then on`() {
        audio.devices += SCO
        headset.watching()
        assertEquals(HeadsetKey.HIDDEN, headset.state.value.key)
        headset.want(true)
        assertEquals("between sessions the key shows the choice", HeadsetKey.ON, headset.state.value.key)
    }

    @Test
    fun `the default leaves the mic alone, even with a headset there`() {
        shown(want = false)
        headset.around { Mic() }.close()
        assertTrue(audio.requests.isEmpty())
        assertEquals(0, audio.clears)
        assertEquals(HeadsetKey.OFF, headset.state.value.key)
    }

    @Test
    fun `wanted, the mic opens first, then the headset is asked for, and it's given back as the mic closes`() {
        shown(want = true)
        val inner = Mic()
        val mic = headset.around {
            assertTrue("nothing slow before the mic opens", audio.requests.isEmpty())
            inner
        }
        assertEquals(listOf(SCO.id), audio.requests)
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
        mic.close()
        mic.close()
        assertTrue(inner.closed)
        assertEquals(1, audio.clears)
        assertNull(audio.current)
        assertEquals("the panel still watches; the choice is kept", HeadsetKey.ON, headset.state.value.key)
    }

    @Test
    fun `an LE Audio headset gets no key and isn't asked for, alone or beside a classic one (#274)`() {
        audio.devices += BLE
        headset.want(true)
        val watch = headset.watching()
        assertEquals(HeadsetKey.HIDDEN, headset.state.value.key)
        headset.around { Mic() }.close()
        assertTrue("the phone's mic", audio.requests.isEmpty())
        audio.devices += SCO
        audio.changed()
        assertEquals(HeadsetKey.ON, headset.state.value.key)
        headset.around { Mic() }
        assertEquals(listOf(SCO.id), audio.requests)
        watch.close()
    }

    @Test
    fun `a failed open asks for nothing`() {
        audio.devices += SCO
        headset.want(true)
        try {
            headset.around { throw MicCaptureException("no mic") }
            fail()
        } catch (expected: MicCaptureException) {
        }
        assertTrue(audio.requests.isEmpty())
        assertEquals(0, audio.watching)
    }

    @Test
    fun `the headset going mid-capture falls back to the phone mic for the rest of it`() {
        shown(want = true)
        val mic = headset.around { Mic() }
        disconnect(SCO)
        assertEquals(HeadsetState(HeadsetKey.HIDDEN, fellBack = true), headset.state.value)
        // Another headset arriving later in the same capture isn't taken: the message stays true.
        connect(CommDevice(11, AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = true), headset.state.value)
        assertEquals(listOf(SCO.id), audio.requests)
        mic.close()
        assertFalse("the next session starts clean", headset.state.value.fellBack)
        assertEquals("the choice is kept", HeadsetKey.ON, headset.state.value.key)
    }

    @Test
    fun `a refused headset falls back, and a tap on the unlit key tries it again`() {
        audio.refuse += SCO.id
        shown(want = true)
        val mic = headset.around { Mic() }
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = true), headset.state.value)
        audio.refuse.clear()
        headset.want(true)
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
        assertEquals(SCO.id, audio.current)
        // A tap on the lit key: the phone's mic.
        headset.want(false)
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = false), headset.state.value)
        assertNull(audio.current)
        mic.close()
    }

    @Test
    fun `lit only while the link is up, a link that never comes is given up`() {
        audio.slowLink = true
        shown(want = true)
        val mic = headset.around { Mic() }
        // The first request's wait (the voice link opening): lit, and a change meanwhile doesn't ask again.
        assertEquals(HeadsetKey.ON, headset.state.value.key)
        audio.changed()
        assertEquals(listOf(SCO.id), audio.requests)
        repeat(HeadsetMic.MAX_ATTEMPTS) {
            audio.elapse()
            assertEquals("not lit while the platform routes elsewhere", HeadsetKey.OFF, headset.state.value.key)
            assertFalse(headset.state.value.fellBack)
        }
        assertEquals(1 + HeadsetMic.MAX_ATTEMPTS, audio.requests.size)
        audio.elapse()
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = true), headset.state.value)
        assertEquals(1, audio.clears)
        mic.close()
        assertEquals(1, audio.clears)
    }

    @Test
    fun `a link that opens late lights the key and stays lit`() {
        audio.slowLink = true
        shown(want = true)
        headset.around { Mic() }
        audio.current = SCO.id
        audio.changed()
        audio.elapse()
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
        assertEquals(listOf(SCO.id), audio.requests)
    }

    @Test
    fun `a link that drops goes unlit, and coming back lights it and resets the count`() {
        shown(want = true)
        headset.around { Mic() }
        repeat(5) {
            // The headset closes its link while it stays connected; the request brings it back.
            audio.slowLink = true
            audio.current = null
            audio.changed()
            assertEquals(HeadsetKey.OFF, headset.state.value.key)
            audio.current = SCO.id
            audio.elapse()
            assertEquals(HeadsetKey.ON, headset.state.value.key)
        }
        assertFalse(headset.state.value.fellBack)
    }

    @Test
    fun `a link that drops and comes back at once, again and again, is never given up`() {
        shown(want = true)
        headset.around { Mic() }
        repeat(HeadsetMic.MAX_ATTEMPTS + 3) {
            // The platform routes elsewhere; the repeat request routes at once (no timer involved).
            audio.current = null
            audio.changed()
            assertEquals(SCO.id, audio.current)
        }
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
        assertEquals(1 + HeadsetMic.MAX_ATTEMPTS + 3, audio.requests.size)
        assertEquals(0, audio.clears)
    }

    @Test
    fun `phone calls that end again and again never use up the headset's retries`() {
        shown(want = true)
        headset.around { Mic() }
        repeat(HeadsetMic.MAX_ATTEMPTS + 2) {
            audio.mode = AudioManager.MODE_IN_CALL
            audio.current = EARPIECE.id
            audio.changed()
            // The call ends; this platform doesn't hand the route back by itself, so it's asked for again.
            audio.mode = AudioManager.MODE_NORMAL
            audio.changed()
            assertEquals(SCO.id, audio.current)
        }
        assertFalse(headset.state.value.fellBack)
        assertEquals(HeadsetKey.ON, headset.state.value.key)
    }

    @Test
    fun `a capture that closes with a check pending - the check finds nothing to do`() {
        audio.slowLink = true
        shown(want = true)
        val mic = headset.around { Mic() }
        mic.close()
        val requests = audio.requests.size
        audio.elapse()
        assertEquals(requests, audio.requests.size)
        assertEquals(1, audio.clears)
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
    }

    @Test
    fun `the stored choice applies once per process, never over a tap`() {
        audio.devices += SCO
        headset.watching()
        headset.restore(true)
        assertEquals(HeadsetKey.ON, headset.state.value.key)
        headset.tap {}
        assertEquals(HeadsetKey.OFF, headset.state.value.key)
        // A second keyboard service's late read of the old value.
        headset.restore(true)
        assertEquals(HeadsetKey.OFF, headset.state.value.key)
    }

    @Test
    fun `quick taps each see the last one's result, on the route's thread`() {
        val posted = mutableListOf<Runnable>()
        val h = HeadsetMic(audio) { posted += it }
        audio.devices += SCO
        h.restore(false)
        h.watching()
        val saved = mutableListOf<Boolean>()
        h.tap { saved += it }
        h.tap { saved += it }
        h.tap { saved += it }
        posted.forEach { it.run() }
        assertEquals(listOf(true, false, true), saved)
        assertEquals(HeadsetKey.ON, h.state.value.key)
    }

    @Test
    fun `a tap that arrives after the headset went does nothing and saves nothing`() {
        val posted = mutableListOf<Runnable>()
        val h = HeadsetMic(audio) { posted += it }
        audio.devices += SCO
        h.restore(false)
        h.watching()
        posted.forEach { it.run() }
        posted.clear()
        assertEquals(HeadsetKey.OFF, h.state.value.key)
        // The headset goes, and the route's thread hears it before the tap it raced with.
        audio.devices -= SCO
        audio.changed()
        val saved = mutableListOf<Boolean>()
        h.tap { saved += it }
        posted.forEach { it.run() }
        posted.clear()
        assertEquals(HeadsetKey.HIDDEN, h.state.value.key)
        assertEquals("not saved as the headset's mic", emptyList<Boolean>(), saved)
        // Back again, the choice is still the phone's mic.
        audio.devices += SCO
        audio.changed()
        posted.forEach { it.run() }
        assertEquals(HeadsetKey.OFF, h.state.value.key)
    }

    @Test
    fun `a phone call has the route meanwhile, and isn't counted against the headset`() {
        shown(want = true)
        headset.around { Mic() }
        audio.mode = AudioManager.MODE_IN_CALL
        audio.current = EARPIECE.id
        repeat(5) {
            audio.changed()
            audio.elapse()
        }
        assertEquals(listOf(SCO.id), audio.requests)
        assertEquals("the call's mic, not the headset's", HeadsetKey.OFF, headset.state.value.key)
        assertFalse(headset.state.value.fellBack)
        audio.mode = AudioManager.MODE_NORMAL
        audio.current = SCO.id
        audio.changed()
        assertEquals(HeadsetKey.ON, headset.state.value.key)
    }

    @Test
    fun `a tap while listening switches at once, both ways`() {
        shown(want = false)
        val mic = headset.around { Mic() }
        headset.want(true)
        assertEquals(SCO.id, audio.current)
        assertEquals(HeadsetKey.ON, headset.state.value.key)
        headset.want(false)
        assertNull(audio.current)
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = false), headset.state.value)
        mic.close()
        assertEquals(1, audio.clears)
    }

    @Test
    fun `wanted between sessions, nothing is routed until a capture opens`() {
        shown(want = true)
        assertTrue(audio.requests.isEmpty())
    }

    @Test
    fun `a request that throws (a SecurityException) is a refusal, the phone mic and the message`() {
        audio.throwing += "set"
        shown(want = true)
        val mic = headset.around { Mic() }
        assertEquals(HeadsetState(HeadsetKey.OFF, fellBack = true), headset.state.value)
        mic.close()
        assertEquals(HeadsetState(HeadsetKey.ON, fellBack = false), headset.state.value)
        assertEquals("the capture's watch is gone, the panel's stays", 1, audio.watching)
    }

    @Test
    fun `every other platform call throwing still ends clean, no crash and no capture left open`() {
        for (call in listOf("clear", "devices", "current", "mode", "later", "watch", "unwatch")) {
            val a = FakeHeadsetAudio().apply {
                devices = devices + SCO
                slowLink = true // so the checks (later, current, mode) run
            }
            val h = HeadsetMic(a)
            h.want(true)
            val panel = h.watching()
            a.throwing += call
            val mic = h.around { Mic() }
            a.changed()
            a.elapse()
            a.changed()
            mic.close()
            a.throwing.clear()
            // The capture ended clean while the panel still shows: no fallback left behind, the
            // choice kept, the route given back.
            h.want(true)
            assertEquals(call, HeadsetState(HeadsetKey.ON, fellBack = false), h.state.value)
            // (A clear that throws leaves it to the platform, which drops it with the process.)
            if (call != "clear") assertNull(call, a.current)
            panel.close()
            assertEquals(call, HeadsetState(), h.state.value)
            if (call != "watch") assertEquals("$call: watcher unregistered", 0, a.watching)
            // Clean enough for the next capture: it asks for the headset again.
            val before = a.requests.size
            h.watching()
            h.around { Mic() }.close()
            assertTrue("$call: next capture", a.requests.size > before)
        }
    }

    @Test
    fun `a headset that disappears from a throwing device list falls back with the message`() {
        shown(want = true)
        headset.around { Mic() }
        audio.throwing += "devices"
        audio.changed()
        assertEquals(HeadsetState(HeadsetKey.HIDDEN, fellBack = true), headset.state.value)
        assertEquals(1, audio.clears)
    }

    @Test
    fun `everything runs on the route's own thread, none of it on the caller's`() {
        val posted = mutableListOf<Runnable>()
        val h = HeadsetMic(audio) { posted += it }
        audio.devices += SCO
        h.want(true)
        h.watching()
        val mic = h.around { Mic() }
        mic.close()
        assertTrue("nothing ran yet", audio.requests.isEmpty() && audio.watching == 0)
        posted.forEach { it.run() }
        assertEquals(listOf(SCO.id), audio.requests)
        assertEquals(1, audio.clears)
    }

    @Test
    fun `no platform (before Android 12), no key, and the mic opens as before`() {
        val none = HeadsetMic(null)
        none.want(true)
        none.watching().close()
        val mic = Mic()
        assertTrue(none.around { mic } === mic)
        assertEquals(HeadsetState(), none.state.value)
    }
}
