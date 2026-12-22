package app.marmalade.stt.speech

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.InterruptedIOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Why an audio file can't be transcribed (#137). */
class FileAudioException(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Reason {
        /** The file couldn't be opened or read, or Android has no decoder for its audio. */
        UNREADABLE,

        /** The file has no audio track. */
        NO_AUDIO,
    }
}

/** A decoded audio file as a session's capture, with its progress ([FileAudio]; tests fake it). */
interface AudioFile : MicCapture {
    /** The audio's length in ms, or null when the file doesn't say. */
    val durationMs: Long?

    /** Audio handed to the session so far, in ms. */
    val decodedMs: Long

    /** Reading ended well before the file's stated length: an I/O error, which the extractor reports as the end. */
    val cutShort: Boolean get() = false
}

/**
 * An audio file the user picked or shared (#137), decoded as a [MicCapture]
 * so a listening session transcribes it as it would the mic:
 * [SpeechEngineManager.listen] with it as [ListenRequest.audioInput].
 *
 * Android's own `MediaExtractor` and `MediaCodec` decode it (no library, so
 * nothing GPL), straight from the file descriptor the picker or the sharing
 * app handed over: no copy is made, in the cache or anywhere, and nothing is
 * written. Each decoded buffer goes through a [PcmHopper] (downmix, resample to
 * [MIC_SAMPLE_RATE], 100 ms hops) and on to the session as soon as it is
 * decoded.
 *
 * Not [live]: the session reads it only as fast as it consumes it, through
 * its small non-live queue ([NON_LIVE_QUEUED_HOPS]), so memory stays the same
 * whatever the file's length; and not [paced]: a file never counts as the
 * engine falling behind. No platform AGC ([hasPlatformAgc] false), as for a
 * caller's stream: a quiet recording gets [SoftAgc], as the mic does.
 *
 * [decodedMs] counts the audio handed on so far, for progress against
 * [durationMs]. One collection of [hops]; [close] from any thread ends it,
 * and the decoder and the file are released once, when it ends (or at
 * [close], if it never started).
 *
 * Two failures look like something else and are caught here. The extractor
 * reports a read error (a provider whose file goes away partway) as the end
 * of the file: [cutShort] says so when reading ended well before the file's
 * stated length ([FileReadChecks.endedEarly]) and the file no longer reads to
 * its end ([readsToItsEnd]). A stated length is often only an estimate (a VBR
 * MP3 without a Xing or VBRI header, a WAV header claiming more data than
 * there is), so ending short of it alone isn't a failed read (#218). And a decoder that stops
 * giving output would hold the run, its service and its wake lock until the
 * user cancels: [hops] fails instead ([FileReadChecks.Stall]).
 */
class FileAudio private constructor(
    private val file: AssetFileDescriptor,
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val trackFormat: MediaFormat,
    /** The audio track's length, or null when the file doesn't say. */
    override val durationMs: Long?,
) : AudioFile {

    override val live: Boolean get() = false

    override val hasPlatformAgc: Boolean get() = false

    /** Audio decoded and handed to the session so far, in ms (a few hops ahead of what it has transcribed). */
    @Volatile
    override var decodedMs: Long = 0L
        private set

    @Volatile
    override var cutShort: Boolean = false
        private set

    /** The last compressed sample's time, in µs; -1 before the first. The decoding loop's only. */
    private var lastSampleUs = -1L

    /** The byte just past the file's end when it was opened, or -1 if the descriptor doesn't say (not a regular file). */
    private val endAtOpen: Long = fileEnd()

    private val lock = Any()
    private var closed = false // guarded by lock
    private var decoding = false // guarded by lock: the decoder is in use, only the loop may release it
    private var released = false // guarded by lock

    override val hops: Flow<FloatArray> = flow {
        synchronized(lock) {
            if (closed || decoding || released) return@flow
            decoding = true
        }
        try {
            val hopper = PcmHopper(StreamingSession.MIC_HOP_SAMPLES)
            var formatSet = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var bytes = ByteArray(0)
            val stall = FileReadChecks.Stall()
            while (!isClosed()) {
                currentCoroutineContext().ensureActive()
                val out = mutableListOf<FloatArray>()
                var ended = false
                try {
                    if (!inputDone) {
                        when (queueInput()) {
                            Input.NONE -> Unit
                            Input.QUEUED -> stall.progressed()
                            Input.END -> {
                                inputDone = true
                                stall.progressed()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || index >= 0) stall.progressed()
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            setFormat(hopper, codec.outputFormat, out)
                            formatSet = true
                        }
                        index >= 0 -> {
                            if (!formatSet) {
                                // No format change came first: the decoder's output is the track's rate and channels.
                                setFormat(hopper, codec.outputFormat, out)
                                formatSet = true
                            }
                            if (info.size > 0) {
                                val buffer = checkNotNull(codec.getOutputBuffer(index)) { "no output buffer $index" }
                                if (bytes.size < info.size) bytes = ByteArray(info.size)
                                buffer.position(info.offset)
                                buffer.get(bytes, 0, info.size)
                                out += hopper.push(bytes, info.size)
                            }
                            codec.releaseOutputBuffer(index, false)
                            ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        }
                    }
                } catch (e: FileAudioException) {
                    throw MicCaptureException("Couldn't decode the file: ${e.message}", e)
                } catch (e: IllegalStateException) {
                    // MediaCodec.CodecException is one; so is a decoder that died.
                    throw MicCaptureException("Couldn't decode the file", e)
                } catch (e: IllegalArgumentException) {
                    throw MicCaptureException("Couldn't decode the file", e)
                }
                if (ended) out += hopper.finish()
                for (hop in out) {
                    decodedMs = hopper.samplesOut * 1000 / MIC_SAMPLE_RATE
                    emit(hop)
                }
                decodedMs = hopper.samplesOut * 1000 / MIC_SAMPLE_RATE
                if (ended) break
                // The time the session took over the hops isn't the decoder's.
                if (out.isNotEmpty()) stall.progressed()
                if (stall.stalled(inputDone)) throw MicCaptureException("The decoder stopped giving output")
            }
        } finally {
            synchronized(lock) {
                decoding = false
                releaseLocked()
            }
        }
    }

    private fun isClosed(): Boolean = synchronized(lock) { closed }

    private enum class Input { NONE, QUEUED, END }

    /** Feeds the decoder one compressed sample if it has room, or the end of the track. */
    private fun queueInput(): Input {
        val index = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
        if (index < 0) return Input.NONE
        val buffer = checkNotNull(codec.getInputBuffer(index)) { "no input buffer $index" }
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) {
            // The end of the file, or a read error: the extractor says the same for both.
            if (FileReadChecks.endedEarly(lastSampleUs, durationMs)) {
                cutShort = !readsToItsEnd()
                val at = "Reading stopped at ${maxOf(lastSampleUs, 0) / 1000} ms of $durationMs ms"
                Log.w(TAG, if (cutShort) "$at: the file no longer reads to its end" else "$at; the file is whole, its length an estimate")
            }
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return Input.END
        }
        lastSampleUs = extractor.sampleTime
        codec.queueInputBuffer(index, 0, size, lastSampleUs, 0)
        extractor.advance()
        return Input.QUEUED
    }

    private fun fileEnd(): Long = try {
        val size = Os.fstat(file.fileDescriptor).st_size
        if (file.declaredLength >= 0) minOf(size, file.startOffset + file.declaredLength) else size
    } catch (e: ErrnoException) {
        -1L
    }

    /**
     * Whether the file still reads to the end it had when opened: it is no
     * shorter, and bytes across the part the extractor never reached read,
     * through to the last. The extractor's "end" after a read error (a
     * provider failing, a file cut while read) then shows as false; a
     * container whose stated length was only an estimate as true. False when
     * it can't be told, so an early end then counts as cut short.
     *
     * The unread part starts about where the stated length puts the last
     * sample ([lastSampleUs] of [durationMs]); that falls inside the file
     * when the length was overstated. Several points across it, not only the
     * last byte: a file's tail (an M4A's moov box, an MP3's ID3v1 tag) is read
     * at open and may be answered from a cache. A read error that has gone
     * away by now can't be told from a whole file (#218).
     */
    private fun readsToItsEnd(): Boolean {
        val end = endAtOpen
        if (end <= 0) return false
        val fd = file.fileDescriptor
        val reached = if (durationMs == null || lastSampleUs <= 0) 0L else (end * (lastSampleUs / 1000.0 / durationMs)).toLong()
        val from = reached.coerceIn(0L, end - 1)
        val probes = (0 until PROBES).map { from + (end - 1 - from) * it / PROBES } + (end - 1)
        val one = ByteArray(1)
        return try {
            Os.fstat(fd).st_size >= end && probes.all { Os.pread(fd, one, 0, 1, it) == 1 }
        } catch (e: ErrnoException) {
            false
        } catch (e: InterruptedIOException) {
            false
        }
    }

    private fun setFormat(hopper: PcmHopper, format: MediaFormat, out: MutableList<FloatArray>) {
        val rate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, trackFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, 0))
        val channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, trackFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, 0))
        val encoding = format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        if (!PcmHopper.supports(rate, channels, encoding)) {
            throw FileAudioException(
                FileAudioException.Reason.UNREADABLE,
                "decoded audio is $rate Hz, $channels channels, encoding $encoding",
            )
        }
        out += hopper.format(rate, channels, encoding)
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            if (!decoding) releaseLocked()
        }
    }

    /** Caller holds [lock]. */
    private fun releaseLocked() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
        runCatching { file.close() }
    }

    companion object {
        private const val TAG = "FileAudio"

        /** Reads across the part of a file the extractor never reached, besides its last byte ([readsToItsEnd]). */
        private const val PROBES = 8

        /** How long one wait for a decoder buffer lasts, in µs: short, so a [close] is noticed soon. */
        private const val DEQUEUE_TIMEOUT_US = 10_000L

        private fun MediaFormat.intOr(key: String, default: Int): Int = if (containsKey(key)) getInteger(key) else default

        /**
         * Opens [uri]'s first audio track and a decoder for it. Blocking (it
         * reads the file's header): call it off the main thread. Throws
         * [FileAudioException]: [FileAudioException.Reason.NO_AUDIO] for a
         * file without an audio track, [FileAudioException.Reason.UNREADABLE]
         * for one that can't be opened or read, or whose audio Android can't
         * decode. [cancel] ends a wait for the file's provider, which may be
         * downloading it, if the provider heeds it (#285).
         */
        fun open(resolver: ContentResolver, uri: Uri, cancel: CancellationSignal? = null): FileAudio {
            val file = try {
                resolver.openAssetFileDescriptor(uri, "r", cancel)
            } catch (e: Exception) {
                // FileNotFoundException, SecurityException (no grant), IllegalArgumentException (bad URI),
                // OperationCanceledException ([cancel]).
                throw FileAudioException(FileAudioException.Reason.UNREADABLE, "couldn't open the file", e)
            } ?: throw FileAudioException(FileAudioException.Reason.UNREADABLE, "no file behind the link")
            return open(file)
        }

        /** [open] on a descriptor already opened, which this then owns (closed on failure too). Tests: a failing provider's. */
        internal fun open(file: AssetFileDescriptor): FileAudio {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                try {
                    extractor.setDataSource(file)
                } catch (e: Exception) {
                    // IOException: not a container Android reads (or a stream it can't seek in).
                    throw FileAudioException(FileAudioException.Reason.UNREADABLE, "not a file Android can read", e)
                }
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: throw FileAudioException(FileAudioException.Reason.NO_AUDIO, "no audio track")
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME)
                val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
                    ?: throw FileAudioException(FileAudioException.Reason.UNREADABLE, "no decoder for $mime")
                codec = try {
                    MediaCodec.createByCodecName(name).also {
                        it.configure(format, null, null, 0)
                        it.start()
                    }
                } catch (e: Exception) {
                    throw FileAudioException(FileAudioException.Reason.UNREADABLE, "the $mime decoder failed to start", e)
                }
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
                Log.i(TAG, "Decoding $mime with $name, ${if (durationUs > 0) "${durationUs / 1000} ms" else "length unknown"}")
                return FileAudio(file, extractor, codec, format, durationUs.takeIf { it > 0 }?.let { it / 1000 })
            } catch (e: Exception) {
                codec?.let { runCatching { it.release() } }
                runCatching { extractor.release() }
                runCatching { file.close() }
                throw e
            }
        }
    }
}

/** [FileAudio]'s two checks on a file's reading, apart from Android's classes so they are unit-tested. */
internal object FileReadChecks {
    /** A shortfall under this is the container's length being a little off, not a failed read. */
    const val EARLY_MIN_MS = 2_000L

    /** Nor under this share of the length (a VBR MP3's length is an estimate). */
    const val EARLY_FRACTION = 0.05

    /** No buffer back for this long after the end of the input went in: the decoder is stuck. */
    const val STALL_AFTER_INPUT_MS = 10_000L

    /** No buffer in or out for this long, before the end of the input: stuck too. */
    const val STALL_MS = 30_000L

    /**
     * Whether reading ended well before the file's stated [durationMs], its
     * last sample at [lastSampleUs] (-1 if none was read): by more than
     * [EARLY_MIN_MS] and [EARLY_FRACTION] of it. Unknown length: never.
     */
    fun endedEarly(lastSampleUs: Long, durationMs: Long?): Boolean {
        if (durationMs == null || durationMs <= 0) return false
        val shortMs = durationMs - maxOf(lastSampleUs, 0L) / 1000
        return shortMs > EARLY_MIN_MS && shortMs > durationMs * EARLY_FRACTION
    }

    /**
     * Time since the decoding last moved (a sample in, a buffer out, hops
     * taken by the session), on [now]'s clock in ms. Time inside a slow read
     * that does return counts as moving. The clock is the time the phone was
     * awake (uptime), not wall time: without the wake lock (a refused
     * foreground start, or past its ceiling) a phone can sleep mid-run, and
     * an hour asleep isn't a decoder that stopped (#218).
     */
    class Stall(private val now: () -> Long = SystemClock::uptimeMillis) {
        private var last = now()

        fun progressed() {
            last = now()
        }

        fun stalled(inputDone: Boolean): Boolean = now() - last > if (inputDone) STALL_AFTER_INPUT_MS else STALL_MS
    }
}

/**
 * A decoder's PCM output as the session's hops: interleaved [format] frames
 * downmixed to mono ([pcmToMono]), resampled to [MIC_SAMPLE_RATE] by a
 * [Resampler] unless already there, cut into [hopSamples]-long hops, the
 * last one shorter ([finish]). Frames split across buffers are put back
 * together. Pure: unit-tested on the JVM; [FileAudio] feeds it. Not
 * thread-safe.
 */
internal class PcmHopper(private val hopSamples: Int) {
    private var sampleRate = 0
    private var channels = 0
    private var encoding = 0
    private var frameBytes = 0
    private var resampler: Resampler? = null
    private var pending = ByteArray(0) // the bytes of an incomplete frame
    private val hop = FloatArray(hopSamples)
    private var filled = 0

    /** Samples handed out in hops so far, at [MIC_SAMPLE_RATE]. */
    var samplesOut = 0L
        private set

    /**
     * The PCM that follows is [sampleRate] Hz, [channels] channels, in
     * [encoding] (must pass [supports]). Before the first [push], and again
     * when a decoder changes its output; the hops the old rate still owed come
     * back.
     */
    fun format(sampleRate: Int, channels: Int, encoding: Int): List<FloatArray> {
        require(supports(sampleRate, channels, encoding)) { "unsupported PCM: $sampleRate Hz, $channels channels, encoding $encoding" }
        if (sampleRate == this.sampleRate && channels == this.channels && encoding == this.encoding) return emptyList()
        val out = mutableListOf<FloatArray>()
        resampler?.let { add(it.flush(), out) }
        this.sampleRate = sampleRate
        this.channels = channels
        this.encoding = encoding
        frameBytes = pcmSampleBytes(encoding) * channels
        pending = ByteArray(0)
        resampler = if (sampleRate == MIC_SAMPLE_RATE) null else Resampler(sampleRate, MIC_SAMPLE_RATE)
        return out
    }

    /** The first [length] bytes of [bytes]; the whole hops they complete. */
    fun push(bytes: ByteArray, length: Int): List<FloatArray> {
        check(frameBytes > 0) { "format() first" }
        val all = if (pending.isEmpty()) bytes else pending + bytes.copyOf(length)
        val available = if (pending.isEmpty()) length else all.size
        val frames = available / frameBytes
        pending = all.copyOfRange(frames * frameBytes, available)
        val mono = pcmToMono(all, frames, channels, encoding)
        val out = mutableListOf<FloatArray>()
        add(resampler?.process(mono) ?: mono, out)
        return out
    }

    /** The end of the audio: what the resampler still holds, and the last, shorter hop. A trailing partial frame is dropped. */
    fun finish(): List<FloatArray> {
        val out = mutableListOf<FloatArray>()
        resampler?.let { add(it.flush(), out) }
        resampler = null
        if (filled > 0) {
            out += hop.copyOf(filled)
            samplesOut += filled
            filled = 0
        }
        return out
    }

    private fun add(samples: FloatArray, out: MutableList<FloatArray>) {
        var from = 0
        while (from < samples.size) {
            val n = minOf(hopSamples - filled, samples.size - from)
            samples.copyInto(hop, destinationOffset = filled, startIndex = from, endIndex = from + n)
            filled += n
            from += n
            if (filled == hopSamples) {
                out += hop.copyOf()
                samplesOut += hopSamples
                filled = 0
            }
        }
    }

    companion object {
        /** What [format] takes: integer or float PCM [pcmSampleBytes] knows, 1 to 8 channels, 8–192 kHz (as [StreamCapture]). */
        fun supports(sampleRate: Int, channels: Int, encoding: Int): Boolean =
            pcmSampleBytes(encoding) > 0 && channels in 1..8 && sampleRate in 8_000..192_000
    }
}
