package app.marmalade.stt.ime

import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import app.marmalade.stt.textproc.HeldStop

/**
 * The full stops "Remove trailing period" took off the voice keyboard's last
 * Final in each field (#249), kept for the next utterance there. The service
 * passes [PROCESS] to its [ImeTextWriter]: each switch to our keyboard makes a
 * new service, and the next session in the same field must still find the
 * stop. Lost when Android ends the app's process (while you're on another
 * keyboard, say).
 *
 * Kept by field ([Field]), for [MAX_FIELDS] fields and [MAX_AGE_MS] at most. A
 * [HeldStop] holds the end of the field's text, so a private field (a
 * password, or one that asks for no personalised learning, an incognito tab's)
 * has no [Field]: the writer keeps its stops there, as with the switch off.
 *
 * The key can't tell every field apart: views without an id (-1), Compose
 * fields (0) and a WebView's fields (every tab) share one per app, and so do
 * windows side by side, or a chat app's conversations reusing one input. The
 * [HeldStop]'s match with the text before the cursor guards those.
 */
class HeldStops(private val now: () -> Long = { SystemClock.elapsedRealtime() }) {

    /** A field: the app's package and the field's id in it (`EditorInfo.fieldId`). */
    data class Field(val packageName: String, val fieldId: Int)

    private class Entry(val stop: HeldStop, val atMs: Long)

    private val held = LinkedHashMap<Field, Entry>()

    /** How many fields hold a stop, expired ones not yet dropped included (for tests). */
    internal val size: Int
        @Synchronized get() = held.size

    /** [field]'s held stop, null when none, expired, or for a private field (null). */
    @Synchronized
    fun get(field: Field?): HeldStop? {
        field ?: return null
        val entry = held[field] ?: return null
        if (now() - entry.atMs > MAX_AGE_MS) {
            held.remove(field)
            return null
        }
        return entry.stop
    }

    /** Keeps [stop] for [field] (null: none); nothing for a private field (null). Drops expired ones. */
    @Synchronized
    fun set(field: Field?, stop: HeldStop?) {
        field ?: return
        val at = now()
        held.remove(field)
        held.values.removeAll { at - it.atMs > MAX_AGE_MS }
        if (stop == null) return
        held[field] = Entry(stop, at)
        while (held.size > MAX_FIELDS) held.remove(held.keys.first())
    }

    companion object {
        /** The app process's, shared by every instance of the voice keyboard's service. */
        val PROCESS = HeldStops()

        /** An hour, counting deep sleep: a stop held longer belongs to another conversation. */
        const val MAX_AGE_MS = 60 * 60_000L

        const val MAX_FIELDS = 8

        /** [info]'s field, or null for a private one: a password, or no personalised learning (incognito). */
        fun fieldOf(info: EditorInfo): Field? {
            if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return null
            if (isPassword(info.inputType)) return null
            return Field(info.packageName.orEmpty(), info.fieldId)
        }
    }
}
