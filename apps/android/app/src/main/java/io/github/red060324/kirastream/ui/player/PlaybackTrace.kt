package io.github.red060324.kirastream.ui.player

import kotlinx.coroutines.flow.MutableStateFlow

internal object PlaybackTrace {
    val records = MutableStateFlow<List<String>>(emptyList())
    private var current: String? = null
    private var startMs = 0L
    private var first: Long? = null
    private var status = ""
    private var cached = false

    @Synchronized fun cacheHit() { if (current != null) cached = true }
    private fun now() = System.nanoTime() / 1_000_000

    @Synchronized fun start(format: String, target: Long) {
        finish("已取消")
        current = "$format · ${playerClock(target)}"
        startMs = now()
        first = null
        cached = false
        status = ""
    }

    @Synchronized fun response(code: Int) {
        if (current != null) status = "HTTP $code"
    }

    @Synchronized fun bytes() {
        if (current != null && first == null) first = now()-startMs
    }

    @Synchronized fun finish(result: String) {
        val item = current ?: return
        val network = first?.let { "首读 ${it}ms" } ?: "未观测到网络首读"
        val cache = if (cached) " · 命中缓存" else ""
        records.value = (listOf("$item $status$cache · $network · $result ${now()-startMs}ms") + records.value).take(20)
        current = null
    }
}
