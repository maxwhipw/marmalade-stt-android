package app.marmalade.stt.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.R
import app.marmalade.stt.notices.Notice
import app.marmalade.stt.notices.NoticeFile
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.SettingsSwitchRow
import app.marmalade.stt.util.openUrl
import app.marmalade.ui.components.MarmaladeCard
import java.util.Locale

// -----------------------------------------------------------------------------
// The notices check's UI (#190), shown only while BuildConfig.NOTICES_UI is on
// (debug builds until Max has seen the captures; the callers check it).
//   Dictate tab → NoticesSlot ◄── NoticesViewModel.state
//     not yet asked → NoticesOptInCard: Yes / No thanks → vm.setEnabled
//     else a notice → NoticeCard: link → browser; × → vm.dismiss(id)
//     ON_START → vm.onVisible → NoticeChecker.checkIfDue (about once a day)
//   Settings → About → NoticesSettingRow: switch → vm.setEnabled
// -----------------------------------------------------------------------------

/** The opt-in card or the current notice, then a gap; nothing (no gap) when neither. */
@Composable
fun NoticesSlot(viewModel: NoticesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onVisible() }
    val s = state ?: return
    when {
        s.showOptIn -> NoticesOptInCard(onAnswer = viewModel::setEnabled)
        s.notice != null -> NoticeCard(s.notice, onDismiss = { viewModel.dismiss(s.notice.id) })
        else -> return
    }
    Spacer(Modifier.height(16.dp))
}

/** Settings → About: the notices switch. */
@Composable
fun NoticesSettingRow(viewModel: NoticesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val s = state ?: return
    SettingsSwitchRow(
        label = stringResource(R.string.notices_setting),
        supporting = stringResource(R.string.notices_setting_desc),
        checked = s.enabled,
        onCheckedChange = viewModel::setEnabled,
    )
}

@Composable
fun NoticesOptInCard(onAnswer: (Boolean) -> Unit) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.notices_opt_in_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.notices_opt_in_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.align(Alignment.End),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarmaladeTextButton(onClick = { onAnswer(false) }) {
                    Text(stringResource(R.string.notices_opt_in_no))
                }
                // Toast, not the accent: the mic below stays the screen's accent.
                Button(
                    onClick = { onAnswer(true) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Text(stringResource(R.string.notices_opt_in_yes))
                }
            }
        }
    }
}

/**
 * One notice, in the user's language (the file's fallback: exact tag,
 * language, English). Plain text only. An important one carries an icon and
 * says so to TalkBack. The link opens the browser on a tap, nothing sooner.
 */
@Composable
fun NoticeCard(notice: Notice, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // The phone's own language, which a notice may have a text in even where the UI has none (#308).
    val locale: Locale = Locale.getDefault()
    val openInBrowser = stringResource(R.string.a11y_open_in_browser)
    val importantLabel = stringResource(R.string.notices_important)
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (notice.important) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = importantLabel,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = NoticeFile.localized(notice.title, locale),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = TITLE_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = 8.dp)
                        .semantics { heading() },
                )
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = stringResource(R.string.notices_dismiss))
                }
            }
            Text(
                text = NoticeFile.localized(notice.body, locale),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = BODY_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 12.dp),
            )
            notice.link?.let { link ->
                Spacer(Modifier.height(4.dp))
                MarmaladeTextButton(
                    onClick = { openUrl(context, link.url) },
                    modifier = Modifier
                        .align(Alignment.End)
                        .semantics { onClick(label = openInBrowser) { openUrl(context, link.url) } },
                ) {
                    Text(NoticeFile.localized(link.label, locale), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Room for the file's caps (title 120, body 500 characters) at normal sizes;
 * past them, at large font sizes, the text ends in an ellipsis instead of
 * pushing the mic off the screen.
 */
private const val TITLE_MAX_LINES = 3
private const val BODY_MAX_LINES = 12
