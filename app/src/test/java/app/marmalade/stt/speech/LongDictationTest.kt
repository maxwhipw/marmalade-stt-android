package app.marmalade.stt.speech

import java.util.Collections
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A long dictation (#152) costs the same per utterance at minute 10 as at
 * minute 1: no decode, buffer or partial grows with the session's length,
 * only with the utterance's. The hub's voice lab re-checked all the audio so
 * far at every pause (its #22), which made a long session's work grow with
 * the square of its length.
 *
 * The script is one block (an utterance, then a pause the VAD ends it in)
 * repeated for 10 minutes, on virtual time as in [PartialSchedulingTest]: the
 * VAD advances the clock 32 ms per window, each decode by a cost that grows
 * with its audio. Every block must then cost exactly what the first one did.
 */
class LongDictationTest {

    private class VirtualClock {
        @Volatile
        var ms = 0L
    }

    /**
     * Silero as a function of the samples accepted: speech in the first
     * [speechSamples] of every [blockSamples], each utterance's segment
     * closing [minSilenceSamples] after its speech ends, holding exactly its
     * speech. Advances [clock] by each window's duration.
     */
    private class BlockVad(
        private val blockSamples: Int,
        private val speechSamples: Int,
        private val minSilenceSamples: Int,
        private val clock: VirtualClock,
    ) : SpeechVad {
        /** Samples accepted so far: where the session's consumer is in the script. */
        @Volatile
        var accepted = 0
            private set
        private val speech = mutableListOf<FloatArray>()
        private var speechFrom = -1
        private val segments = ArrayDeque<VadSegment>()

        override fun acceptWaveform(samples: FloatArray) {
            val inBlock = accepted % blockSamples
            if (inBlock < speechSamples) {
                if (speech.isEmpty()) speechFrom = accepted
                speech += samples.copyOf()
            }
            accepted += samples.size
            clock.ms += samples.size * 1000L / MIC_SAMPLE_RATE
            if (speech.isNotEmpty() && inBlock >= speechSamples + minSilenceSamples - samples.size) flush()
        }

        override fun isSpeechDetected() = (accepted - 1).mod(blockSamples) < speechSamples
        override fun empty() = segments.isEmpty()
        override fun front() = segments.first()
        override fun pop() {
            segments.removeFirst()
        }

        override fun flush() {
            if (speech.isEmpty()) return
            segments.addLast(VadSegment(speechFrom, speech.reduce { a, b -> a + b }))
            speech.clear()
        }

        override fun resetModel() = Unit
        override fun reset() = Unit
        override fun release() = Unit
    }

    /** One decode: the block it ran in, its audio, and whether it was a Final's (a closed segment waiting). */
    private data class Decode(val block: Int, val samples: Int, val final: Boolean)

    /** Costs 50 ms plus 0.1x the audio's duration, a fast phone's offline engine. */
    private class CostTranscriber(
        private val clock: VirtualClock,
        private val vad: SpeechVad,
        private val blockAt: () -> Int,
    ) : OfflineTranscriber {
        val decodes: MutableList<Decode> = Collections.synchronizedList(mutableListOf())

        override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean): String {
            decodes += Decode(blockAt(), samples.size, final = !vad.empty())
            clock.ms += 50 + samples.size / 160
            return "word${decodes.size}"
        }

        override fun release() = Unit
    }

    private class Run(val events: List<SttEvent>, val decodes: List<Decode>, val bufferPeak: Int, val preGainPeak: Int, val blocks: Int)

    /**
     * [minutes] of blocks of [speechHops] of speech and [pauseHops] of pause,
     * in [end] mode. A block is a whole number of VAD windows (a multiple of
     * 16 hops), so every block meets the same window boundaries.
     */
    private suspend fun dictate(minutes: Int, speechHops: Int = SPEECH_HOPS, pauseHops: Int = PAUSE_HOPS, end: EndOfDictation = EndOfDictation.PAUSE): Run {
        val blockHops = speechHops + pauseHops
        require(blockHops * HOP % StreamingSession.VAD_WINDOW_SIZE == 0)
        val blocks = minutes * 600 / blockHops
        val clock = VirtualClock()
        val vad = BlockVad(blockHops * HOP, speechHops * HOP, minSilenceSamples = 19_200, clock = clock)
        lateinit var s: StreamingSession
        val transcriber = CostTranscriber(clock, vad) { (vad.accepted - 1) / (blockHops * HOP) }
        val script = List(blocks * blockHops) { if (it % blockHops < speechHops) loudHop else quietHop }
        // Read in step (live = false): a live mic's 10 minutes, delivered at once, would read as 30 s
        // behind and stop (#154), and catch-up (#30) would skip partials, which are under test here.
        val mic = FakeMic(script, afterScript = { s.stop() }, live = false)
        s = StreamingSession(transcriber, vad, SessionOptions(end = end), openMic = { _, _ -> mic }, nowMs = { clock.ms }, catchUp = false)
        val events = s.run().toList().filterNot { it is SttEvent.Level }
        return Run(events, transcriber.decodes.toList(), s.bufferPeak, s.preGainPeak, blocks)
    }

    /**
     * The audio decoded in each block from the second (the first has no
     * pause before it for the pre-roll) to the last but one (stop() flushes
     * the last), Finals and partials apart.
     */
    private fun perBlock(run: Run, final: Boolean) =
        (1 until run.blocks - 1).map { b -> run.decodes.filter { it.block == b && it.final == final }.map { it.samples } }

    @Test
    fun `every utterance of a 10-minute dictation costs what the first one did`() = runTest(timeout = TEST_TIMEOUT) {
        val run = dictate(minutes = 10)

        assertEquals(37, run.blocks)
        assertEquals(run.blocks, run.events.count { it is SttEvent.Final })
        val finals = perBlock(run, final = true)
        val partials = perBlock(run, final = false)
        // One Final per utterance: its speech and some pre-roll, never the audio before that.
        val speech = SPEECH_HOPS * HOP
        assertTrue("${finals[0]}", finals[0].single() in speech..speech + StreamingSession.PREROLL_SAMPLES)
        for ((b, f) in finals.withIndex()) assertEquals("block ${b + 1}", finals[0], f)
        // Its partials decode exactly what the first block's did: a 12.8 s utterance
        // commits its older part once (PARTIAL_WINDOW_SAMPLES), so that path runs too.
        assertTrue("${partials[0]}", partials[0].size > 10)
        for ((b, p) in partials.withIndex()) assertEquals("block ${b + 1}", partials[0], p)
    }

    @Test
    fun `the session's audio stays one utterance long however long the dictation`() = runTest(timeout = TEST_TIMEOUT) {
        val short = dictate(minutes = 1)
        val long = dictate(minutes = 10)

        assertEquals(short.bufferPeak, long.bufferPeak)
        assertTrue("buffered ${long.bufferPeak} samples", long.bufferPeak <= SPEECH_HOPS * HOP + 3 * MIC_SAMPLE_RATE)
        assertEquals(short.preGainPeak, long.preGainPeak)
        assertTrue("held ${long.preGainPeak} samples", long.preGainPeak <= SPEECH_HOPS * HOP + 3 * PreGainAudio.LOOKBACK_SAMPLES)
        assertEquals(short.decodes.maxOf { it.samples }, long.decodes.maxOf { it.samples })
    }

    private companion object {
        /** 12.8 s of speech, then 3.2 s of pause: the VAD ends the utterance 1.2 s into it. */
        const val SPEECH_HOPS = 128
        const val PAUSE_HOPS = 32
    }
}
