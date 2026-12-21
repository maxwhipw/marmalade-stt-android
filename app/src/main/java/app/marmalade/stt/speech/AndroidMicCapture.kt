package app.marmalade.stt.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import app.marmalade.stt.BuildConfig
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "MicCapture"

/**
 * Opens the microphone and starts capture: `AudioRecord` with source
 * `VOICE_RECOGNITION`, the CDD-mandated flat capture path for speech
 * recognition (no telephony DSP; don't switch to `MIC`), 16 kHz mono PCM16.
 *
 * Needs RECORD_AUDIO at runtime. The caller asks for it; a missing grant
 * surfaces here as [MicCaptureException].
 *
 * The platform `AutomaticGainControl` and `AcousticEchoCanceler` are attached
 * to the record session where the device has them, and the `NoiseSuppressor`
 * with [platformNs]. On the VOICE_RECOGNITION path they are the only
 * NS/AGC/AEC in the chain. The echo canceller (#134) keeps what the phone
 * itself plays (a game, a video) out of the transcript; how much it cancels
 * depends on the phone (1–7 dB on a Pixel 6a).
 *
 * @param hopSamples samples per emitted hop at [MIC_SAMPLE_RATE].
 * @param platformNs attach the platform noise suppressor: false while the
 *   session runs its own ([SessionOptions.noiseReduction], #169), true
 *   otherwise.
 * @param attribution an attribution context for another app (Android 12+,
 *   `Context.createContext` with the caller as next attribution source):
 *   the RecognitionService records for the app that asked, so Android checks
 *   and blames that app's mic access, and lets it through while that app is
 *   in the foreground and ours is not (#90). Null: the mic is ours.
 * @throws MicCaptureException when the mic can't be opened or started.
 */
fun openMicCapture(hopSamples: Int, platformNs: Boolean, attribution: Context? = null): MicCapture =
    MicOverride.factory?.invoke(hopSamples, platformNs) ?: openAndroidMic(hopSamples, platformNs, attribution)

/**
 * Which of [openMicCapture]'s platform effects may be attached. Only
 * `debug/ClipMic`'s `DebugKnobs` (`platformNs=false`, `platformAec=false`)
 * turns one off, for #169's live-mic pass (DeepFilterNet3 with and without
 * the platform noise suppressor, the phone's own speaker as the source:
 * `docs/benchmarks/2026-11-df3-live-mic.md`). A release build ignores the
 * knobs (`PlatformEffectsTest`, run in both variants); its noise suppressor
 * is left off only for noise reduction ([noiseSuppressorFor]). Read at each
 * mic open.
 */
internal object PlatformEffects {
    @Volatile var noiseSuppressor = true
        set(value) {
            field = value || !BuildConfig.DEBUG
        }

    /**
     * Attach the platform noise suppressor to a mic opened with [platformNs]: never while the session
     * runs DeepFilterNet3 (#169), else unless a debug knob took it off.
     */
    fun noiseSuppressorFor(platformNs: Boolean): Boolean = platformNs && noiseSuppressor

    @Volatile var echoCanceler = true
        set(value) {
            field = value || !BuildConfig.DEBUG
        }
}

/**
 * The real microphone: [openMicCapture] without [MicOverride]. A
 * [RecoveringMic], so losing the input device mid-capture (a headset
 * unplugged, #131) reopens on Android's default route instead of failing.
 * Other apps' media pauses while it is open ([MediaFocus], #134); the focus
 * is held across reopens.
 */
internal fun openAndroidMic(hopSamples: Int, platformNs: Boolean, attribution: Context? = null): MicCapture =
    MediaFocus.around({ RecoveringMic(hopSamples, { openAudioRecord(hopSamples, platformNs, attribution) }) })

/**
 * Opens and starts one `AudioRecord`. No device is chosen: Android routes it.
 * AOSP's default policy for `VOICE_RECOGNITION` takes a wired or USB
 * headset's mic while one is connected, else the phone's own; a classic
 * Bluetooth headset's mic only while the communication route is already on
 * it (a call, or an app's `setCommunicationDevice`/`startBluetoothSco`: the
 * voice keyboard's Bluetooth key does that, [HeadsetMic], #246).
 */
// Permission is the caller's job; a missing grant is caught below as SecurityException.
@SuppressLint("MissingPermission")
private fun openAudioRecord(hopSamples: Int, platformNs: Boolean, attribution: Context?): MicStream {
    val minBuf = AudioRecord.getMinBufferSize(
        MIC_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufferBytes = maxOf(minBuf * 2, hopSamples * 2 * 4)
    // Before Android 10 a second capture can't start while one is active, and
    // the last recording may still be closing on its thread.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        lastClose?.let { runCatching { it.get(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS) } }
    }
    val record = try {
        if (attribution != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioRecord.Builder()
                .setContext(attribution)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(MIC_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
        } else {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MIC_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }
    } catch (e: SecurityException) {
        throw MicCaptureException("Microphone permission not granted", e)
    } catch (e: IllegalArgumentException) {
        throw MicCaptureException("Microphone configuration rejected", e)
    } catch (e: UnsupportedOperationException) {
        throw MicCaptureException("Microphone configuration rejected", e)
    }
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        throw MicCaptureException("Couldn't initialize the microphone")
    }

    var noiseSuppressor: NoiseSuppressor? = null
    var agc: AutomaticGainControl? = null
    var aec: AcousticEchoCanceler? = null
    val session = record.audioSessionId
    val wantNs = PlatformEffects.noiseSuppressorFor(platformNs)
    val wantAec = PlatformEffects.echoCanceler
    if (wantNs) {
        noiseSuppressor = attachEffect(
            "noise suppressor",
            create = { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session) else null },
            enable = { it.setEnabled(true) == AudioEffect.SUCCESS },
            release = { it.release() },
        )
    }
    agc = attachEffect(
        "gain control",
        create = { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session) else null },
        enable = { it.setEnabled(true) == AudioEffect.SUCCESS },
        release = { it.release() },
    )
    if (wantAec) aec = openEchoCanceler(session)
    fun state(effect: AudioEffect?, wanted: Boolean = true) = when {
        !wanted -> "off"
        effect != null -> "true"
        else -> "unavailable"
    }
    Log.i(TAG, "Mic effects: noiseSuppressor=${state(noiseSuppressor, wantNs)} agc=${state(agc)} aec=${state(aec, wantAec)}")

    fun releaseAll() {
        runCatching { noiseSuppressor?.release() }
        runCatching { agc?.release() }
        runCatching { aec?.release() }
        record.release()
    }

    try {
        record.startRecording()
    } catch (e: Exception) {
        releaseAll()
        throw MicCaptureException("Couldn't start recording", e)
    }
    // startRecording() can return without starting (e.g. another app holds
    // the mic); every read would then fail.
    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
        releaseAll()
        throw MicCaptureException("Couldn't start recording (microphone busy?)")
    }
    return AudioRecordStream(record, noiseSuppressor, agc, aec)
}

private class AudioRecordStream(
    private val record: AudioRecord,
    private val noiseSuppressor: NoiseSuppressor?,
    private val agc: AutomaticGainControl?,
    private val aec: AcousticEchoCanceler?,
) : MicStream {

    private val closed = AtomicBoolean(false)

    override val hasPlatformAgc: Boolean = agc != null // attached means enabled (attachEffect)

    override fun read(buffer: ShortArray, offset: Int, size: Int): Int = record.read(buffer, offset, size)

    /**
     * Returns at once; the recording is stopped and released on [closer].
     * `AudioRecord.stop()` waits for a read stuck restoring a recording whose
     * input went away (#131: it holds the record's lock until the audio server
     * answers), and the stop path calls this on the main thread: blocking
     * there was an ANR (an emulator with audioserver stopped mid-listen).
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lastClose = closer.submit(Runnable {
            val startedAt = System.nanoTime()
            runCatching { noiseSuppressor?.release() }
            runCatching { agc?.release() }
            runCatching { aec?.release() }
            runCatching { record.stop() }
            runCatching { record.release() }
            val ms = (System.nanoTime() - startedAt) / 1_000_000
            if (ms >= SLOW_CLOSE_MS) Log.w(TAG, "Closing the microphone took $ms ms")
        })
    }
}

/**
 * The device's echo canceller on [sessionId], enabled, or null when it has
 * none or only AOSP's software one: that one gets no echo reference, so it
 * cancels nothing (WebRTC skips it too). An OEM's (Fortemedia on a Pixel 6a)
 * switches the recording to the HAL's echo-cancelled input path.
 */
private fun openEchoCanceler(sessionId: Int): AcousticEchoCanceler? = attachEffect(
    "echo canceller",
    create = { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sessionId) else null },
    enable = { it.descriptor.uuid != AOSP_SOFTWARE_AEC && it.setEnabled(true) == AudioEffect.SUCCESS },
    release = { it.release() },
)

/**
 * One platform effect on a recording, created and enabled, or null: the
 * device has none ([create] returns null), or creating or enabling it threw
 * or [enable] said no; a created one is then released. Effects are
 * optional, so a broken one is logged and the recording goes on without it
 * (before #134 a throwing enable leaked the AudioRecord).
 */
internal fun <T : Any> attachEffect(name: String, create: () -> T?, enable: (T) -> Boolean, release: (T) -> Unit): T? {
    val effect = try {
        create()
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't create the $name", e)
        null
    } ?: return null
    val enabled = try {
        enable(effect)
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't enable the $name", e)
        false
    }
    if (enabled) return effect
    runCatching { release(effect) }
    return null
}

/** AOSP's software echo canceller (libeffects/preprocessing). */
private val AOSP_SOFTWARE_AEC: UUID = UUID.fromString("bb392ec0-8d4d-11e0-a896-0002a5d5c51b")

/** Closes recordings off the caller's thread; one thread each, so a stuck close holds up no other. */
private val closer = Executors.newCachedThreadPool { r -> Thread(r, "MicClose").apply { isDaemon = true } }

/** The latest close, which a new recording waits for before Android 10. */
@Volatile
private var lastClose: Future<*>? = null

private const val SLOW_CLOSE_MS = 200
private const val CLOSE_WAIT_MS = 500L
