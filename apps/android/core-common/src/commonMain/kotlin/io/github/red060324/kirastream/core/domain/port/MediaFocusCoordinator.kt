package io.github.red060324.kirastream.core.domain.port

import io.github.red060324.kirastream.core.PlatformLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Minimal pure-state cross-domain focus coordinator.
 * Allows any exclusive foreground playback domain to claim focus without coupling sibling plugins.
 */
interface MediaFocusCoordinator {
    val isExclusiveForegroundActive: StateFlow<Boolean>
    val activeOwnerId: StateFlow<String?>

    fun requestExclusiveForeground(ownerId: String)
    fun release(ownerId: String): Boolean
}

class InMemoryMediaFocusCoordinator : MediaFocusCoordinator {
    private val lock = PlatformLock()
    private val _activeOwnerId = MutableStateFlow<String?>(null)
    private val _isExclusiveForegroundActive = MutableStateFlow(false)

    override val activeOwnerId: StateFlow<String?> = _activeOwnerId.asStateFlow()
    override val isExclusiveForegroundActive: StateFlow<Boolean> = _isExclusiveForegroundActive.asStateFlow()

    override fun requestExclusiveForeground(ownerId: String) {
        require(ownerId.isNotBlank()) { "ownerId must not be blank" }
        lock.withLock {
            _activeOwnerId.value = ownerId
            _isExclusiveForegroundActive.value = true
        }
    }

    override fun release(ownerId: String): Boolean = lock.withLock {
        if (_activeOwnerId.value != ownerId) {
            return@withLock false
        }
        _activeOwnerId.value = null
        _isExclusiveForegroundActive.value = false
        true
    }
}
