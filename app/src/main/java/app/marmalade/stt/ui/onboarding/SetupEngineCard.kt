package app.marmalade.stt.ui.onboarding

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.formatBytes
import app.marmalade.stt.ui.rememberUiLocale
import app.marmalade.stt.ui.screen.AccentPill
import app.marmalade.stt.ui.screen.ButtonLabel
import app.marmalade.stt.ui.screen.EngineAction
import app.marmalade.stt.ui.screen.EngineActionBar
import app.marmalade.stt.ui.screen.EngineMeters
import app.marmalade.stt.ui.screen.EngineStatus
import app.marmalade.stt.ui.screen.slowOnlyLabel
import app.marmalade.stt.ui.screen.engineActions
import app.marmalade.stt.ui.screen.languageNameInText
import app.marmalade.stt.ui.screen.rememberResumeFocus
import app.marmalade.stt.ui.screen.spokenAs
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.components.MarmaladeCard
import app.marmalade.ui.theme.depth

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   OnboardingScreen → ModelStep → SetupEngineCard per offered engine (#244)
//     engines        ◄── vm.choices (SetupChoices: recommended, lighter, others)
//     selected       ◄── vm.chosen (the recommended engine until another is tapped)
//     state          ◄── vm.installState(engine)
//     speedTier      ◄── vm.speechPrefs.speedTier(engine)
//     meters         ◄── EngineMeters (#227): speed, and accuracy in each ticked
//                        language (#244), with "Doesn't transcribe X" for the rest
//     why            ◄── recommendationText(rec) + autoDetectedLanguages(engine)
//                        (recommended); the lighter line (lighter)
//
//   Tap a card → onSelect → vm.choose(engine): its radio, and the Download
//   Picked, not downloaded → the accent "Download · 402 MB" → onAction(DOWNLOAD)
//     → vm.download(engine) (OnboardingScreen), no confirm
//   Downloading or installed (picked or not) → EngineStatus + the install
//                    lifecycle's buttons (engineActions(state, onDetail = false))
//     When their status text grows, the page scrolls to keep the buttons in view (#253)
//   Import files sits under the engines, on ModelStep (#211; Max, 2026-12-20)
// -----------------------------------------------------------------------------

/** Which of the model step's engines a card shows. */
enum class SetupCardKind {
    /** The recommended engine: the "Recommended for you" pill and the line of why. */
    RECOMMENDED,

    /** The lighter option ([app.marmalade.stt.install.SetupEngineChoices.lighter]): a "Smaller download" pill. */
    LIGHTER,

    /**
     * Whisper turbo where a ticked language has no recommendation of its own
     * (#264, [SetupChoices.slowOnly]): "The only engine for Hebrew", never
     * "Recommended".
     */
    SLOW_ONLY,

    /** Under "Other engines": a short row until picked. */
    OTHER,
}

/**
 * One engine on the setup guide's model step (#244), grown from the design
 * lab's C1 card (Max, 2026-09-28): a radio card the user picks by tapping.
 * The picked card carries the step's one accent button, Download; a card whose engine is
 * downloading or installed shows that and its buttons whether picked or not.
 * An unpicked "Other engines" card is a short row: name, size and the meters.
 *
 * @param why the line under the name ([recommendationWhy], [lighterWhy]), or null.
 * @param alsoWrites the phone's other languages this engine writes ([SetupLanguage.alsoWrites]).
 * @param slowOnlyFor for [SetupCardKind.SLOW_ONLY], the languages it is the only engine for ([SetupChoices.slowOnlyFor]).
 * @param languages the ticked languages, main first: accuracy is rated in each, and
 *   "Doesn't transcribe X" names those the engine doesn't write.
 * @param importBelow Import files is under the engines, for this card's engine: a failed download says so.
 */
@Composable
internal fun SetupEngineCard(
    engine: SttEngineDescriptor,
    kind: SetupCardKind,
    why: String?,
    alsoWrites: List<String>,
    languages: List<String>,
    selected: Boolean,
    installState: InstallState,
    speedTier: SpeedTier?,
    onSelect: () -> Unit,
    onAction: (EngineAction) -> Unit,
    modifier: Modifier = Modifier,
    slowOnlyFor: List<String> = emptyList(),
    importBelow: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val resumeFocus = rememberResumeFocus(installState)
    val short = kind == SetupCardKind.OTHER && !selected
    // The library's card (#84). Picked: its own fill, and a neutral edge of
    // 3:1 or more against the page (Max, 2026-12-20: keep the card's colour,
    // change only the border; never an accent edge, the library's rule).
    // The radio says it too, for TalkBack and in High contrast.
    val depth = MaterialTheme.depth
    MarmaladeCard(
        shape = MaterialTheme.shapes.large,
        selected = selected,
        border = if (selected) BorderStroke(1.dp, depth.faint) else null,
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = if (short) 8.dp else 16.dp, bottom = if (short) 8.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    when (kind) {
                        SetupCardKind.RECOMMENDED -> AccentPill(stringResource(R.string.engine_badge_recommended))
                        SetupCardKind.LIGHTER -> QuietPill(stringResource(R.string.setup_engine_lighter_pill))
                        SetupCardKind.SLOW_ONLY -> if (slowOnlyFor.isNotEmpty()) QuietPill(slowOnlyLabel(slowOnlyFor))
                        SetupCardKind.OTHER -> Unit
                    }
                    if (kind != SetupCardKind.OTHER && !(kind == SetupCardKind.SLOW_ONLY && slowOnlyFor.isEmpty())) Spacer(Modifier.height(10.dp))
                    Text(
                        text = engine.displayName,
                        style = if (short) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    )
                    // The picked card's Download says the size, and the smaller one's line does.
                    if (!selected && kind != SetupCardKind.LIGHTER && installState == InstallState.NotInstalled) {
                        Text(
                            text = stringResource(R.string.setup_engine_size, formatBytes(engine.sizeBytes)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                // The card is the radio: this only draws it.
                RadioButton(
                    selected = selected,
                    onClick = null,
                    colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.accent.text),
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp),
                )
            }
            Column(Modifier.padding(end = 8.dp)) {
                if (!short) {
                    if (why != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = why, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    if (alsoWrites.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = alsoWritesText(alsoWrites), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
                // Every card, the short ones too (Max, 2026-12-20 7:47 PM): how it does in each ticked
                // language, and plainly which it doesn't write.
                val missing = languages.filterNot { EngineLanguages.supports(engine, it) }
                if (missing.isNotEmpty()) {
                    Spacer(Modifier.height(if (short) 2.dp else 4.dp))
                    Text(
                        text = missingText(missing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(if (short) 8.dp else 14.dp))
                EngineMeters(engine = engine, speedTier = speedTier, languages = languages)
                val keepInView = rememberKeepInView(installState, startInView = selected)
                when {
                    selected && installState == InstallState.NotInstalled -> {
                        Spacer(Modifier.height(14.dp))
                        // Each button tells TalkBack and Voice Access whose it is, as on the Engines tab (#301).
                        val size = formatBytes(engine.sizeBytes)
                        val spoken = stringResource(R.string.a11y_engine_download_named, engine.displayName, size)
                        Button(
                            onClick = { onAction(EngineAction.DOWNLOAD) },
                            colors = accentButtonColors(),
                            modifier = Modifier.fillMaxWidth().then(keepInView).spokenAs(spoken),
                        ) {
                            ButtonLabel(stringResource(R.string.engine_action_download_size, size), spoken)
                        }
                    }
                    installState != InstallState.NotInstalled -> {
                        Spacer(Modifier.height(14.dp))
                        // Import files is just below (#215).
                        EngineStatus(state = installState, importHere = importBelow)
                        val actions = engineActions(installState, onDetail = false)
                        if (actions.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            EngineActionBar(
                                actions = actions,
                                onAction = onAction,
                                modifier = keepInView,
                                engineName = engine.displayName,
                                resumeFocus = resumeFocus,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * For the card's buttons: when [state]'s text grows and pushes them off the page (a blocked
 * download's message is up to ten lines), the page scrolls just enough to show them again (#253).
 * Not when they were already out of view: the user has scrolled away. [startInView]: what to assume
 * of a card just opened, so a guide opened on a blocked download shows its Cancel.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun rememberKeepInView(state: InstallState, startInView: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val layout = remember { ButtonsLayout(inView = startInView) }
    // What the text says, without the progress, which changes all the time.
    val shown: Any = if (state is InstallState.Downloading) state.trouble ?: InstallState.Downloading::class else state
    // Read while composing: where the buttons were before the new text is laid out.
    val wereInView = remember(shown) { layout.inView }
    val margin = with(LocalDensity.current) { 16.dp.toPx() }
    LaunchedEffect(shown) {
        if (!wereInView || state == InstallState.NotInstalled || state == InstallState.Installed) return@LaunchedEffect
        // The new text's layout.
        withFrameNanos {}
        withFrameNanos {}
        requester.bringIntoView(Rect(0f, 0f, layout.size.width.toFloat(), layout.size.height + margin))
    }
    return Modifier
        .bringIntoViewRequester(requester)
        .onGloballyPositioned {
            layout.size = it.size
            // Half is enough: a button can be tapped, and its 48 dp are taller than it looks.
            layout.inView = it.boundsInRoot().height >= it.size.height / 2f
        }
}

/** Where a card's buttons are ([rememberKeepInView]); not state, so scrolling recomposes nothing. */
private class ButtonsLayout(var inView: Boolean) {
    var size = IntSize.Zero
}

/** "Smaller download": the lighter card's pill, quiet beside the recommended one's toast. */
@Composable
private fun QuietPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** The reason ([recommendationText]), then "25 languages, detected automatically." where that applies. */
@Composable
internal fun recommendationWhy(recommendation: EngineRecommender.Recommendation): String {
    val why = recommendationText(recommendation, rememberUiLocale())
    val reason = stringResource(why.res, *why.args.toTypedArray())
    val languages = autoDetectedLanguages(recommendation.engine)
        ?.let { pluralStringResource(R.plurals.onboarding_recommend_languages, it, it) }
    return listOfNotNull(reason, languages).joinToString(" ")
}

/** [recommendationWhy] for setup's recommended card, for all the ticked languages ([setupRecommendationText]). */
@Composable
internal fun setupRecommendationWhy(choices: SetupChoices): String {
    val why = setupRecommendationText(choices, rememberUiLocale(), stringResource(R.string.list_separator))
    val reason = stringResource(why.res, *why.args.toTypedArray())
    val languages = autoDetectedLanguages(choices.recommended.engine)
        ?.let { pluralStringResource(R.plurals.onboarding_recommend_languages, it, it) }
    return listOfNotNull(reason, languages).joinToString(" ")
}

/** The lighter card's line: "135 MB instead of 402 MB, and it needs less memory." */
@Composable
internal fun lighterWhy(lighter: SttEngineDescriptor, recommended: SttEngineDescriptor): String =
    stringResource(R.string.setup_engine_lighter_why, formatBytes(lighter.sizeBytes), formatBytes(recommended.sizeBytes))

/** "Doesn't transcribe Hebrew, Greek", the names as written mid-sentence. */
@Composable
private fun missingText(codes: List<String>): String {
    val locale = rememberUiLocale()
    val names = codes.joinToString(stringResource(R.string.list_separator)) { languageNameInText(it, locale) }
    return stringResource(R.string.engine_card_language_missing, names)
}

/** "Also transcribes: English, French", the names as written mid-sentence. */
@Composable
private fun alsoWritesText(codes: List<String>): String {
    val locale = rememberUiLocale()
    val names = codes.joinToString(stringResource(R.string.list_separator)) { languageNameInText(it, locale) }
    return stringResource(R.string.setup_engine_also, names)
}

// --- Previews (light and dark) -------------------------------------------------

@Preview(name = "Setup cards light", widthDp = 380)
@Preview(name = "Setup cards dark", widthDp = 380, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SetupEngineCardPreview() {
    val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
    val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
    val recommendation = EngineRecommender.Recommendation(ultra, EngineRecommender.Reason.BEST_FIT, "en", languageCovered = true)
    MarmaladeSttTheme {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp)) {
                SetupEngineCard(
                    engine = ultra,
                    kind = SetupCardKind.RECOMMENDED,
                    why = recommendationWhy(recommendation),
                    alsoWrites = listOf("fr"),
                    languages = listOf("en"),
                    selected = true,
                    installState = InstallState.NotInstalled,
                    speedTier = SpeedTier.FASTEST,
                    onSelect = {},
                    onAction = {},
                )
                Spacer(Modifier.height(12.dp))
                SetupEngineCard(
                    engine = small,
                    kind = SetupCardKind.LIGHTER,
                    why = lighterWhy(small, ultra),
                    alsoWrites = emptyList(),
                    languages = listOf("en"),
                    selected = false,
                    installState = InstallState.NotInstalled,
                    speedTier = SpeedTier.FASTEST,
                    onSelect = {},
                    onAction = {},
                )
            }
        }
    }
}
