package io.github.red060324.kirastream.data.rule

import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only controlled values enter the in-memory log, including on the failure path. */
internal enum class DiagnosticEvent(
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

internal class DiagnosticTimeline {
    private var next = 0L
    private var generation = 0L
    private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val state = MutableStateFlow<List<RuleDiagnosticEntry>>(emptyList())
    val entries = state.asStateFlow()

    // A short process-local alias, unrelated across launches. The original rule
    // name can contain user data and must not be retained or copied.
    private val aliases = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, algorithm))
    }

    @Synchronized fun begin() = DiagnosticOperation(++next, generation)

    @Synchronized fun clear() {
        generation++
        state.value = emptyList()
    }

    @Synchronized fun record(
        ruleName: String,
        event: DiagnosticEvent,
        operation: DiagnosticOperation?,
        status: Int = 0,
        durationMs: Long? = null,
    ) {
        if (operation != null && operation.generation != generation) return
        val source = if (ruleName.isBlank()) "本机" else
            "源 " + aliases.doFinal(ruleName.toByteArray()).take(3).joinToString("") { "%02X".format(Locale.ROOT, it) }
        val heading = buildList {
            add(time.format(Date()))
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
