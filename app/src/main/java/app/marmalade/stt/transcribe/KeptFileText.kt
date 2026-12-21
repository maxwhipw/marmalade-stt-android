package app.marmalade.stt.transcribe

import android.util.Log
import app.marmalade.stt.speech.SttEvent
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The text of a finished file run nobody has seen yet, kept in the app's
 * private storage (#222, Max's option B) so it survives Android ending the
 * app (a swipe from Recents) before the user opens it. Text only: the run's
 * raw Finals, its file name and how it ended; the audio is never written.
 * [FileTranscription] writes it at the end of a run with no Dictate screen on
 * show and deletes it once the text has been in front of the user for a moment
 * ([FileTranscription.delivered]), or a new run starts. One file, replaced
 * whole (written beside it, synced, then renamed).
 */
class KeptFileText(private val file: File) {

    private val tmp get() = File(file.path + ".tmp")

    fun write(run: FileRun) {
        val json = buildJsonObject {
            put("version", VERSION)
            put("name", run.name)
            put("durationMs", run.durationMs)
            put("decodedMs", run.decodedMs)
            put("notice", run.notice?.name)
            put("cancelled", run.cancelled)
            put(
                "finals",
                buildJsonArray {
                    for (f in run.finals) {
                        add(
                            buildJsonObject {
                                put("text", f.text)
                                put("nearSilent", f.nearSilent)
                                put("endWord", f.endWord)
                                put("silent", f.silent)
                            },
                        )
                    }
                },
            )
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
            error("Couldn't move the kept text into place")
        }
    }

    /** The kept run (finished, id 0: the caller gives it one), or null if there is none or it can't be read (then it's deleted). */
    fun read(): FileRun? {
        // A write the process didn't live to finish: never the copy itself.
        tmp.delete()
        if (!file.exists()) return null
        return try {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            require(o.long("version") == VERSION.toLong()) { "version ${o["version"]}" }
            FileRun(
                id = 0,
                name = o.string("name"),
                running = false,
                decodedMs = o.long("decodedMs") ?: 0L,
                durationMs = o.long("durationMs"),
                finals = o.getValue("finals").jsonArray.map { e ->
                    val f = e.jsonObject
                    SttEvent.Final(
                        text = f.string("text")!!,
                        nearSilent = f.getValue("nearSilent").jsonPrimitive.boolean,
                        endWord = f.getValue("endWord").jsonPrimitive.boolean,
                        silent = f.getValue("silent").jsonPrimitive.boolean,
                    )
                },
                notice = o.string("notice")?.let { FileNotice.valueOf(it) },
                cancelled = o.getValue("cancelled").jsonPrimitive.boolean,
            )
        } catch (e: Exception) {
            // The class only: the message could quote the text.
            Log.w(TAG, "Couldn't read the kept text, deleting it: ${e.javaClass.simpleName}")
            delete()
            null
        }
    }

    fun delete() {
        file.delete()
        tmp.delete()
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.long(key: String): Long? =
        get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull

    companion object {
        private const val TAG = "KeptFileText"
        private const val VERSION = 1

        /** Its name in the app's no-backup files directory. */
        const val FILE_NAME = "kept-file-text.json"
    }
}
