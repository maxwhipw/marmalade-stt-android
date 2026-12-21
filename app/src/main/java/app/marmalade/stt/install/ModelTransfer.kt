package app.marmalade.stt.install

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// Model import and export (#211): the types [ModelInstaller.importFiles] and
// [ModelInstaller.exportFiles] take and return. The Storage Access Framework
// side, which makes them from what the user picked, is [ModelFileTransfers].

/**
 * One file the user picked to import. [label] is the name the other app reports: shown in
 * messages, never used as a path or to pick a catalog file. [sizeHint] is the size it reports,
 * or null; a wrong hint can only get a pick refused unread, never accepted. [open] is called at
 * most once and may throw an [IOException] (the pick is then unreadable).
 */
class ImportPick(val label: String, val sizeHint: Long?, val open: () -> InputStream)

/** Why a picked file wasn't used. */
enum class ImportRefusal {
    /** Its size or its SHA-256 is no file's of this engine. */
    NOT_THIS_ENGINE,

    /** It has the size of one of the engine's files but not its SHA-256. */
    DAMAGED,

    /** The file it matches is already imported or downloaded. */
    DUPLICATE,

    /** It couldn't be read. */
    UNREADABLE,
}

/** A picked file that wasn't used, by its [label][ImportPick.label]. */
data class RefusedPick(val label: String, val reason: ImportRefusal)

/**
 * What an import did. [installed]: the engine's current files are all in place now (or already
 * were). [imported]: the [ModelFile.downloadName]s this import matched. [missing]: how many of
 * the engine's files are still to come, by download or another import; they wait in staging
 * like a paused download.
 */
data class ImportReport(
    val installed: Boolean,
    val imported: List<String>,
    val refused: List<RefusedPick>,
    val missing: Int,
)

/** Where an export writes: a folder the user picked. */
fun interface ExportTarget {
    /** A new, empty file called [name] in the export folder. */
    @Throws(IOException::class)
    fun create(name: String): OutputStream
}

/** The name of the checksum list an export writes beside the files, in `sha256sum -c` format. */
const val SHA256SUMS = "SHA256SUMS"

/** Why an export failed, for the UI to word. */
enum class ExportFailure {
    /** The engine isn't installed (any more). */
    NOT_INSTALLED,

    /** A download of it holds the files; try again after it. */
    BUSY,

    /** An installed file didn't match its SHA-256; the engine now shows as damaged. */
    DAMAGED,

    /** Writing to the picked folder failed. */
    WRITE,
}

class ExportException(val failure: ExportFailure, message: String, cause: Throwable? = null) : IOException(message, cause)

/** [d]'s download links, one per line, for "Copy download links": the catalog URLs (D5), nothing else. */
fun downloadLinks(d: ModelDownload): String = d.files.joinToString("\n") { it.url }
