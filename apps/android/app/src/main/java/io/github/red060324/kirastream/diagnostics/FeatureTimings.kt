package io.github.red060324.kirastream.diagnostics

import android.os.SystemClock
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.core.metrics.OperationSample
import io.github.red060324.kirastream.core.metrics.OperationWindow

/** Only these labels cross the diagnostics boundary. Never accept a route, content ID or error text. */
enum class Feature(val label: String) {
    INTRO("首次引导"),
    HOME("首次打开推荐"),
    TAB_ANIME("切到番剧"),
    TAB_MUSIC("切到音乐"),
    TAB_LIBRARY("切到收藏"),
    TAB_PROFILE("切到我的"),
    DETAIL("番剧详情"),
    KEYWORD("关键词找番"),
    AI("AI 找番"),
    SONG_SEARCH("搜歌"),
    VIDEO("视频起播"),
    AUDIO("音乐起播");

    val playback get() = this == VIDEO || this == AUDIO

    fun resultLabel(result: OperationResult): String = when (result) {
        OperationResult.EMPTY -> "无结果"
        OperationResult.FAILURE -> "失败"
        OperationResult.INTERRUPTED -> "中断"
        OperationResult.UNCONFIRMED -> "未确认"
        OperationResult.SUCCESS -> when (this) {
            VIDEO -> "目标画面"
            AUDIO -> "已推进"
            TAB_ANIME, TAB_MUSIC, TAB_LIBRARY, TAB_PROFILE -> "切页首绘"
            else -> "已绘制"
        }
    }
}

data class ActivityStart(val startedMs: Long, val launcher: Boolean, val restored: Boolean)

class FeatureTimings(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val window = OperationWindow<Feature>(CAPACITY)
    private var firstActivity = true

    /** The very first Activity may have been restored or launched by a notification. */
    @Synchronized
    fun firstOpen(startedMs: Long, launcher: Boolean, restored: Boolean, onboarding: Boolean): Measurement? {
        if (!firstActivity) return null
        firstActivity = false
        if (!launcher || restored) return null
        return beginAt(if (onboarding) Feature.INTRO else Feature.HOME, startedMs)
    }

    fun begin(feature: Feature): Measurement? = readClock()?.let { beginAt(feature, it) }

    private fun beginAt(feature: Feature, startedMs: Long): Measurement =
        Measurement(feature, this, window.begin(feature, startedMs))

    internal fun finish(ticket: OperationWindow.Ticket<Feature>, result: OperationResult) {
        readClock()?.let { window.end(ticket, result, it) }
    }

    private fun readClock(): Long? = try {
        clock()
    } catch (_: RuntimeException) {
        null
    }

    fun snapshot(): List<OperationSample<Feature>> = window.snapshot()

    fun clear() = window.clear()

    companion object {
        const val CAPACITY = 100
    }
}

/** A handle belongs to exactly one request, independent of how many callbacks it produces. */
class Measurement internal constructor(
    val feature: Feature,
    private val owner: FeatureTimings,
    private val ticket: OperationWindow.Ticket<Feature>,
) {
    @Volatile
    private var ended = false

    fun finish(result: OperationResult) {
        if (ended) return
        synchronized(this) {
            if (ended) return
            ended = true
            owner.finish(ticket, result)
        }
    }

    fun interrupt() = finish(OperationResult.INTERRUPTED)
}
