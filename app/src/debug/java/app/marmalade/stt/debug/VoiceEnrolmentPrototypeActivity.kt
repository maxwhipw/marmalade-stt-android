package app.marmalade.stt.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import app.marmalade.stt.R
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.VoiceEnrolment
import app.marmalade.stt.speech.VoicePrintStore
import app.marmalade.stt.ui.components.JarMascot
import app.marmalade.stt.ui.components.JarMascotState
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.SectionHeader
import app.marmalade.stt.ui.components.SettingsSwitchRow
import app.marmalade.stt.ui.components.TopBarTitle
import app.marmalade.stt.ui.onboarding.accentButtonColors
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.ui.components.MarmaladeCard
import app.marmalade.ui.theme.depth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Debug-only prototype of voice enrolment's screens (#189): the setup step
 * ("Record your voice") and the "Your voice" row in Settings, under
 * "Also remove other voices" (#187's lab, card H's sketch and card C's
 * suggested revision). Unlike #187's prototype it is wired: Record runs
 * [SpeechEngineManager.recordVoice] (the mic, or ClipMic's clip when one is
 * armed) and Delete deletes the stored print. The strings are the lab's
 * placeholders, not resources: card C's wording is still Max's to decide.
 * Recording needs x7 and CAM++ on the phone (`DebugKnobs`
 * `voiceIsolation=<folder>,speakerCheck=<file>`, or the installed pack with
 * `cleanupPack=true`, #192). Not in release builds.
 *
 * `adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.VoiceEnrolmentPrototypeActivity`
 * with extras:
 * - `--es screen setup|settings` (default setup);
 * - `--ez dark true`;
 * - `--es show idle|recording|done|retry|nomodel|delete` to draw a state for
 *   captures without recording (`delete`: Settings' delete dialog open;
 *   Settings shows the stored print's real status otherwise);
 * - `--es action enrol|delete|status`: do it at once (the 6a check drives
 *   enrolment from a ClipMic clip this way), log the result as
 *   `VoiceEnrolment: debug <action>: <result>` and close the screen (once: not
 *   again when a rotation recreates it).
 */
@AndroidEntryPoint
class VoiceEnrolmentPrototypeActivity : ComponentActivity() {

    /** Records through its session arbiter ([SpeechEngineManager.recordVoice], #192 G3). */
    @Inject lateinit var speechEngines: SpeechEngineManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = intent.getStringExtra("screen") == "settings"
        val dark = intent.getBooleanExtra("dark", false)
        val show = intent.getStringExtra("show")
        val ui = mutableStateOf(
            when (show) {
                "recording" -> Ui.Recording(4.2f)
                "done" -> Ui.Done
                "retry" -> Ui.Message(RETRY)
                "nomodel" -> Ui.Message(NO_MODEL)
                else -> Ui.Idle
            },
        )
        val recorded = mutableStateOf(show == "done")
        // The store's status reads the file and the model ids, which can hash a debug knob's files (~62 MB on a cold
        // cache): never on the main thread.
        suspend fun status() = withContext(Dispatchers.IO) { VoiceEnrolment.status() }
        if (show == null || show == "delete") lifecycleScope.launch { recorded.value = status() != VoicePrintStore.Status.NONE }
        val action = intent.getStringExtra("action")
        fun record() {
            ui.value = Ui.Recording(0f)
            lifecycleScope.launch {
                val r = speechEngines.recordVoice { _, s -> ui.value = Ui.Recording(s) }
                Log.i(TAG, "debug enrol: $r")
                ui.value = when (r) {
                    VoiceEnrolment.Result.Stored -> Ui.Done
                    VoiceEnrolment.Result.NotEnoughSpeech -> Ui.Message(RETRY)
                    VoiceEnrolment.Result.NoModel -> Ui.Message(NO_MODEL)
                    VoiceEnrolment.Result.Busy -> Ui.Message(BUSY)
                    is VoiceEnrolment.Result.Failed -> Ui.Message("Couldn't save it (${r.reason}). Try again.")
                }
                recorded.value = status() != VoicePrintStore.Status.NONE
                if (action != null) finish()
            }
        }
        fun delete(then: () -> Unit = {}) {
            lifecycleScope.launch {
                val gone = withContext(Dispatchers.IO) { VoiceEnrolment.delete() }
                Log.i(TAG, "debug delete: ${status()}" + if (gone) "" else " (the delete failed)")
                recorded.value = !gone
                ui.value = Ui.Idle
                then()
            }
        }
        // Only on the first create: a rotation recreates the activity with the same intent, and mustn't record again.
        if (savedInstanceState == null) when (action) {
            "enrol" -> record()
            "delete" -> delete(::finish)
            "status" -> lifecycleScope.launch { Log.i(TAG, "debug status: ${status()}"); finish() }
        }
        setContent {
            MarmaladeSttTheme(darkTheme = dark) {
                if (settings) {
                    SettingsPrototype(ui.value, recorded.value, show == "delete", ::record) { delete() }
                } else {
                    SetupStepPrototype(ui.value, ::record)
                }
            }
        }
    }

    private companion object {
        const val TAG = "VoiceEnrolment"
    }
}

private sealed interface Ui {
    data object Idle : Ui

    data class Recording(val seconds: Float) : Ui

    data object Done : Ui

    data class Message(val text: String) : Ui
}

// The lab's placeholder strings (#187 card H's sketch, card C's suggested revision); not final, not resources.
private const val SETUP_TITLE = "Record your voice"
private const val SETUP_BODY =
    "So the app can keep your voice when other people talk nearby, read the passage below aloud. " +
        "Hold the phone as when you dictate, somewhere quiet and not echoey. It takes about 10 seconds."
private const val PASSAGE =
    "The orange cat sat by the window and watched the rain fall on the garden. When the clouds cleared, " +
        "it stretched, yawned and went off to look for its dinner."
private const val STORED_NOTE =
    "Your voice print is a stored sample of your voice. It stays on this phone, is never sent anywhere, " +
        "and you can delete it in Settings."
private const val RECORD = "Record"
private const val RECORD_AGAIN = "Record again"
private const val RECORDING = "Listening… keep reading"
private const val DONE = "Your voice is recorded."
private const val RETRY = "We didn't hear enough of your voice. Try again, a little closer to the phone."
private const val NO_MODEL = "The voice files aren't on this phone yet."
private const val BUSY = "The microphone is in use. Try again when dictation has finished."
private const val SKIP = "Skip"
private const val NEXT = "Next"
private const val BACK = "Back"
private const val NOISE_TITLE = "Reduce background noise"
private const val NOISE_DESC = "Softens steady noise such as traffic, fans and kitchens."
private const val VOICES_TITLE = "Also remove other voices"
private const val VOICES_DESC = "Keeps your voice and quiets other people and TV. English only."
private const val YOUR_VOICE = "Your voice"
private const val YOUR_VOICE_RECORDED = "Recorded"
private const val YOUR_VOICE_NONE = "Not recorded. It learns the voice that speaks first."
private const val RE_RECORD = "Re-record"
private const val DELETE = "Delete"
private const val DELETE_TITLE = "Delete your voice?"
private const val DELETE_BODY =
    "This deletes the voice print stored on this phone. Removing other voices then learns the voice that speaks first."
private const val CANCEL = "Cancel"

/** The setup step, drawn like the onboarding's step pages (mascot, title, body, the step's own content, the nav bar). */
@Composable
private fun SetupStepPrototype(ui: Ui, onRecord: () -> Unit) {
    Scaffold(
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarmaladeTextButton(onClick = {}) { Text(BACK) }
                Spacer(Modifier.weight(1f))
                MarmaladeTextButton(onClick = {}) { Text(if (ui == Ui.Done) NEXT else SKIP) }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            JarMascot(state = if (ui is Ui.Recording) JarMascotState.LISTENING else JarMascotState.IDLE, size = 96.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                text = SETUP_TITLE,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = SETUP_BODY,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = PASSAGE,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            RecordControls(ui, onRecord)
            Spacer(Modifier.height(16.dp))
            Text(
                text = STORED_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Record, then progress over the 10 s while recording, then the outcome in words (a polite live region). */
@Composable
private fun RecordControls(ui: Ui, onRecord: () -> Unit, compactStart: Boolean = false) {
    Column(
        horizontalAlignment = if (compactStart) Alignment.Start else Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        when (ui) {
            is Ui.Recording -> {
                Text(RECORDING, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { ui.seconds / VoiceEnrolment.READING_SECONDS },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> {
                val status = when (ui) {
                    Ui.Done -> DONE
                    is Ui.Message -> ui.text
                    else -> null
                }
                if (status != null) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = if (compactStart) TextAlign.Start else TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (!compactStart) {
                    Button(onClick = onRecord, colors = accentButtonColors()) {
                        Text(if (ui == Ui.Idle) RECORD else RECORD_AGAIN)
                    }
                }
            }
        }
    }
}

/** Settings' Speech section with the voices switch nested under noise (B3) and "Your voice" nested under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPrototype(ui: Ui, recorded: Boolean, deleteAtStart: Boolean, onRecord: () -> Unit, onDelete: () -> Unit) {
    var noise by remember { mutableStateOf(true) }
    var voices by remember { mutableStateOf(true) }
    var confirming by remember { mutableStateOf(deleteAtStart) }
    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { TopBarTitle(stringResource(R.string.settings_title)) }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_speech))
            SettingsSwitchRow(label = NOISE_TITLE, supporting = NOISE_DESC, checked = noise, onCheckedChange = { noise = it })
            SettingsSwitchRow(
                label = VOICES_TITLE,
                supporting = VOICES_DESC,
                checked = voices && noise,
                onCheckedChange = { voices = it },
                enabled = noise,
                indent = true,
            )
            if (voices && noise) {
                Column(modifier = Modifier.padding(start = 48.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                    Text(YOUR_VOICE, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = if (recorded) YOUR_VOICE_RECORDED else YOUR_VOICE_NONE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (ui is Ui.Recording || ui is Ui.Message) {
                        Spacer(Modifier.height(8.dp))
                        RecordControls(ui, onRecord, compactStart = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MarmaladeTextButton(onClick = onRecord, enabled = ui !is Ui.Recording) {
                            Text(if (recorded) RE_RECORD else RECORD)
                        }
                        if (recorded) {
                            MarmaladeTextButton(onClick = { confirming = true }, enabled = ui !is Ui.Recording) { Text(DELETE) }
                        }
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(top = 8.dp), color = MaterialTheme.depth.line)
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(DELETE_TITLE, modifier = Modifier.semantics { heading() }) },
            text = { Text(DELETE_BODY) },
            confirmButton = {
                MarmaladeTextButton(onClick = {
                    confirming = false
                    onDelete()
                }) { Text(DELETE) }
            },
            dismissButton = { MarmaladeTextButton(onClick = { confirming = false }) { Text(CANCEL) } },
        )
    }
}
