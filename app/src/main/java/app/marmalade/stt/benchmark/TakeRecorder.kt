package app.marmalade.stt.benchmark

import app.marmalade.stt.speech.AudioPreprocessor
import app.marmalade.stt.speech.Df3Denoiser
import app.marmalade.stt.speech.HopPreprocessor
import app.marmalade.stt.speech.MIC_SAMPLE_RATE
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.NearSilence
import app.marmalade.stt.speech.NoiseReduction
import app.marmalade.stt.speech.SoftAgc
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.speech.VoiceIsolation
import app.marmalade.stt.speech.VoiceIsolator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext

/**
 * A recorded take: 16 kHz mono float PCM, in memory only.
 *
 * @property preGain the same instants before [SoftAgc], voice isolation and
 *   noise reduction (the same array when none ran): the live session judges
 *   near-silence on this.
 * @property softAgc true when [SoftAgc] ran on it because the mic had no
 *   platform AGC, as a live session would on this phone.
 */
class RecordedTake(val samples: FloatArray, val preGain: FloatArray, val softAgc: Boolean) {
    /** Zero both copies, before the take is dropped (D10: no audio waits in memory for the GC). */
    fun wipe() {
        samples.fill(0f)
        preGain.fill(0f)
    }
}

/**
 * Records one take for the A/B benchmark, **into memory only**: the samples
 * live in a FloatArray and are never written to disk or logged
 * (ARCHITECTURE.md D10).
 *
 * The mic is opened as a live session opens it (100 ms hops, platform
 * NoiseSuppressor/AGC on, the suppressor off with noise reduction) and every
 * hop goes through the session's own [HopPreprocessor]: the
 * [AudioPreprocessor] high-pass, then [SoftAgc] when the mic has no platform
 * AGC, then voice isolation (#188) and DeepFilterNet3 with noise reduction
 * (#169). So the engines hear
 * what they would hear live. The rest of `micSession` (its queue, lag monitor and 30 s backlog
 * cap, #154) doesn't apply: each hop is copied into the take as it is read,
 * so a take never falls behind the mic, and it lasts 30 s at most anyway.
 * One recorder per take.
 *
 * @param openMic mic factory, called with (hop size, attach the platform
 *   noise suppressor); production passes `::openMicCapture`.
 * @param maxSamples the cap; [MAX_TAKE_SECONDS] of audio by default.
 * @param newDenoiser the take's denoiser with noise reduction ([NoiseReduction]; tests give their own).
 * @param newIsolator the take's isolator with voice isolation ([VoiceIsolation]; tests give their own).
 */
class TakeRecorder internal constructor(
    private val openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture,
    private val maxSamples: Int = MAX_TAKE_SECONDS * MIC_SAMPLE_RATE,
    private val newDenoiser: () -> Df3Denoiser? = NoiseReduction::denoiserOrNull,
    private val newIsolator: () -> VoiceIsolator? = { VoiceIsolation.isolatorOrNull() },
) {
    @Volatile
    private var stopRequested = false

    /** End the take after the hop being read. Safe from any thread, also before [record] starts. */
    fun stop() {
        stopRequested = true
    }

    /**
     * Record until [stop] or [maxSamples], then return the preprocessed take
     * (possibly empty). Reads the mic on [Dispatchers.IO]; the mic is closed
     * and the full-size scratch copies are zeroed however this ends.
     *
     * @param noiseReduction as a live session would (`SpeechPrefs.noiseReduction`).
     * @param voiceIsolation as a live session would (`SpeechPrefs.voiceIsolation`): only beside a
     *   denoiser.
     * @param onProgress per hop: the hop's level in dBFS ([NearSilence.rmsDb])
     *   and the seconds recorded so far. Called on the recording thread.
     * @throws app.marmalade.stt.speech.MicCaptureException when the mic can't
     *   be opened or fails mid-take.
     */
    suspend fun record(
        noiseReduction: Boolean = false,
        voiceIsolation: Boolean = false,
        onProgress: (levelDb: Float, elapsedSeconds: Float) -> Unit,
    ): RecordedTake =
        withContext(Dispatchers.IO) {
            val buffer = FloatArray(maxSamples)
            var count = 0
            // Loaded before the mic opens, so no audio waits on it; a model that won't load keeps the platform suppressor.
            val denoiser = if (noiseReduction) newDenoiser() else null
            val isolator = if (voiceIsolation && denoiser != null) newIsolator() else null
            val mic = openMic(StreamingSession.MIC_HOP_SAMPLES, denoiser == null)
            val preprocessor = HopPreprocessor(mic.hasPlatformAgc, denoiser, isolator)
            val preGain = if (preprocessor.changesAudio) FloatArray(maxSamples) else null
            try {
                mic.hops
                    .takeWhile { !stopRequested }
                    // Ends right after the hop that fills the take, without another mic read.
                    .transformWhile<FloatArray, Nothing> { raw ->
                        val hop = preprocessor.process(raw)
                        val n = minOf(hop.audio.size, maxSamples - count)
                        preGain?.let { hop.preGain.copyInto(it, destinationOffset = count, endIndex = n) }
                        hop.audio.copyInto(buffer, destinationOffset = count, endIndex = n)
                        count += n
                        onProgress(NearSilence.rmsDb(hop.audio), count.toFloat() / MIC_SAMPLE_RATE)
                        count < maxSamples
                    }
                    .collect()
                val samples = buffer.copyOf(count)
                RecordedTake(samples, preGain = preGain?.copyOf(count) ?: samples, softAgc = preprocessor.softAgc)
            } finally {
                preprocessor.finishIsolation()
                mic.close()
                buffer.fill(0f)
                preGain?.fill(0f)
            }
        }

    companion object {
        /** The longest take. Long enough for a few sentences, short enough to keep slow engines bearable. */
        const val MAX_TAKE_SECONDS = 30
    }
}
