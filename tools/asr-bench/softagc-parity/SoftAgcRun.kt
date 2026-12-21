import app.marmalade.stt.speech.SoftAgc
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The app's SoftAgc on a raw float32 little-endian stream, hop by hop: `SoftAgcRun <in> <out> [hop]`. */
fun main(args: Array<String>) {
    val hop = args.getOrNull(2)?.toInt() ?: 1600
    val inBuf = ByteBuffer.wrap(File(args[0]).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val samples = FloatArray(inBuf.remaining()).also { inBuf.get(it) }
    val agc = SoftAgc()
    var i = 0
    while (i < samples.size) {
        val n = minOf(hop, samples.size - i)
        val chunk = samples.copyOfRange(i, i + n)
        agc.process(chunk).copyInto(samples, i)
        i += n
    }
    val out = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    out.asFloatBuffer().put(samples)
    File(args[1]).writeBytes(out.array())
}
