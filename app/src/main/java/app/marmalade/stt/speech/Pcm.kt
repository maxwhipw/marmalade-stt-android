package app.marmalade.stt.speech

import android.media.AudioFormat

/*
 * Interleaved PCM to the speech stack's mono float, shared by the two
 * non-mic captures: a caller's raw stream ([StreamCapture], #90) and a
 * decoded audio file ([FileAudio], #137).
 */

/** Bytes per sample of an `AudioFormat.ENCODING_*` PCM encoding: 8-, 16-, 24- (packed) or 32-bit integer, or float. 0 for any other. */
internal fun pcmSampleBytes(encoding: Int): Int = when (encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> 1
    AudioFormat.ENCODING_PCM_16BIT -> 2
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
    else -> 0
}

/**
 * The first [frames] frames of [bytes] (interleaved, little-endian, [channels]
 * per frame, in [encoding], which [pcmSampleBytes] must know), each the mean
 * of its channels, in [-1, 1]. 16-bit samples are sample / 32768, as the
 * mic's are; 8-bit PCM is unsigned; float PCM past full scale is clipped and
 * NaN reads as 0 (the models expect neither).
 */
internal fun pcmToMono(bytes: ByteArray, frames: Int, channels: Int, encoding: Int): FloatArray {
    val sampleBytes = pcmSampleBytes(encoding)
    require(sampleBytes > 0) { "unsupported PCM encoding $encoding" }
    var at = 0
    return FloatArray(frames) {
        var sum = 0f
        repeat(channels) {
            sum += pcmSample(bytes, at, encoding)
            at += sampleBytes
        }
        sum / channels
    }
}

/** The sample at byte [at], in [-1, 1]. */
private fun pcmSample(b: ByteArray, at: Int, encoding: Int): Float = when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT -> ((b[at].toInt() and 0xff) or (b[at + 1].toInt() shl 8)).toShort() / 32768f
    AudioFormat.ENCODING_PCM_8BIT -> ((b[at].toInt() and 0xff) - 128) / 128f
    AudioFormat.ENCODING_PCM_24BIT_PACKED ->
        ((b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or (b[at + 2].toInt() shl 16)) / 8_388_608f
    AudioFormat.ENCODING_PCM_32BIT -> int32(b, at) / 2_147_483_648f
    else -> Float.fromBits(int32(b, at)).let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
}

private fun int32(b: ByteArray, at: Int): Int =
    (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or
        ((b[at + 2].toInt() and 0xff) shl 16) or (b[at + 3].toInt() shl 24)
