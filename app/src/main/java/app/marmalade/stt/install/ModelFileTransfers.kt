package app.marmalade.stt.install

import android.util.Log
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Data flow (#211)
// -----------------------------------------------------------------------------
//   ModelFileButtons (Import files / Import a folder / Export files / Cancel)
//     → the system picker (OpenMultipleDocuments / OpenDocumentTree; the app
//       holds no storage permission) → EnginesViewModel / OnboardingViewModel
//     → importDocuments / importFolder / export / cancel, in the app scope,
//       the picker's grant held (persisted) for the transfer (GrantHolds):
//         import: ModelDownloads.cancel(id) (a running download holds the lock)
//                 → ImportPick per document (name and size from the provider,
//                   labels only) → ModelInstaller.importFiles; a download it
//                   cancelled resumes when the import took no file
//         export: a new folder "Marmalade STT - <engine>" in the picked one
//                 → ModelInstaller.exportFiles → on failure our new folder goes
//     busy ◄── the engine's running transfer; outcomes ◄── each engine's last
//     result, shown by TransferOutcomeDialog wherever the user is, then outcomeShown(id)
// -----------------------------------------------------------------------------

/** A transfer running for an engine. */
enum class Transfer { IMPORT, EXPORT }

/** Why an import failed as a whole. */
enum class ImportFailure {
    /** Not enough storage for the rest of the engine, or for a pick's copy. */
    NO_SPACE,

    /** The provider wouldn't list the picked folder. */
    FOLDER_UNREADABLE,

    /** A write in app storage failed. */
    ERROR,
}

/** How an import or export ended, for the screen to show once. */
sealed interface TransferOutcome {
    val engineId: String

    data class Imported(override val engineId: String, val report: ImportReport) : TransferOutcome

    data class ImportFailed(override val engineId: String, val failure: ImportFailure) : TransferOutcome

    /** Written into the new folder [folder] (its name as the provider made it). */
    data class Exported(override val engineId: String, val folder: String) : TransferOutcome

    data class ExportFailed(override val engineId: String, val failure: ExportFailure) : TransferOutcome
}

/**
 * Model import and export through the Storage Access Framework (#211): turns what the user
 * picked into [ImportPick]s and an [ExportTarget] for [ModelInstaller], in an app-wide scope so
 * leaving the screen doesn't stop it. Offered only where `BuildConfig.MODEL_IMPORT_EXPORT`.
 *
 * No foreground service: an import or export is local copying and hashing, seconds for the
 * biggest engine, started from the app's own screen. If Android kills the process meanwhile,
 * the matched files stay in staging (a paused download) and the scratch copy is deleted at the
 * next probe; nothing is left hidden. The picker's grant is held for each transfer ([GrantHolds]).
 *
 * Every call into the other app's provider (listing, creating, opening, writing, deleting) runs
 * so that a cancel doesn't wait for it: a cloud provider can stall in any of them.
 *
 * Logs name the engine and the outcome's kind, never a document, a URI or a file name: those
 * say where the user keeps things.
 */
@Singleton
class ModelFileTransfers @Inject constructor(
    private val store: DocumentStore,
    private val installer: ModelInstaller,
    private val downloads: ModelDownloads,
    private val holds: GrantHolds,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()

    /** Where a transfer's job runs. A seam so a test can hold a job in the dispatcher's queue. */
    internal var dispatcher: CoroutineDispatcher = Dispatchers.IO

    private val _busy = MutableStateFlow<Map<String, Transfer>>(emptyMap())

    /** The transfer running per engine id, until its job has finished (a cancelled one too). */
    val busy: StateFlow<Map<String, Transfer>> = _busy.asStateFlow()

    private val _outcomes = MutableStateFlow<Map<String, TransferOutcome>>(emptyMap())

    /** Each engine's last finished transfer, until [outcomeShown]. */
    val outcomes: StateFlow<Map<String, TransferOutcome>> = _outcomes.asStateFlow()

    fun outcomeShown(engineId: String) = _outcomes.update { it - engineId }

    /** Import the documents the user picked ("Import files"). */
    fun importDocuments(engineId: String, docs: List<String>) = import(engineId, docs) {
        docs.map { doc -> store.describe(doc).let { ImportPick(it.name, it.size) { store.openInput(doc) } } }
    }

    /**
     * Import the files directly in the folder the user picked ("Import a folder"). Subfolders
     * are skipped, and so is an export's own [SHA256SUMS], which listing as refused would only confuse.
     */
    fun importFolder(engineId: String, tree: String) = import(engineId, listOf(tree)) {
        store.children(store.treeRoot(tree))
            .filter { !it.isDir && it.name != SHA256SUMS }
            .map { child -> ImportPick(child.name, child.size) { store.openInput(child.ref) } }
    }

    /** Stop [engineId]'s running transfer. An import keeps the files it already placed. */
    fun cancel(engineId: String) = synchronized(jobs) { jobs[engineId]?.cancel() }

    private fun import(engineId: String, grants: List<String>, picks: () -> List<ImportPick>) =
        launchTransfer(engineId, Transfer.IMPORT, grants, write = false) {
            val downloading = engineId in downloads.running.value
            downloads.cancel(engineId)
            var tookAFile = false
            try {
                val listed = try {
                    abandonOnCancel(scope) { picks() }
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't list the picks for $engineId: ${e.javaClass.simpleName}")
                    return@launchTransfer TransferOutcome.ImportFailed(engineId, ImportFailure.FOLDER_UNREADABLE)
                }
                installer.importFiles(engineId, listed).fold(
                    onSuccess = { report ->
                        tookAFile = report.imported.isNotEmpty() || report.installed
                        TransferOutcome.Imported(engineId, report)
                    },
                    onFailure = { e ->
                        val noSpace = (e as? InstallException)?.failure == InstallFailure.NO_SPACE
                        TransferOutcome.ImportFailed(engineId, if (noSpace) ImportFailure.NO_SPACE else ImportFailure.ERROR)
                    },
                )
            } finally {
                // The import took the download's place; if it brought nothing, give it back.
                if (downloading && !tookAFile) downloads.start(engineId)
            }
        }

    /** Export [engineId]'s files into a new folder inside [tree] ("Export files"). */
    fun export(engineId: String, tree: String) = launchTransfer(engineId, Transfer.EXPORT, listOf(tree), write = true) {
        val name = "$EXPORT_FOLDER_PREFIX${SttEngineCatalog.byId(engineId)?.displayName ?: engineId}"
        val made = AtomicReference<ExportFolder?>()
        val folder = try {
            // Cancelled, the provider may still make the folder: it goes again once it is there (#302).
            abandonOnCancel(scope, onAbandoned = { made.get()?.let { scope.launch { undoExport(it, emptyList()) } } }) {
                newFolder(store.treeRoot(tree), name).also(made::set)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't make the export folder for $engineId: ${e.javaClass.simpleName}")
            null
        } ?: return@launchTransfer TransferOutcome.ExportFailed(engineId, ExportFailure.WRITE)
        val created = mutableListOf<DocumentStore.Entry>()
        var undone = false // under created's lock, as the list is
        val result = try {
            installer.exportFiles(engineId) { file ->
                val entry = store.createFile(folder.entry, file)
                // A cancel doesn't wait for the create: a file that comes after its undo is deleted here (#302).
                val late = synchronized(created) { created += entry; undone }
                if (late) {
                    undoExport(folder, listOf(entry))
                    throw CancellationException("The export was cancelled")
                }
                store.openOutput(entry)
            }
        } catch (e: CancellationException) {
            // Not waited for: the provider that stalled the export may stall the deletes too.
            val files = synchronized(created) { undone = true; created.toList() }
            scope.launch { undoExport(folder, files) }
            throw e
        }
        result.fold(
            onSuccess = { TransferOutcome.Exported(engineId, folder.entry.name) },
            onFailure = { e ->
                undoExport(folder, created)
                TransferOutcome.ExportFailed(engineId, (e as? ExportException)?.failure ?: ExportFailure.WRITE)
            },
        )
    }

    /** A folder an export writes into; [ours]: this export made it, so it may go once it is empty again. */
    private class ExportFolder(val entry: DocumentStore.Entry, val ours: Boolean)

    /**
     * A new folder named [name] (or as the provider renames it, "… (1)") in [parent]. It is ours
     * when it wasn't among [parent]'s children before and lists empty: a cloud provider's listing
     * may be partial or still loading, so a missing id alone proves nothing. A folder that isn't
     * ours is used only if it lists empty; one whose listing fails gets nothing (null).
     */
    private fun newFolder(parent: DocumentStore.Entry, name: String): ExportFolder? {
        val before = runCatching { store.children(parent).map { it.id }.toSet() }.getOrNull()
        val folder = store.createFolder(parent, name)
        if (runCatching { store.children(folder).isEmpty() }.getOrNull() != true) return null
        if (before != null && folder.id !in before) {
            return ExportFolder(folder.copy(name = displayedName(parent, folder) ?: name), ours = true)
        }
        return ExportFolder(folder, ours = false)
    }

    /** [folder]'s name as [parent] lists it: the provider may have renamed it ("… (1)"). */
    private fun displayedName(parent: DocumentStore.Entry, folder: DocumentStore.Entry): String? =
        runCatching { store.children(parent).firstOrNull { it.id == folder.id }?.name }.getOrNull()?.takeIf { it.isNotEmpty() }

    /**
     * Delete what a failed export wrote: the files it made, then its own folder if that lists
     * empty again. A folder with anything else in it is never deleted.
     */
    private fun undoExport(folder: ExportFolder, created: List<DocumentStore.Entry>) {
        try {
            created.forEach(store::delete)
            if (folder.ours && store.children(folder.entry).isEmpty()) store.delete(folder.entry)
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't delete part of a failed export: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Run [block] for [engineId] unless a transfer of it is still running (or still finishing a
     * cancel), holding the picker's grants on [grants] meanwhile; publish its outcome. A cancel
     * publishes none.
     */
    private fun launchTransfer(
        engineId: String,
        kind: Transfer,
        grants: List<String>,
        write: Boolean,
        block: suspend () -> TransferOutcome,
    ) {
        synchronized(jobs) {
            if (engineId in jobs) return
            _busy.update { it + (engineId to kind) }
            val job = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                val held = mutableListOf<AutoCloseable>()
                try {
                    val outcome = try {
                        grants.mapTo(held) { holds.hold(it, write) }
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // A provider's surprise must not take the app down from this scope.
                        Log.w(TAG, "The ${kind.name.lowercase()} of $engineId failed: ${e.javaClass.simpleName}")
                        when (kind) {
                            Transfer.IMPORT -> TransferOutcome.ImportFailed(engineId, ImportFailure.ERROR)
                            Transfer.EXPORT -> TransferOutcome.ExportFailed(engineId, ExportFailure.WRITE)
                        }
                    }
                    Log.i(TAG, "${kind.name.lowercase()} of $engineId: ${outcome.javaClass.simpleName}")
                    _outcomes.update { it + (engineId to outcome) }
                } finally {
                    held.forEach { runCatching { it.close() } }
                }
            }
            jobs[engineId] = job
            // On completion, not in the body: a job cancelled before its body ever ran (still
            // queued for a thread) completes without it. Only this job's own entry goes.
            job.invokeOnCompletion {
                synchronized(jobs) {
                    if (jobs[engineId] === job) {
                        jobs.remove(engineId)
                        _busy.update { it - engineId }
                    }
                }
            }
            job.start()
        }
    }

    private companion object {
        const val TAG = "ModelFileTransfers"
        const val EXPORT_FOLDER_PREFIX = "Marmalade STT - "
    }
}
