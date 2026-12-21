package app.marmalade.stt.speech

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.concurrent.thread

/**
 * A capture-path model every session shares ([NoiseReduction]'s DF3,
 * [VoiceIsolation]'s x7): loaded from its [K] key (the file or folder on the
 * phone) the first time a session wants it, kept loaded, and loaded again
 * only when the key changes (a debug knob). A load that fails is remembered as
 * null, so it isn't retried per session.
 *
 * @param tag the log tag, also the background load's thread name.
 * @param failed the log line for a load that failed: what the sessions do without it.
 * @param load builds the model; throws when it can't.
 */
internal class SharedModel<K : Any, G : AutoCloseable>(
    private val tag: String,
    private val failed: String,
    private val load: (K) -> G,
) {
    /** The last load: its key, and its model or null when it failed. */
    private class Loaded<K, G>(val key: K, val model: G?)

    @Volatile private var loaded: Loaded<K, G>? = null
    private val loading = AtomicBoolean(false)
    private val lock = ReentrantLock() // held for each load

    /**
     * Whether [key]'s model has loaded. Never waits (#78: the mic opens before
     * anything slow): before the first load has finished it says no and starts
     * one in the background, so that session goes without and a later one gets
     * it; a model that failed to load says no until the key changes.
     */
    fun ready(key: K?): Boolean {
        if (key == null) return false
        loaded?.takeIf { it.key == key }?.let { return it.model != null }
        if (loading.compareAndSet(false, true)) {
            thread(name = tag, isDaemon = true) {
                try {
                    get(key)
                } finally {
                    loading.set(false)
                }
            }
        }
        return false
    }

    /**
     * Runs [block] unless a load is reading its files right now: then null, nothing done. No load starts while
     * [block] runs. The installer deletes the model's files inside it (#192, [CleanupPack.swapIfNotLoading]), as
     * it waits for an idle engine (#142): deleting files a load is reading can abort it in native code.
     */
    fun <R> ifNotLoading(block: () -> R): R? {
        if (!lock.tryLock()) return null
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** [key]'s model, or null when it won't load. Loads it the first time (blocking). */
    fun get(key: K): G? = lock.withLock {
        loaded?.takeIf { it.key == key }?.let { return@withLock it.model }
        // Only a debug knob changes the key: a session still running the old model then fails, and
        // HopPreprocessor drops it.
        loaded?.model?.close()
        val model = try {
            load(key)
        } catch (e: Exception) {
            Log.w(tag, failed, e)
            null
        } catch (e: LinkageError) {
            Log.w(tag, "ONNX Runtime failed to load: $failed", e)
            null
        }
        loaded = Loaded(key, model)
        model
    }
}
