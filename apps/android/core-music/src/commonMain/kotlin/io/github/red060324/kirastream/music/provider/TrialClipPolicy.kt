package io.github.red060324.kirastream.music.provider

/**
 * Pure KMP functional-core policy for detecting severely truncated VIP trial/preview clips
 * (commonly 30s–60s valid HTTP 200 audio returned for 4–5 minute catalog tracks).
 *
 * Strictly zero platform imports (`android.*` / `java.*`), portable across all 5 KMP targets.
 *
 * Guardrails against false positives:
 * - Offline local files (`isOffline == true`) are ALWAYS exempt.
 * - Legitimate short tracks (`expectedDurationMs < 90_000L`) and tracks with unknown catalog
 *   duration (`expectedDurationMs <= 0L`) are ALWAYS exempt.
 * - Unknown/unset player duration (`actualDurationMs <= 0L`) is NEVER treated as a trial clip.
 */
object TrialClipPolicy {
    const val MIN_EXPECTED_DURATION_MS: Long = 90_000L
    const val MAX_TRIAL_CLIP_DURATION_MS: Long = 65_000L
    const val MAX_SEVERE_RATIO: Double = 0.45
    const val MIN_MISSING_DURATION_MS: Long = 60_000L

    /**
     * Resolves the immutable expected track duration from track metadata.
     * Falls back to [originDurationMs] when [effectiveDurationMs] is unknown (e.g. Migu `0L`).
     */
    fun expectedDurationMs(originDurationMs: Long, effectiveDurationMs: Long): Long =
        effectiveDurationMs.takeIf { it > 0L } ?: originDurationMs.coerceAtLeast(0L)

    fun isSuspectedTrialClip(
        expectedDurationMs: Long,
        actualDurationMs: Long,
        isOffline: Boolean,
    ): Boolean {
        if (isOffline) return false
        if (expectedDurationMs < MIN_EXPECTED_DURATION_MS) return false
        if (actualDurationMs <= 0L) return false
        if (actualDurationMs <= MAX_TRIAL_CLIP_DURATION_MS) return true
        val severeCutoffMs = (expectedDurationMs * MAX_SEVERE_RATIO).toLong()
        return actualDurationMs < severeCutoffMs &&
            (expectedDurationMs - actualDurationMs) >= MIN_MISSING_DURATION_MS
    }
}
