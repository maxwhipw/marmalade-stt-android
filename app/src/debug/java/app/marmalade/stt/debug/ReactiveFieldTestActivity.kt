package app.marmalade.stt.debug

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/**
 * Debug-only stand-in for a reactive chat input (#130). Two ways an app can
 * restart the keyboard's input connection on the same field:
 *
 * - On a blank value (GitHub #22): a Compose `TextField` that resets as soon
 *   as its value turns blank and restarts its input connection, as a chat app
 *   may when it switches between its empty and filled input. An input method
 *   that empties its partial before committing the Final, outside one batch
 *   edit, then loses the Final and leaves "".
 * - Mid-utterance (`--ei restartAfterMs N`): one restart N ms after the first
 *   change, as an app that changes the field's inputType while you speak.
 *   A plain `EditText` (`--ez editText true`) commits the composing partial
 *   when its connection closes; the keyboard must not leave it behind. With
 *   `--es selectOnRestart 0-4` the field selects that range as it restarts
 *   (#238): the keyboard must neither replace the selection nor double the partial.
 * - A messenger's Send (`--ez send true`, with `editText`; #161, #223): a
 *   Send button under the field logs the box's text and clears it with
 *   `setText("")`, which restarts input, as Signal-style apps do.
 *
 * Every value the field publishes is logged under tag ReactiveField
 * (and each Send as `SEND box="…"`):
 * ```
 * adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.ReactiveFieldTestActivity --es text " "
 * adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.ReactiveFieldTestActivity --ez editText true --ei restartAfterMs 1200
 * adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.ReactiveFieldTestActivity --ez editText true --ei restartAfterMs 4000 --es selectOnRestart 0-4
 * adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.ReactiveFieldTestActivity --ez editText true --ez send true
 * adb logcat -s ReactiveField
 * ```
 * `--es text` is the field's starting text (default "").
 */
class ReactiveFieldTestActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var restartScheduled = false

    /** `--es selectOnRestart <start>-<end>`: an EditText selects that range as its input restarts (#238). */
    private var selectOnRestart: IntRange? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initial = intent.getStringExtra("text").orEmpty()
        val restartAfterMs = intent.getIntExtra("restartAfterMs", 0)
        selectOnRestart = intent.getStringExtra("selectOnRestart")?.split('-')?.let { (a, b) -> a.toInt()..b.toInt() }
        if (intent.getBooleanExtra("editText", false)) {
            val field = EditText(this).apply {
                setText(initial)
                setSelection(initial.length)
            }
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) {
                    Log.i(TAG, "value=\"$s\"")
                    scheduleRestart(field, restartAfterMs)
                }
            })
            // Below the status bar (edge to edge); a Send button under the field with `send`.
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(field)
            }
            if (intent.getBooleanExtra("send", false)) {
                root.addView(
                    Button(this).apply {
                        text = "Send"
                        setOnClickListener {
                            Log.i(TAG, "SEND box=\"${field.text}\"")
                            field.setText("")
                        }
                    },
                )
            }
            setContentView(root)
            field.requestFocus()
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            return
        }
        setContent {
            MaterialTheme {
                var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
                val view = LocalView.current
                val focus = remember { FocusRequester() }
                TextField(
                    value = value,
                    onValueChange = { next ->
                        Log.i(TAG, "value=\"${next.text}\"")
                        if (next.text.isBlank() && value.text.isNotBlank()) {
                            value = TextFieldValue("")
                            restartInput(view)
                        } else {
                            value = next
                            scheduleRestart(view, restartAfterMs)
                        }
                    },
                    modifier = Modifier.safeDrawingPadding().padding(16.dp).fillMaxWidth().focusRequester(focus),
                )
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }

    /** Once, [afterMs] after the first change (0: never). */
    private fun scheduleRestart(view: View, afterMs: Int) {
        if (afterMs <= 0 || restartScheduled) return
        restartScheduled = true
        handler.postDelayed({ restartInput(view) }, afterMs.toLong())
    }

    private fun restartInput(view: View) {
        val select = selectOnRestart
        if (view is EditText && select != null) view.setSelection(select.first, minOf(select.last, view.text.length))
        getSystemService(InputMethodManager::class.java).restartInput(view)
        Log.i(TAG, if (view is EditText) "restart sel=${view.selectionStart}-${view.selectionEnd}" else "restart")
    }

    private companion object {
        const val TAG = "ReactiveField"
    }
}
