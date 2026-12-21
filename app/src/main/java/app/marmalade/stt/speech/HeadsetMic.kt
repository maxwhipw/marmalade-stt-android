package app.marmalade.stt.speech

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "HeadsetMic"

/** A communication device as the route sees it ([AudioDeviceInfo]'s id and type; never its name). */
data class CommDevice(val id: Int, val type: Int)

/**
 * The slice of [AudioManager] [HeadsetMic] uses, so its choices are testable
 * over a fake ([PlatformHeadsetAudio] is the real one). Any call may throw:
 * [HeadsetMic] treats a throw as the platform saying no.
 */
interface HeadsetAudio {
    /** [AudioManager.getMode]: who has the audio mode (a phone call, another app's call), whoever set it. */
    val mode: Int

    /** [AudioManager.getAvailableCommunicationDevices]. */
    val devices: List<CommDevice>

    /** [AudioManager.setCommunicationDevice]; false when refused or no longer there. */
    fun setDevice(id: Int): Boolean

    /** [AudioManager.clearCommunicationDevice]: withdraws this app's request only. */
    fun clearDevice()

    /** [AudioManager.getCommunicationDevice]'s id: where the platform routes communication now. */
    val current: Int?

    /** Runs [block] after [ms] on [HeadsetMic]'s thread; closing it cancels. */
    fun later(ms: Long, block: () -> Unit): AutoCloseable

    /**
     * Calls [onChange] on [HeadsetMic]'s thread when a device comes or goes,
     * the mode changes, or the communication device changes.
     */
    fun watch(onChange: () -> Unit): AutoCloseable
}

/** The voice keyboard's Bluetooth key (#246): what it shows. */
enum class HeadsetKey {
    /** No connected device offers a mic: no key. */
    HIDDEN,

    /** The phone's mic: in use now, or the choice for the next session. */
    OFF,

    /** The headset's mic: in use now, or the choice for the next session. */
    ON,
}

/** What [HeadsetMic] tells the keyboard panel. [fellBack]: this capture left the headset for the phone's mic. */
data class HeadsetState(val key: HeadsetKey = HeadsetKey.HIDDEN, val fellBack: Boolean = false)

/**
 * The voice keyboard's headset mic (#246, GitHub #41). Off by default: the
 * phone's own mic is cleaner, and a headset's call mic (HFP/SCO) is low
 * bit-rate and drops its music to call quality while it is open.
 *
 * - **The key** ([state]) shows only while a classic headset
 *   (`TYPE_BLUETOOTH_SCO`) is among the communication devices; [watching] keeps
 *   that live while the panel is shown. Between sessions it shows the
 *   remembered choice; while a capture is open it is lit only while the
 *   platform reports the headset as its communication device (or during the
 *   first [CONFIRM_MS] after the request, while the voice link opens), so lit
 *   always means the headset's mic (Max's answer 3: the lit key is enough).
 * - **While a capture is open** ([around]) and the user wants the headset
 *   ([want]), the capture's audio is routed to it with
 *   [AudioManager.setCommunicationDevice]: the platform then takes the
 *   headset's mic for the `VOICE_RECOGNITION` recording (AOSP's input policy
 *   follows the communication device). The mic opens first, on the phone's
 *   mic, and the request follows, so nothing slow delays it; the recording
 *   moves over once the link is up. The request is given back when the
 *   capture closes, which every session's exit path does; Android also drops
 *   it if the process dies. A tap while listening switches at once.
 * - **No call mode, no permission.** `setCommunicationDevice` declares no
 *   permission and needs no `MODE_IN_COMMUNICATION`; without the mode the
 *   platform honours an app's request while that app records. So nothing
 *   asks for `BLUETOOTH_CONNECT` or `MODIFY_AUDIO_SETTINGS`, and device names
 *   are never read. (To confirm on a phone with a real headset before
 *   release: Max, 2026-12-20; each request logs how long it took.)
 * - **Falls back to the phone's mic** ([HeadsetState.fellBack], "Switched to
 *   the phone mic") when the headset goes away mid-capture, the platform
 *   refuses it (or throws: a `SecurityException` is a no, never a crash), or
 *   it won't keep the route: a request it accepts isn't a route yet (the voice
 *   link opens a moment later), and a headset can close the link while it
 *   stays connected (the Assistant met both in the car, #414). So each change,
 *   and a check [CONFIRM_MS] after each request, compares the platform's
 *   communication device with ours, asks again up to [MAX_ATTEMPTS] times,
 *   then gives the headset up for this capture. The recording itself carries
 *   on: the platform moves it to the phone's mic (and [RecoveringMic] reopens
 *   one that stops delivering). A phone call takes the route by itself (the
 *   mode owner wins); that isn't counted.
 *
 * Ported from the Marmalade Assistant's `CommunicationDeviceRouter` and
 * `CallAudioRoute` (Max's own code, `apps/android/.../speech/` in the
 * Marmalade monorepo), without their call mode and loudspeaker parts.
 *
 * Threading: every platform call and all state run on [worker] (on a phone,
 * the route's own thread, [get]), never the main thread or the engine's: a
 * `setCommunicationDevice` can block for a while. [want], [watching] and
 * [around] only post to it. The lock covers a [worker] that runs tasks on the
 * caller's thread (tests). [audio] null (Android before 12): never a key,
 * nothing routed.
 */
class HeadsetMic(
    private val audio: HeadsetAudio?,
    private val worker: Executor = Executor { it.run() },
) {

    private val _state = MutableStateFlow(HeadsetState())
    val state: StateFlow<HeadsetState> = _state.asStateFlow()

    private val lock = Any()

    /** The user's choice ([want]). */
    private var wanted = false

    /** [want] has been called: until the stored choice is read, no key (it would flash off, then on). */
    private var wantKnown = false

    /** A capture is open ([around]). */
    private var capturing = false

    /** This capture gave the headset up. */
    private var fellBack = false

    /** The device our request holds; null when none. */
    private var held: CommDevice? = null

    /** The first [CONFIRM_MS] after a request the platform hasn't routed yet: the key may stay lit. */
    private var firstWindow = false

    /** Requests for [held] since the platform last routed to it. */
    private var attempts = 0

    /** The look again after the latest request; null when the platform has routed to [held]. */
    private var check: AutoCloseable? = null

    private var watchers = 0
    private var watcher: AutoCloseable? = null

    /**
     * The user's choice: [on] routes open captures to a headset, at once for
     * an open one. [on] while the key is unlit in a capture (it fell back, or
     * the link is down) tries the headset again; off gives it back.
     */
    fun want(on: Boolean) = onWorker { wantLocked(on) }

    /**
     * The stored choice, read when a keyboard service starts: applied only
     * if nothing was chosen yet in this process. A second service's late read
     * mustn't undo a tap made meanwhile (the route outlives its services).
     */
    fun restore(on: Boolean) = onWorker { if (!wantKnown) wantLocked(on) }

    /**
     * The key's tap: flips what the key shows now (on the route's thread, so
     * two quick taps see each other's result), and passes the new choice to
     * [save]. Lit (the headset's mic) → the phone's; unlit → the headset's,
     * which also tries it again after a fallback. A tap that arrives after the
     * headset went (the key hidden) does nothing: it would otherwise read as
     * "unlit" and save the headset's mic.
     */
    fun tap(save: (Boolean) -> Unit) = onWorker {
        if (_state.value.key == HeadsetKey.HIDDEN) return@onWorker
        val on = _state.value.key != HeadsetKey.ON
        wantLocked(on)
        save(on)
    }

    private fun wantLocked(on: Boolean) {
        wantKnown = true
        wanted = on
        if (!on) {
            leaveLocked()
        } else if (capturing) {
            fellBack = false
            held?.let { mine ->
                attempts = 0
                if (!requestLocked(mine)) giveUpLocked()
            }
        }
        evaluateLocked()
    }

    /** Keeps [state]'s key live while the returned handle is open (the panel is shown). */
    fun watching(): AutoCloseable {
        onWorker { startWatchLocked() }
        val closed = AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) onWorker { stopWatchLocked() } }
    }

    /**
     * Opens the mic with [open], then routes it to a headset while [want]
     * says so; the returned capture gives the route back as it closes. A
     * failed open asks for nothing.
     */
    fun around(open: () -> MicCapture): MicCapture {
        if (audio == null) return open()
        val mic = open()
        onWorker {
            capturing = true
            fellBack = false
            startWatchLocked()
        }
        return RoutedMic(mic) { onWorker(::endedLocked) }
    }

    private fun endedLocked() {
        capturing = false
        fellBack = false
        leaveLocked()
        stopWatchLocked()
        evaluateLocked()
    }

    private fun onWorker(block: () -> Unit) {
        worker.execute {
            synchronized(lock) {
                try {
                    block()
                } catch (e: RuntimeException) {
                    // A platform call is guarded on its own (platform()); this is a bug here, not a crash for the keyboard.
                    Log.e(TAG, "headset route step failed", e)
                }
            }
        }
    }

    /** [block]'s platform call, or [default] when it throws (a `SecurityException` on some phone, a dead audio service). */
    private inline fun <T> platform(what: String, default: T, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        Log.w(TAG, "$what failed: ${e.javaClass.simpleName}")
        default
    }

    private fun startWatchLocked() {
        val a = audio ?: return
        if (watchers++ == 0) watcher = platform("watch", null) { a.watch { onWorker(::evaluateLocked) } }
        evaluateLocked()
    }

    private fun stopWatchLocked() {
        if (watchers == 0 || --watchers > 0) return
        watcher?.let { w -> platform("unwatch", Unit) { w.close() } }
        watcher = null
        publish(available = false)
    }

    private fun evaluateLocked() {
        val a = audio ?: return
        val available = headsets(platform("devices", emptyList()) { a.devices })
        val mine = held
        if (capturing && wanted && !fellBack) {
            if (mine == null) {
                take(available)
            } else if (available.none { it.id == mine.id }) {
                Log.i(TAG, "headset gone (${typeName(mine.type)} id=${mine.id}): the phone's mic carries on")
                giveUpLocked()
            } else {
                keepLocked(a, mine)
            }
        }
        publish(available.isNotEmpty())
    }

    /** Asks for the first headset the platform accepts; none accepted: the phone's mic. */
    private fun take(available: List<CommDevice>) {
        if (available.isEmpty()) return
        for (d in available) {
            held = d
            attempts = 0
            if (requestLocked(d)) {
                Log.i(TAG, "capture routed to the headset: ${typeName(d.type)} id=${d.id}")
                return
            }
            held = null
        }
        fellBack = true
    }

    /**
     * Asks the platform for [d]: false when it says no. Accepted but not
     * routed yet (the voice link opens a moment later): the key stays lit for
     * the first look, [CONFIRM_MS] on.
     */
    private fun requestLocked(d: CommDevice): Boolean {
        val a = audio ?: return false
        val start = System.nanoTime()
        val accepted = platform("setCommunicationDevice", false) { a.setDevice(d.id) }
        // The time only, for the real-phone check (#246): the call can block on some versions.
        val ms = (System.nanoTime() - start) / 1_000_000
        Log.i(TAG, "setCommunicationDevice ${typeName(d.type)}: ${if (accepted) "accepted" else "refused"} in $ms ms")
        if (!accepted) return false
        if (currentLocked(a) == d.id) {
            // Routed at once: a retry that worked starts the count again, as the timer's look does.
            attempts = 0
        } else {
            firstWindow = true
            checkLaterLocked()
        }
        return true
    }

    /** Our device is still there: is the platform routing to it? If not, ask again, or give it up. */
    private fun keepLocked(a: HeadsetAudio, mine: CommDevice) {
        val now = currentLocked(a)
        if (now == mine.id) return
        // A request is on its way (the voice link takes a moment): its check looks again.
        if (check != null) return
        // A phone call (or another app's) has the mode, and with it the route: not ours to fight.
        if (platform("mode", AudioManager.MODE_NORMAL) { a.mode } != AudioManager.MODE_NORMAL) return
        if (attempts >= MAX_ATTEMPTS) {
            Log.w(TAG, "the platform keeps id=$now, not ${typeName(mine.type)} id=${mine.id}: the phone's mic carries on")
            giveUpLocked()
            return
        }
        attempts++
        Log.i(TAG, "communication device is id=$now, not ${typeName(mine.type)} id=${mine.id}: asking again ($attempts/$MAX_ATTEMPTS)")
        if (!requestLocked(mine)) {
            giveUpLocked()
            return
        }
        // Only the first request's wait keeps the key lit: a link that dropped shows the phone's mic until it's back.
        firstWindow = false
    }

    private fun checkLaterLocked() {
        val a = audio ?: return
        check?.close()
        var me: AutoCloseable? = null
        me = platform("later", null) {
            a.later(CONFIRM_MS) {
                onWorker {
                    if (check !== me) return@onWorker
                    check = null
                    firstWindow = false
                    val mine = held
                    if (mine != null && currentLocked(a) == mine.id) attempts = 0
                    evaluateLocked()
                }
            }
        }
        check = me
    }

    private fun currentLocked(a: HeadsetAudio): Int? = platform("getCommunicationDevice", null) { a.current }

    private fun giveUpLocked() {
        leaveLocked()
        fellBack = true
    }

    private fun leaveLocked() {
        held ?: return
        held = null
        attempts = 0
        firstWindow = false
        check?.close()
        check = null
        audio?.let { a -> platform("clearCommunicationDevice", Unit) { a.clearDevice() } }
    }

    private fun publish(available: Boolean) {
        val mine = held
        val lit = when {
            !wanted -> false
            !capturing -> true
            fellBack || mine == null -> false
            else -> firstWindow || audio?.let(::currentLocked) == mine.id
        }
        val key = when {
            // Nobody keeps the device list live (the panel is hidden), or the choice isn't read yet.
            !available || watchers == 0 || !wantKnown -> HeadsetKey.HIDDEN
            lit -> HeadsetKey.ON
            else -> HeadsetKey.OFF
        }
        _state.value = HeadsetState(key, fellBack = capturing && fellBack)
    }

    companion object {
        /** How long a request has to show up as the platform's communication device (a voice link opening). */
        const val CONFIRM_MS = 2_000L

        /** Requests for a headset the platform moved the route off, before the capture gives it up. */
        const val MAX_ATTEMPTS = 3

        /**
         * Devices whose mic a recording gets: classic headsets only (Max, 2026-12-20). AOSP's
         * default policy engine (`enginedefault/src/Engine.cpp`, `getDeviceForInputSource`) gives a
         * `VOICE_RECOGNITION` recording the SCO headset's mic when the communication device is SCO,
         * but an LE Audio headset's mic (`IN_BLE_HEADSET`) only to `VOICE_COMMUNICATION`, so with an
         * LE headset the key would light while the phone's mic records. An LE Audio key needs
         * explicit input routing: #274, after 1.3.0.
         */
        private val HEADSETS = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)

        internal fun headsets(devices: List<CommDevice>): List<CommDevice> =
            devices.filter { it.type in HEADSETS }.sortedBy { HEADSETS.indexOf(it.type) }

        private fun typeName(type: Int): String = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
            else -> "type $type"
        }

        @Volatile
        private var instance: HeadsetMic? = null

        /**
         * The process's headset route (one, like the route itself): Android
         * 12+ (`setCommunicationDevice`) on its own thread, which lives with the
         * process so a capture closing after its keyboard service has gone
         * still gives the route back. Before Android 12, no key.
         */
        fun get(context: Context): HeadsetMic = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(context: Context): HeadsetMic {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return HeadsetMic(null)
            val thread = HandlerThread("HeadsetMic").apply { start() }
            val handler = Handler(thread.looper)
            return HeadsetMic(PlatformHeadsetAudio(context.getSystemService(AudioManager::class.java), handler)) {
                handler.post(it)
            }
        }
    }
}

/** [mic], giving the headset route back ([release]) once it closes. */
private class RoutedMic(private val mic: MicCapture, private val release: () -> Unit) : MicCapture {
    private val closed = AtomicBoolean(false)

    override val hops: Flow<FloatArray> get() = mic.hops
    override val hasPlatformAgc: Boolean get() = mic.hasPlatformAgc
    override val live: Boolean get() = mic.live
    override val paced: Boolean get() = mic.paced
    override val pendingHops: Int get() = mic.pendingHops
    override val backlogHops: Int get() = mic.backlogHops

    override fun close() {
        try {
            mic.close()
        } finally {
            if (closed.compareAndSet(false, true)) {
                runCatching { release() }.onFailure { Log.w(TAG, "Couldn't give the headset route back", it) }
            }
        }
    }
}

/**
 * [HeadsetAudio] over the real [AudioManager] (Android 12+), calling back on
 * [handler]'s thread. None of these calls needs a permission; a device's name
 * is never read. Each listener is registered on its own, so one the platform
 * refuses doesn't leave the others behind.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class PlatformHeadsetAudio(private val am: AudioManager, private val handler: Handler) : HeadsetAudio {

    override val mode: Int get() = am.mode

    override val devices: List<CommDevice>
        get() = am.availableCommunicationDevices.map { CommDevice(it.id, it.type) }

    override fun setDevice(id: Int): Boolean {
        val d = am.availableCommunicationDevices.firstOrNull { it.id == id } ?: return false
        return am.setCommunicationDevice(d)
    }

    override fun clearDevice() = am.clearCommunicationDevice()

    override val current: Int? get() = am.communicationDevice?.id

    override fun later(ms: Long, block: () -> Unit): AutoCloseable {
        val r = Runnable(block)
        handler.postDelayed(r, ms)
        return AutoCloseable { handler.removeCallbacks(r) }
    }

    override fun watch(onChange: () -> Unit): AutoCloseable {
        val executor = Executor { handler.post(it) }
        val modes = AudioManager.OnModeChangedListener { onChange() }
        val comm = AudioManager.OnCommunicationDeviceChangedListener { onChange() }
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = onChange()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = onChange()
        }
        val undo = mutableListOf<() -> Unit>()
        fun register(what: String, add: () -> Unit, remove: () -> Unit) {
            try {
                add()
                undo += remove
            } catch (e: RuntimeException) {
                Log.w(TAG, "$what listener refused: ${e.javaClass.simpleName}")
            }
        }
        register("mode", { am.addOnModeChangedListener(executor, modes) }, { am.removeOnModeChangedListener(modes) })
        register(
            "communication device",
            { am.addOnCommunicationDeviceChangedListener(executor, comm) },
            { am.removeOnCommunicationDeviceChangedListener(comm) },
        )
        register("device", { am.registerAudioDeviceCallback(devices, handler) }, { am.unregisterAudioDeviceCallback(devices) })
        return AutoCloseable { undo.forEach { runCatching(it) } }
    }
}
