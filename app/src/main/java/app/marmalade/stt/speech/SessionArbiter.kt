package app.marmalade.stt.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * Who gets the engine when two sessions want it (#90, Max 2026-10-21: "your
 * own use wins"). Another app's RecognitionService session is
 * [preemptible][enter]: the user starting one of their own surfaces (the
 * voice keyboard, Dictate, the speak-now sheet) ends it, rather than being
 * turned away busy for as long as that app keeps listening (up to an hour
 * for a stream). Never the other way round: another app's request is
 * still turned away busy while the user's own session runs.
 *
 * The pre-empted session is cancelled, so its capture (mic or the caller's
 * stream) closes and the engine's claim is given back, and it ends with
 * [SttEvent.Error] ([SttErrorKind.BUSY], [PREEMPTED_MESSAGE]): what it had
 * heard is dropped. The engine and its loaded model stay as they are, so
 * the user's session doesn't reload a model the pre-empted one was using.
 *
 * Voice enrolment (#189) records through here too ([enterExclusive], ship
 * gate G3): it gets the mic only while no session runs, and every session that
 * starts while it records, the user's or another app's, is turned away busy.
 *
 * Transcribing a file (#137) is one of the user's own sessions that runs alone
 * ([enter] with `exclusive`): it is turned away while another of the user's
 * own starts or runs (a dictation, the keyboard, the speak-now sheet) or
 * enrolment records, pre-empts another app's like any of the user's own, and
 * until it ends every other session is turned away busy. One engine, one
 * model in memory, the mic and a file never at once.
 *
 * Framework-free and thread-safe; unit-tested with a real [SherpaSttEngine].
 */
class SessionArbiter {

    /**
     * One session's place, from [enter] to [leave]. [exclusive]: it turns every other session away
     * (enrolment, a file); [userSession]: it counts as one of the user's own.
     */
    class Slot internal constructor(
        internal val preemptible: Boolean,
        internal val exclusive: Boolean = false,
        internal val userSession: Boolean = !preemptible,
    ) {
        internal val preempt = CompletableDeferred<Unit>()

        /** The session let go of the engine, or never took one. */
        internal val ended = CompletableDeferred<Unit>()

        /** [makeRoom] asked this session (another app's) to give way. */
        val preempted: Boolean get() = preempt.isCompleted
    }

    private val lock = Any()

    /** Other apps' sessions from [enter] until they let go of the engine. */
    private val running = mutableSetOf<Slot>()

    /** The user's own sessions from [enter] to [leave]. */
    private var userSessions = 0

    /** Voice enrolment holds the mic ([enterExclusive]), or a file is transcribed ([enter] exclusive), until [leave]. */
    private var exclusive = false

    /**
     * A session starts; call [leave] with its slot when it ends. One of the
     * user's own is counted from here, and other apps' sessions, running or
     * still picking their engine, are asked to give way in the same step
     * (#140), even if the user's session then fails (no model installed);
     * [makeRoom] then waits for them. Another app's gets null while
     * one of the user's own is starting or running: turned away busy at
     * once, before it picks an engine (routed to another engine or language
     * hint, it would otherwise build a second engine beside the user's and
     * claim it: two mics, two models).
     *
     * [exclusive] (one of the user's own, never [preemptible]: a file, #137): null while another of the
     * user's own is starting or running, or one exclusive holds; otherwise it holds until [leave], and
     * every [enter] meanwhile gets null.
     */
    fun enter(preemptible: Boolean, exclusive: Boolean = false): Slot? = synchronized(lock) {
        require(!(preemptible && exclusive)) { "another app's session can't run alone" }
        if (this.exclusive) return null // voice enrolment is recording, or a file is being transcribed
        if (exclusive) {
            if (userSessions > 0) return null // the user's own session is starting or running
            this.exclusive = true
        }
        if (!preemptible) {
            userSessions++
            running.forEach { it.preempt.complete(Unit) }
        } else if (userSessions > 0) {
            return null
        }
        Slot(preemptible, exclusive).also { if (preemptible) running += it }
    }

    /**
     * Voice enrolment's hold on the mic (#192, G3): null while any session, the user's or another app's, is
     * starting or running, or another enrolment holds it; nothing is pre-empted. Until [leave], [enter] turns
     * every session away (null, which [SpeechEngineManager.listen] reports as busy).
     */
    fun enterExclusive(): Slot? = synchronized(lock) {
        if (exclusive || userSessions > 0 || running.isNotEmpty()) return null
        exclusive = true
        Slot(preemptible = false, exclusive = true, userSession = false)
    }

    fun leave(slot: Slot) {
        synchronized(lock) {
            if (slot.exclusive) exclusive = false
            if (slot.userSession) userSessions--
        }
        letGo(slot)
    }

    /** Whoever waits in [makeRoom] for [slot] may start now. */
    private fun letGo(slot: Slot) {
        synchronized(lock) { running -= slot }
        slot.ended.complete(Unit)
    }

    /**
     * Make room for a session: for one of the user's own ([preemptible]
     * false), wait until the other apps' sessions its [enter] ended have let
     * go of the engine. Does nothing for a preemptible one.
     */
    suspend fun makeRoom(preemptible: Boolean) {
        if (preemptible) return
        synchronized(lock) { running.toList() }.forEach { it.ended.await() }
    }

    /**
     * [events] (the engine's session) as [slot]'s arbitrated session. A
     * preemptible one ends early, with the BUSY error above, when [makeRoom]
     * asks, and never starts [events] if it asked already; [onPreempted]
     * runs then, before the error is sent.
     */
    fun session(
        slot: Slot,
        events: Flow<SttEvent>,
        onPreempted: () -> Unit = {},
    ): Flow<SttEvent> = channelFlow {
        try {
            val preempted = slot.preempted || run {
                val engine = launch { events.collect { send(it) } }
                val watcher = launch {
                    slot.preempt.await()
                    engine.cancel()
                }
                // Until the engine's session has finished unwinding: its capture closed, its claim given back.
                engine.join()
                watcher.cancel()
                engine.isCancelled && slot.preempted
            }
            letGo(slot)
            if (preempted) {
                onPreempted()
                send(SttEvent.Error(SttErrorKind.BUSY, PREEMPTED_MESSAGE))
            }
        } finally {
            letGo(slot)
        }
    }

    companion object {
        const val PREEMPTED_MESSAGE = "busy: the user started listening in Marmalade STT"
    }
}
