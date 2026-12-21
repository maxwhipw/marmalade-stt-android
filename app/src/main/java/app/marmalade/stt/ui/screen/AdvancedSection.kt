package app.marmalade.stt.ui.screen

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.speech.WarmHold
import app.marmalade.stt.speech.WarmHoldTime
import app.marmalade.stt.ui.components.SettingsRow
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.components.chevronAngle
import app.marmalade.ui.theme.MarmaladeMotion

/**
 * Settings → Advanced (#262): collapsed by default so people don't change
 * these by accident; the open state is remembered
 * ([SpeechPrefs.advancedExpanded]). Holds only "Keep the engine loaded after
 * use" for now.
 */
@Composable
internal fun AdvancedSection(
    prefs: SpeechPrefs,
    onExpandedChange: (Boolean) -> Unit,
    onWarmHoldChange: (WarmHoldTime) -> Unit,
) {
    val expanded = prefs.advancedExpanded
    AdvancedHeader(expanded = expanded, onToggle = { onExpandedChange(!expanded) })
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(MarmaladeMotion.BASE_MS, easing = MarmaladeMotion.Ease)) + MarmaladeMotion.fadeEnter,
        exit = shrinkVertically(tween(MarmaladeMotion.BASE_MS, easing = MarmaladeMotion.Ease)) + MarmaladeMotion.fadeExit,
        label = "advanced",
    ) {
        Column { WarmHoldRow(prefs, onWarmHoldChange) }
    }
}

/**
 * The section's header, a section label like the others with a chevron that
 * points down while it is closed; the whole line toggles it. TalkBack reads a
 * heading and a button with its state.
 */
@Composable
private fun AdvancedHeader(expanded: Boolean, onToggle: () -> Unit) {
    val stateLabel = stringResource(if (expanded) R.string.engines_other_expanded else R.string.engines_other_collapsed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics {
                heading()
                stateDescription = stateLabel
            }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.settings_advanced),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.accent.text,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        // One chevron that turns, as on the Engines tab's Other engines (#84).
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.accent.text,
            modifier = Modifier.rotate(chevronAngle(expanded)),
        )
    }
}

/** Keep the engine loaded after use: the choice (Automatic says what it means on this phone), then what it trades. */
@Composable
private fun WarmHoldRow(prefs: SpeechPrefs, onChange: (WarmHoldTime) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.settings_warm_hold)
    SettingsRow(
        label = title,
        supporting = warmHoldValue(prefs.warmHold, prefs.deviceTotalMemBytes) + "\n" +
            stringResource(R.string.settings_warm_hold_desc),
        modifier = Modifier.clickable(role = Role.Button) { choosing = true },
    )
    if (choosing) {
        LanguageDialog(
            title = title,
            options = WarmHoldTime.entries.map { it.name },
            selected = prefs.warmHold.name,
            label = { name ->
                val time = WarmHoldTime.valueOf(name)
                val text = stringResource(time.labelRes())
                if (time == WarmHoldTime.AUTOMATIC) stringResource(R.string.settings_choice_default, text) else text
            },
            onSelect = { name ->
                onChange(WarmHoldTime.valueOf(name))
                choosing = false
            },
            onDismiss = { choosing = false },
        )
    }
}

/** The row's value: the choice, Automatic with what it gives on this phone when its memory is known. */
@Composable
private fun warmHoldValue(time: WarmHoldTime, totalMemBytes: Long?): String {
    if (time != WarmHoldTime.AUTOMATIC || totalMemBytes == null) return stringResource(time.labelRes())
    val on = WarmHold.lingerMs(totalMemBytes) > 0
    return stringResource(if (on) R.string.settings_warm_hold_auto_on else R.string.settings_warm_hold_auto_off)
}

@StringRes
private fun WarmHoldTime.labelRes(): Int = when (this) {
    WarmHoldTime.AUTOMATIC -> R.string.settings_warm_hold_auto
    WarmHoldTime.OFF -> R.string.settings_warm_hold_off
    WarmHoldTime.SECONDS_30 -> R.string.settings_warm_hold_30s
    WarmHoldTime.MINUTE_1 -> R.string.settings_warm_hold_1min
    WarmHoldTime.MINUTES_5 -> R.string.settings_warm_hold_5min
}
