package app.marmalade.stt.speech

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Kotlin [VoiceIsolator] on the real x7-longcall files against the
 * harness's `run_live` (`tools/asr-bench/asrbench/voxlock.py`, itself
 * parity-checked against the voxlock package) on one clip, in the app's
 * 100 ms hops (#188). Needs the model, so it runs only when
 * VOXLOCK_PARITY_DIR points at a folder made by
 * `tools/voice-isolation/parity_ref.py` on this machine (int8 results differ
 * between CPUs); otherwise it is skipped.
 */
class VoiceIsolationParityTest {

    private fun floats(file: File): FloatArray {
        val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buf.remaining()).also { buf.get(it) }
    }

    @Test
    fun `the app's isolation matches the harness's on a real clip`() {
        val dir = System.getenv("VOXLOCK_PARITY_DIR")?.let(::File)
        assumeTrue("VOXLOCK_PARITY_DIR not set", dir != null && dir.isDirectory)
        val input = floats(File(dir, "input.f32"))
        val expected = floats(File(dir, "expected.f32"))
        val lockedAt = Json.parseToJsonElement(File(dir, "meta.json").readText()).jsonObject.getValue("locked_at").jsonPrimitive.int
        // The harness sets this on x86 (exact int8 without VNNI, #104); the same here, so both run the same kernels.
        OnnxVoxLockGraphs(
            File(dir, VoiceIsolation.ENROLL_FILE),
            File(dir, VoiceIsolation.CHUNK_FILE),
            mapOf("session.x64quantprecision" to "1"),
        ).use { graphs ->
            val iso = VoiceIsolator(graphs, runWarmUp = { it() }) // inline: the switch comes where VoxLock's does
            val hop = StreamingSession.MIC_HOP_SAMPLES
            val out = FloatArray(input.size / hop * hop)
            var locked = -1
            for (h in 0 until input.size / hop) {
                iso.process(input.copyOfRange(h * hop, (h + 1) * hop)).copyInto(out, h * hop)
                if (locked < 0 && iso.locked) locked = (h + 1) * hop
            }
            assertEquals("locked at the same sample", lockedAt, locked)
            assertEquals(null, iso.stopped)
            // The app's output is LATENCY late; the harness's last samples come from its flush, which the app doesn't run.
            val d = VoiceIsolator.LATENCY
            var worst = 0f
            var sumSq = 0.0
            for (n in 0 until out.size - d) {
                worst = maxOf(worst, abs(out[n + d] - expected[n]))
                sumSq += expected[n].toDouble() * expected[n]
            }
            val rms = sqrt(sumSq / (out.size - d))
            println("max |diff| $worst, reference rms $rms, locked at $locked")
            assertTrue("max |diff| $worst", worst < 1e-4f)
            // And the isolation did something: after the lock the output isn't the input.
            var changed = 0.0
            for (n in lockedAt + 8000 until out.size - d) changed += abs(out[n + d] - input[n])
            assertTrue("isolated audio equals the input", changed > 1.0)
        }
    }
}
