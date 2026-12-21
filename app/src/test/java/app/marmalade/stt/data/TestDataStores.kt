package app.marmalade.stt.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.rules.ExternalResource

/**
 * The real Preferences DataStores a unit test opens, each on its own IO scope, closed and waited
 * for (#255). Every DataStore test opens its stores here:
 *
 * ```
 * @get:Rule val stores = TestDataStores()
 * … stores.open(File(tmp.root, "s.preferences_pb"))
 * ```
 *
 * A DataStore holds its file as active until its scope's job has completed, and a bare
 * `scope.cancel()` returns before that: the store's own coroutines are still finishing on an IO
 * thread. A second store opened on the same file meanwhile (a simulated restart) throws "There
 * are multiple DataStores active for the same file", now and then. So [open] closes the file's
 * previous store and waits for it first, and the rule closes every store and waits after each
 * test (after its `@After` methods), 10 s at most each.
 */
class TestDataStores : ExternalResource() {
    private val jobs = mutableMapOf<File, Job>()

    /** A new DataStore on [file], as after a process restart: the file's previous store is closed first. */
    fun open(file: File, corruptionHandler: ReplaceFileCorruptionHandler<Preferences>? = null): DataStore<Preferences> {
        close(file)
        val job = SupervisorJob()
        synchronized(jobs) { jobs[file.absoluteFile] = job }
        return PreferenceDataStoreFactory.create(
            corruptionHandler = corruptionHandler,
            scope = CoroutineScope(Dispatchers.IO + job),
            produceFile = { file },
        )
    }

    /** Close [file]'s store, if one is open, and wait until the file is free. */
    fun close(file: File) {
        synchronized(jobs) { jobs.remove(file.absoluteFile) }?.let(::join)
    }

    override fun after() {
        synchronized(jobs) { jobs.values.toList().also { jobs.clear() } }.forEach(::join)
    }

    private fun join(job: Job) = runBlocking { withTimeout(10_000) { job.cancelAndJoin() } }
}
