package app.marmalade.stt.ui.screen

import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.install.ExportFailure
import app.marmalade.stt.install.ImportFailure
import app.marmalade.stt.install.ImportRefusal
import app.marmalade.stt.install.ModelDownload
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.Transfer
import app.marmalade.stt.install.TransferOutcome
import app.marmalade.stt.install.downloadLinks
import app.marmalade.stt.ui.components.MarmaladeOutlinedButton
import app.marmalade.ui.components.WorkingDots

// -----------------------------------------------------------------------------
// Data flow (#211)
// -----------------------------------------------------------------------------
//   EngineInfoDialog (under Source) / RecommendedEngineCard (under Download)
//     → ModelFileButtons(engine, canImport, canExport, actions)
//         Import files    → OpenMultipleDocuments → actions.onImportFiles
//         Import a folder → OpenDocumentTree      → actions.onImportFolder
//         Export files    → OpenDocumentTree      → actions.onExport
//         Copy download links → the clipboard (downloadLinks: catalog URLs only)
//     actions ◄── the screen's ViewModel → ModelFileTransfers; null hides them
//       (BuildConfig.MODEL_IMPORT_EXPORT off: no flavor since #232)
//   EnginesScreen / OnboardingScreen → TransferOutcomeDialog(vm.transferOutcome)
// -----------------------------------------------------------------------------

/** What the model-file buttons do, and which transfer of the engine is running ([busy]). */
class ModelFileActions(
    val busy: Transfer?,
    val onImportFiles: (List<Uri>) -> Unit,
    val onImportFolder: (Uri) -> Unit,
    val onExport: (Uri) -> Unit,
    val onCancel: () -> Unit,
)

/**
 * Import files, Import a folder, Export files and Copy download links for [engine] (#211).
 * The import buttons show while [canImport], Export while [canExport]; all of them wait while
 * a transfer of the engine runs, which shows on its button, with a Cancel beside it (a stalled
 * provider would otherwise hold the engine).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelFileButtons(
    engine: ModelDownload,
    canImport: Boolean,
    canExport: Boolean,
    actions: ModelFileActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) actions.onImportFiles(uris)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(actions.onImportFolder)
    }
    val pickExportFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(actions.onExport)
    }
    val idle = actions.busy == null
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (canImport) {
            TransferButton(R.string.model_import_files, R.string.model_importing, actions.busy == Transfer.IMPORT, enabled = idle) {
                launchPicker { pickFiles.launch(arrayOf("*/*")) }
            }
            TransferButton(R.string.model_import_folder, enabled = idle) { launchPicker { pickFolder.launch(null) } }
        }
        if (canExport) {
            TransferButton(R.string.model_export, R.string.model_exporting, actions.busy == Transfer.EXPORT, enabled = idle) {
                launchPicker { pickExportFolder.launch(null) }
            }
        }
        if (!idle) TransferButton(R.string.engine_action_cancel, enabled = true, onClick = actions.onCancel)
        TransferButton(R.string.model_copy_links, enabled = true) { copyLinks(context, engine) }
    }
}

/**
 * Setup's one import button (#244, Max: "under the other engines I would just have an import
 * button"): Import files for the picked engine, "Importing…" while it runs, with a Cancel beside it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImportFilesButton(actions: ModelFileActions, modifier: Modifier = Modifier) {
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) actions.onImportFiles(uris)
    }
    val idle = actions.busy == null
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TransferButton(R.string.model_import_files, R.string.model_importing, actions.busy == Transfer.IMPORT, enabled = idle) {
            launchPicker { pickFiles.launch(arrayOf("*/*")) }
        }
        if (!idle) TransferButton(R.string.engine_action_cancel, enabled = true, onClick = actions.onCancel)
    }
}

/** A phone without a document picker (some stripped-down builds) has nothing to open. */
private inline fun launchPicker(launch: () -> Unit) {
    try {
        launch()
    } catch (e: ActivityNotFoundException) {
        Log.w("ModelFileButtons", "No document picker")
    }
}

/** An outlined button; while [running], [runningLabel] ("Importing…") with the working dots. */
@Composable
private fun TransferButton(
    @StringRes label: Int,
    @StringRes runningLabel: Int = label,
    running: Boolean = false,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    MarmaladeOutlinedButton(onClick = onClick, enabled = enabled) {
        if (running) {
            WorkingDots(dotSize = 4.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(runningLabel))
        } else {
            Text(stringResource(label))
        }
    }
}

/** Put [engine]'s download links on the clipboard; Android 13+ confirms that itself. */
private fun copyLinks(context: Context, engine: ModelDownload) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.model_copy_links), downloadLinks(engine)))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.model_links_copied, Toast.LENGTH_SHORT).show()
    }
}

/** How the last import or export ended ([TransferOutcome]), until [onDismiss]. */
@Composable
fun TransferOutcomeDialog(outcome: TransferOutcome, onDismiss: () -> Unit) {
    val name = SttEngineCatalog.byId(outcome.engineId)?.displayName ?: outcome.engineId
    val import = outcome is TransferOutcome.Imported || outcome is TransferOutcome.ImportFailed
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(if (import) R.string.model_import_title else R.string.model_export_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(outcomeText(outcome, name))
                val refused = (outcome as? TransferOutcome.Imported)?.report?.refused.orEmpty()
                if (refused.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.model_import_refused_heading), style = MaterialTheme.typography.titleSmall)
                    // A huge folder's list is cut short: the first few say what went wrong.
                    for (pick in refused.take(MAX_REFUSED_SHOWN)) {
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.model_import_refused_line, pick.label, stringResource(pick.reason.labelRes())))
                    }
                    val more = refused.size - MAX_REFUSED_SHOWN
                    if (more > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(pluralStringResource(R.plurals.model_import_refused_more, more, more))
                    }
                }
            }
        },
        confirmButton = { EngineTextButton(label = stringResource(R.string.engine_dialog_close), onClick = onDismiss) },
    )
}

@Composable
private fun outcomeText(outcome: TransferOutcome, name: String): String = when (outcome) {
    is TransferOutcome.Imported -> if (outcome.report.installed) {
        stringResource(R.string.model_import_installed, name)
    } else {
        pluralStringResource(R.plurals.model_import_missing, outcome.report.missing, outcome.report.missing, name)
    }
    is TransferOutcome.ImportFailed -> stringResource(
        when (outcome.failure) {
            ImportFailure.NO_SPACE -> R.string.engine_failure_no_space
            ImportFailure.FOLDER_UNREADABLE -> R.string.model_import_folder_unreadable
            ImportFailure.ERROR -> R.string.model_import_failed
        },
    )
    is TransferOutcome.Exported -> stringResource(R.string.model_export_done, outcome.folder)
    is TransferOutcome.ExportFailed -> stringResource(
        when (outcome.failure) {
            ExportFailure.BUSY -> R.string.model_export_busy
            ExportFailure.DAMAGED -> R.string.model_export_damaged
            ExportFailure.NOT_INSTALLED -> R.string.model_export_not_installed
            ExportFailure.WRITE -> R.string.model_export_failed
        },
    )
}

/** Refused files the outcome dialog lists by name; the rest are counted. */
internal const val MAX_REFUSED_SHOWN = 10

@StringRes
private fun ImportRefusal.labelRes(): Int = when (this) {
    ImportRefusal.NOT_THIS_ENGINE -> R.string.model_refused_not_this_engine
    ImportRefusal.DAMAGED -> R.string.model_refused_damaged
    ImportRefusal.DUPLICATE -> R.string.model_refused_duplicate
    ImportRefusal.UNREADABLE -> R.string.model_refused_unreadable
}
