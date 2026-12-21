package app.marmalade.stt.speech

import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Where one capture-path model's files are (#192: [NoiseReduction]'s DF3, [VoiceIsolation]'s x7, [SpeakerCheck]'s
 * CAM++): a debug knob's [override] if set, else the voice-cleanup pack's [installed] files ([CleanupPack]), else
 * nowhere (the model is off). [files] lists the files a path stands for (a file itself, or x7's two in a folder).
 *
 * [id] names those exact files by their SHA-256 (ship gate G1): a stored voice made with other files reads as
 * outdated ([VoicePrintStore]). An install's are the catalog's, which the download verified before it installed
 * them; an override's are hashed from the files themselves, once per file version. The same bytes get the same id
 * either way, so a voice recorded through a knob stays usable when the pack installs the same files.
 */
internal class ModelSource(private val files: (File) -> List<File>) {
    /** The pack's install of this model: its [path] and the verified SHA-256 of each of [files], in order. */
    class Installed(val path: File, val sha256: List<String>)

    /** A debug knob's file or folder; wins over [installed]. */
    @Volatile var override: File? = null

    @Volatile var installed: Installed? = null

    /** The file or folder in use; null: none. */
    val path: File? get() = override ?: installed?.path

    /** The files in use (see [files]); empty without a model. */
    fun files(): List<File> = path?.let(files).orEmpty()

    /**
     * The SHA-256 of each file in use, lower-case hex joined by `+`; null without a model, or when an override's
     * file can't be read. An override is hashed the first time (blocking: off the listen path, as the store's reads
     * are) and again only when a file's size or time changes.
     */
    fun id(): String? {
        override?.let { return idOf(files(it)) }
        return installed?.sha256?.joinToString(ID_SEPARATOR) { it.lowercase() }
    }

    companion object {
        const val ID_SEPARATOR = "+"

        private class Version(val path: String, val length: Long, val modified: Long)

        private val hashes = ConcurrentHashMap<String, Pair<Version, String>>()

        /** [files]' SHA-256 joined as [id] does, or null when one can't be read. */
        fun idOf(files: List<File>): String? = try {
            files.joinToString(ID_SEPARATOR) { sha256(it) }
        } catch (e: IOException) {
            Log.w("ModelSource", "Couldn't hash a model file; no stored voice is used with it", e)
            null
        }

        private fun sha256(file: File): String {
            if (!file.isFile) throw IOException("no file $file")
            val v = Version(file.path, file.length(), file.lastModified())
            hashes[v.path]?.takeIf { (seen, _) -> seen.length == v.length && seen.modified == v.modified }?.let { return it.second }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }.also { hashes[v.path] = v to it }
        }
    }
}
