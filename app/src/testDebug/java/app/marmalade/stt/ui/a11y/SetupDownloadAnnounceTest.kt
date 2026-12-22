package app.marmalade.stt.ui.a11y

import android.app.Application
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.install.EngineRecommender.Recommendation
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.onboarding.ModelStep
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the setup guide's model step says to TalkBack about its engines' downloads, whichever card is picked (#68, #301). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class SetupDownloadAnnounceTest {
    @get:Rule
    val rule = createComposeRule()

    private val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
    private val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
    private val downloading = InstallState.Downloading(1_000_000, ultra.sizeBytes, "encoder")

    private val accessibility = shadowOf(
        ApplicationProvider.getApplicationContext<Application>().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager,
    )
    private var picked by mutableStateOf(ultra.id)
    private val states = mutableStateMapOf<String, InstallState>()

    @Before
    fun talkBackOn() = accessibility.setEnabled(true)

    private fun show(ultraState: InstallState, smallState: InstallState) {
        states[ultra.id] = ultraState
        states[small.id] = smallState
        rule.setThemedContent {
            ModelStep(
                choices = SetupChoices(Recommendation(ultra, Reason.BEST_FIT, "en", true), lighter = small, others = emptyList()),
                chosen = picked,
                chosenState = states.getValue(picked),
                stateOf = { states.getValue(it) },
                languages = listOf("en"),
                allLanguages = listOf("en"),
                languagesHeld = false,
                loadFailed = false,
                onRetry = {},
                onChangeLanguages = {},
                card = { _, _, _ -> },
            )
        }
        spoken()
    }

    /** What was announced since the last call. */
    private fun spoken(): List<String> {
        rule.waitForIdle()
        val events = accessibility.sentAccessibilityEvents.filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        val texts = events.map { it.text.joinToString() }
        return texts.drop(heard).also { heard = texts.size }
    }

    private var heard = 0

    @Test
    fun `picking an installed engine while another downloads says nothing`() {
        show(ultraState = downloading, smallState = InstallState.Installed)
        picked = small.id
        assertEquals(emptyList<String>(), spoken())
    }

    @Test
    fun `a download that finishes while another card is picked is announced by its own name`() {
        show(ultraState = downloading, smallState = InstallState.NotInstalled)
        picked = small.id
        states[ultra.id] = InstallState.Installed
        assertEquals(listOf(string(R.string.a11y_download_ready, ultra.displayName)), spoken())
    }

    @Test
    fun `the picked engine's download is announced as it starts and pauses`() {
        show(ultraState = InstallState.NotInstalled, smallState = InstallState.NotInstalled)
        states[ultra.id] = downloading
        assertEquals(listOf(string(R.string.a11y_download_started, ultra.displayName)), spoken())
        states[ultra.id] = InstallState.Paused(1_000_000, ultra.sizeBytes)
        assertEquals(listOf(string(R.string.a11y_download_paused, ultra.displayName)), spoken())
    }
}
