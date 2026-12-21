package app.marmalade.stt.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.SectionHeader
import app.marmalade.stt.ui.components.SettingsRow
import app.marmalade.stt.ui.components.SettingsSwitchRow
import app.marmalade.stt.ui.components.TopBarTitle
import app.marmalade.stt.ui.screen.EndOfSpeechSection
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.ui.theme.depth

/**
 * Debug-only design prototype for the "remove background voices" switch
 * (#187's design lab). It draws the Settings screen's Speech section with
 * the app's own rows and theme, in one of the lab's layouts, so the lab can
 * show real captures. Nothing here is wired to the engine or saved; the
 * strings are the lab's drafts, not resources. Not in release builds.
 *
 * `adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.BackgroundVoicesPrototypeActivity`
 * with extras:
 * - `--es variant B1|B2|B3|B4` (default B3): two switches, one choice with
 *   levels, voices nested under noise, or a section where voices imply noise;
 * - `--ez dark true`;
 * - `--es lang en|de` (default en); German shows the noise switch off by
 *   default (#169's rule) and the voices row per `--es d D1|D2|D3`
 *   (hidden, greyed with a reason, or on with a warning; default D2);
 * - `--ez voices true|false` (default true), `--ez noise true|false`
 *   (default: on for English, off for German);
 * - `--ez dialog true` (B2: the choice dialog open);
 * - `--ez download true` (the voices row while its model downloads).
 */
class BackgroundVoicesPrototypeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val english = (intent.getStringExtra("lang") ?: "en") == "en"
        val start = Proto(
            variant = intent.getStringExtra("variant") ?: "B3",
            english = english,
            nonEnglish = intent.getStringExtra("d") ?: "D2",
            noise = intent.getBooleanExtra("noise", english),
            voices = intent.getBooleanExtra("voices", true),
            download = intent.getBooleanExtra("download", false),
        )
        val dark = intent.getBooleanExtra("dark", false)
        val dialog = intent.getBooleanExtra("dialog", false)
        setContent {
            MarmaladeSttTheme(darkTheme = dark) { PrototypeScreen(start, dialog) }
        }
    }
}

private data class Proto(
    val variant: String,
    val english: Boolean,
    val nonEnglish: String,
    val noise: Boolean,
    val voices: Boolean,
    val download: Boolean,
) {
    /** The voices option can be turned on: English, or D3 (allowed with a warning). */
    val voicesAllowed: Boolean get() = english || nonEnglish == "D3"
    val voicesShown: Boolean get() = english || nonEnglish != "D1"
}

private const val NOISE_TITLE = "Reduce background noise"
private const val NOISE_DESC = "Softens steady noise such as traffic, fans and kitchens."
private const val NOISE_OFF_BY_DEFAULT = "Off by default for German."
private const val VOICES_TITLE = "Remove background voices"
private const val VOICES_DESC =
    "Quiets other people and TV after a few seconds of your speech. Nothing is stored. English only."
private const val NESTED_TITLE = "Also remove other voices"
private const val NESTED_DESC =
    "Follows the voice that speaks first and quiets the others after a few seconds. Nothing is stored. English only."
private const val ENGLISH_ONLY = "English only. Other languages get worse in noise with it."
private const val WARNING = "Made for English. In other languages it can make noisy dictation worse."
private const val DOWNLOADING = "Downloading, 14 of 32 MB. Starts working when it's done."
private const val NOISE_LOCKED = "On while background voices are removed."
private const val SOUND_TITLE = "Background sound"
private val LEVELS = listOf(
    Triple("Off", "The microphone as it is.", false),
    Triple("Reduce noise", NOISE_DESC, false),
    Triple("Reduce noise and other voices", "Also quiets other people and TV after a few seconds of your speech. English only.", true),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrototypeScreen(start: Proto, dialogAtStart: Boolean) {
    var p by remember { mutableStateOf(start) }
    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { TopBarTitle(stringResource(R.string.settings_title)) }) },
    ) { innerPadding ->
        val line = MaterialTheme.depth.line
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_speech))
            SettingsRow(
                label = stringResource(R.string.settings_recognition_language),
                supporting = (if (p.english) "English" else "German") + "\n" +
                    stringResource(R.string.settings_recognition_language_desc),
                modifier = Modifier.clickable(role = Role.Button) { p = p.copy(english = !p.english) },
            )
            when (p.variant) {
                "B1" -> {
                    NoiseRow(p) { p = p.copy(noise = it) }
                    VoicesRow(p, VOICES_TITLE, VOICES_DESC, indent = false) { p = p.copy(voices = it) }
                }
                "B2" -> LevelRow(p, dialogAtStart) { noise, voices -> p = p.copy(noise = noise, voices = voices) }
                "B4" -> {
                    HorizontalDivider(modifier = Modifier.padding(top = 8.dp), color = line)
                    SectionHeader(SOUND_TITLE)
                    val locked = p.voices && p.voicesAllowed && p.voicesShown
                    SettingsSwitchRow(
                        label = NOISE_TITLE,
                        supporting = if (locked) NOISE_LOCKED else noiseDesc(p),
                        checked = p.noise || locked,
                        onCheckedChange = { p = p.copy(noise = it) },
                        enabled = !locked,
                    )
                    VoicesRow(p, VOICES_TITLE, VOICES_DESC, indent = false) { p = p.copy(voices = it) }
                }
                else -> {
                    NoiseRow(p) { p = p.copy(noise = it) }
                    VoicesRow(p, NESTED_TITLE, NESTED_DESC, indent = true, needsNoise = true) { p = p.copy(voices = it) }
                }
            }
            if (p.variant == "B4") HorizontalDivider(modifier = Modifier.padding(top = 8.dp), color = line)
            SettingsSwitchRow(
                label = stringResource(R.string.settings_speech_keep_loaded),
                supporting = stringResource(R.string.settings_speech_keep_loaded_desc),
                checked = false,
                onCheckedChange = {},
            )
            HorizontalDivider(modifier = Modifier.padding(top = 8.dp), color = line)
            EndOfSpeechSection(
                prefs = SpeechPrefs(),
                onKeyboardEndChange = {},
                onAppsEndChange = {},
                onMinSilenceChange = {},
                onPatienceChange = {},
                onEndWordsChange = {},
            )
        }
    }
}

private fun noiseDesc(p: Proto): String = if (p.english) NOISE_DESC else "$NOISE_DESC\n$NOISE_OFF_BY_DEFAULT"

@Composable
private fun NoiseRow(p: Proto, onChange: (Boolean) -> Unit) {
    SettingsSwitchRow(label = NOISE_TITLE, supporting = noiseDesc(p), checked = p.noise, onCheckedChange = onChange)
}

/**
 * The voices switch per the language rule (D1 hidden, D2 greyed with the
 * reason, D3 allowed with a warning) and, with [needsNoise], only while the
 * noise switch is on (B3).
 */
@Composable
private fun VoicesRow(
    p: Proto,
    title: String,
    desc: String,
    indent: Boolean,
    needsNoise: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    if (!p.voicesShown) return
    val enabled = p.voicesAllowed && (!needsNoise || p.noise)
    val supporting = when {
        !p.voicesAllowed -> ENGLISH_ONLY
        !p.english -> WARNING
        p.download && p.voices -> DOWNLOADING
        else -> desc
    }
    SettingsSwitchRow(
        label = title,
        supporting = supporting,
        checked = p.voices && enabled,
        onCheckedChange = onChange,
        enabled = enabled,
        indent = indent,
    )
    if (p.download && p.voices && enabled) {
        LinearProgressIndicator(
            progress = { 14f / 32f },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (indent) 32.dp else 16.dp, end = 16.dp, bottom = 8.dp),
        )
    }
}

/** B2: one row with the chosen level; a dialog of the three levels (the third only in English). */
@Composable
private fun LevelRow(p: Proto, dialogAtStart: Boolean, onSelect: (Boolean, Boolean) -> Unit) {
    var choosing by remember { mutableStateOf(dialogAtStart) }
    val selected = when {
        p.voices && p.voicesAllowed -> 2
        p.noise -> 1
        else -> 0
    }
    val value = LEVELS[selected].first + if (p.english) "" else "\n$NOISE_OFF_BY_DEFAULT"
    SettingsRow(
        label = SOUND_TITLE,
        supporting = value,
        modifier = Modifier.clickable(role = Role.Button) { choosing = true },
    )
    if (!choosing) return
    AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(SOUND_TITLE, modifier = Modifier.semantics { heading() }) },
        text = {
            Column(modifier = Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                LEVELS.forEachIndexed { i, (label, desc, voices) ->
                    if (voices && !p.voicesShown) return@forEachIndexed
                    val enabled = !voices || p.voicesAllowed
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = i == selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = {
                                    onSelect(i >= 1, i == 2)
                                    choosing = false
                                },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = i == selected, onClick = null, enabled = enabled)
                        Spacer(Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                            )
                            Text(
                                text = when {
                                    !voices -> desc
                                    !p.voicesAllowed -> ENGLISH_ONLY
                                    !p.english -> WARNING
                                    else -> desc
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            MarmaladeTextButton(onClick = { choosing = false }) { Text(stringResource(R.string.settings_dialog_cancel)) }
        },
    )
}
