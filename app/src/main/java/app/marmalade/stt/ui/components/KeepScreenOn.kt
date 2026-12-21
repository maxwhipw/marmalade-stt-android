package app.marmalade.stt.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * Keeps the screen awake while [on] (#248): a long dictation must not end
 * because the phone's screen timeout ran out mid-sentence. It sets
 * `View.keepScreenOn` on the composition's view, which holds the screen only
 * while that view's window is visible and needs no permission (no wake lock).
 * Off again as soon as [on] turns false or this leaves the composition, so
 * the screen then times out as usual.
 */
@Composable
fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
