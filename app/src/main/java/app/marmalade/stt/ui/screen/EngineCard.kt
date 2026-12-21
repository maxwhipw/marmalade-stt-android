package app.marmalade.stt.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.formatBytes
import app.marmalade.stt.ui.progressPercent
import app.marmalade.stt.ui.rememberUiLocale
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.components.MarmaladeCard
import app.marmalade.ui.theme.depth
import java.util.Locale

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   EnginesScreen → EngineCard(engine, state, prefs) per EngineGroups.main
//     engineCardUi(engine, state, prefs) → selection + actions
//     prefs.speedTier(engine)            → the speed meter
//     engineFactsFor(...)                → pills (Recommended, slow only #264),
//                                          size-line tags (Streaming, Developer)
//     languageNote(engine, prefs, locale) → "Doesn't transcribe Japanese" /
//                                          "Can't detect the language…"
//     missingLanguages(...)              → "Doesn't transcribe Greek" for the
//                                          user's other languages
//     ratingLanguages(prefs, locale)     → the languages accuracy rates in
//                                          (the user's languages, #244, else
//                                          the Recognition language)
//     EngineMeters                       → speed + accuracy per language (#227)
//
//   Show more → onShowMore → EngineInfoDialog (B1)
//   Action row: Remove + Use (→ onUse → vm.select) / Remove + "✓ In use" /
//   the download bar + Cancel / Download · size / Resume, Retry, … (→ onAction)
//   update (#119, installer.update): + "Update" (or the engine's updateLabel), then
//   the update's own download bar, Resume, Retry, … with the radio row kept
// -----------------------------------------------------------------------------

/**
 * One engine as a full card, the design lab's A1 (Max, 2026-09-28), after
 * marmalade-tts-android's cards: name, pills, the full description, the
 * language note, the size line and "Show more", then the meters
 * ([EngineMeters], #227's D5a) at full width; the buttons in a full-width row at the bottom, secondary
 * at the start and primary at the end. The card itself isn't a button: "Use"
 * picks the engine. The card in use has one sign of it (#227, Max
 * 2026-12-20: "one in-use signal, not three"): the "✓ In use" pill where
 * "Use" would be. No outline or wash, and "Recommended for you" only where
 * the recommender puts it. Its frame: [EngineCardFrame].
 *
 * [prefs] is null until the settings have been read: no Use button, pills or
 * speed then, rather than a guess. [update] is the installer's update state
 * for an install of previous files (#119): the card offers it, then shows its
 * download.
 */
@Composable
fun EngineCard(
    engine: SttEngineDescriptor,
    state: InstallState,
    prefs: SpeechPrefs?,
    onUse: () -> Unit,
    onShowMore: () -> Unit,
    onAction: (EngineAction) -> Unit,
    modifier: Modifier = Modifier,
    update: InstallState? = null,
) {
    val ui = engineCardUi(engine, state, prefs, update)
    val shown = shownState(state, update)
    val tier = prefs?.speedTier(engine)
    val selected = ui.selection == EngineSelection.SELECTED
    val systemLocale = Locale.getDefault().toLanguageTag()
    val facts = engineFactsFor(engine, prefs, inUse = selected, tier = tier, systemLocale = systemLocale)
    val note = languageNote(engine, prefs, systemLocale)
    val missing = missingLanguages(engine, prefs, systemLocale)
    val languages = ratingLanguages(prefs, systemLocale)
    EngineCardFrame(
        // One TalkBack stop for the card's text; its links and buttons stay their own.
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            EngineCardText(engine = engine, state = state, update = update, facts = facts, note = note, missing = missing, onShowMore = onShowMore)
            Spacer(Modifier.height(12.dp))
            EngineMeters(engine = engine, speedTier = tier, languages = languages)
            EngineCardActions(engine = engine, state = shown, ui = ui, onUse = onUse, onAction = onAction)
        }
    }
}

/**
 * An engine card's frame, the same in use or not (#227: the "✓ In use"
 * pill is the one sign). Light mode: the outlined card from before the
 * library (Max, #87 round 3: "I want the before of the stt engine cards"),
 * the page's colour inside a hairline. Dark mode: the library's card (#84),
 * as TTS's Engines tab.
 */
@Composable
private fun EngineCardFrame(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (MaterialTheme.depth.isDark) {
        MarmaladeCard(modifier = modifier, content = content)
    } else {
        OutlinedCard(
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.outlinedCardColors(),
            border = CardDefaults.outlinedCardBorder(),
            modifier = modifier,
            content = content,
        )
    }
}

/** The card's text: name, pills, description, language notes, size line and "Show more". */
@Composable
private fun EngineCardText(
    engine: SttEngineDescriptor,
    state: InstallState,
    update: InstallState?,
    facts: List<EngineFact>,
    note: LanguageNote?,
    missing: List<String>,
    onShowMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        Text(
            text = engine.displayName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            // Merges up: the whole card is a heading stop, so TalkBack's
            // heading navigation jumps card to card (#68).
            modifier = Modifier.semantics { heading() },
        )
        val pills = facts.filter { it == EngineFact.Recommended || it is EngineFact.SlowOnly || it == EngineFact.MayBeSlow || it == EngineFact.MayNotFit }
        if (pills.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            EnginePills(pills)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(engine.description),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        languageNotesText(note, missing)?.let { text ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = sizeLine(engine, state, update, facts),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
        )
        ShowMoreLink(engineName = engine.displayName, onClick = onShowMore)
    }
}

/**
 * "Doesn't transcribe Japanese", and on the engine in use "… Whisper Large v3
 * Turbo does."; for an engine that can't detect the language, "Can't
 * detect the language. Choose one in Settings → Recognition language:
 * English, Spanish, German, French."
 */
@Composable
fun languageNoteText(note: LanguageNote): String {
    if (note.choices.isNotEmpty()) {
        val locale = rememberUiLocale()
        val names = note.choices.joinToString(stringResource(R.string.list_separator)) { languageNameInText(it, locale) }
        return stringResource(R.string.engine_card_language_choose, names)
    }
    val language = languageNameInText(note.language)
    return note.suggestion?.let { stringResource(R.string.engine_card_language_suggest, language, it.displayName) }
        ?: stringResource(R.string.engine_card_language_missing, language)
}

/**
 * [languageNoteText] for [note], then "Doesn't transcribe Greek, Catalan"
 * for the user's other languages the engine doesn't write ([missing],
 * [missingLanguages]); one line when the note is a plain "Doesn't
 * transcribe". Null when there is neither.
 */
@Composable
fun languageNotesText(note: LanguageNote?, missing: List<String>): String? {
    if (missing.isEmpty()) return note?.let { languageNoteText(it) }
    val plain = note == null || (note.choices.isEmpty() && note.suggestion == null)
    val codes = if (note != null && plain) listOf(note.language) + missing else missing
    val locale = rememberUiLocale()
    val names = codes.joinToString(stringResource(R.string.list_separator)) { languageNameInText(it, locale) }
    val line = stringResource(R.string.engine_card_language_missing, names)
    return if (note == null || plain) line else languageNoteText(note) + "\n" + line
}

/**
 * "682 MB on your phone" / "682 MB download", then the languages ("English",
 * "25 languages"), " · Streaming · 1120 ms steps" and " · Developer".
 * With an [update] offered or running, the installed previous files' size ([installedBytes]).
 */
@Composable
private fun sizeLine(engine: SttEngineDescriptor, state: InstallState, update: InstallState?, facts: List<EngineFact>): String {
    val onDisk = state is InstallState.Installed || state is InstallState.Corrupt
    val size = stringResource(
        if (onDisk) R.string.engine_card_size_on_disk else R.string.engine_card_size_download,
        formatBytes(installedBytes(engine, state, update)),
    )
    val tags = facts.filter { it is EngineFact.Streaming || it == EngineFact.Developer }.map { factLabel(it) }
    return (listOf(size, languagesText(EngineLanguages.of(engine))) + tags).joinToString(FACT_SEPARATOR)
}

/** An engine's languages for its size line: the one language's name, or "25 languages". */
@Composable
fun languagesText(codes: Set<String>): String = when (val label = languagesLabel(codes)) {
    is LanguagesLabel.One -> languageName(label.code)
    is LanguagesLabel.Many -> pluralStringResource(R.plurals.engine_languages_count, label.count, label.count)
}

/**
 * "Show more" in the link colour; TalkBack and Voice Access get "Show more,
 * <engine>", like the card's buttons: the visible words first, then whose
 * (the visible text is replaced, not read after it, see [ButtonLabel]). Its
 * tap target is 48 dp tall (and at least 48 wide) but it takes the room of
 * the 24 dp link: the extra hangs over the size line above and the gap below
 * ([overhang]), so nothing moves (#68).
 */
@Composable
private fun ShowMoreLink(engineName: String, onClick: () -> Unit) {
    val label = stringResource(R.string.engine_show_more)
    val spoken = stringResource(R.string.a11y_engine_action_named, label, engineName)
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.accent.ink,
        modifier = Modifier
            .padding(top = 2.dp)
            .overhang(ShowMoreOverhang)
            .clip(MaterialTheme.shapes.extraSmall)
            .clickable(role = Role.Button, onClick = onClick)
            // Clears the Text's own text; the click above it stays.
            .clearAndSetSemantics { contentDescription = spoken }
            .widthIn(min = 48.dp)
            .padding(vertical = 4.dp + ShowMoreOverhang),
    )
}

/**
 * Lays the content out [extra] shorter at the top and the bottom than it
 * measures, drawn [extra] higher: padding inside this grows a tap target
 * without taking room from its neighbours.
 */
private fun Modifier.overhang(extra: Dp): Modifier = layout { measurable, constraints ->
    val px = extra.roundToPx()
    val placeable = measurable.measure(constraints.offset(vertical = 2 * px))
    layout(placeable.width, (placeable.height - 2 * px).coerceAtLeast(0)) { placeable.place(0, -px) }
}

private val ShowMoreOverhang = 12.dp

/**
 * The card's bottom row. Downloading: the progress bar, "Downloading · 280
 * of 682 MB" and the percent, and a text "Cancel". Paused, failed or damaged:
 * what happened ([EngineStatus]) above the buttons. Otherwise the buttons of
 * [ui], with "Use" or "✓ In use" at the end for an installed engine.
 */
@Composable
private fun EngineCardActions(
    engine: SttEngineDescriptor,
    state: InstallState,
    ui: EngineCardUi,
    onUse: () -> Unit,
    onAction: (EngineAction) -> Unit,
) {
    val resumeFocus = rememberResumeFocus(state)
    if (state is InstallState.Downloading) {
        Spacer(Modifier.height(10.dp))
        EngineProgressBar(done = state.bytesDone, total = state.totalBytes)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = shortStatusText(state, engine.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // The bar already tells TalkBack the percent.
            Text(
                text = stringResource(R.string.engine_progress_percent, progressPercent(state.bytesDone, state.totalBytes)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            val cancel = stringResource(R.string.engine_action_cancel)
            EngineTextButton(
                label = cancel,
                onClick = {
                    resumeFocus.cancelled()
                    onAction(EngineAction.CANCEL)
                },
                spokenLabel = namedActionLabel(cancel, engine.displayName),
            )
        }
        return
    }
    if (state is InstallState.Paused || state is InstallState.Failed || state is InstallState.Corrupt) {
        Spacer(Modifier.height(12.dp))
        EngineStatus(state = state)
        Spacer(Modifier.height(8.dp))
    } else {
        Spacer(Modifier.height(12.dp))
    }
    EngineActionBar(
        actions = ui.actions,
        onAction = onAction,
        downloadSize = formatBytes(engine.sizeBytes),
        engineName = engine.displayName,
        resumeFocus = resumeFocus,
        updateLabel = engine.updateLabel?.let { stringResource(it) },
    ) {
        when (ui.selection) {
            EngineSelection.SELECTED -> InUsePill()
            EngineSelection.SELECTABLE -> {
                TonalEngineButton(
                    label = stringResource(R.string.engine_action_use),
                    onClick = onUse,
                    spokenLabel = stringResource(R.string.engine_action_use_named, engine.displayName),
                )
            }
            EngineSelection.NONE -> Unit
        }
    }
}
