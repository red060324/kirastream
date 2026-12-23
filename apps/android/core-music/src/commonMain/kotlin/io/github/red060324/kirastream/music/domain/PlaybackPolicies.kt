package io.github.red060324.kirastream.music.domain

import kotlin.random.Random

object QueueNavigationPolicy {
    fun nextIndex(
        queueSize: Int,
        currentIndex: Int,
        mode: PlayMode,
        manualSkip: Boolean,
        random: Random = Random.Default,
    ): Int {
        if (queueSize <= 0) return -1
        val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
        return when (mode) {
            PlayMode.REPEAT_ONE -> if (manualSkip) (safeCurrent + 1) % queueSize else safeCurrent
            PlayMode.SEQUENTIAL -> (safeCurrent + 1) % queueSize
            PlayMode.SHUFFLE -> {
                if (queueSize == 1) {
                    0
                } else {
                    val offset = random.nextInt(1, queueSize)
                    (safeCurrent + offset) % queueSize
                }
            }
        }
    }

    fun previousIndex(
        queueSize: Int,
        currentIndex: Int,
        mode: PlayMode,
        random: Random = Random.Default,
    ): Int {
        if (queueSize <= 0) return -1
        val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
        return when (mode) {
            PlayMode.SHUFFLE -> {
                if (queueSize == 1) 0 else (safeCurrent + random.nextInt(1, queueSize)) % queueSize
            }
            PlayMode.SEQUENTIAL,
            PlayMode.REPEAT_ONE,
            -> if (safeCurrent > 0) safeCurrent - 1 else queueSize - 1
        }
    }
}

enum class SleepTimerPreset(
    val label: String,
    val durationMs: Long?,
) {
    OFF("关闭", null),
    MIN_15("15 分钟", 15L * 60_000L),
    MIN_30("30 分钟", 30L * 60_000L),
    MIN_60("60 分钟", 60L * 60_000L),
    END_OF_TRACK("播完当前曲", null),
}

data class SleepTimerState(
    val preset: SleepTimerPreset = SleepTimerPreset.OFF,
    val endAtEpochMs: Long? = null,
    val remainingMs: Long? = null,
) {
    val isActive: Boolean
        get() = preset != SleepTimerPreset.OFF
}

object SleepTimerPolicy {
    fun start(preset: SleepTimerPreset, nowEpochMs: Long): SleepTimerState = when (preset) {
        SleepTimerPreset.OFF -> SleepTimerState()
        SleepTimerPreset.END_OF_TRACK -> SleepTimerState(
            preset = SleepTimerPreset.END_OF_TRACK,
            endAtEpochMs = null,
            remainingMs = null,
        )
        else -> {
            val dur = preset.durationMs ?: 0L
            SleepTimerState(
                preset = preset,
                endAtEpochMs = nowEpochMs + dur,
                remainingMs = dur,
            )
        }
    }

    fun tick(state: SleepTimerState, nowEpochMs: Long): Pair<SleepTimerState, Boolean> {
        if (!state.isActive || state.preset == SleepTimerPreset.END_OF_TRACK) {
            return state to false
        }
        val target = state.endAtEpochMs ?: return SleepTimerState() to false
        val remain = (target - nowEpochMs).coerceAtLeast(0L)
        return if (remain == 0L) {
            SleepTimerState() to true
        } else {
            state.copy(remainingMs = remain) to false
        }
    }

    fun shouldPauseOnTrackEnd(state: SleepTimerState): Boolean =
        state.preset == SleepTimerPreset.END_OF_TRACK
}

object OstSearchQuerySanitizer {
    private val BRACKETED_REGEX = Regex("""[\(（\[【「『].*?[\)）\]】」』]""")
    private val PREFIX_REGEX = Regex(
        """^(?:TV\s*动画|电视动画|动画|剧场版|OVA|OAD|OP\d*|ED\d*|IN\d*|OST|Original\s+Soundtrack|主题曲|片头曲|片尾曲|插曲|原声带)[\s:：\-·/]+""",
        RegexOption.IGNORE_CASE,
    )
    private val SUFFIX_NOISE_REGEX = Regex(
        """[\s\-·/]*(?:Original\s+Soundtrack|OST|Single|Album|TV\s*Size|Short\s*Ver\.?|Full\s*Ver\.?|OP\d*|ED\d*|主题曲|原声带|片头曲|片尾曲|单曲|专辑)$""",
        RegexOption.IGNORE_CASE,
    )
    private val MULTISPACE_REGEX = Regex("""\s+""")

    fun sanitizeCandidates(rawTitle: String, fallbackAnimeTitle: String = ""): List<String> {
        val out = linkedSetOf<String>()
        val trimmed = rawTitle.trim()
        if (trimmed.isNotEmpty()) {
            val stripped = cleanOnce(trimmed)
            if (stripped.isNotEmpty()) out += stripped
            val withoutBrackets = MULTISPACE_REGEX.replace(BRACKETED_REGEX.replace(trimmed, " "), " ").trim()
            if (withoutBrackets.isNotEmpty()) out += withoutBrackets
            out += trimmed
        }
        val animeClean = cleanOnce(fallbackAnimeTitle.trim())
        if (animeClean.isNotEmpty() && out.isEmpty()) {
            out += animeClean
        }
        return out.toList()
    }

    private fun cleanOnce(input: String): String {
        var cur = BRACKETED_REGEX.replace(input, " ")
        cur = PREFIX_REGEX.replace(cur, "")
        cur = SUFFIX_NOISE_REGEX.replace(cur, "")
        cur = cur.replace("「", " ").replace("」", " ").replace("『", " ").replace("』", " ")
        return MULTISPACE_REGEX.replace(cur, " ").trim()
    }
}
