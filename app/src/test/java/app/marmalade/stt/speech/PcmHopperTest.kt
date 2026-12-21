package app.marmalade.stt.speech

import android.media.AudioFormat
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A decoder's PCM to the session's hops (#137): what [FileAudio] hands on. */
class PcmHopperTest {

    private fun pcm16(samples: ShortArray): ByteArray =
        ByteArray(samples.size * 2).also { b ->
            samples.forEachIndexed { i, s ->
                b[2 * i] = (s.toInt() and 0xff).toByte()
                b[2 * i + 1] = (s.toInt() shr 8).toByte()
            }
        }

    private fun float32(samples: FloatArray): ByteArray =
        ByteArray(samples.size * 4).also { b ->
            samples.forEachIndexed { i, f ->
                val bits = f.toRawBits()
                for (k in 0 until 4) b[4 * i + k] = (bits shr (8 * k)).toByte()
            }
        }

    private fun List<FloatArray>.joined(): FloatArray = fold(FloatArray(0)) { a, b -> a + b }

    @Test
    fun `16 kHz mono 16-bit comes through as the mic's samples, in 100 ms hops and a shorter last one`() {
        val samples = ShortArray(4_000) { ((it * 37) % 65_536 - 32_768).toShort() }
        val hopper = PcmHopper(HOP)
        val hops = hopper.format(MIC_SAMPLE_RATE, 1, AudioFormat.ENCODING_PCM_16BIT) +
            hopper.push(pcm16(samples), samples.size * 2) + hopper.finish()

        assertEquals(listOf(HOP, HOP, 800), hops.map { it.size })
        assertArrayEquals(FloatArray(samples.size) { samples[it] / 32768f }, hops.joined(), 0f)
        assertEquals(4_000L, hopper.samplesOut)
    }

    @Test
    fun `48 kHz float stereo is downmixed, then resampled as the Resampler does it`() {
        val frames = 48_000
        val left = FloatArray(frames) { (0.5 * sin(2 * PI * 440 * it / 48_000.0)).toFloat() }
        val right = FloatArray(frames) { (0.25 * sin(2 * PI * 1000 * it / 48_000.0)).toFloat() }
        val interleaved = FloatArray(frames * 2) { if (it % 2 == 0) left[it / 2] else right[it / 2] }
        val hopper = PcmHopper(HOP)
        hopper.format(48_000, 2, AudioFormat.ENCODING_PCM_FLOAT)
        // In uneven buffers, as a decoder hands them out.
        val bytes = float32(interleaved)
        val hops = mutableListOf<FloatArray>()
        var at = 0
        var size = 1_000
        while (at < bytes.size) {
            val n = minOf(size, bytes.size - at)
            hops += hopper.push(bytes.copyOfRange(at, at + n), n)
            at += n
            size = size * 7 % 9_001 + 3 // odd sizes: frames split across buffers
        }
        hops += hopper.finish()

        val mono = FloatArray(frames) { (left[it] + right[it]) / 2 }
        val resampler = Resampler(48_000, MIC_SAMPLE_RATE)
        val expected = resampler.process(mono) + resampler.flush()
        assertEquals(16_000, expected.size)
        assertArrayEquals(expected, hops.joined(), 0f)
        assertTrue(hops.dropLast(1).all { it.size == HOP })
    }

    @Test
    fun `a decoder that changes its rate mid-way gets the old rate's tail first`() {
        val hopper = PcmHopper(HOP)
        hopper.format(22_050, 1, AudioFormat.ENCODING_PCM_16BIT)
        val first = hopper.push(pcm16(ShortArray(22_050) { 1000 }), 22_050 * 2)
        val tail = hopper.format(44_100, 1, AudioFormat.ENCODING_PCM_16BIT)
        val second = hopper.push(pcm16(ShortArray(44_100) { 1000 }), 44_100 * 2) + hopper.finish()

        // The 22 kHz resampler's held samples come out at the change: its whole second.
        assertEquals(16_000, (first + tail).joined().size)
        // A second at each rate: 2 s at 16 kHz in all.
        assertEquals(32_000, (first + tail + second).joined().size)
        // The same format again changes nothing.
        assertTrue(hopper.format(44_100, 1, AudioFormat.ENCODING_PCM_16BIT).isEmpty())
    }

    @Test
    fun `formats outside what the stream capture reads are refused`() {
        assertFalse(PcmHopper.supports(16_000, 9, AudioFormat.ENCODING_PCM_16BIT))
        assertFalse(PcmHopper.supports(4_000, 1, AudioFormat.ENCODING_PCM_16BIT))
        assertFalse(PcmHopper.supports(16_000, 1, AudioFormat.ENCODING_MP3))
        assertTrue(PcmHopper.supports(96_000, 6, AudioFormat.ENCODING_PCM_24BIT_PACKED))
    }
}
