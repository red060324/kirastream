package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.formatClockTime
import io.github.red060324.kirastream.core.randomBytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/** Only controlled values enter the in-memory log, including on the failure path. */
enum class DiagnosticEvent(
    val stage: String,
    val label: String,
    val http: Boolean = false,
    val failed: Boolean = false,
) {
    Challenge("搜索", "需要网站验证", true),
    Hits("搜索", "找到结果", true),
    Empty("搜索", "无结果", true),
    ConnectionFailed("搜索", "连接失败", true, true),
    SearchError("搜索", "请求或解析失败", true, true),
    Chapters("选集", "已取得剧集", true),
    NoChapters("选集", "未找到剧集", true, true),
    ChapterError("选集", "获取剧集失败", true, true),
    Candidate("获取视频地址", "已取得候选地址，尚未确认播放"),
    NoCandidate("获取视频地址", "未取得候选地址", failed = true),
    TimedOut("获取视频地址", "客户端等待超时", failed = true),
    PageError("获取视频地址", "页面加载失败", failed = true),
    Loading("媒体加载", "正在读取媒体"),
    FirstFrame("画面", "已出帧"),
    MediaError("媒体加载", "媒体读取失败", true, true),
    ParseError("媒体解析", "媒体解析失败", true, true),
    DecodeError("解码", "画面解码失败", failed = true),
    PlayerError("播放", "播放失败，原因未确认", failed = true),
    RepositoryError("规则仓库", "拉取失败", true, true),
}

class DiagnosticOperation internal constructor(val id: Long, internal val generation: Long)

@ConsistentCopyVisibility
data class RuleDiagnosticEntry internal constructor(
    val heading: String,
    val summary: String,
    val failed: Boolean,
    val source: String,
    val operationId: Long?,
) {
    fun export(): String = "$heading\n$summary"
}

class DiagnosticTimeline {
    private val lock = PlatformLock()
    private var next = 0L
    private var generation = 0L
    private val state = MutableStateFlow<List<RuleDiagnosticEntry>>(emptyList())
    val entries = state.asStateFlow()

    // A short process-local alias, unrelated across launches. The original rule
    // name can contain user data and must not be retained or copied.
    private val aliasKey = randomBytes(32).toByteString()

    fun begin(): DiagnosticOperation = lock.withLock { DiagnosticOperation(++next, generation) }

    fun clear() = lock.withLock {
        generation++
        state.value = emptyList()
    }

    fun record(
        ruleName: String,
        event: DiagnosticEvent,
        operation: DiagnosticOperation?,
        status: Int = 0,
        durationMs: Long? = null,
    ) = lock.withLock {
        if (operation != null && operation.generation != generation) return@withLock
        val source = if (ruleName.isBlank()) {
            "本机"
        } else {
            val mac = ruleName.encodeUtf8().hmacSha256(aliasKey)
            "源 " + mac.substring(0, 3).hex().uppercase()
        }
        val heading = buildList {
            add(formatClockTime())
            add(source)
            if (operation != null) add("操作 #${operation.id}")
            add(event.stage)
            if (durationMs != null && durationMs >= 0) add("${durationMs}ms")
        }.joinToString(" · ")
        val prefix = if (event.http && status in 100..599) "HTTP $status · " else ""
        val entry = RuleDiagnosticEntry(heading, prefix + event.label, event.failed, source, operation?.id)
        state.value = (listOf(entry) + state.value).take(40)
    }
}
