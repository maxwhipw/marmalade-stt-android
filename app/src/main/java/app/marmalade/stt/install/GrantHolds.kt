package app.marmalade.stt.install

import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The picker's grants, held for the transfers that use them (#211). A grant from the picker
 * belongs to the activity that asked and goes when that activity finishes (Back on the main
 * screen does that up to Android 11), which would cut off a transfer that outlives the screen.
 * So it is persisted while any transfer of it runs and released when the last one ends: two
 * transfers on one folder share it.
 *
 * Only the modes this persisted are released, never a grant the app already held (another
 * feature, such as file transcription, may persist one of its own). Each grant this persisted is
 * listed in [record] meanwhile, so one that a process death left persisted is released when this
 * is created, before any transfer can start. [record] is app-private, and gone between transfers.
 */
class GrantHolds(private val store: DocumentStore, private val record: File) {
    private class Held(var count: Int, var ours: Int)

    private val held = mutableMapOf<String, Held>()

    init {
        synchronized(this) {
            for ((uri, modes) in readRecord()) store.release(uri, modes)
            record.delete()
        }
    }

    /** Hold [uri] (read; and write, when [write]) until the handle is closed. A second close does nothing. */
    fun hold(uri: String, write: Boolean): AutoCloseable = synchronized(this) {
        val h = held.getOrPut(uri) { Held(0, 0) }
        h.count++
        val wanted = DocumentStore.READ or (if (write) DocumentStore.WRITE else 0)
        val missing = wanted and store.persistedModes(uri).inv()
        if (missing != 0 && store.persist(uri, missing)) {
            h.ours = h.ours or missing
            writeRecord()
        }
        val closed = AtomicBoolean()
        AutoCloseable { if (closed.compareAndSet(false, true)) release(uri) }
    }

    private fun release(uri: String) = synchronized(this) {
        val h = held[uri] ?: return@synchronized
        if (--h.count > 0) return@synchronized
        held.remove(uri)
        if (h.ours != 0) {
            store.release(uri, h.ours)
            writeRecord()
        }
    }

    /** One "<modes> <uri>" line per grant this persisted, written whole and renamed into place. */
    private fun writeRecord() {
        val lines = held.filterValues { it.ours != 0 }.map { (uri, h) -> "${h.ours} $uri" }
        try {
            if (lines.isEmpty()) {
                record.delete()
                return
            }
            val tmp = File(record.path + ".tmp")
            tmp.writeText(lines.joinToString("\n", postfix = "\n"))
            if (!tmp.renameTo(record)) throw IOException("Not renamed")
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't record the held grants: ${e.javaClass.simpleName}")
        }
    }

    private fun readRecord(): List<Pair<String, Int>> = runCatching {
        record.readLines().mapNotNull { line ->
            val (modes, uri) = line.split(' ', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            modes.toIntOrNull()?.let { uri to it }
        }
    }.getOrDefault(emptyList())

    private companion object {
        const val TAG = "GrantHolds"
    }
}
