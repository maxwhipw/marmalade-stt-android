package app.marmalade.stt.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.R
import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.LanguageSource
import app.marmalade.stt.ui.components.DetailTopBar
import app.marmalade.stt.ui.onboarding.accentButtonColors
import app.marmalade.stt.ui.rememberUiLocale
import app.marmalade.stt.ui.theme.accent

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   Setup's model step / the Engines tab / Settings: "Languages you speak …
//     Change" → AppRoot → Routes.Languages → LanguagesScreen(onBack)
//
//   rows ◄── vm.rows (UserLanguageStore.choices: the phone's signals, read
//            again on resume, the added and excluded ones, then every other
//            language an engine counts for; in the order they first had)
//   search field → LanguagesViewModel.searchRows (this screen's state)
//   tick / untick → vm.set(choice, ticked); a tick from search clears it
//   Every change → UserLanguageStore (the user's choice; Auto follows it)
//     + SpeedCalibrator.recommendAgain; setup offers the ticked languages'
//     engines when back (OnboardingViewModel)
//   Done / back → onBack
// -----------------------------------------------------------------------------

/**
 * "Languages you speak" (#103, Max's layout C2, 2026-11-07, shared with
 * Marmalade TTS): a round search field pinned over one list, the user's
 * languages first with where they came from (the first ticked one is the
 * main language, unlabelled), then every other language an engine counts
 * for. Ticking adds a language, unticking takes it off, a system or
 * keyboard language too (Q3); a row stays where it is until the screen is
 * opened again. The system's language settings are never changed. The last
 * ticked language can't be unticked: an empty list would mean English anyway.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LanguagesScreen(
    onBack: () -> Unit,
    viewModel: LanguagesViewModel = hiltViewModel(),
) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val saveFailed by viewModel.saveFailed.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    SaveFailedSnackbar(saveFailed, snackbarHostState, viewModel::saveFailedShown)

    Scaffold(
        // Nested-Scaffold inset handoff — see DetailTopBar.
        contentWindowInsets = WindowInsets(0),
        topBar = { DetailTopBar(title = stringResource(R.string.languages_title), onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            // The keyboard covers it while the user types.
            if (!WindowInsets.isImeVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.languages_system_unchanged),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onBack, colors = accentButtonColors()) { Text(stringResource(R.string.languages_done)) }
                }
            }
        },
    ) { innerPadding ->
        val all = rows ?: return@Scaffold
        val locale = rememberUiLocale()
        val shown = remember(all, query, locale) { LanguagesViewModel.searchRows(all, query, locale) }
        // As the setup guide: AppRoot pads the system bars without consuming them.
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(WindowInsets.systemBars)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            SearchPill(query = query, onQueryChange = { query = it })
            Box(Modifier.weight(1f)) {
                LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp)) {
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.languages_no_match, query.trim()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp),
                            )
                        }
                    }
                    items(items = shown, key = { it.code }) { row ->
                        LanguageRow(
                            row = row,
                            enabled = LanguagesViewModel.canToggle(all, row),
                            onToggle = { on ->
                                viewModel.set(row, on)
                                if (query.isNotBlank()) {
                                    query = ""
                                    focus.clearFocus()
                                }
                            },
                        )
                    }
                }
                // A soft fade where the list scrolls under the field, no hard line.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.background, Color.Transparent))),
                )
            }
        }
    }
}

/** The round search field (Material 3's search bar shape). */
@Composable
private fun SearchPill(query: String, onQueryChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = CircleShape,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.languages_search_clear))
                }
            }
        },
        placeholder = { Text(stringResource(R.string.languages_search)) },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** A tick box, the language, its own name and where it came from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageRow(row: LanguageChoice, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val locale = rememberUiLocale()
    val name = languageName(row.code, locale)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = row.ticked, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle)
            .padding(start = 8.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = row.ticked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            LanguagesViewModel.ownName(row.code).takeIf { it != name }?.let { own ->
                // Tagged with its language, so TalkBack reads "Deutsch" with a German voice.
                val tagged = AnnotatedString(own, SpanStyle(localeList = LocaleList(row.code)))
                Text(tagged, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // The app's own language is a system language too (one tag, as in Marmalade TTS).
            val sources = SOURCE_ORDER.filter { it in row.sources }.map { if (it == LanguageSource.APP) LanguageSource.PHONE else it }.distinct()
            if (sources.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    sources.forEach { SourceTag(it) }
                }
            }
        }
    }
}

@Composable
private fun SourceTag(source: LanguageSource) {
    val added = source == LanguageSource.ADDED
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (added) MaterialTheme.accent.pill else colors.surfaceVariant,
        contentColor = if (added) MaterialTheme.accent.pillInk else colors.onSurfaceVariant,
    ) {
        Text(
            text = stringResource(source.labelRes()),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** The tags' order on a row: as the list is built. [LanguageSource.APP] shows as a system language. */
private val SOURCE_ORDER = listOf(LanguageSource.APP, LanguageSource.PHONE, LanguageSource.KEYBOARD, LanguageSource.ADDED)

private fun LanguageSource.labelRes(): Int = when (this) {
    LanguageSource.APP, LanguageSource.PHONE -> R.string.languages_source_system
    LanguageSource.KEYBOARD -> R.string.languages_source_keyboard
    LanguageSource.ADDED -> R.string.languages_source_added
}
