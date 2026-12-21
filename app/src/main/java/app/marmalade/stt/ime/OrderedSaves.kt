package app.marmalade.stt.ime

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs saves one after another, in the order they were asked for, so the last
 * of two quick Bluetooth-key taps is the choice stored (#246). Each save starts
 * on a one-at-a-time view of [dispatcher] in launch order, and the (fair) lock
 * keeps one from starting while another is suspended mid-write. The scope is
 * the owner's: a keyboard service going away doesn't cancel a save.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class OrderedSaves(dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher.limitedParallelism(1))
    private val lock = Mutex()

    fun launch(save: suspend () -> Unit) {
        scope.launch { lock.withLock { save() } }
    }
}
