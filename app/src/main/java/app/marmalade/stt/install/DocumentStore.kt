package app.marmalade.stt.install

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The Storage Access Framework as [ModelFileTransfers] uses it (#211), by URI strings: a seam
 * so its rules can be tested on the JVM. Every call into the other app's provider throws only
 * [IOException], whatever the provider throws, and its messages never carry a URI or a name.
 */
interface DocumentStore {
    /** A document: [ref] addresses it, [id] is its document id (stable across URI forms). */
    data class Entry(val ref: String, val id: String, val name: String, val size: Long?, val isDir: Boolean)

    /** The documents the user picked ("Import files"): name and size, as far as the provider says. */
    fun describe(doc: String): Entry

    /** The folder the user picked, as a document. */
    fun treeRoot(tree: String): Entry

    /** The documents directly in [folder] (a [treeRoot] or one of its folders). */
    @Throws(IOException::class)
    fun children(folder: Entry): List<Entry>

    @Throws(IOException::class)
    fun createFolder(parent: Entry, name: String): Entry

    @Throws(IOException::class)
    fun createFile(parent: Entry, name: String): Entry

    @Throws(IOException::class)
    fun delete(doc: Entry)

    @Throws(IOException::class)
    fun openInput(doc: String): InputStream

    @Throws(IOException::class)
    fun openOutput(doc: Entry): OutputStream

    /** The modes ([READ], [WRITE] bits) of the app's persisted grant on [uri]; 0 for none. */
    fun persistedModes(uri: String): Int

    /** Persist the app's grant on [uri] for [modes]; false when it can't be. [GrantHolds] decides when. */
    fun persist(uri: String, modes: Int): Boolean

    /** Release [modes] of the app's persisted grant on [uri]; its other modes stay. */
    fun release(uri: String, modes: Int)

    companion object {
        const val READ = 1
        const val WRITE = 2
    }
}

/** [DocumentStore] over the app's [ContentResolver]. */
class AndroidDocumentStore(private val context: Context) : DocumentStore {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun describe(doc: String): DocumentStore.Entry {
        val uri = Uri.parse(doc)
        var name = ""
        var size: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.stringOrNull(0).orEmpty()
                    size = c.longOrNull(1)
                }
            }
        }
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrDefault(doc)
        return DocumentStore.Entry(doc, id, name, size, isDir = false)
    }

    override fun treeRoot(tree: String): DocumentStore.Entry {
        val uri = Uri.parse(tree)
        val id = DocumentsContract.getTreeDocumentId(uri)
        return DocumentStore.Entry(DocumentsContract.buildDocumentUriUsingTree(uri, id).toString(), id, "", null, isDir = true)
    }

    override fun children(folder: DocumentStore.Entry): List<DocumentStore.Entry> = provider {
        val uri = Uri.parse(folder.ref)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, folder.id)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("No listing")
        cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.stringOrNull(0) ?: continue
                    val ref = DocumentsContract.buildDocumentUriUsingTree(uri, id).toString()
                    add(DocumentStore.Entry(ref, id, c.stringOrNull(1).orEmpty(), c.longOrNull(2), c.stringOrNull(3) == Document.MIME_TYPE_DIR))
                }
            }
        }
    }

    override fun createFolder(parent: DocumentStore.Entry, name: String) = create(parent, Document.MIME_TYPE_DIR, name, isDir = true)

    override fun createFile(parent: DocumentStore.Entry, name: String) = create(parent, MIME_BINARY, name, isDir = false)

    private fun create(parent: DocumentStore.Entry, mime: String, name: String, isDir: Boolean): DocumentStore.Entry = provider {
        val uri = DocumentsContract.createDocument(resolver, Uri.parse(parent.ref), mime, name) ?: throw IOException("Not created")
        DocumentStore.Entry(uri.toString(), DocumentsContract.getDocumentId(uri), name, null, isDir)
    }

    override fun delete(doc: DocumentStore.Entry) {
        provider { if (!DocumentsContract.deleteDocument(resolver, Uri.parse(doc.ref))) throw IOException("Not deleted") }
    }

    override fun openInput(doc: String): InputStream =
        provider { resolver.openInputStream(Uri.parse(doc)) } ?: throw FileNotFoundException("No stream")

    override fun openOutput(doc: DocumentStore.Entry): OutputStream =
        provider { resolver.openOutputStream(Uri.parse(doc.ref)) } ?: throw FileNotFoundException("No stream")

    override fun persistedModes(uri: String): Int = runCatching {
        val parsed = Uri.parse(uri)
        resolver.persistedUriPermissions.filter { it.uri == parsed }.fold(0) { modes, p ->
            modes or (if (p.isReadPermission) DocumentStore.READ else 0) or (if (p.isWritePermission) DocumentStore.WRITE else 0)
        }
    }.getOrDefault(0)

    override fun persist(uri: String, modes: Int): Boolean =
        runCatching { resolver.takePersistableUriPermission(Uri.parse(uri), flags(modes)) }.isSuccess

    override fun release(uri: String, modes: Int) {
        runCatching { resolver.releasePersistableUriPermission(Uri.parse(uri), flags(modes)) }
    }

    private fun flags(modes: Int): Int =
        (if ((modes and DocumentStore.READ) != 0) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if ((modes and DocumentStore.WRITE) != 0) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)

    /** A call into another app's provider: whatever it throws (SecurityException, …) becomes an IOException. */
    private inline fun <T> provider(call: () -> T): T = try {
        call()
    } catch (e: IOException) {
        throw IOException(e.javaClass.simpleName) // the provider's own message may name the path
    } catch (e: RuntimeException) {
        throw IOException(e.javaClass.simpleName)
    }

    private fun Cursor.stringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
    private fun Cursor.longOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)

    private companion object {
        const val MIME_BINARY = "application/octet-stream"
    }
}
