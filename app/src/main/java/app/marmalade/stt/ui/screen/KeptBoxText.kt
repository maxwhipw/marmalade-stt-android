package app.marmalade.stt.ui.screen

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The Dictate box's text while Android's "Save to" picker is open (#254, Max
 * 2026-12-20), so Android closing the app behind the picker doesn't lose it.
 * Kept in the app's private no-backup storage ([Context.getNoBackupFilesDir]:
 * no other app can read it, and backup is off app-wide besides), beside
 * #222's kept file text. Text and its done card only, never in a log.
 *
 * [DictateViewModel] keeps it just before the picker opens and deletes it
 * when the picker returns, whatever it returns (saved, failed or cancelled).
 * Android closing the app first leaves it for the next process: its first
 * Dictate screen gets it back ([takeOnce]), the picker's result then saves it
 * and deletes it, or, if no result comes (the app swiped away with the picker
 * open), it goes once it has been on show for a moment, as #222's text does.
 * One file, replaced whole (written beside it, synced, then renamed).
 *
 * Every step runs off the main thread, one at a time, in the order it was
 * asked for: a Clear's delete asked while the copy is being written runs
 * after the write, never before it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class KeptBoxText internal constructor(private val file: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, FILE_NAME))

    /** What the box held: its [text], and the finished file's card ([done]) if it showed one. */
    data class Box(val text: String, val done: FileDone?)

    private val io = Dispatchers.IO.limitedParallelism(1)

    /** The process's own, not a screen's: a delete asked as a screen goes still happens. */
    private val scope = CoroutineScope(SupervisorJob() + io)

    private val tmp get() = File(file.path + ".tmp")

    /** A screen of this process has had its chance at [takeOnce], or this process wrote the copy. Only on [io]. */
    private var looked = false

    /** Tests: each write and delete that ran, in order ("write", "delete"); appended on [io]. */
    internal var steps: MutableList<String>? = null

    /** Keeps [text] and [done], replacing what was kept. False if it couldn't: then nothing is kept. */
    suspend fun keep(text: String, done: FileDone?): Boolean = withContext(io) {
        try {
            write(text, done)
            true
        } catch (e: Exception) {
            // The class only: the message could quote the text.
            Log.w(TAG, "Couldn't keep the box text for the Save picker: ${e.javaClass.simpleName}")
            deleteNow()
            false
        }
    }

    private fun write(text: String, done: FileDone?) {
        val json = buildJsonObject {
            put("version", VERSION)
            put("text", text)
            put("done", done != null)
            put("name", done?.name)
            put("stopped", done?.stopped ?: false)
        }
        file.parentFile?.mkdirs()
        val tmp = tmp
        FileOutputStream(tmp).use { out ->
            out.write(json.toString().toByteArray(Charsets.UTF_8))
            // On disk before the rename: a power cut can't leave an empty copy in place.
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            error("Couldn't move the kept box text into place")
        }
        // Written by this process: no later screen of it takes it back as an earlier process's.
        looked = true
        steps?.add("write")
    }

    /**
     * The box an earlier process kept, the first time a screen asks in this
     * process (or after a [handOver]); null after that, if there is none, or
     * if it can't be read (then it's deleted). It stays on disk until deleted.
     */
    suspend fun takeOnce(): Box? = withContext(io) {
        if (looked) return@withContext null
        looked = true
        // A write the process didn't live to finish: never the copy itself.
        tmp.delete()
        if (!file.exists()) return@withContext null
        try {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            require(o.long("version") == VERSION.toLong()) { "version ${o["version"]}" }
            Box(
                text = o.getValue("text").jsonPrimitive.content,
                done = if (o.getValue("done").jsonPrimitive.boolean) {
                    FileDone(name = o.string("name"), stopped = o.getValue("stopped").jsonPrimitive.boolean)
                } else {
                    null
                },
            ).takeIf { it.text.isNotEmpty() } ?: run {
                deleteNow()
                null
            }
        } catch (e: Exception) {
            // The class only: the message could quote the text.
            Log.w(TAG, "Couldn't read the kept box text, deleting it: ${e.javaClass.simpleName}")
            deleteNow()
            null
        }
    }

    /**
     * The screen that had the copy (its picker open, or the box it read back
     * not yet seen) went, and this process lives on: the next screen's
     * [takeOnce] gets it.
     */
    fun handOver() {
        scope.launch { looked = false }
    }

    /** Deletes the copy, after any step asked before. */
    fun delete() {
        scope.launch { deleteNow() }
    }

    /** Tests: waits until every step asked so far has run. */
    internal fun flush() = runBlocking(io) {}

    /** Tests: every step asked from here on (a [takeOnce]) waits until [gate] opens, for 10 s at most. */
    internal fun hold(gate: CountDownLatch) {
        scope.launch { gate.await(10, TimeUnit.SECONDS) }
    }

    private fun deleteNow() {
        file.delete()
        tmp.delete()
        steps?.add("delete")
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.long(key: String): Long? =
        get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull

    companion object {
        private const val TAG = "KeptBoxText"
        private const val VERSION = 1

        /** Its name in the app's no-backup files directory, beside #222's [app.marmalade.stt.transcribe.KeptFileText.FILE_NAME]. */
        const val FILE_NAME = "kept-box-text.json"
    }
}
