package app.marmalade.stt.speech

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "MicCapture"

/** One open recording that [RecoveringMic] reads: an `AudioRecord` with its effects in production. */
internal interface MicStream {
    /** The platform `AutomaticGainControl` runs on this recording. */
    val hasPlatformAgc: Boolean

    /**
     * Blocking read, `AudioRecord.read` semantics: the samples read (possibly
     * fewer than [size]), 0, or a negative `AudioRecord.ERROR_*` code.
     */
    fun read(buffer: ShortArray, offset: Int, size: Int): Int

    /** Stop and release. Idempotent, callable from another thread, quick; unblocks a pending [read] (eventually). */
    fun close()
}

/** A read that returned `AudioRecord.ERROR_*` [code]. */
private class ReadFailed(val code: Int) : Exception("AudioRecord error $code")

/**
 * A live mic that survives losing its input device (#131, GitHub #21: a wired
 * headset unplugged mid-capture). When a read fails (`ERROR_DEAD_OBJECT` and
 * the like) or no audio arrives for [stallMs], the recording is closed and a
 * new one opened with [open]. A new recording takes Android's default route,
 * so the capture carries on from the phone's own mic. It gives up, throwing
 * [MicCaptureException] from [hops], when reopening fails or more than
 * [MAX_REOPENS] reopens in a row don't bring [STEADY_SAMPLES] of audio.
 *
 * Each recording is read on its own thread, which hands what it reads to
 * [hops]. A read can hang in native code for a minute or more while Android
 * restores a recording whose input went away (seen on the emulator with the
 * audio server stopped); that thread is then left behind rather than waited
 * for, and ends when the read returns.
 *
 * [hasPlatformAgc] is the first recording's: a reopened one is assumed to
 * match (the same source and effects).
 *
 * [hops] are always [hopSamples] long, across partial reads and reopens (the
 * session counts captured audio in whole hops), except a shorter last one
 * after [close]. After [close], [hops] ends once the recording's last audio is
 * read, or after [closeGraceMs] at most if its read hangs. Collect [hops] once:
 * each collection starts its own reader.
 *
 * @param open opens and starts a recording; throws [MicCaptureException].
 *   Called once here (so a failure to open surfaces from the constructor) and
 *   again for each reopen.
 */
internal class RecoveringMic(
    private val hopSamples: Int,
    private val open: () -> MicStream,
    private val stallMs: Long = STALL_MS,
    private val reopenDelayMs: Long = REOPEN_DELAY_MS,
    private val closeGraceMs: Long = CLOSE_GRACE_MS,
) : MicCapture {

    companion object {
        /** A live mic delivers every few tens of ms; this long with nothing means the input is gone. */
        const val STALL_MS = 3_000L

        /**
         * Reopens in a row before the capture gives up. A reopen counts until
         * its recording has delivered [STEADY_SAMPLES], so an input that
         * delivers a moment and fails again (a loose connector) ends with an
         * error instead of reopening forever.
         */
        const val MAX_REOPENS = 2

        /** 1 s of audio: a recording that delivers this long is working again. */
        const val STEADY_SAMPLES = MIC_SAMPLE_RATE

        /** After [close], how long the recording's last audio may take to arrive. */
        const val CLOSE_GRACE_MS = 300L

        /** Lets the audio policy settle on the new route before the reopen. */
        const val REOPEN_DELAY_MS = 200L

        /**
         * The pause after a read that returned nothing (10 ms). `AudioRecord`
         * returns 0 at once after `stop()`, and some devices do when the input
         * is lost; without a pause the reader would spin a core until the
         * stall reopens the mic. The record buffers far more than this.
         */
        private const val EMPTY_READ_PAUSE_NANOS = 10_000_000L
    }

    private val lock = Any()
    private var current: MicStream = open() // guarded by lock
    private var closed = false // guarded by lock

    /** Completed by [close]: wakes [hops] waiting for audio. */
    private val closing = CompletableDeferred<Unit>()

    override val hasPlatformAgc: Boolean = current.hasPlatformAgc

    override val hops: Flow<FloatArray> = flow {
        val hop = ShortArray(hopSamples)
        var filled = 0
        var reopens = 0 // in a row, without STEADY_SAMPLES of audio from one recording
        var sinceOpen = 0 // samples from the current recording
        var stream = synchronized(lock) { if (closed) null else current } ?: return@flow
        var reads = startReader(stream)
        try {
            while (true) {
                // After close() nothing reopens: give the recording's last audio a short grace, then end.
                val wasClosed = closing.isCompleted
                val got = withTimeoutOrNull(if (wasClosed) closeGraceMs else stallMs) {
                    select<ChannelResult<ShortArray>?> {
                        reads.onReceiveCatching { it }
                        if (!wasClosed) closing.onAwait { null }
                    }
                }
                if (got == null && !wasClosed && closing.isCompleted) continue
                val audio = got?.getOrNull()
                if (audio != null) {
                    sinceOpen += audio.size
                    if (sinceOpen >= STEADY_SAMPLES) reopens = 0
                    var i = 0
                    while (i < audio.size) {
                        val n = minOf(hopSamples - filled, audio.size - i)
                        audio.copyInto(hop, filled, i, i + n)
                        filled += n
                        i += n
                        if (filled == hopSamples) {
                            emit(toFloats(hop, filled))
                            filled = 0
                        }
                    }
                    continue
                }
                if (closing.isCompleted) {
                    if (filled > 0) emit(toFloats(hop, filled))
                    return@flow
                }
                val reason = if (got == null) "no audio for $stallMs ms" else "${got.exceptionOrNull()?.message}"
                reads.cancel()
                stream.close()
                delay(reopenDelayMs)
                // Stopped meanwhile: end as a stop, not as a lost mic.
                if (closing.isCompleted) {
                    if (filled > 0) emit(toFloats(hop, filled))
                    return@flow
                }
                if (++reopens > MAX_REOPENS) throw MicCaptureException("Microphone lost: $reason")
                Log.w(TAG, "Microphone lost ($reason): reopening it")
                val fresh = try {
                    open()
                } catch (e: MicCaptureException) {
                    if (closing.isCompleted) {
                        // Stopped during the reopen: a stop, not a lost mic, so what was heard is kept (#284).
                        if (filled > 0) emit(toFloats(hop, filled))
                        return@flow
                    }
                    throw MicCaptureException("Microphone lost ($reason) and couldn't be reopened", e)
                }
                val keep = synchronized(lock) {
                    if (!closed) current = fresh
                    !closed
                }
                if (!keep) {
                    // Stopped during the reopen: as above.
                    fresh.close()
                    if (filled > 0) emit(toFloats(hop, filled))
                    return@flow
                }
                stream = fresh
                sinceOpen = 0
                reads = startReader(fresh)
            }
        } finally {
            reads.cancel()
        }
    }

    /**
     * Reads [stream] on a new thread until a read fails or the returned
     * channel is cancelled: audio as it comes, and a failure as the channel's
     * close cause ([ReadFailed]).
     */
    private fun startReader(stream: MicStream): ReceiveChannel<ShortArray> {
        val out = Channel<ShortArray>(Channel.UNLIMITED)
        val abandoned = AtomicBoolean(false)
        out.invokeOnClose { abandoned.set(true) }
        thread(name = "MicRead", isDaemon = true) {
            val buffer = ShortArray(hopSamples)
            while (true) {
                val n = stream.read(buffer, 0, buffer.size)
                when {
                    n > 0 -> if (out.trySend(buffer.copyOf(n)).isFailure) break
                    // Nothing read: the record is stopping or its input is gone. Don't spin on it.
                    n == 0 -> if (abandoned.get()) break else LockSupport.parkNanos(EMPTY_READ_PAUSE_NANOS)
                    else -> {
                        out.close(ReadFailed(n))
                        break
                    }
                }
            }
        }
        return out
    }

    override fun close() {
        val stream = synchronized(lock) {
            if (closed) return
            closed = true
            current
        }
        closing.complete(Unit)
        stream.close()
    }

    private fun toFloats(buffer: ShortArray, n: Int) = FloatArray(n) { buffer[it] / 32768.0f }
}
