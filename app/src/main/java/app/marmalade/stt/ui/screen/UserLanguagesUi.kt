package app.marmalade.stt.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.ui.MarmaladeIcons
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.rememberUiLocale
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.components.MarmaladeCard

/**
 * "LANGUAGES YOU SPEAK / English, Hebrew · Change" (#103's line, Max's option
 * (a), 2026-11-07; #244): on top of the Engines tab and in the setup guide,
 * where the engines below are for these languages. Plain text: the list is
 * changed only on the languages screen, which Change opens (Max, #244
 * walkthrough, 2026-12-20). [held] holds Change while an engine downloads
 * and tells TalkBack why. It always says "Change", also when no keyboard
 * reports a language (FUTO Keyboard).
 */
@Composable
fun LanguagesLine(
    languages: List<String>,
    onChange: () -> Unit,
    modifier: Modifier = Modifier,
    held: Boolean = false,
) {
    val heldReason = stringResource(R.string.setup_language_held)
    val heldSemantics = if (held) Modifier.semantics { stateDescription = heldReason } else Modifier
    val title = stringResource(R.string.languages_line_title)
    val locale = rememberUiLocale()
    val separator = stringResource(R.string.list_separator)
    MarmaladeCard(shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MarmaladeIcons.Translate,
                contentDescription = null,
                tint = MaterialTheme.accent.ink,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
            // Title and names are one TalkBack stop; Change is its own.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Text(
                    text = title.uppercase(locale),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = languages.joinToString(separator) { languageName(it, locale) },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            MarmaladeTextButton(
                onClick = onChange,
                enabled = !held,
                contentColor = MaterialTheme.accent.ink,
                modifier = heldSemantics,
            ) {
                Text(stringResource(R.string.languages_line_change), fontWeight = FontWeight.Bold)
            }
        }
    }
}
