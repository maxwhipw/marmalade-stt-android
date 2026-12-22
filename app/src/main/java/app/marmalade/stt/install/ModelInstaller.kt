package app.marmalade.stt.install

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   Engines screen ──ModelDownloads.start(id)──► ModelInstaller.install(id)
//     │                                             (per-engine Mutex, Dispatchers.IO)
//     │  state(id): StateFlow<InstallState> ◄──────────┤
//     │                                                ├─ delete staging files not of the current set
//     │                                                ├─ free-space check: the rest of this download, the
//     │                                                │    rest of every other one running, and 50 MB (#155)
//     │                                                ├─ for each ModelFile not yet verified in staging:
//     │                                                │    HttpFetcher.openRange(url, bytes in <name>.part)
//     │                                                │       (a cancel stops waiting for it at once, #142)
//     │                                                │    ─► append to models/<id>.partial/<name>.part,
//     │                                                │       streaming SHA-256 (existing bytes re-hashed)
//     │                                                │    ─► sha ok: rename .part → <name>  (else CHECKSUM)
//     │                                                │    ─► the stated file size must match the catalog's
//     │                                                │       before the .part is touched (else NETWORK)
//     │                                                │    a dropped connection, wrong size or HTTP 408/429/5xx:
//     │                                                │       retried after 2/5/10/20 s, resuming the .part
//     │                                                │       (NETWORK once they run out, with the last try's
//     │                                                │       NetworkProblem: which host, what failed, #215; other 4xx at once;
//     │                                                │       416: the .part is deleted, CHECKSUM)
//     │                                                ├─ write .install.json (name → sha256)
//     │                                                ├─ EngineRelease.release(id); delete old models/<id>
//     │                                                └─ rename models/<id>.partial → models/<id> (atomic)
//     │
//   Speech layer ──installedModel(id)──► InstalledModel(descriptor, models/<id>) ─► path(role)
//     (an install of the descriptor's previousFiles, #78, comes back with
//      descriptor.files = those files and previousFormat = true)
//   Update (#119): an install of an entry's previous files keeps
//     state(id) Installed and runs on; update(id) offers the
//     new files (NotInstalled), and install(id) downloads them into staging,
//     publishing its progress there, then swaps the dirs as above (the old
//     files are deleted). activity(id) is the two in one, for the progress UI.
//   Import (#211): ModelFileTransfers ──importFiles(id, picks)──► the same mutex;
//     each pick ─► models/<id>.partial/.import.tmp (capped at the largest missing
//     file, SHA-256 while copying) ─► renamed to its catalog <name> only on a size +
//     sha match; all in ─► the same record + swap as a download. exportFiles(id,
//     target) re-hashes each file while copying it out, then writes SHA256SUMS.
//   MarmaladeSttApplication ──removeUnknownModels()──► deletes every models/<id>
//     (and <id>.partial) whose id is no longer in the catalog (#44, #45)
//
//   Staging survives cancel, a full disk and process death: a later state()
//   probe reports Paused(bytesOnDisk) and install() resumes from the bytes on disk.
// -----------------------------------------------------------------------------

import android.os.SystemClock
import android.util.Log
import app.marmalade.stt.speech.OrtTuning
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The directory `models/` lives in: `Context.filesDir` in production, a temp dir in tests. */
fun interface ModelFilesDir {
    fun get(): File
}

/**
 * Frees an engine's loaded model before its files are deleted or replaced.
 * Must be idempotent and safe to call when the engine isn't loaded.
 */
fun interface EngineRelease {
    fun release(engineId: String)

    /**
     * [release], then [swap] (delete the old files, rename the new ones in;
     * or, to uninstall, delete them) while no engine can be built on the old
     * paths; unless the engine is loading, warming up or running a session:
     * then nothing happens and it returns false (#119, #142: an update's swap
     * and an uninstall wait for that rather than delete files a load is
     * reading). [swap]'s exception propagates.
     */
    fun swapIfIdle(engineId: String, swap: () -> Unit): Boolean {
        release(engineId)
        swap()
        return true
    }
}

/**
 * An engine whose files passed the install probe. [descriptor]'s files are
 * the set on disk: the catalog's, or, when [previousFormat], the
 * [SttEngineDescriptor.previousFiles] an older version installed (#78), which
 * still run. [SttEngineDescriptor.sizeBytes] is then their size.
 */
data class InstalledModel(
    val descriptor: SttEngineDescriptor,
    val dir: File,
    val previousFormat: Boolean = false,
) {
    fun path(role: FileRole): File = File(dir, descriptor.file(role).name)
}

/**
 * Downloads, verifies and removes engine model files (ARCHITECTURE.md D5)
 * under `models/` in app-private storage; since #192 the voice-cleanup models
 * ([CleanupModels]) too, the same way. Their ids share the namespace.
 *
 * Invariants:
 *  1. Nothing the speech layer reads is ever partial: files land in
 *     `models/<id>.partial/` and the whole directory is renamed into place
 *     once every file matched its SHA-256.
 *  2. A partial download survives cancel, a full disk and process death; there is no
 *     startup sweep of catalog engines. A verified file in staging is never
 *     fetched again.
 *  3. One operation per engine at a time (a [Mutex] per engine). While an
 *     install holds it, [verify] reports the live state instead of
 *     publishing a disk probe over the progress.
 *  4. The network is used only by [install]. An import ([importFiles]) lands
 *     files in staging only once each matched a catalog file's size and
 *     SHA-256, under that file's name; then it installs through the same swap.
 *  5. A final dir holding an engine's [SttEngineDescriptor.previousFiles]
 *     (exactly that set, by its install record) is Installed and runs from
 *     them (#78); [uninstall] removes it. [install] downloads the current
 *     files as an update ([update], #119) while the previous ones keep
 *     running, and replaces them only once every file is verified.
 */
@Singleton
open class ModelInstaller @Inject constructor(
    private val filesDir: ModelFilesDir,
    private val fetcher: HttpFetcher,
    private val release: EngineRelease,
) {
    private val states = mutableMapOf<String, MutableStateFlow<InstallState>>()
    private val updates = mutableMapOf<String, MutableStateFlow<InstallState?>>()
    private val mutexes = mutableMapOf<String, Mutex>()
    private val loggedPrevious = mutableSetOf<String>()

    /** The bytes each running download has still to write, by engine: room a new one must leave (#155). */
    private val unwritten = mutableMapOf<String, AtomicLong>()

    /** Where [openRange] runs: outside the install, so a cancelled install needn't wait for it. */
    private val abandonable = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The live state of [engineId]. The first call per engine probes the disk
     * (presence, sizes, install record; no hashing). Unknown ids are
     * [InstallState.NotInstalled].
     */
    fun state(engineId: String): StateFlow<InstallState> = stateFlow(engineId).asStateFlow()

    /**
     * The update [engineId] offers (#119): null unless its
     * [SttEngineDescriptor.previousFiles] are installed (its current files
     * are, or nothing is); [InstallState.NotInstalled] when it is offered
     * and nothing of it is downloaded; Downloading, Paused or Failed for its
     * download. Meanwhile [state] stays Installed: the previous files run.
     */
    fun update(engineId: String): StateFlow<InstallState?> = updateFlow(engineId).asStateFlow()

    /**
     * Create [state] and [update] of each of [engineIds] off the main thread:
     * the first call per engine probes the disk, and may finish an
     * interrupted swap (deletes and a rename). Screens call this before they
     * read them (#142).
     */
    suspend fun warmUp(engineIds: List<String>): Unit = withContext(Dispatchers.IO) {
        for (id in engineIds) {
            state(id)
            update(id)
        }
    }

    /**
     * What a progress display shows for [engineId]: its update's download
     * while one is running, paused or failed ([update]), else [state].
     */
    fun activity(engineId: String): Flow<InstallState> =
        combine(state(engineId), update(engineId)) { state, update ->
            update?.takeIf { it != InstallState.NotInstalled } ?: state
        }

    /**
     * Download [engineId]'s files, resuming whatever is on disk, and install
     * them. A no-op success when the engine's current files are installed;
     * over its previous files (invariant 5) this downloads the current ones
     * as an update ([update]). The state
     * flow is updated before this returns. Cancelling the calling coroutine
     * stops the download promptly, leaves [InstallState.Paused] with the bytes
     * kept, and rethrows the [CancellationException].
     */
    suspend fun install(engineId: String): Result<Unit> {
        val descriptor = download(engineId) ?: return unknownEngine(engineId)
        return withContext(Dispatchers.IO) { mutex(engineId).withLock { runInstall(descriptor) } }
    }

    /**
     * Release the engine, then delete its installed files and any partial
     * download. Waits while an engine of it is loading or in a session, as an
     * update's swap does (#119, [EngineRelease.swapIfIdle]): deleting files a
     * load is reading can abort it in native code (#142).
     */
    suspend fun uninstall(engineId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val descriptor = download(engineId) ?: return@withContext unknownEngine(engineId)
        mutex(engineId).withLock {
            var deleted = false
            val delete = { deleted = deleteDir(finalDir(engineId)) && deleteDir(stagingDir(engineId)) }
            while (!release.swapIfIdle(engineId, delete)) swapWait(SWAP_WAIT_MS)
            publishProbe(descriptor)
            if (deleted) Result.success(Unit) else Result.failure(IOException("Couldn't delete the model files."))
        }
    }

    /** Delete a partial download (the "Remove download" action), then re-probe. */
    suspend fun discardDownload(engineId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val descriptor = download(engineId) ?: return@withContext unknownEngine(engineId)
        mutex(engineId).withLock {
            val deleted = deleteDir(stagingDir(engineId))
            publishProbe(descriptor)
            if (deleted) Result.success(Unit) else Result.failure(IOException("Couldn't delete the download."))
        }
    }

    /**
     * Re-check [engineId] on disk and publish the result. [deep] also re-hashes
     * every installed file (the user-facing "Check files"). While an install
     * of the engine is running, returns its live state and publishes nothing.
     */
    suspend fun verify(engineId: String, deep: Boolean = false): InstallState = withContext(Dispatchers.IO) {
        val descriptor = download(engineId) ?: return@withContext InstallState.NotInstalled
        val mutex = mutex(engineId)
        if (!mutex.tryLock()) return@withContext stateFlow(engineId).value
        try {
            var result = probe(descriptor)
            // Over the damaged mark too (#217): a pass clears it.
            if (deep && installedSet(descriptor, finalDir(engineId)) != null) {
                result = deepCheck(descriptor).takeIf { it is InstallState.Corrupt } ?: probe(descriptor)
            }
            stateFlow(engineId).value = result
            updateFlow(engineId).value = probeUpdate(descriptor)
            result
        } finally {
            mutex.unlock()
        }
    }

    /**
     * The installed files of [engineId], or null unless the (cheap) probe says
     * Installed. An install of its previous files (invariant 5) comes back
     * with them as the descriptor's files and [InstalledModel.previousFormat].
     */
    fun installedModel(engineId: String): InstalledModel? {
        val descriptor = descriptor(engineId) ?: return null
        finishInterruptedSwap(descriptor)
        // A file a deep check or an export found damaged is not loaded (#217): the card offers "Download again".
        if (knownDamaged(descriptor) != null) return null
        val dir = finalDir(engineId)
        val files = recordedSet(descriptor, dir) ?: return null
        if (checkFiles(files, dir) != InstallState.Installed) return null
        if (files == descriptor.files) return InstalledModel(descriptor, dir)
        if (synchronized(loggedPrevious) { loggedPrevious.add(engineId) }) {
            Log.i(TAG, "$engineId runs from its previous files: ${files.joinToString { it.name }}")
        }
        // Previous files run with ONNX Runtime's defaults, as they were measured (#119: int8 Ultra spins).
        return InstalledModel(descriptor.copy(files = files, ortTuning = OrtTuning.DEFAULT), dir, previousFormat = true)
    }

    /**
     * Delete everything under `models/` whose id is no longer in the catalog:
     * installed files and partial downloads of engines that left the app
     * (#45), and the Smart Turn download from before the model was bundled
     * (#44). The app calls it at startup. Catalog engines are left alone (that
     * is [uninstall]). Returns the ids it removed.
     */
    suspend fun removeUnknownModels(): List<String> = withContext(Dispatchers.IO) {
        val ids = modelsRoot().listFiles { f -> f.isDirectory }.orEmpty()
            .map { it.name.removeSuffix(STAGING_SUFFIX) }
            .distinct()
            .filter { download(it) == null }
        ids.filter { id ->
            mutex(id).withLock { deleteDir(finalDir(id)) && deleteDir(stagingDir(id)) }.also { deleted ->
                if (deleted) Log.i(TAG, "Removed $id, no longer in the catalog") else Log.w(TAG, "Couldn't remove $id")
            }
        }
    }

    /**
     * The install directory of [id] (an engine or a [CleanupModels] entry) when its current files pass the
     * cheap probe (install record, sizes; no hashing), else null. Their SHA-256 values are the catalog's, which
     * the download verified before the record was written. Touches the disk: call it only when something
     * asks for the model (#192).
     */
    fun installedDir(id: String): File? {
        val d = download(id) ?: return null
        finishInterruptedSwap(d)
        val dir = finalDir(id)
        if (knownDamaged(d) != null) return null
        return dir.takeIf { recordedSet(d, it) == d.files && checkFiles(d.files, it) == InstallState.Installed }
    }

    /** Catalog lookup. A seam so tests can install synthetic engines. */
    internal open fun descriptor(engineId: String): SttEngineDescriptor? = SttEngineCatalog.byId(engineId)

    /** The voice-cleanup models (#192), which install like engines. A seam so tests can add their own. */
    internal open fun cleanupModel(id: String): ModelDownload? = CleanupModels.byId(id)

    /** An engine or a cleanup model: everything the installer knows. */
    private fun download(id: String): ModelDownload? = descriptor(id) ?: cleanupModel(id)

    /** Bytes this app may still write on [dir]'s volume. A seam so tests can fake a full disk. */
    internal open fun usableSpaceBytes(dir: File): Long = dir.usableSpace

    /** The pause before a dropped download is retried. A seam so tests don't wait. */
    internal open suspend fun networkRetryDelay(millis: Long) = delay(millis)

    /** A monotonic clock for the no-bytes ceiling (#233) that counts deep sleep too. A seam so tests move it. */
    internal open fun nowMs(): Long = SystemClock.elapsedRealtime()

    /** How long a host may take no TCP connection before the download says "can't reach" (#233). A seam for tests. */
    internal open val connectWarnMs: Long get() = CONNECT_WARN_MS

    /** How long a connected host may take to answer before the download says "can't reach" it (#233). A seam for tests. */
    internal open val answerWarnMs: Long get() = ANSWER_WARN_MS

    /** The pause before an update's swap or an uninstall asks again whether the engine is idle. A seam so tests don't wait. */
    internal open suspend fun swapWait(millis: Long) = delay(millis)

    // -- install pipeline ------------------------------------------------------

    /** Caller holds the engine's mutex and runs on an IO dispatcher. */
    private suspend fun runInstall(d: ModelDownload): Result<Unit> {
        val staging = stagingDir(d.id)
        val final = finalDir(d.id)
        // Over a file a deep check found damaged (its mark, #217), the sizes still match: every
        // file counts as missing, however often the repair is paused, failed or resumed.
        val installed = installedSet(d, final)?.takeUnless { knownDamaged(d) != null }
        if (installed == d.files) {
            deleteDir(staging)
            stateFlow(d.id).value = InstallState.Installed
            return Result.success(Unit)
        }
        // An update (#119): the previous files stay Installed and run until the swap; its progress
        // goes to the update flow. Previous files a deep check found damaged are downloaded again
        // like any other broken install, the progress on the state flow.
        val update = installed != null && stateFlow(d.id).value == InstallState.Installed
        val sf: MutableStateFlow<in InstallState> = if (update) updateFlow(d.id) else stateFlow(d.id)
        return try {
            prepareStaging(d, staging)
            val left = reserveSpace(d, staging)

            val total = d.sizeBytes
            val step = maxOf(total / 100L, PROGRESS_MIN_BYTES)
            var done = bytesOnDisk(d, staging)
            var lastEmit = done
            // Stuck and retrying by itself (#233): set by a failed attempt or the connect
            // watchdog, cleared by the next bytes. The watchdog runs beside the attempt.
            val trouble = AtomicReference<DownloadTrouble?>(null)
            var bytesAt = nowMs()
            for (file in d.files) {
                if (File(staging, file.name).isFile) continue // hashed before it was renamed
                // A new file starts clean: one stuck and then finished without bytes (a complete .part
                // only hashed) mustn't keep the next file's watchdog from saying so.
                trouble.set(null)
                sf.value = InstallState.Downloading(done, total, file.name)
                // A dropped connection (a cell handover, a VPN reconnecting) is retried here
                // before the user sees it: a few times for an error a retry may not fix, and
                // for as long as the download runs when the server can't be reached or the
                // connection stalled (#233), up to an hour without a byte. Any bytes gained
                // since the last drop start the counts again.
                var retries = 0
                var waits = 0
                while (true) {
                    val before = done
                    try {
                        downloadFile(
                            d, file, staging,
                            object : OpenWatch {
                                /** Drops a "can't reach" that [which] matches, and says so if it was showing. */
                                fun clear(which: (DownloadTrouble.Unreachable) -> Boolean) {
                                    val was = trouble.getAndUpdate { t -> if (t is DownloadTrouble.Unreachable && which(t)) null else t }
                                    if (was is DownloadTrouble.Unreachable && which(was)) {
                                        sf.value = InstallState.Downloading(done, total, file.name)
                                    }
                                }

                                override fun noConnection() {
                                    // "Can't reach", over a stall too (the reconnect is what hangs now), but
                                    // not over the host a failed attempt already named.
                                    val now = trouble.updateAndGet { it as? DownloadTrouble.Unreachable ?: DownloadTrouble.Unreachable(null) }
                                    Log.i(TAG, "No connection for ${d.id}/${file.name} after $connectWarnMs ms; still trying")
                                    sf.value = InstallState.Downloading(done, total, file.name, now)
                                }

                                override fun noAnswer(host: String) {
                                    val now = DownloadTrouble.Unreachable(NetworkProblem(NetworkProblem.Kind.NO_ANSWER, host))
                                    trouble.set(now)
                                    Log.i(TAG, "No answer from $host for ${d.id}/${file.name} after $answerWarnMs ms; still trying")
                                    sf.value = InstallState.Downloading(done, total, file.name, now)
                                }

                                // A connection ends only A's own unnamed warning: a host a failed attempt named
                                // stays named through the retry's connects, or the card would flap every cycle.
                                override fun connected() = clear { it.problem == null }

                                // A named warning always has a host. Host names are case-blind, and java.net.URL
                                // keeps the case a redirect's Location was written in.
                                override fun answered(host: String) =
                                    clear { it.problem == null || it.problem.host.equals(host, ignoreCase = true) }

                                override fun opened() = clear { true }
                            },
                        ) { delta ->
                            done += delta
                            left.set(total - done)
                            if (delta > 0) bytesAt = nowMs()
                            val cleared = delta > 0 && trouble.getAndSet(null) != null
                            if (cleared || done - lastEmit >= step || lastEmit - done >= step) {
                                lastEmit = done
                                sf.value = InstallState.Downloading(done, total, file.name)
                            }
                        }
                        break
                    } catch (e: InstallException) {
                        if (!e.isRetryable()) throw e
                        if (done > before) {
                            retries = 0
                            waits = 0
                        }
                        val problem = networkProblem(e)
                        val stuck = when {
                            problem.kind == NetworkProblem.Kind.STALLED -> DownloadTrouble.Stalled
                            problem.keepsTrying -> DownloadTrouble.Unreachable(problem)
                            else -> null
                        }
                        if (stuck != null) {
                            if (nowMs() - bytesAt >= NO_BYTES_GIVE_UP_MS) throw e
                            trouble.set(stuck)
                            sf.value = InstallState.Downloading(done, total, file.name, stuck)
                            Log.i(TAG, "Download of ${d.id}/${file.name} stuck ($problem); retry ${waits + 1}")
                            networkRetryDelay(STUCK_RETRY_DELAYS_MS[minOf(waits++, STUCK_RETRY_DELAYS_MS.lastIndex)])
                        } else {
                            // The server answered (an error status, the wrong size) or dropped mid-body:
                            // not "can't reach" or "stalled" any more.
                            if (trouble.getAndSet(null) != null) sf.value = InstallState.Downloading(done, total, file.name)
                            if (retries == NETWORK_RETRY_DELAYS_MS.size) throw e
                            Log.i(TAG, "Connection dropped for ${d.id}/${file.name} (${e.cause}, $problem); retry ${retries + 1}")
                            networkRetryDelay(NETWORK_RETRY_DELAYS_MS[retries++])
                        }
                    }
                }
            }
            sf.value = InstallState.Downloading(total, total, d.files.last().name)

            swapIn(d, update)
            Log.i(TAG, if (update) "Updated ${d.id}" else "Installed ${d.id}")
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException || !coroutineContext.isActive) {
                Log.i(TAG, "Download of ${d.id} paused")
                sf.value = InstallState.Paused(bytesOnDisk(d, staging), d.sizeBytes)
                throw t as? CancellationException ?: CancellationException("Download cancelled").apply { initCause(t) }
            }
            Log.w(TAG, "Install of ${d.id} failed", t)
            // ENOSPC anywhere in the cause chain wins over how the step was labelled.
            val failure = if (t.isOutOfSpace()) InstallFailure.NO_SPACE else (t as? InstallException)?.failure
            // A full disk keeps the partial too (#142): the space check already counts the bytes on
            // disk, so deleting them never lets a retry pass, it only loses them. The card offers
            // "Remove download" for that.
            val reason = when {
                failure == InstallFailure.NO_SPACE -> NO_SPACE_MESSAGE
                t is InstallException -> t.message ?: GENERIC_FAILURE_MESSAGE
                else -> GENERIC_FAILURE_MESSAGE
            }
            val toFree = if (failure == InstallFailure.NO_SPACE) synchronized(unwritten) { spaceShortfall(d, staging) } else 0L
            val network = if (failure == InstallFailure.NETWORK) networkProblem(t) else null
            sf.value = InstallState.Failed(reason, failure, bytesOnDisk(d, staging), toFree, network)
            // A swap that failed half way (#119) may have left the previous files broken or gone:
            // then it is no update any more, just an install to finish.
            if (update && probe(d) != InstallState.Installed) {
                stateFlow(d.id).value = probe(d)
                updateFlow(d.id).value = null
            }
            val sameKind = t is InstallException && t.failure == failure
            Result.failure(if (failure == null || sameKind) t else InstallException(failure, reason, t))
        } finally {
            synchronized(unwritten) { unwritten.remove(d.id) }
        }
    }

    /**
     * Make [staging] hold nothing but [d]'s current files and their `.part`s. Anything else
     * would ride into the final dir with the rename: a partial of the previous files (#78), of
     * an older catalog entry, or an import's scratch copy. Caller holds the engine's mutex.
     */
    private fun prepareStaging(d: ModelDownload, staging: File) {
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("Could not create $staging")
        val wanted = d.files.flatMap { listOf(it.name, it.name + PART_SUFFIX) }.toSet()
        staging.listFiles().orEmpty().filter { it.name !in wanted }.forEach {
            Log.i(TAG, "Deleting ${d.id}.partial/${it.name}, not one of its files")
            if (!it.deleteRecursively()) throw IOException("Could not delete $it")
        }
        // A "verified" file of the wrong size can only be a catalog change; fetch it again.
        for (f in d.files) File(staging, f.name).takeIf { it.isFile && it.length() != f.sizeBytes }?.delete()
    }

    /**
     * Every one of [d]'s files is verified in staging: write the record and rename staging into
     * place. An [update] waits until no session is loading or using the old files (#119).
     * Caller holds the engine's mutex.
     */
    private suspend fun swapIn(d: ModelDownload, update: Boolean) {
        val staging = stagingDir(d.id)
        val final = finalDir(d.id)
        writeRecord(d, staging)
        val swap = {
            if (final.exists() && !final.deleteRecursively()) throw IOException("Could not delete the old $final")
            if (!staging.renameTo(final)) throw IOException("Could not rename $staging to $final")
        }
        when {
            !final.exists() -> swap()
            update -> while (!release.swapIfIdle(d.id, swap)) swapWait(SWAP_WAIT_MS)
            else -> {
                release.release(d.id)
                swap()
            }
        }
        stateFlow(d.id).value = InstallState.Installed
        updateFlow(d.id).value = null
    }

    // -- import and export (#211) ----------------------------------------------

    /**
     * Install [engineId] from files the user picked, verified before touch: each pick is copied
     * into app-private scratch (no further than the largest file still missing), and only the
     * hasher reads it there. It moves into staging, under the catalog's name, only when its size
     * and SHA-256 are those of one of the engine's current files; a size hint no missing file
     * has is refused unread. No archive is opened. Once every file is in, the existing swap
     * installs them ([swapIn]; over installed previous files it waits for an idle engine, #119);
     * otherwise the matched files wait in staging like a paused download. Over an engine a deep
     * check found damaged, every file counts as missing. Caller cancels a running download first
     * (it holds the lock). A cancel stops at once, even with a provider stalled in an open or a
     * read. Fails with [InstallFailure.NO_SPACE] when there isn't room for the rest of the engine,
     * or for a pick's scratch copy; the report says what else happened.
     */
    suspend fun importFiles(engineId: String, picks: List<ImportPick>): Result<ImportReport> {
        val d = download(engineId) ?: return Result.failure(IllegalArgumentException("Unknown engine: $engineId"))
        return withContext(Dispatchers.IO) {
            mutex(engineId).withLock {
                try {
                    Result.success(runImport(d, picks, damaged = knownDamaged(d) != null))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    Log.w(TAG, "Import of ${d.id} failed: ${e.javaClass.simpleName}")
                    Result.failure(if (e.isOutOfSpace()) InstallException(InstallFailure.NO_SPACE, NO_SPACE_MESSAGE, e) else e)
                } finally {
                    File(stagingDir(d.id), IMPORT_SCRATCH).delete()
                    synchronized(unwritten) { unwritten.remove(d.id) }
                    publishProbe(d)
                }
            }
        }
    }

    /**
     * The damaged mark (#217): a deep check or an export found this file of the installed set
     * damaged. A file in the final dir, so it outlives the process and a paused or failed repair,
     * and goes only with that dir: a full install's swap (every file hash-verified) or an
     * uninstall. A deep check that passes clears it too.
     */
    private fun knownDamaged(d: ModelDownload): InstallState.Corrupt? {
        val mark = File(finalDir(d.id), DAMAGED_MARK).takeIf { it.isFile } ?: return null
        val name = runCatching { mark.readText().trim() }.getOrDefault("")
        return InstallState.Corrupt(CorruptProblem.DAMAGED, name.takeIf { n -> (d.files + d.previousFiles).any { it.name == n } }.orEmpty())
    }

    private fun markDamaged(d: ModelDownload, file: ModelFile): InstallState.Corrupt {
        try {
            File(finalDir(d.id), DAMAGED_MARK).writeText(file.name)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't mark ${d.id} damaged: ${e.javaClass.simpleName}")
        }
        return InstallState.Corrupt(CorruptProblem.DAMAGED, file.name)
    }

    /** Caller holds the engine's mutex and runs on an IO dispatcher. [damaged]: see [knownDamaged]. */
    private suspend fun runImport(d: ModelDownload, picks: List<ImportPick>, damaged: Boolean): ImportReport {
        val staging = stagingDir(d.id)
        val installed = installedSet(d, finalDir(d.id))?.takeUnless { damaged }
        if (installed == d.files) return ImportReport(installed = true, imported = emptyList(), refused = emptyList(), missing = 0)
        val update = installed != null && stateFlow(d.id).value == InstallState.Installed
        prepareStaging(d, staging)
        val left = reserveSpace(d, staging)
        val scratch = File(staging, IMPORT_SCRATCH)
        val imported = mutableListOf<String>()
        val refused = mutableListOf<RefusedPick>()
        // Picks whose stated size is a missing file's first: they can match, wherever a big folder
        // lists them, and by the time an unsized one is read the cap is as small as it gets. Only
        // picks that are opened count against MAX_IMPORT_PICKS; one refused by its size is never read.
        val missingSizes = d.files.filterNot { File(staging, it.name).isFile }.map { it.sizeBytes }.toSet()
        val ordered = picks.sortedBy { if (it.sizeHint?.let { h -> h in missingSizes } == true) 0 else 1 }
        var opens = 0
        for (pick in ordered) {
            coroutineContext.ensureActive()
            val missing = d.files.filterNot { File(staging, it.name).isFile }
            when (val outcome = importOne(d, pick, missing, scratch, left) { opens++ < MAX_IMPORT_PICKS }) {
                is PickOutcome.Placed -> imported += outcome.file.downloadName
                is PickOutcome.Refused -> refused += RefusedPick(pick.label, outcome.reason)
            }
            left.set(d.sizeBytes - bytesOnDisk(d, staging))
        }
        val stillMissing = d.files.count { !File(staging, it.name).isFile }
        if (stillMissing == 0) {
            swapIn(d, update)
            Log.i(TAG, "Imported ${d.id}")
        }
        return ImportReport(installed = stillMissing == 0, imported = imported, refused = refused, missing = stillMissing)
    }

    /** What [importOne] did with a pick. */
    private sealed interface PickOutcome {
        data class Placed(val file: ModelFile) : PickOutcome
        data class Refused(val reason: ImportRefusal) : PickOutcome
    }

    /**
     * Copy, hash and place one [pick]: renamed into staging as the [ModelFile] it matches, or
     * refused. [missing] are the files not in staging yet; [left] is the engine's #155
     * reservation, raised to the scratch copy while it is written; [mayOpen] is asked before the
     * pick is opened (the [MAX_IMPORT_PICKS] budget), not for one refused unread. An
     * [IOException] writing the scratch copy (a full disk) propagates; one from the pick makes it
     * UNREADABLE.
     */
    private suspend fun importOne(
        d: ModelDownload,
        pick: ImportPick,
        missing: List<ModelFile>,
        scratch: File,
        left: AtomicLong,
        mayOpen: () -> Boolean,
    ): PickOutcome {
        fun refuse(reason: ImportRefusal) = PickOutcome.Refused(reason)
        if (missing.isEmpty()) return refuse(ImportRefusal.DUPLICATE)
        val hint = pick.sizeHint?.takeIf { it > 0L }
        if (hint != null && d.files.none { it.sizeBytes == hint }) return refuse(ImportRefusal.NOT_THIS_ENGINE)
        if (hint != null && missing.none { it.sizeBytes == hint }) return refuse(ImportRefusal.DUPLICATE)
        if (!mayOpen()) return refuse(ImportRefusal.NOT_THIS_ENGINE)
        // The copy stops at the stated size, which is what it reserved; unsized, at the largest missing file.
        val cap = hint ?: missing.maxOf { it.sizeBytes }
        reserveScratch(d, cap, left)
        try {
            val input = openPick(pick) ?: return refuse(ImportRefusal.UNREADABLE)
            val copied = input.use { closeOnCancel(input) { copyPick(input, scratch, cap) } }
            coroutineContext.ensureActive()
            val (size, sha) = when (copied) {
                is Copied.Unreadable -> return refuse(ImportRefusal.UNREADABLE)
                // Longer than it said it was: not the file its size claimed. Unsized and bigger than
                // every missing file, it is none of them; named like a bigger file that's already
                // in, it's most likely that one again.
                is Copied.TooBig -> {
                    val again = hint == null && d.files.any { it.sizeBytes > cap && pick.label in setOf(it.name, it.downloadName) }
                    return refuse(if (again) ImportRefusal.DUPLICATE else ImportRefusal.NOT_THIS_ENGINE)
                }
                is Copied.Done -> copied.size to copied.sha256
            }
            val match = d.files.firstOrNull { it.sizeBytes == size && it.sha256.equals(sha, ignoreCase = true) }
            return when {
                match == null && d.files.any { it.sizeBytes == size } -> refuse(ImportRefusal.DAMAGED)
                match == null -> refuse(ImportRefusal.NOT_THIS_ENGINE)
                match !in missing -> refuse(ImportRefusal.DUPLICATE)
                else -> {
                    val staging = stagingDir(d.id)
                    File(staging, match.name + PART_SUFFIX).delete() // a download's partial of the same file
                    syncToDisk(scratch)
                    if (!scratch.renameTo(File(staging, match.name))) throw IOException("Could not rename the scratch copy")
                    PickOutcome.Placed(match)
                }
            }
        } finally {
            scratch.delete() // a no-op once renamed
        }
    }

    /**
     * Fail with [InstallFailure.NO_SPACE] unless the free space holds a scratch copy of [bytes]
     * on top of what the other running downloads still have to write and the margin: the #155
     * reservation counts a `.part` as written, but the copy of that file is written in full
     * before the `.part` goes. Then [left] covers the copy until it is placed or deleted.
     */
    private fun reserveScratch(d: ModelDownload, bytes: Long, left: AtomicLong) = synchronized(unwritten) {
        val others = unwritten.filterKeys { it != d.id }.values.sumOf { it.get() }
        if (bytes + others + FREE_SPACE_MARGIN_BYTES > usableSpaceBytes(stagingDir(d.id))) {
            Log.w(TAG, "Not enough space to check a pick for ${d.id}")
            throw InstallException(InstallFailure.NO_SPACE, NO_SPACE_MESSAGE)
        }
        left.set(maxOf(left.get(), bytes))
    }

    /**
     * [ImportPick.open], given up on as soon as the caller is cancelled: a provider can block in
     * it, deaf to cancellation, as a stalled connect does ([openRange]). A stream that opens after
     * all is closed. Null when the open fails.
     */
    private suspend fun openPick(pick: ImportPick): InputStream? {
        val opened = AtomicReference<InputStream?>()
        val call = abandonable.async { pick.open().also(opened::set) }
        return try {
            call.await()
        } catch (e: CancellationException) {
            call.cancel()
            call.invokeOnCompletion { runCatching { opened.get()?.close() } }
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't open a pick: ${e.javaClass.simpleName}")
            null
        }
    }

    /** How [copyPick] ended. */
    private sealed interface Copied {
        data class Done(val size: Long, val sha256: String) : Copied
        data object TooBig : Copied
        data object Unreadable : Copied
    }

    /** Copy [input] into [scratch] with its SHA-256, stopping once it passes [cap] bytes. */
    private suspend fun copyPick(input: InputStream, scratch: File, cap: Long): Copied {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        FileOutputStream(scratch).use { out ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val n = try {
                    input.read(buf)
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't read a pick: ${e.javaClass.simpleName}")
                    return Copied.Unreadable
                }
                if (n == -1) break
                if (size + n > cap) return Copied.TooBig
                out.write(buf, 0, n)
                digest.update(buf, 0, n)
                size += n
            }
        }
        return Copied.Done(size, digest.digest().toHex())
    }

    /**
     * Copy [engineId]'s installed files (the set its record names, previous files included) to
     * [target] under their download names, then a [SHA256SUMS] list of them. Each file is
     * re-hashed as it is copied: a damaged one stops the export, and the engine is marked damaged
     * ([knownDamaged]); a marked one isn't exported. A cancel returns at once, even with
     * [target] stalled.
     * Fails at once with [ExportFailure.BUSY] while a download or another operation holds the
     * engine; undoing what [target] got is the caller's.
     */
    suspend fun exportFiles(engineId: String, target: ExportTarget): Result<List<String>> = withContext(Dispatchers.IO) {
        val d = download(engineId) ?: return@withContext Result.failure(IllegalArgumentException("Unknown engine: $engineId"))
        val mutex = mutex(engineId)
        if (!mutex.tryLock()) return@withContext Result.failure(ExportException(ExportFailure.BUSY, "The engine is busy"))
        try {
            val dir = finalDir(d.id)
            val files = installedSet(d, dir)
                ?: return@withContext Result.failure(ExportException(ExportFailure.NOT_INSTALLED, "Not installed"))
            if (knownDamaged(d) != null) return@withContext Result.failure(ExportException(ExportFailure.DAMAGED, "A file is damaged"))
            for (f in files) {
                val sha = write(target, f.downloadName) { out ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    File(dir, f.name).inputStream().use { input ->
                        val buf = ByteArray(BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n == -1) break
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                    digest.digest().toHex()
                }
                if (!sha.equals(f.sha256, ignoreCase = true)) {
                    Log.w(TAG, "Export: ${d.id}/${f.name} is damaged")
                    stateFlow(d.id).value = markDamaged(d, f)
                    return@withContext Result.failure(ExportException(ExportFailure.DAMAGED, "A file is damaged"))
                }
            }
            val sums = files.joinToString("") { "${it.sha256.lowercase()}  ${it.downloadName}\n" }
            write(target, SHA256SUMS) { it.write(sums.toByteArray(Charsets.US_ASCII)) }
            Log.i(TAG, "Exported ${d.id}")
            Result.success(files.map { it.downloadName } + SHA256SUMS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Export of ${d.id} failed: ${e.javaClass.simpleName}")
            Result.failure(e as? ExportException ?: ExportException(ExportFailure.WRITE, "Couldn't write the export", e))
        } finally {
            mutex.unlock()
        }
    }

    /**
     * [block] on a new file [name] of [target]; failing to create it is [ExportFailure.WRITE]. All
     * of it, the create, the writes and the close, runs outside the export, which stops waiting
     * for it at a cancel: a cloud provider can block in any of them, deaf to cancellation.
     */
    private suspend fun <T> write(target: ExportTarget, name: String, block: suspend (OutputStream) -> T): T =
        abandonOnCancel(abandonable) {
            val out = try {
                target.create(name)
            } catch (e: IOException) {
                throw ExportException(ExportFailure.WRITE, "Couldn't create $name", e)
            }
            out.use { block(it) }
        }

    /**
     * Fetch [file] into `<name>.part` (resuming it), check its SHA-256 and
     * rename it to `<name>`. [onBytes] gets byte-count deltas (negative when a
     * partial is discarded because the server ignored the Range).
     */
    private suspend fun downloadFile(
        d: ModelDownload,
        file: ModelFile,
        staging: File,
        watch: OpenWatch = OpenWatch.NONE,
        onBytes: (Long) -> Unit,
    ) {
        val part = File(staging, file.name + PART_SUFFIX)
        val digest = MessageDigest.getInstance("SHA-256")
        val have = if (part.isFile) part.length() else 0L
        if (have >= file.sizeBytes) {
            // Asking for `bytes=<size>-` would get HTTP 416. The hash decides.
            part.inputStream().use { hashInto(digest, it) }
        } else {
            val range = try {
                // Each hop (the release URL, then each redirect) is timed on its own (#233):
                // A. no TCP connection within connectWarnMs: "can't reach", while it goes on trying
                //    the host's other addresses (CONNECT_TIMEOUT_MS each);
                // B. connected, but no answer (TLS, then the headers) within answerWarnMs: "can't
                //    reach" naming the host: far more often a filter than a slow link, which took
                //    11-16 s for both on the emulator's EDGE and UMTS;
                // C. (the read timeout) no bytes for READ_TIMEOUT_MS after that: "stalled".
                // A connection clears only A's unnamed warning. A warning that names a host (B's, or
                // a failed attempt's) stays until that host answers (its redirect, or the file's
                // headers) or bytes come: github.com's 302 doesn't clear one naming the CDN. A hop
                // with no connection signal (plain http) keeps A's wait until its answer.
                // Everything here is under [lock] and stops with [open]: the fetcher's callbacks
                // come on its own thread, and still come after a cancel gave up on it (#142).
                coroutineScope {
                    val lock = Any()
                    var open = true
                    var timer: Job? = null
                    var connected = false
                    fun after(ms: Long, warn: () -> Unit) {
                        timer?.cancel()
                        lateinit var job: Job
                        job = launch {
                            delay(ms)
                            synchronized(lock) { if (open && timer === job) warn() }
                        }
                        timer = job
                    }
                    /** A new hop: A's wait again. The caller holds [lock] and has checked [open]. */
                    fun hop() {
                        connected = false
                        after(connectWarnMs, watch::noConnection)
                    }
                    val onConnected = { host: String ->
                        synchronized(lock) {
                            if (open && !connected) {
                                // Later routes of the same hop (OkHttp trying the next address) keep B's wait.
                                connected = true
                                watch.connected()
                                after(answerWarnMs) { watch.noAnswer(host) }
                            }
                        }
                    }
                    // One lock hold, so the old hop's B can't fire between the answer and the new hop.
                    val onRedirect = { from: String ->
                        synchronized(lock) {
                            if (open) {
                                watch.answered(from)
                                hop()
                            }
                        }
                    }
                    synchronized(lock) { hop() }
                    try {
                        network { openRange(file.url, have, onConnected, onRedirect) }
                    } finally {
                        synchronized(lock) {
                            open = false
                            timer?.cancel()
                        }
                    }
                }.also { watch.opened() }
            } catch (e: InstallException) {
                if ((e.cause as? HttpStatusException)?.code != HTTP_RANGE_NOT_SATISFIABLE) throw e
                // The server's file is shorter than our partial, so neither is this file.
                Log.w(TAG, "HTTP 416 resuming ${d.id}/${file.name} at $have bytes; deleting the partial")
                part.delete()
                throw InstallException(InstallFailure.CHECKSUM, CHECKSUM_MESSAGE, e)
            }
            range.stream.use { input ->
                // Checked before the .part is touched: a captive portal answers
                // 200 with its login page, which would truncate and overwrite it (#74).
                if (range.totalBytes != file.sizeBytes) {
                    Log.w(TAG, "Server states ${range.totalBytes} bytes for ${d.id}/${file.name}, expected ${file.sizeBytes}")
                    throw InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, WrongFileException(range.host, range.totalBytes))
                }
                val append = when {
                    have > 0L && range.startedAtBytes == have -> true
                    range.startedAtBytes == 0L -> false
                    else -> throw InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, WrongFileException(range.host, range.totalBytes))
                }
                if (append) {
                    part.inputStream().use { hashInto(digest, it) }
                    Log.d(TAG, "Resuming ${d.id}/${file.name} at $have bytes")
                } else if (have > 0L) {
                    Log.d(TAG, "Server ignored Range for ${d.id}/${file.name}; restarting it")
                    onBytes(-have)
                }
                closeOnCancel(input) {
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(BUFFER_SIZE)
                        var written = if (append) have else 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = network { input.read(buf) }
                            if (n == -1) break
                            // A body longer than the file stops at its size (#136): a server can't fill
                            // the disk, whatever length it stated.
                            if (written + n > file.sizeBytes) {
                                Log.w(TAG, "Server sent more than ${file.sizeBytes} bytes for ${d.id}/${file.name}")
                                out.close()
                                part.delete()
                                throw InstallException(InstallFailure.CHECKSUM, CHECKSUM_MESSAGE)
                            }
                            written += n
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            onBytes(n.toLong())
                        }
                    }
                }
            }
            // A body that ended early is a dropped connection, not a damaged
            // file: keep the bytes for a resume instead of hashing them.
            if (part.length() < file.sizeBytes) throw InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE)
        }
        val actual = digest.digest().toHex()
        if (!actual.equals(file.sha256, ignoreCase = true)) {
            Log.w(TAG, "SHA-256 mismatch for ${d.id}/${file.name}: expected ${file.sha256}, got $actual")
            part.delete()
            throw InstallException(InstallFailure.CHECKSUM, CHECKSUM_MESSAGE)
        }
        syncToDisk(part)
        if (!part.renameTo(File(staging, file.name))) throw IOException("Could not rename $part")
    }

    /**
     * [HttpFetcher.openRange], given up on as soon as the caller is cancelled:
     * a connect or a wait for the headers can block through a cancel, and a
     * stalled DNS lookup obeys no timeout (#142). The call is cancelled too
     * ([UrlHttpFetcher] hangs up), and a connection that opens after all is
     * closed.
     */
    private suspend fun openRange(url: String, fromBytes: Long, onConnected: (String) -> Unit, onRedirect: (String) -> Unit): RangeResult {
        val opened = AtomicReference<RangeResult?>()
        val call = abandonable.async { fetcher.openRange(url, fromBytes, onConnected, onRedirect).also(opened::set) }
        return try {
            call.await()
        } catch (e: CancellationException) {
            call.cancel()
            call.invokeOnCompletion { runCatching { opened.get()?.stream?.close() } }
            throw e
        }
    }

    /**
     * Close [stream] as soon as the coroutine is cancelled, so a read blocked on
     * a stalled connection ends at once instead of after the read timeout.
     */
    private suspend fun <T> closeOnCancel(stream: InputStream, block: suspend () -> T): T = coroutineScope {
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                runCatching { stream.close() }
            }
        }
        try {
            block()
        } finally {
            watcher.cancel()
        }
    }

    /**
     * Fail with [InstallFailure.NO_SPACE] unless there is room for the rest of
     * [d]'s download; else count that rest in [unwritten] until the install
     * ends, and return its counter for the download to bring down. Checked and
     * counted under one lock, so two downloads starting at once can't both
     * take the same free space (#155).
     */
    private fun reserveSpace(d: ModelDownload, staging: File): AtomicLong = synchronized(unwritten) {
        val shortfall = spaceShortfall(d, staging)
        if (shortfall > 0L) {
            Log.w(TAG, "Not enough space for ${d.id}: $shortfall more bytes needed")
            throw InstallException(InstallFailure.NO_SPACE, NO_SPACE_MESSAGE)
        }
        AtomicLong(d.sizeBytes - bytesOnDisk(d, staging)).also { unwritten[d.id] = it }
    }

    /**
     * How many more bytes must be free for [d]'s download: the rest of it, what
     * the other running downloads have still to write and the margin, less the
     * free space. 0 when it fits. Caller holds [unwritten]'s lock.
     */
    private fun spaceShortfall(d: ModelDownload, staging: File): Long {
        val others = unwritten.filterKeys { it != d.id }.values.sumOf { it.get() }
        val needed = (d.sizeBytes - bytesOnDisk(d, staging)).coerceAtLeast(0L) + others + FREE_SPACE_MARGIN_BYTES
        return (needed - usableSpaceBytes(staging)).coerceAtLeast(0L)
    }

    // -- probing ---------------------------------------------------------------

    /**
     * Cheap disk probe: an Installed final dir wins; otherwise a partial
     * download is Paused; otherwise a final dir that exists is Corrupt.
     */
    private fun probe(d: ModelDownload): InstallState {
        finishInterruptedSwap(d)
        removeStaleScratch(d)
        val finalState = probeFinal(d, finalDir(d.id))
        if (finalState == InstallState.Installed) return finalState
        val staged = bytesOnDisk(d, stagingDir(d.id))
        if (staged > 0L) return InstallState.Paused(staged, d.sizeBytes)
        return finalState ?: InstallState.NotInstalled
    }

    /**
     * Finish an install or update whose swap a process death cut short (#119):
     * the staged set is complete (its record is written only once every file
     * passed its hash) while the final dir is gone or no working install
     * (deleted part way). Without this the engine would read as a paused
     * download and nothing could transcribe until the user resumed it. Skipped
     * while an install holds the engine's mutex: that one swaps itself.
     */
    private fun finishInterruptedSwap(d: ModelDownload) {
        val staging = stagingDir(d.id)
        // Cheap: almost every probe ends here (no staged set with a record).
        if (!File(staging, RECORD_FILE).isFile) return
        swapRepairCheckpoint()
        val mutex = mutex(d.id)
        if (!mutex.tryLock()) return
        try {
            // Every decision under the lock: an install that held it may just have swapped staging in.
            if (readRecord(staging) != expectedRecord(d.files)) return
            if (d.files.any { File(staging, it.name).length() != it.sizeBytes }) return
            val final = finalDir(d.id)
            if (installedSet(d, final) != null && knownDamaged(d) == null) return
            if (final.exists() && !final.deleteRecursively()) return
            if (!staging.renameTo(final)) return
            Log.i(TAG, "Finished the interrupted install of ${d.id}")
            // Flows that already exist; a flow being created right now probes after this.
            synchronized(states) { states[d.id] }?.value = InstallState.Installed
            synchronized(updates) { updates[d.id] }?.value = null
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Delete an import's scratch copy that a process death left behind (#211): no byte count or
     * button shows it. Skipped while an operation holds the engine's mutex: a running import
     * deletes its own.
     */
    private fun removeStaleScratch(d: ModelDownload) {
        val scratch = File(stagingDir(d.id), IMPORT_SCRATCH)
        if (!scratch.exists()) return
        val mutex = mutex(d.id)
        if (!mutex.tryLock()) return
        try {
            if (scratch.delete()) Log.i(TAG, "Deleted a stale import copy of ${d.id}")
        } finally {
            mutex.unlock()
        }
    }

    /** Between [finishInterruptedSwap]'s first look and its lock. A seam so a test can run an install's swap there. */
    internal open fun swapRepairCheckpoint() {}

    /** Publish the disk probe of [d] and of its update. */
    private fun publishProbe(d: ModelDownload) {
        stateFlow(d.id).value = probe(d)
        updateFlow(d.id).value = probeUpdate(d)
    }

    /**
     * [update]'s disk probe: null unless [d]'s previous files are installed
     * intact; then Paused with the bytes of the
     * update already in staging, or NotInstalled.
     */
    private fun probeUpdate(d: ModelDownload): InstallState? {
        if (d.previousFiles.isEmpty() || installedSet(d, finalDir(d.id)) != d.previousFiles || knownDamaged(d) != null) return null
        val staged = bytesOnDisk(d, stagingDir(d.id))
        return if (staged > 0L) InstallState.Paused(staged, d.sizeBytes) else InstallState.NotInstalled
    }

    /** The file set intact in [dir] (its record names it, each file at its size), or null. */
    private fun installedSet(d: ModelDownload, dir: File): List<ModelFile>? =
        recordedSet(d, dir)?.takeIf { checkFiles(it, dir) == InstallState.Installed }

    /**
     * Installed / Corrupt for an existing final dir, judged against the file
     * set its record names (invariant 5); null when there is no final dir.
     */
    private fun probeFinal(d: ModelDownload, dir: File): InstallState? {
        if (!dir.isDirectory) return null
        val files = recordedSet(d, dir) ?: return InstallState.Corrupt(CorruptProblem.OUTDATED)
        return checkFiles(files, dir).let { if (it == InstallState.Installed) knownDamaged(d) ?: it else it }
    }

    /**
     * Which of [d]'s file sets [dir]'s install record names exactly: its
     * current files, or its previous files (#78). Null for neither: no record,
     * a garbled one, or one from an older catalog.
     */
    private fun recordedSet(d: ModelDownload, dir: File): List<ModelFile>? {
        val record = readRecord(dir) ?: return null
        return when {
            record == expectedRecord(d.files) -> d.files
            d.previousFiles.isNotEmpty() && record == expectedRecord(d.previousFiles) -> d.previousFiles
            else -> null
        }
    }

    /** Installed when each of [files] is in [dir] at its size, else Corrupt. */
    private fun checkFiles(files: List<ModelFile>, dir: File): InstallState {
        for (f in files) {
            val file = File(dir, f.name)
            if (!file.isFile) return InstallState.Corrupt(CorruptProblem.MISSING, f.name)
            if (file.length() != f.sizeBytes) return InstallState.Corrupt(CorruptProblem.WRONG_SIZE, f.name)
        }
        return InstallState.Installed
    }

    /** Re-hash the installed files: the set the record names, previous files included. */
    private suspend fun deepCheck(d: ModelDownload): InstallState {
        val files = recordedSet(d, finalDir(d.id)) ?: return InstallState.Corrupt(CorruptProblem.OUTDATED)
        for (f in files) {
            val digest = MessageDigest.getInstance("SHA-256")
            File(finalDir(d.id), f.name).inputStream().use { hashInto(digest, it) }
            if (!digest.digest().toHex().equals(f.sha256, ignoreCase = true)) {
                Log.w(TAG, "Deep verify: ${d.id}/${f.name} is damaged")
                return markDamaged(d, f)
            }
        }
        if (File(finalDir(d.id), DAMAGED_MARK).delete()) Log.i(TAG, "${d.id} passed a deep check; damaged mark cleared")
        return InstallState.Installed
    }

    /** Bytes of [d]'s files in staging: verified files plus `.part` files. */
    private fun bytesOnDisk(d: ModelDownload, staging: File): Long = d.files.sumOf { f ->
        val done = File(staging, f.name)
        val part = File(staging, f.name + PART_SUFFIX)
        when {
            done.isFile -> done.length()
            part.isFile -> part.length()
            else -> 0L
        }
    }

    // -- install record (.install.json) ----------------------------------------
    // A flat {"files": {"<name>": "<sha256>"}} map, written by hand: org.json is
    // a stub in JVM unit tests and names are catalog-controlled [A-Za-z0-9._-].

    private fun expectedRecord(files: List<ModelFile>): Map<String, String> =
        files.associate { it.name to it.sha256.lowercase() }

    private fun writeRecord(d: ModelDownload, dir: File) {
        val entries = expectedRecord(d.files).entries.joinToString(",\n") { (name, sha) -> "    \"$name\": \"$sha\"" }
        val record = File(dir, RECORD_FILE)
        record.writeText("{\n  \"files\": {\n$entries\n  }\n}\n")
        syncToDisk(record)
    }

    /**
     * Waits until [file]'s bytes are on the disk itself (#302). Every new file is, before it gets its name and
     * so before the working files are deleted for it: the renames can outlive a power loss that the bytes,
     * still in Android's cache, don't.
     */
    internal open fun syncToDisk(file: File) = RandomAccessFile(file, "rw").use { it.fd.sync() }

    private fun readRecord(dir: File): Map<String, String>? {
        val file = File(dir, RECORD_FILE)
        if (!file.isFile) return null
        return runCatching {
            RECORD_ENTRY.findAll(file.readText()).associate { it.groupValues[1] to it.groupValues[2].lowercase() }
        }.getOrNull()
    }

    // -- helpers ---------------------------------------------------------------

    private fun stateFlow(engineId: String): MutableStateFlow<InstallState> = synchronized(states) {
        states.getOrPut(engineId) {
            MutableStateFlow(download(engineId)?.let { probe(it) } ?: InstallState.NotInstalled)
        }
    }

    private fun updateFlow(engineId: String): MutableStateFlow<InstallState?> = synchronized(updates) {
        updates.getOrPut(engineId) { MutableStateFlow(download(engineId)?.let { probeUpdate(it) }) }
    }

    private fun mutex(engineId: String): Mutex = synchronized(mutexes) { mutexes.getOrPut(engineId) { Mutex() } }

    private fun modelsRoot(): File = File(filesDir.get(), MODELS_DIR)
    private fun finalDir(engineId: String): File = File(modelsRoot(), engineId)
    private fun stagingDir(engineId: String): File = File(modelsRoot(), engineId + STAGING_SUFFIX)

    /** Unknown ids are rejected before they can become a path under `models/`. */
    private fun unknownEngine(engineId: String): Result<Unit> =
        Result.failure(IllegalArgumentException("Unknown engine: $engineId"))

    private fun deleteDir(dir: File): Boolean = !dir.exists() || dir.deleteRecursively()

    private suspend fun hashInto(digest: MessageDigest, input: InputStream) {
        val buf = ByteArray(BUFFER_SIZE)
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buf)
            if (n == -1) return
            digest.update(buf, 0, n)
        }
    }

    /**
     * Whether retrying can help: a dropped connection, a wrong-size answer, or
     * an HTTP 408/429/5xx. Not a full disk, nor 401/403/416 and other 4xx (#74).
     */
    private fun InstallException.isRetryable(): Boolean =
        failure == InstallFailure.NETWORK && !isOutOfSpace() && (cause as? HttpStatusException)?.retryable != false

    /** Run a network step; a plain [IOException] from it becomes [InstallFailure.NETWORK]. */
    private inline fun <T> network(block: () -> T): T = try {
        block()
    } catch (e: InstallException) {
        throw e
    } catch (e: IOException) {
        throw InstallException(InstallFailure.NETWORK, NETWORK_MESSAGE, e)
    }

    internal companion object {
        private const val TAG = "ModelInstaller"
        const val MODELS_DIR = "models"
        const val STAGING_SUFFIX = ".partial"
        const val PART_SUFFIX = ".part"
        const val RECORD_FILE = ".install.json"

        /** The damaged mark in a final dir (#217, [knownDamaged]); never one of an engine's names. */
        const val DAMAGED_MARK = ".damaged"

        /** An import's copy of the pick being checked, in staging (#211); never one of an engine's names. */
        const val IMPORT_SCRATCH = ".import.tmp"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_MIN_BYTES = 256L * 1024L
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        /**
         * Pauses before each automatic retry of a dropped download, about 40 s
         * in all: long enough for a network handover or a VPN to reconnect.
         */
        val NETWORK_RETRY_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L, 20_000L)

        /**
         * Pauses before each retry of a download that can't reach its server or stalled
         * ([DownloadTrouble], #233), the last one repeated for as long as the download runs.
         */
        val STUCK_RETRY_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L)

        /**
         * A stuck download gives up (Failed, with Retry) after this long without a byte (#233,
         * head's call): it keeps trying through any outage the user is likely to wait out, but a
         * foreground service whose notification Android 13+ hides (downloads never ask for the
         * permission, #232) can't retry unseen forever on Android 13 and 14, which have no
         * 6-hour limit on it.
         */
        const val NO_BYTES_GIVE_UP_MS = 60L * 60L * 1_000L

        /**
         * A host that has taken no TCP connection after this long says "can't reach the download
         * server" (#233), while it goes on trying the host's other addresses: a silent drop
         * otherwise took 4 addresses × 15 s × 5 attempts, ~5.7 minutes, to say anything (#216).
         */
        const val CONNECT_WARN_MS = 10_000L

        /**
         * A connected host that hasn't answered (TLS, then the response headers) after this long
         * says "can't reach" it (#233, the head's rule B). A filter that drops the TLS handshake by
         * its server name looks like this, and OkHttp then tries each of the CDN's addresses for
         * a read timeout each (4 × 20 s) before the attempt fails. A slow link answered in
         * 11-16 s on the emulator's EDGE and UMTS. On a host with one address the 20 s read
         * timeout fails the attempt first, already NO_ANSWER and naming the host, so this
         * matters mostly for hosts with several addresses, as GitHub's CDN has.
         */
        const val ANSWER_WARN_MS = 25_000L

        /** How often an update's swap (#119) or an uninstall (#142) asks again whether the engine is idle. */
        const val SWAP_WAIT_MS = 1_000L

        /** Headroom left beyond the download so the app can still write its settings. */
        const val FREE_SPACE_MARGIN_BYTES = 50L * 1024L * 1024L

        /** Picks an import opens; beyond them a huge folder's picks are refused unread. */
        const val MAX_IMPORT_PICKS = 256

        private val RECORD_ENTRY = Regex(""""([A-Za-z0-9._-]+)"\s*:\s*"([0-9a-fA-F]{64})"""")
    }
}

/**
 * Run [block] in [scope] and stop waiting for it the moment the caller is cancelled: a call into
 * another app's provider can block, deaf to cancellation, as a stalled connect does (#142, #211).
 * [block] is cancelled too and ends by itself; its exception, if it fails first, is the caller's.
 * [onAbandoned] runs once an abandoned [block] has ended, to undo what it did after all.
 */
internal suspend fun <T> abandonOnCancel(scope: CoroutineScope, onAbandoned: () -> Unit = {}, block: suspend () -> T): T {
    val call = scope.async { block() }
    return try {
        call.await()
    } catch (e: CancellationException) {
        call.cancel()
        call.invokeOnCompletion { onAbandoned() }
        throw e
    }
}

/** True when this or a cause is the filesystem reporting a full disk. */
private fun Throwable.isOutOfSpace(): Boolean = generateSequence(this) { it.cause }.any { t ->
    val message = t.message ?: return@any false
    "ENOSPC" in message || "No space left on device" in message
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * What [ModelInstaller]'s per-hop timers (#233) tell the install about an open: no TCP connection
 * yet (rule A), no answer yet from [noAnswer]'s host (rule B), a connection, a redirect's answer
 * from a host, or the file's own answer.
 */
internal interface OpenWatch {
    fun noConnection()
    fun noAnswer(host: String)

    /** A TCP connection is up: only A's unnamed "can't reach" goes. */
    fun connected()

    /** [host] answered with a redirect: A's warning and any naming [host] go. */
    fun answered(host: String)

    /** The file's response headers came: no "can't reach" is left. */
    fun opened()

    companion object {
        val NONE = object : OpenWatch {
            override fun noConnection() = Unit
            override fun noAnswer(host: String) = Unit
            override fun connected() = Unit
            override fun answered(host: String) = Unit
            override fun opened() = Unit
        }
    }
}
