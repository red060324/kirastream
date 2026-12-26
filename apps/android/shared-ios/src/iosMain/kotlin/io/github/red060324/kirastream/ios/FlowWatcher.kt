package io.github.red060324.kirastream.ios

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Explicit handle returned to Swift callers to stop observing a Kotlin [Flow].
 * Calling [cancel] immediately cancels the underlying coroutine so no further
 * callbacks are dispatched after view/ViewModel teardown.
 */
interface CancellableHandle {
    fun cancel()
}

/**
 * Thin Kotlin -> Swift reactive bridge that collects any [Flow] and dispatches
 * every emission on the iOS main queue (`Dispatchers.Main.immediate`).
 */
class FlowWatcher<T>(
    private val flow: Flow<T>,
) {
    fun watch(onEach: (T) -> Unit): CancellableHandle {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val job: Job = flow
            .onEach { value -> onEach(value) }
            .launchIn(scope)
        return object : CancellableHandle {
            override fun cancel() {
                job.cancel()
                scope.cancel()
            }
        }
    }
}

fun <T> Flow<T>.asWatcher(): FlowWatcher<T> = FlowWatcher(this)
