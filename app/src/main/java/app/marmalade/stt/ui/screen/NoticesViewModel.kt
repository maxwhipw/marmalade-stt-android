package app.marmalade.stt.ui.screen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.BuildConfig
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.notices.Notice
import app.marmalade.stt.notices.NoticeChecker
import app.marmalade.stt.notices.NoticeContext
import app.marmalade.stt.notices.NoticeFile
import app.marmalade.stt.notices.NoticePrefs
import app.marmalade.stt.notices.NoticeSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * @property enabled the Settings switch.
 * @property showOptIn the one-time card asking whether to get notices.
 * @property notice the notice to show, or null.
 */
data class NoticesUiState(val enabled: Boolean, val showOptIn: Boolean, val notice: Notice?)

/**
 * The notices card on the Dictate tab and the Settings switch (#190). The
 * check runs from here only, and only at two moments: the Dictate tab
 * starting ([onVisible]) and the user turning notices on ([setEnabled]).
 * Opening Settings checks nothing. [NoticeChecker] holds it to once a day.
 */
@HiltViewModel
class NoticesViewModel @Inject constructor(
    private val settings: NoticeSettings,
    private val checker: NoticeChecker,
    private val filesDir: ModelFilesDir,
) : ViewModel() {

    private val today = MutableStateFlow(todayUtc())

    val state: StateFlow<NoticesUiState?> = combine(settings.prefs, today) { prefs, day -> uiState(prefs, day) }
        // The file is parsed and the engine folders looked at here.
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // A stored file this version can't use (an older app's, or damaged) is dropped, not parsed again each time.
        // Judged inside one edit, so a good file stored meanwhile is never removed.
        save { settings.dropFileUnless { NoticeFile.parse(it) != null } }
    }

    /** The Dictate tab started: a new day may have begun, and a check may be due. The job is for tests. */
    fun onVisible(): Job {
        today.value = todayUtc()
        return checker.requestCheck()
    }

    /**
     * The opt-in card's Yes / No thanks, and the Settings switch. Off only
     * hides; on shows the stored file at once and checks if a check is due.
     */
    fun setEnabled(enabled: Boolean): Job = save {
        settings.setEnabled(enabled)
        if (enabled) checker.requestCheck().join()
    }

    fun dismiss(id: String): Job = save { settings.dismiss(id) }

    private fun save(block: suspend () -> Unit): Job = viewModelScope.launch(Dispatchers.IO) {
        try {
            block()
        } catch (e: IOException) {
            // Nothing to tell the user: the card stays, and a tap tries again.
        }
    }

    private fun uiState(prefs: NoticePrefs, day: LocalDate): NoticesUiState {
        val context = NoticeContext(
            today = day,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            flavor = BuildConfig.FLAVOR,
            isInstalled = ::isInstalled,
        )
        val notice = prefs.file.takeIf { prefs.enabled }
            ?.let(NoticeFile::parse)
            ?.let { NoticeFile.pick(it, context, prefs.dismissed) }
        return NoticesUiState(
            enabled = prefs.enabled,
            showOptIn = !prefs.answered && !NoticeSettings.DEFAULT_ENABLED,
            notice = notice,
        )
    }

    /** An engine's verified files sit in `models/<id>/` (ModelInstaller); partial downloads in `<id>.partial/`. */
    private fun isInstalled(engineId: String): Boolean =
        ENGINE_ID.matches(engineId) && File(filesDir.get(), "models/$engineId").isDirectory

    private companion object {
        val ENGINE_ID = Regex("""[A-Za-z0-9][A-Za-z0-9._-]*""")

        fun todayUtc(): LocalDate = LocalDate.now(ZoneOffset.UTC)
    }
}
