package app.marmalade.stt.ime

import androidx.compose.runtime.Immutable
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.HeadsetKey
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.ui.screen.Dictation
import app.marmalade.stt.ui.screen.DictationNotice

// The voice keyboard panel's state machine, kept free of Android and
// coroutines so it can be unit-tested: VoiceInputService feeds it the
// SttEvents of one listening session plus the user's Cancel / mic / Done
// taps, holds on the mic (push to talk, #132) and the mic's accessibility
// long-press action (the lock, #43). Writing text into the editor is
// ImeTextWriter's job, not this one's.

/** Where the voice keyboard's listening session stands. */
enum class VoiceImePhase {
    /** No session: paused by the user, blocked, or stopped by an error. */
    IDLE,

    /** Session started, the model not in memory; until the mic opens (Listening, #78). */
    LOADING,

    /** The mic is live (the model may still be loading; the audio is kept); nobody is talking. */
    LISTENING,

    /** The VAD heard speech; partials are coming. */
    HEARING,

    /** Pause or Done was tapped; the engine is transcribing what it heard. */
    FINISHING,
    ;

    /** True while a session runs. */
    val isActive: Boolean get() = this != IDLE
}

/** Why the panel can't listen at all. Checked each time the keyboard is shown. */
enum class VoiceImeBlocker { NO_MIC_PERMISSION, NO_MODEL }

/**
 * Everything the voice keyboard panel shows.
 *
 * @property partial the engine's current guess at the utterance in progress,
 *   already through `TextPipeline.cleanPartial` (VoiceInputService does that,
 *   so the editor's composing text is the same).
 * @property level mic input level for the meter, 0 (silence) to 1 (full scale).
 * @property notice what went wrong (or "no speech") in the last session. Shown
 *   while idle; cleared when the next session starts.
 * @property exitWhenDone Done was tapped: switch back to the previous keyboard
 *   once the running session has delivered its Final.
 * @property autoStop the keyboard's end of speech is an auto mode (#43; Smart
 *   Turn, Pause, End word), not Tap to stop: the first Final that adds words
 *   (or an end word) ends listening ([VoiceIme.autoEnds]) and the 30 s idle
 *   pause runs. Set by [VoiceIme.configured] once the session has read the
 *   settings; kept while idle.
 * @property staysOnAutoEnd the end of speech is Smart Turn (#260, Max
 *   2026-12-20): its auto end stops listening as a mic tap does, and the
 *   panel stays, so a user Smart Turn cut off early taps the mic to go on.
 *   Pause and End word end as Done does, switching back. Set with [autoStop].
 * @property endKnown [autoStop] has been read from the settings at least
 *   once since the keyboard service started ([VoiceIme.configured]); kept
 *   from then on, across sessions and the panel's shows. Until then the
 *   talk line doesn't say how listening ends (#228).
 * @property locked the mic's accessibility long-press action ("Lock
 *   listening", #43) in an auto mode: Finals are still committed but none
 *   ends listening, and the idle pause is off, until a tap on the mic stops
 *   listening. A finger's press-and-hold is push to talk ([held]) instead.
 * @property held a finger holds the mic past the hold threshold (push to
 *   talk, #132): listening runs until it lets go, then stops as a mic tap
 *   does. Meanwhile no Final that only adds words ends listening and the idle
 *   pause is off, whatever the end of speech; an end word still ends the
 *   take early ([autoEnds]).
 * @property headset the Bluetooth key (#246): hidden unless a connected
 *   device offers a mic; on while the headset's mic is used (or will be,
 *   at the next session). From [app.marmalade.stt.speech.HeadsetMic].
 * @property micFellBack this session left the headset for the phone's mic
 *   (it went away, was refused or dropped the link): the talk line says
 *   "Switched to the phone mic" while it listens.
 */
@Immutable
data class VoiceImeState(
    val phase: VoiceImePhase = VoiceImePhase.IDLE,
    val partial: String = "",
    val level: Float = 0f,
    val blocker: VoiceImeBlocker? = null,
    val notice: DictationNotice? = null,
    val exitWhenDone: Boolean = false,
    val autoStop: Boolean = false,
    val staysOnAutoEnd: Boolean = false,
    val endKnown: Boolean = false,
    val locked: Boolean = false,
    val held: Boolean = false,
    val headset: HeadsetKey = HeadsetKey.HIDDEN,
    val micFellBack: Boolean = false,
) {
    /**
     * The lock (the accessibility long-press action) means something now:
     * while idle it starts listening locked ([VoiceIme.started]); in an auto
     * mode it locks the running session ([VoiceIme.locking]). In Tap to stop
     * it doesn't, and the action isn't offered.
     */
    val canLock: Boolean
        get() = when (phase) {
            VoiceImePhase.IDLE -> blocker == null
            VoiceImePhase.FINISHING -> false
            else -> autoStop && !locked && !held
        }
}

/** What a mic input makes the service do ([VoiceIme.tapCommand], [VoiceIme.downCommand]). */
enum class MicCommand { NOTHING, START, STOP }

/** Pure transitions of [VoiceImeState]. */
object VoiceIme {

    /** The keyboard was shown and checked what it needs. A non-null [blocker] means don't start. */
    fun blocked(state: VoiceImeState, blocker: VoiceImeBlocker?): VoiceImeState = state.copy(blocker = blocker)

    /**
     * A session is starting. [modelLoaded]: the model is already in memory, so
     * skip "Loading model…". [locked]: started by the mic's long-press
     * accessibility action; [configured] drops the lock again in Tap to stop.
     */
    fun started(state: VoiceImeState, modelLoaded: Boolean, locked: Boolean = false): VoiceImeState = state.copy(
        phase = if (modelLoaded) VoiceImePhase.LISTENING else VoiceImePhase.LOADING,
        partial = "",
        level = 0f,
        notice = null,
        exitWhenDone = false,
        locked = locked,
        held = false,
    )

    /** The session read the keyboard's end of speech ([end]). A lock means nothing in Tap to stop. */
    fun configured(state: VoiceImeState, end: EndOfDictation): VoiceImeState {
        val autoStop = end != EndOfDictation.TAP_STOP
        return state.copy(
            autoStop = autoStop,
            staysOnAutoEnd = end == EndOfDictation.SMART_TURN,
            endKnown = true,
            locked = state.locked && autoStop,
        )
    }

    /** The mic's long-press action during a session (#43): lock it, when [VoiceImeState.canLock]. */
    fun locking(state: VoiceImeState): VoiceImeState =
        if (state.phase.isActive && state.canLock) state.copy(locked = true) else state

    /**
     * A finger has held the mic past the hold threshold (#132): listening runs
     * until it lets go ([VoiceInputService] then stops, as a mic tap). No-op
     * when no session runs or it is already finishing.
     */
    fun holding(state: VoiceImeState): VoiceImeState =
        if (state.phase.isActive && state.phase != VoiceImePhase.FINISHING) state.copy(held = true) else state

    /**
     * The finger let go of the mic (or the gesture was cancelled) after the
     * hold threshold. Returns the state and whether to stop now, as a mic tap
     * does: only while still held, so a take that already ended (an end word,
     * an error) isn't stopped twice.
     */
    fun released(state: VoiceImeState): Pair<VoiceImeState, Boolean> = state.copy(held = false) to state.held

    /** The mic tap (a finger's, a hardware key's, TalkBack's): running → stop, idle → start. */
    fun tapCommand(state: VoiceImeState): MicCommand = when {
        state.phase == VoiceImePhase.FINISHING -> MicCommand.NOTHING
        state.phase.isActive -> MicCommand.STOP
        state.blocker == null -> MicCommand.START
        else -> MicCommand.NOTHING
    }

    /**
     * A finger touched the mic (#132): idle, listening starts at once, so a
     * hold's first words are heard; its lift is then not a tap. Running, wait
     * for the lift or the hold.
     */
    fun downCommand(state: VoiceImeState): MicCommand =
        if (!state.phase.isActive && state.blocker == null) MicCommand.START else MicCommand.NOTHING

    /**
     * Pause ([exitAfter] false; the mic tap or a hold's release, which also drop a lock) or
     * Done ([exitAfter] true) during a session: the engine flushes what it
     * heard, then the session ends. No-op when idle; the service handles
     * Done-while-idle by switching back at once.
     */
    fun stopping(state: VoiceImeState, exitAfter: Boolean): VoiceImeState =
        if (!state.phase.isActive) {
            state
        } else {
            state.copy(
                phase = VoiceImePhase.FINISHING,
                exitWhenDone = state.exitWhenDone || exitAfter,
                locked = false,
                held = false,
            )
        }

    /**
     * The session's flow ended, however it ended. Returns the idle state and
     * whether to switch back to the previous keyboard (Done was tapped and no
     * error came in between).
     */
    fun ended(state: VoiceImeState): Pair<VoiceImeState, Boolean> =
        state.copy(phase = VoiceImePhase.IDLE, partial = "", level = 0f, exitWhenDone = false, locked = false, held = false) to
            state.exitWhenDone

    /**
     * Whether the Final [event], already committed, ends listening by itself
     * (#43; [autoEnded] says how): in an auto mode, unlocked, while listening
     * (not the Final a tap flushes). [addedWords]: it added words to the editor
     * ([ImeTextWriter.commitFinal]); one the cleanup dropped (a
     * hallucination) or one of commands only ("scratch that", "new line",
     * #163) doesn't end listening, but an end word does, even an empty one:
     * the user said they are done. While the mic is held (#132) only an end
     * word does: the release is the end.
     */
    fun autoEnds(state: VoiceImeState, event: SttEvent, addedWords: Boolean): Boolean =
        event is SttEvent.Final &&
            (event.endWord || (addedWords && !state.held)) &&
            state.autoStop &&
            !state.locked &&
            state.phase.isActive &&
            state.phase != VoiceImePhase.FINISHING

    /**
     * A Final ended listening by itself ([autoEnds]): finishing, as Done
     * (switch back once the session ends) in Pause and End word, but as a mic
     * tap (the panel stays) in Smart Turn ([VoiceImeState.staysOnAutoEnd], #260).
     */
    fun autoEnded(state: VoiceImeState): VoiceImeState = stopping(state, exitAfter = !state.staysOnAutoEnd)

    /**
     * Whether the 30 s no-speech pause ([IdleTimeout]) applies now: only in an
     * auto mode, unlocked and not held. In Tap to stop the user asked for the
     * mic to stay on; held, until they let go.
     */
    fun idlePauses(state: VoiceImeState): Boolean = state.autoStop && !state.locked && !state.held

    /**
     * Whether the system Back (the gesture or the button) on the panel finishes as Done (#271):
     * during a session, so what was said lands before the keyboard switches back. Idle, the
     * system's own Back applies (the panel hides and hands the keyboard back).
     */
    fun backFinishes(state: VoiceImeState): Boolean = state.phase.isActive

    /** Cancel, or the keyboard was dismissed: the session is dropped without a Final. */
    fun cancelled(state: VoiceImeState): VoiceImeState =
        state.copy(phase = VoiceImePhase.IDLE, partial = "", level = 0f, exitWhenDone = false, locked = false, held = false)

    /** Apply one event of the running session. */
    fun reduce(state: VoiceImeState, event: SttEvent): VoiceImeState = when (event) {
        // The mic is open (#78; the model may still be loading, the audio is kept), or
        // the session runs: either one ends "Loading model…", whichever comes first.
        SttEvent.Listening, SttEvent.Ready ->
            if (state.phase == VoiceImePhase.LOADING) state.copy(phase = VoiceImePhase.LISTENING) else state

        is SttEvent.Level -> state.copy(level = Dictation.levelFraction(event.rmsDb))

        SttEvent.SpeechStarted ->
            if (state.phase == VoiceImePhase.FINISHING) state else state.copy(phase = VoiceImePhase.HEARING)

        is SttEvent.Partial -> state.copy(partial = event.text)

        // Its Final follows once decoded, and moves the phase on.
        SttEvent.SpeechEnded -> state

        // The text itself goes to the editor (ImeTextWriter); the panel only drops the partial.
        is SttEvent.Final -> state.copy(
            partial = "",
            phase = if (state.phase == VoiceImePhase.HEARING) VoiceImePhase.LISTENING else state.phase,
        )

        // After the backlog's cap (#154) the too-slow message says more than "no speech".
        SttEvent.NoSpeech -> state.copy(partial = "", notice = state.notice.takeIf { it == DictationNotice.TOO_SLOW } ?: DictationNotice.NO_SPEECH)

        // The panel has no room for these (#30); the Dictate screen shows them.
        is SttEvent.CatchingUp, SttEvent.TooSlow -> state

        // The mic stopped at the cap (#154): finishing, as after Pause (no Final ends listening
        // then), and the message waits for the panel to be idle.
        SttEvent.TooFarBehind -> stopping(state, exitAfter = false).copy(notice = DictationNotice.TOO_SLOW)

        // Stay on the panel so the user can read why; Cancel or Done still switch back.
        is SttEvent.Error -> state.copy(
            phase = VoiceImePhase.IDLE,
            partial = "",
            level = 0f,
            exitWhenDone = false,
            locked = false,
            held = false,
            notice = when (event.kind) {
                SttErrorKind.MIC -> DictationNotice.MIC_ERROR
                SttErrorKind.MODEL, SttErrorKind.MODEL_LOAD -> DictationNotice.MODEL_ERROR
                SttErrorKind.RECOGNITION -> DictationNotice.RECOGNITION_ERROR
                SttErrorKind.BUSY -> DictationNotice.BUSY
            },
        )
    }
}
