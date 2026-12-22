package app.marmalade.stt.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.marmalade.stt.system.MicPrompt
import app.marmalade.stt.system.hasMicPermission
import app.marmalade.stt.util.findActivity

/** The microphone permission as a screen shows it ([rememberMicPermission]). */
@Stable
class MicPermission internal constructor(
    /** Allowed, as of the last answer or resume. */
    val granted: Boolean,
    /** Asked for on this screen and refused: say why it is needed. */
    val denied: Boolean,
    /** Android won't show its prompt again ([MicPrompt]): offer the app's settings page instead of [ask]. */
    val blocked: Boolean,
    /** Shows Android's prompt. */
    val ask: () -> Unit,
)

/**
 * The microphone permission for a screen that asks for it: Dictate, the
 * benchmark and the setup guide. [onAnswer] gets each answer to
 * [MicPermission.ask]. Read again on resume: the user may have changed it in
 * Android's settings.
 */
@Composable
fun rememberMicPermission(onAnswer: (granted: Boolean) -> Unit): MicPermission {
    val context = LocalContext.current
    val answer by rememberUpdatedState(onAnswer)
    var granted by remember { mutableStateOf(context.hasMicPermission()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        denied = !allowed
        blocked = context.findActivity()?.let { MicPrompt.answered(it, allowed) } ?: false
        answer(allowed)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = context.hasMicPermission()
        if (granted) {
            denied = false
            MicPrompt.allowed(context)
        }
        if (granted || context.findActivity()?.let(MicPrompt::willAsk) == true) blocked = false
    }
    return MicPermission(granted, denied, blocked, ask = { launcher.launch(Manifest.permission.RECORD_AUDIO) })
}
