package io.github.red060324.kirastream.data.offline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

class ForegroundPreemptedException : CancellationException("Preempted by foreground playback sniffing")

/**
 * Coordinates shared offscreen WebView sniffing so foreground online playback always
 * preempts background offline download sniffing without waiting for background timeouts.
 */
class SniffPriorityCoordinator {
    private val sniffMutex = Mutex()
    private val activeForegroundCount = AtomicInteger(0)
    private val bgLock = Any()
    private var activeBackgroundJob: Job? = null

    suspend fun <T> runForeground(block: suspend () -> T): T {
        activeForegroundCount.incrementAndGet()
        cancelActiveBackground()
        return try {
            sniffMutex.withLock {
                block()
            }
        } finally {
            activeForegroundCount.decrementAndGet()
        }
    }

    suspend fun <T> runBackground(block: suspend () -> T): T {
        if (activeForegroundCount.get() > 0) {
            throw ForegroundPreemptedException()
        }
        return coroutineScope {
            val currentJob = coroutineContext[Job]
            synchronized(bgLock) {
                if (activeForegroundCount.get() > 0) {
                    throw ForegroundPreemptedException()
                }
                activeBackgroundJob = currentJob
            }
            try {
                sniffMutex.withLock {
                    if (activeForegroundCount.get() > 0) {
                        throw ForegroundPreemptedException()
                    }
                    block()
                }
            } finally {
                synchronized(bgLock) {
                    if (activeBackgroundJob === currentJob) {
                        activeBackgroundJob = null
                    }
                }
            }
        }
    }

    fun isForegroundActive(): Boolean = activeForegroundCount.get() > 0

    private fun cancelActiveBackground() {
        val toCancel = synchronized(bgLock) { activeBackgroundJob }
        toCancel?.cancel(ForegroundPreemptedException())
    }
}
