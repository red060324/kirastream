package io.github.red060324.kirastream.ui.player

/**
 * Pure main-thread coordinator governing:
 * 1. Playback intent across solo same-episode road switches, retries, errors, PiP, and backgrounding.
 * 2. Watch Party room session isolation and deferred remote sync commands during blocked loading.
 * 3. Temporary hold-to-speed (2.0x) override isolated from user's selected/default speed.
 */
internal class RoadPlaybackCoordinator(
    initialUserSpeed: Float = 1.0f,
    initialInRoom: Boolean = false,
) {
    data class SoloCarryOverSnapshot(
        val targetPositionMs: Long?,
        val playIntent: Boolean?,
    )

    data class PendingRemoteCommand(
        val roomSessionId: Long,
        val requestSerial: Long,
        val sequence: Long,
        val positionMs: Long?,
        val playIntent: Boolean?,
        val isInitialState: Boolean,
        val isSeekAction: Boolean,
        val senderLabel: String,
    )

    data class AppliedRemoteAction(
        val positionMs: Long?,
        val playIntent: Boolean?,
        val didSeek: Boolean,
        val suppressWindowMs: Long,
        val hudMessage: String?,
    )

    var userSpeed: Float = initialUserSpeed
        private set

    private var activeHoldPressId: Long? = null
    private var activeHoldRequestSerial: Long? = null

    val isHoldSpeedActive: Boolean
        get() = activeHoldPressId != null

    val effectiveSpeed: Float
        get() = if (activeHoldPressId != null) HOLD_SPEED else userSpeed

    /** Most recent known user/playback intent (`true` = play, `false` = pause, `null` = unknown). */
    var knownPlayIntent: Boolean? = null
        private set

    /** Target play intent for the currently loading/preparing request. */
    private var pendingStartPlayIntent: Boolean = true

    /** Whether a pending solo same-episode carry-over explicitly set the start intent. */
    private var hasExplicitCarryOverIntent: Boolean = false

    /** Monotonic sequence counter ordering user intent, background pauses, and remote commands. */
    private var eventSeq: Long = 0L

    /** Sequence of the most recent non-PiP background pause, overriding any earlier start/remote play intent. */
    private var lastBackgroundPauseSeq: Long = -1L

    /** Active Watch Party room session identifier; changes on connect, room switch, or disconnect. */
    var roomSessionId: Long = if (initialInRoom) 1L else 0L
        private set

    var inRoomOrConnecting: Boolean = initialInRoom
        private set

    private var activeRequestSerial: Long = 0L
    private var pendingRemote: PendingRemoteCommand? = null

    /**
     * Captures solo play intent at the exact commit moment of a same-episode road switch.
     * In room mode or when unknown, returns null so normal rules apply.
     */
    fun captureSoloPlayIntent(
        mediaActive: Boolean,
        playerPlayWhenReady: Boolean,
    ): Boolean? {
        if (inRoomOrConnecting) return null
        if (mediaActive) {
            knownPlayIntent = playerPlayWhenReady
            return playerPlayWhenReady
        }
        return knownPlayIntent
    }

    /**
     * Applies a committed playback selection change.
     * - [soloCarryOver]: non-null ONLY for trusted solo `RoadMatch.Same`.
     * - [isRetry]: true for same-row retry (preserves known pause intent if set).
     */
    fun onSelectionCommitted(
        requestSerial: Long,
        soloCarryOver: SoloCarryOverSnapshot?,
        isRetry: Boolean,
    ) {
        activeRequestSerial = requestSerial
        pendingRemote = null
        cancelHoldSpeed()
        if (inRoomOrConnecting) {
            pendingStartPlayIntent = lastBackgroundPauseSeq <= 0L
            hasExplicitCarryOverIntent = false
            return
        }
        when {
            soloCarryOver != null -> {
                val intent = soloCarryOver.playIntent
                if (intent != null) {
                    knownPlayIntent = intent
                    pendingStartPlayIntent = intent
                    hasExplicitCarryOverIntent = true
                } else {
                    pendingStartPlayIntent = true
                    hasExplicitCarryOverIntent = false
                }
            }
            isRetry -> {
                // Retry keeps an explicit pause intent if one is known; otherwise starts normally.
                val intent = knownPlayIntent
                if (intent != null) {
                    pendingStartPlayIntent = intent
                    hasExplicitCarryOverIntent = !intent
                } else {
                    pendingStartPlayIntent = true
                    hasExplicitCarryOverIntent = false
                }
            }
            else -> {
                // New episode or manual choice resets to normal startup unless backgrounded.
                pendingStartPlayIntent = true
                hasExplicitCarryOverIntent = false
            }
        }
    }

    /** Explicit user play/pause toggle (controls, PiP, or controlled input) during playback or while waiting. */
    fun onUserPlayIntent(wantsPlay: Boolean) {
        eventSeq++
        knownPlayIntent = wantsPlay
        pendingStartPlayIntent = wantsPlay
        hasExplicitCarryOverIntent = true
        if (!wantsPlay) cancelHoldSpeed()
    }

    /** Non-PiP Activity background pause: always records pause, even if already paused or loading. */
    fun onNonPipBackgroundPause(hasActivePlayback: Boolean = true) {
        eventSeq++
        lastBackgroundPauseSeq = eventSeq
        if (hasActivePlayback) {
            knownPlayIntent = false
        }
        pendingStartPlayIntent = false
        hasExplicitCarryOverIntent = true
        cancelHoldSpeed()
    }

    /**
     * Resolves the `playWhenReady` value to pass to `exoPlayer` when preparing media for [requestSerial].
     * Also clears any active hold-speed override and records known intent once media attaches.
     *
     * When [deferPlayUntilReady] is true (e.g. a non-zero resume target is waiting for timeline
     * validation at STATE_READY), ExoPlayer prepares paused so an unrecoverable shorter stream
     * never plays frames at 0s; [desiredPlayIntentOnReady] supplies the intent once validated.
     */
    fun resolvePreparePlayWhenReady(
        requestSerial: Long,
        deferPlayUntilReady: Boolean,
    ): Boolean {
        cancelHoldSpeed()
        if (requestSerial != activeRequestSerial) return false
        val desired = desiredPlayIntentForCurrentRequest()
        if (!inRoomOrConnecting && knownPlayIntent == null) {
            knownPlayIntent = desired
        }
        return if (deferPlayUntilReady) false else desired
    }

    /** Desired play intent once the timeline is validated at STATE_READY (before any pending remote override). */
    fun desiredPlayIntentForCurrentRequest(): Boolean {
        if (inRoomOrConnecting) {
            val remote = pendingRemote?.takeIf {
                it.roomSessionId == roomSessionId && it.requestSerial == activeRequestSerial
            }
            if (remote?.playIntent != null) {
                return if (lastBackgroundPauseSeq > remote.sequence) false else remote.playIntent
            }
            return pendingStartPlayIntent
        }
        return pendingStartPlayIntent
    }

    // ---- Watch Party room session & deferred remote commands ----

    fun onRoomSessionStarted(progress: PlaybackProgress) {
        roomSessionId++
        inRoomOrConnecting = true
        pendingRemote = null
        cancelHoldSpeed()
        progress.clearPendingTargetsForRoom()
    }

    fun onRoomSessionEnded(currentPlayerPlayWhenReady: Boolean) {
        roomSessionId++
        inRoomOrConnecting = false
        pendingRemote = null
        knownPlayIntent = currentPlayerPlayWhenReady
        pendingStartPlayIntent = currentPlayerPlayWhenReady
        hasExplicitCarryOverIntent = true
    }

    /**
     * Records or immediately resolves a remote Watch Party `room_state` or `sync` command.
     * - When [mediaReady] is true, returns [AppliedRemoteAction] to apply immediately.
     * - When [mediaReady] is false (loading/sniffing blocked), queues it bound to [roomSessionId]
     *   and [activeRequestSerial] so it is applied with fresh echo suppression only if still valid.
     */
    fun onRemoteCommandReceived(
        sessionId: Long,
        positionMs: Long?,
        playIntent: Boolean?,
        isInitialState: Boolean,
        isSeekAction: Boolean,
        senderLabel: String,
        mediaReady: Boolean,
        currentLocalPositionMs: Long,
    ): AppliedRemoteAction? {
        if (!inRoomOrConnecting || sessionId != roomSessionId) return null
        val seq = ++eventSeq
        if (playIntent != null) {
            knownPlayIntent = playIntent
        }
        if (!mediaReady) {
            val prev = pendingRemote?.takeIf {
                it.roomSessionId == sessionId && it.requestSerial == activeRequestSerial
            }
            pendingRemote = PendingRemoteCommand(
                roomSessionId = sessionId,
                requestSerial = activeRequestSerial,
                sequence = seq,
                positionMs = positionMs ?: prev?.positionMs,
                playIntent = playIntent ?: prev?.playIntent,
                isInitialState = isInitialState || (prev?.isInitialState == true),
                isSeekAction = isSeekAction || (prev?.isSeekAction == true),
                senderLabel = senderLabel.ifBlank { prev?.senderLabel.orEmpty() },
            )
            return null
        }
        return buildRemoteAction(
            positionMs = positionMs,
            playIntent = playIntent,
            isInitialState = isInitialState,
            isSeekAction = isSeekAction,
            senderLabel = senderLabel,
            commandSeq = seq,
            currentLocalPositionMs = currentLocalPositionMs,
        )
    }

    /**
     * Consumes any queued remote command when [requestSerial] reaches STATE_READY.
     * Discards commands from a stale room session or stale request, and respects a later background pause.
     */
    fun consumePendingRemoteOnReady(
        requestSerial: Long,
        currentLocalPositionMs: Long,
    ): AppliedRemoteAction? {
        val queued = pendingRemote ?: return null
        pendingRemote = null
        if (!inRoomOrConnecting || queued.roomSessionId != roomSessionId || queued.requestSerial != requestSerial) {
            return null
        }
        return buildRemoteAction(
            positionMs = queued.positionMs,
            playIntent = queued.playIntent,
            isInitialState = queued.isInitialState,
            isSeekAction = queued.isSeekAction,
            senderLabel = queued.senderLabel,
            commandSeq = queued.sequence,
            currentLocalPositionMs = currentLocalPositionMs,
        )
    }

    private fun buildRemoteAction(
        positionMs: Long?,
        playIntent: Boolean?,
        isInitialState: Boolean,
        isSeekAction: Boolean,
        senderLabel: String,
        commandSeq: Long,
        currentLocalPositionMs: Long,
    ): AppliedRemoteAction {
        val effectivePlay = when {
            playIntent == null -> null
            lastBackgroundPauseSeq > commandSeq -> false
            else -> playIntent
        }
        val didSeek = when {
            positionMs == null -> false
            isInitialState -> positionMs > 1_000L && kotlin.math.abs(currentLocalPositionMs - positionMs) > 1_500L
            else -> isSeekAction || kotlin.math.abs(currentLocalPositionMs - positionMs) > 1_500L
        }
        val suppressMs = if (isInitialState) 1_200L else 900L
        val hud = when {
            isInitialState -> "已同步至房间进度"
            senderLabel.isNotBlank() -> senderLabel
            else -> null
        }
        return AppliedRemoteAction(
            positionMs = if (didSeek) positionMs?.coerceAtLeast(0L) else null,
            playIntent = effectivePlay,
            didSeek = didSeek,
            suppressWindowMs = suppressMs,
            hudMessage = hud,
        )
    }

    // ---- Temporary Hold Speed (2.0x) ----

    /**
     * Attempts to activate temporary 2.0x hold speed for [pressId] on [requestSerial].
     * Returns the new speed to apply to Media3 (`2.0f`) ONLY when eligible and `userSpeed < 2.0f`.
     * Returns `null` when `userSpeed >= 2.0f` or ineligible (zero engine call, zero hint).
     */
    fun beginHoldSpeed(
        pressId: Long,
        requestSerial: Long,
        eligible: Boolean,
    ): Float? {
        if (!eligible || inRoomOrConnecting || requestSerial != activeRequestSerial) return null
        if (userSpeed >= HOLD_SPEED) return null
        if (activeHoldPressId != null) return null
        activeHoldPressId = pressId
        activeHoldRequestSerial = requestSerial
        return HOLD_SPEED
    }

    /**
     * Releases temporary hold speed. When [pressId] is supplied, a stale release whose ID does
     * not match the active press is ignored completely (never clobbering a later speed selection).
     * Returns the user speed to restore to Media3 if a restore is needed, or `null`.
     */
    fun endHoldSpeed(pressId: Long? = null): Float? {
        val current = activeHoldPressId ?: return null
        if (pressId != null && pressId != current) return null
        activeHoldPressId = null
        activeHoldRequestSerial = null
        return userSpeed
    }

    fun cancelHoldSpeed(): Float? = endHoldSpeed(pressId = null)

    /** Applies an explicit menu speed choice, cancelling any active hold first. */
    fun selectUserSpeed(newSpeed: Float): Float {
        activeHoldPressId = null
        activeHoldRequestSerial = null
        userSpeed = newSpeed
        return userSpeed
    }

    companion object {
        const val HOLD_SPEED = 2.0f
    }
}
