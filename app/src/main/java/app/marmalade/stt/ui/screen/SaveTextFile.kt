package app.marmalade.stt.ui.screen

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import java.io.FileNotFoundException

// Save as file (#222): a finished audio file's text, written as a plain .txt
// where the user picks in Android's own "Save to" picker
// (ACTION_CREATE_DOCUMENT). The app gets that one document, nothing else.

/** The picker's type: plain text only (no subtitles, Max 2026-12-19). */
internal const val TEXT_FILE_MIME = "text/plain"

/**
 * Android's "Save to" picker for a [TEXT_FILE_MIME] document; its input is the
 * starting name. Openable only: places whose documents can't be written as a
 * stream (virtual documents) aren't offered.
 */
internal fun saveTextFileContract() = object : ActivityResultContracts.CreateDocument(TEXT_FILE_MIME) {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
}

/**
 * The saved file's starting name: [audioName] with ".txt" in place of its
 * ending ("interview.m4a" → "interview.txt"), or [fallback].txt when the file
 * had no name. An ending is 1–5 letters and digits with a letter in it, so
 * "Meeting 2026.12.18" keeps its date; invisible marks at the ends (a
 * right-to-left mark) and trailing dots go.
 */
internal fun textFileName(audioName: String?, fallback: String): String {
    val base = audioName?.trimInvisible()?.let { name ->
        val dot = name.lastIndexOf('.')
        val ending = if (dot > 0) name.substring(dot + 1) else ""
        val isEnding = ending.length in 1..5 && ending.all { it.isLetterOrDigit() } && ending.any { it.isLetter() }
        (if (isEnding) name.substring(0, dot) else name).trimEnd('.').trimInvisible()
    }?.takeIf { it.isNotEmpty() } ?: fallback
    return "$base.txt"
}

private fun String.trimInvisible(): String =
    trim { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

/** How Save as file ended. */
internal sealed interface SaveResult {
    /** Written; [name] is the document's, as its provider gives it, when it gives one. */
    data class Saved(val name: String?) : SaveResult

    /** The provider wouldn't take it. */
    data object Failed : SaveResult

    /**
     * There was no text left to save: Android closed the app while the
     * picker was open, and the box's kept copy (#254, [KeptBoxText]) couldn't
     * be written or read back, so the text, already seen, went with it.
     */
    data object Lost : SaveResult
}

/**
 * Writes the box's [text] into the document the picker gave at [uri]: a new
 * one it made, or one the user already had and chose to replace. A failure
 * deletes the document ([delete]) only when it was empty before ([size] 0,
 * the picker's new one); any other is left alone. Even a failed write may
 * not have touched the user's original: a cloud provider that uploads at
 * close() keeps its remote copy when that fails. Blocking: call it off the
 * main thread.
 */
internal fun saveBoxText(
    resolver: ContentResolver,
    uri: Uri,
    text: String,
    size: (Uri) -> Long? = { documentSize(resolver, it) },
    write: (wasEmpty: Boolean) -> Boolean = { writeTextFile(resolver, uri, text, it) },
    delete: (Uri) -> Unit = { deleteDocument(resolver, it) },
): SaveResult {
    val empty = size(uri) == 0L
    val result = when {
        text.isEmpty() -> SaveResult.Lost
        write(empty) -> return SaveResult.Saved(documentName(resolver, uri))
        else -> SaveResult.Failed
    }
    if (empty) delete(uri)
    return result
}

/**
 * Writes [text] as UTF-8 to the document at [uri], replacing what it held.
 * False if that failed. "wt" truncates; a provider that doesn't take it gets
 * "w" only when the document [wasEmpty], since "w" may leave the end of a
 * longer old text in place.
 */
internal fun writeTextFile(resolver: ContentResolver, uri: Uri, text: String, wasEmpty: Boolean = false): Boolean = try {
    val out = try {
        resolver.openOutputStream(uri, "wt")
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: FileNotFoundException) {
        null
    } ?: if (wasEmpty) resolver.openOutputStream(uri, "w") else null
    if (out == null) {
        false
    } else {
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        true
    }
} catch (e: Exception) {
    // The class only: a provider's message can carry the path.
    Log.w("SaveTextFile", "Couldn't save the text: ${e.javaClass.simpleName}")
    false
}

/** Removes the picker's new, empty document when nothing could be saved into it. */
internal fun deleteDocument(resolver: ContentResolver, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(resolver, uri) }
}

/** The saved document's name as its provider gives it, or null. */
internal fun documentName(resolver: ContentResolver, uri: Uri): String? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()?.takeIf { it.isNotBlank() }

/** The document's size in bytes as its provider gives it, or null if it gives none. */
internal fun documentSize(resolver: ContentResolver, uri: Uri): Long? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
    }
}.getOrNull()
