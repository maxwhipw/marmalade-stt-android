package app.marmalade.stt.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.BuildConfig
import app.marmalade.stt.R
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.components.MarmaladeOutlinedButton
import app.marmalade.stt.ui.components.TopBarTitle
import app.marmalade.stt.ui.components.rememberAnnouncer
import app.marmalade.ui.components.chevronAngle
import app.marmalade.ui.theme.MarmaladeMotion

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   Bottom-nav "Engines" tab → EnginesScreen(isCurrent, onOpenLicense, onChangeLanguages)
//     │
//     ├── on first show: vm.refresh() → installer.verify(id) per engine
//     │   (cheap disk probe; the installer publishes the result)
//     ├── vm init: SpeedCalibrator.ensureMeasured() (once per phone, #24)
//     │
//     ├── engines  ◄── engineGroups(prefs, installed ids): main (offered on
//     │                this phone, the recommended engine first) and other
//     ├── prefs    ◄── SpeechSettings.prefs: active engine, recommended engine,
//     │                speed budget, language picks, "Other engines" expanded
//     │                (null until read)
//     ├── states   ◄── combine(installer.state(id) for every catalog engine)
//     ├── updates  ◄── installer.update(id): an install of previous files
//     │                offered its new ones, or their download (#119)
//     │   (both read after ModelInstaller.warmUp on IO, #142; shownStates,
//     │    the two merged, drives the end-of-download announcements)
//     │
//     ├── languages ◄── UserLanguageStore ("Languages you speak", #103, #244;
//     │                read again on refresh) → LanguagesLine on top; Change →
//     │                onChangeLanguages → LanguagesScreen
//     ├── engines.main  → EngineCard (A1, EngineCard.kt) each
//     ├── "Other engines (N)" → vm.setOtherEnginesExpanded(!expanded) (remembered)
//     └── engines.other → EngineRow (A3, EngineRow.kt) each, while expanded
//
//   Card / row actions:
//     Use, row tap    → vm.select(id) → SpeechSettings.setSelectedEngine →
//                       SpeechEngineManager rebuilds the engine for the next session
//     Download        → vm.download(id), no confirm (the button says the size)
//     Update          → UpdateConfirmDialog (its size) → vm.download(id);
//                       the old files run until the swap (#119)
//     Resume / Retry /
//     Download again  → vm.download(id)  ─┐
//     Cancel          → vm.cancel(id)     ├─► ModelDownloads (app-wide
//                                         │    scope) → installer.install
//     Remove download → vm.removeDownload(id) → installer.discardDownload; a
//                       retired engine's asks first (RemoveConfirmDialog, #252)
//     Remove          → RemoveConfirmDialog → vm.remove(id) → uninstall,
//                       selection back to the default if it was this one
//     Show more / ›   → EngineInfoDialog (B1, centered modal): details,
//                       language, Check files (vm.checkFiles), Remove, License
//                       → onOpenLicense → AppRoot → license_text/{key}
//                       (the dialog hides while it's on top, #278);
//                       Import / Export / Copy download links (#211)
//                       → vm.fileActions → ModelFileTransfers, whose
//                       outcome shows in TransferOutcomeDialog
//
//   Failures and "Check files" results surface as a snackbar via vm.message,
//   hosted by the details dialog while it is open.
//   A download that stops (Downloading → Installed or Paused, or → Failed) is
//   spoken to TalkBack once from here (downloadOutcomes, #68), wherever its
//   card, row or dialog is; their own status lines carry no live region.
// -----------------------------------------------------------------------------

/**
 * Engines tab: a full card per engine offered on this phone, then "Other
 * engines" (over the phone's speed budget, installed leftovers, and with
 * Developer engines on the developer engines) as compact rows behind a
 * button. Picking an engine is its card's "Use" or a tap on its row; "Show
 * more" or a row's chevron opens everything else in a dialog, shown while
 * [isCurrent]: Engines is the top of the navigation back stack.
 */
@Composable
fun EnginesScreen(
    isCurrent: Boolean,
    onOpenLicense: (licenseKey: String) -> Unit,
    onChangeLanguages: () -> Unit,
    viewModel: EnginesViewModel = hiltViewModel(),
) {
    val engines by viewModel.engines.collectAsStateWithLifecycle()
    val languages by viewModel.languages.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val states by viewModel.states.collectAsStateWithLifecycle()
    val updates by viewModel.updates.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val transferOutcomes by viewModel.transferOutcomes.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingRemoveId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRemoveDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingUpdateId by rememberSaveable { mutableStateOf<String?>(null) }
    var infoEngineId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { viewModel.refresh() }

    // #68: the card, row or dialog shows the end of a download in nodes that
    // weren't there before (the Use button, the size line), which a live region
    // can't report; one announcement from here covers all three.
    val announce = rememberAnnouncer()
    val resources = LocalContext.current.resources
    val previousStates = remember { mutableMapOf<String, InstallState>() }
    val shownStates by viewModel.shownStates.collectAsStateWithLifecycle()
    LaunchedEffect(shownStates) {
        // An update's download counts as the engine's (#119): Downloading → Installed is "ready".
        val shown = shownStates ?: return@LaunchedEffect
        downloadOutcomes(previousStates, shown).forEach { (id, outcome) ->
            val name = SttEngineCatalog.byId(id)?.displayName ?: return@forEach
            announce(resources.getString(outcome.announcement, name))
        }
        previousStates.clear()
        previousStates.putAll(shown)
    }

    val messageText = message?.let { stringResource(it) }
    LaunchedEffect(messageText) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.messageShown()
        }
    }

    val onAction: (String, EngineAction) -> Unit = { id, action ->
        when (action) {
            // No confirm: the button says the size (Max, 2026-12-20). An update's doesn't, so it asks.
            EngineAction.DOWNLOAD,
            EngineAction.RESUME,
            EngineAction.RETRY,
            EngineAction.DOWNLOAD_AGAIN,
            -> viewModel.download(id)
            EngineAction.UPDATE -> pendingUpdateId = id
            EngineAction.CANCEL -> viewModel.cancel(id)
            EngineAction.REMOVE_DOWNLOAD -> {
                val engine = SttEngineCatalog.byId(id)
                if (engine != null && removeDownloadConfirms(engine, states[id] ?: InstallState.NotInstalled)) {
                    pendingRemoveDownloadId = id
                } else {
                    viewModel.removeDownload(id)
                }
            }
            EngineAction.CHECK_FILES -> viewModel.checkFiles(id)
            EngineAction.REMOVE -> pendingRemoveId = id
        }
    }
    val otherExpanded = prefs?.otherEnginesExpanded == true

    Scaffold(
        // Nested-Scaffold inset handoff — see DetailTopBar.
        contentWindowInsets = WindowInsets(0),
        topBar = {
            CenterAlignedTopAppBar(
                title = { TopBarTitle(stringResource(R.string.engines_title)) },
                windowInsets = WindowInsets(0),
            )
        },
        // While the details dialog is open it hosts the snackbar; this one would be under it.
        snackbarHost = { if (infoEngineId == null) SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .selectableGroup(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            languages?.let { codes ->
                item(key = LANGUAGES_KEY) {
                    LanguagesLine(languages = codes, onChange = onChangeLanguages, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
            items(items = engines.main, key = { it.id }) { engine ->
                EngineCard(
                    engine = engine,
                    state = states[engine.id] ?: InstallState.NotInstalled,
                    prefs = prefs,
                    onUse = { viewModel.select(engine.id) },
                    onShowMore = { infoEngineId = engine.id },
                    onAction = { onAction(engine.id, it) },
                    // Cards sit 12 dp apart, rows 8.
                    modifier = Modifier.itemMotion(this).padding(bottom = 4.dp),
                    update = updates[engine.id],
                )
            }
            if (engines.other.isNotEmpty()) {
                item(key = OTHER_ENGINES_KEY) {
                    OtherEnginesButton(
                        count = engines.other.size,
                        expanded = otherExpanded,
                        onToggle = { viewModel.setOtherEnginesExpanded(!otherExpanded) },
                        modifier = Modifier.itemMotion(this),
                    )
                }
                // Opening and closing animate through itemMotion (#84): the rows
                // fade, the items around them slide. Lazy items animate this
                // way; AnimatedVisibility would leave collapsed rows in the list.
                if (otherExpanded) {
                    items(items = engines.other, key = { it.id }) { engine ->
                        val state = states[engine.id] ?: InstallState.NotInstalled
                        EngineRow(
                            engine = engine,
                            state = state,
                            prefs = prefs,
                            onSelect = {
                                if (engineCardUi(engine, state, prefs, updates[engine.id]).selection == EngineSelection.SELECTABLE) {
                                    viewModel.select(engine.id)
                                }
                            },
                            onShowMore = { infoEngineId = engine.id },
                            onAction = { onAction(engine.id, it) },
                            modifier = Modifier.itemMotion(this),
                            update = updates[engine.id],
                        )
                    }
                }
            }
        }
    }

    // The dialog is its own window, over every screen. While a screen it opened
    // (License) is on top, it stays closed but remembered: shown there, it took
    // the predictive Back gesture's focus, so the gesture was cancelled and Back
    // from the license never got past it (#278). It's back once Engines is.
    infoEngineId?.takeIf { isCurrent }?.let(SttEngineCatalog::byId)?.let { engine ->
        EngineInfoDialog(
            engine = engine,
            state = states[engine.id] ?: InstallState.NotInstalled,
            prefs = prefs,
            checking = engine.id in checking,
            snackbarHostState = snackbarHostState,
            onAction = { onAction(engine.id, it) },
            onSetLanguage = { code -> viewModel.setLanguage(engine.id, code) },
            onOpenLicense = onOpenLicense,
            onDismiss = { infoEngineId = null },
            update = updates[engine.id],
            fileActions = if (BuildConfig.MODEL_IMPORT_EXPORT) viewModel.fileActions(engine.id, transfers[engine.id]) else null,
        )
    }

    pendingUpdateId?.let(SttEngineCatalog::byId)?.let { engine ->
        UpdateConfirmDialog(
            engine = engine,
            onConfirm = {
                viewModel.download(engine.id)
                pendingUpdateId = null
            },
            onDismiss = { pendingUpdateId = null },
        )
    }
    // One at a time; another engine's waits for this one's Close.
    transferOutcomes.values.firstOrNull()?.let { TransferOutcomeDialog(it, onDismiss = { viewModel.transferOutcomeShown(it.engineId) }) }
    pendingRemoveId?.let(SttEngineCatalog::byId)?.let { engine ->
        RemoveConfirmDialog(
            engine = engine,
            onConfirm = {
                viewModel.remove(engine.id)
                pendingRemoveId = null
            },
            onDismiss = { pendingRemoveId = null },
            sizeBytes = installedBytes(engine, states[engine.id] ?: InstallState.NotInstalled, updates[engine.id]),
        )
    }
    pendingRemoveDownloadId?.let(SttEngineCatalog::byId)?.let { engine ->
        RemoveConfirmDialog(
            engine = engine,
            onConfirm = {
                viewModel.removeDownload(engine.id)
                pendingRemoveDownloadId = null
            },
            onDismiss = { pendingRemoveDownloadId = null },
            sizeBytes = downloadedBytes(states[engine.id] ?: InstallState.NotInstalled),
            body = R.string.engine_remove_download_confirm_body_retired,
            confirmLabel = R.string.engine_action_remove_download,
        )
    }
}

/**
 * "Other engines (3)" with a chevron that points down while they are hidden
 * and turns up while they show; the state is remembered ([EnginesViewModel.setOtherEnginesExpanded]).
 * The setup guide's model step folds its other engines behind it too (#244).
 */
@Composable
internal fun OtherEnginesButton(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val stateLabel = stringResource(if (expanded) R.string.engines_other_expanded else R.string.engines_other_collapsed)
    MarmaladeOutlinedButton(
        onClick = onToggle,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .semantics { stateDescription = stateLabel },
    ) {
        Text(stringResource(R.string.engines_other, count))
        Spacer(Modifier.width(8.dp))
        // One chevron that turns (#84).
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier
                .size(18.dp)
                .rotate(chevronAngle(expanded)),
        )
    }
}

/** A list item fading in and out and sliding to its place on the app's motion spec (#84). */
private fun Modifier.itemMotion(scope: LazyItemScope): Modifier = with(scope) {
    this@itemMotion.animateItem(
        fadeInSpec = MarmaladeMotion.base(),
        placementSpec = MarmaladeMotion.slow(),
        fadeOutSpec = MarmaladeMotion.fast(),
    )
}

private const val OTHER_ENGINES_KEY = "other-engines"
private const val LANGUAGES_KEY = "languages"
