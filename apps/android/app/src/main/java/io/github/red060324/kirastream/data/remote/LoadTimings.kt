package io.github.red060324.kirastream.data.remote

import coil3.request.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Call
import java.io.IOException

object LoadTimings {
    val lines = MutableStateFlow<List<String>>(emptyList())
    fun add(line: String) = lines.update { (listOf(line) + it).take(40) }
    fun now() = System.nanoTime() / 1_000_000
}

class HttpTiming(private val label: String) : okhttp3.EventListener() {
    private var start = 0L
    private var queue = 0L
    private var first = 0L
    override fun callStart(call: Call) { start = LoadTimings.now() }
    override fun requestHeadersStart(call: Call) { queue = LoadTimings.now() - start }
    override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
        first = LoadTimings.now() - start
    }
    override fun callEnd(call: Call) {
        LoadTimings.add("$label 排队及连接 ${queue}ms · 响应头 ${first}ms · 完成 ${LoadTimings.now()-start}ms")
    }
    override fun callFailed(call: Call, ioe: IOException) {
        LoadTimings.add(label + if (call.isCanceled()) " 已取消" else " 请求失败")
    }
}

class PosterTiming : coil3.EventListener() {
    private val start = LoadTimings.now()
    private var decoding = 0L
    private var decoded = 0L
    override fun decodeStart(request: ImageRequest, decoder: coil3.decode.Decoder, options: Options) {
        decoding = LoadTimings.now()
    }
    override fun decodeEnd(request: ImageRequest, decoder: coil3.decode.Decoder, options: Options, result: coil3.decode.DecodeResult?) {
        decoded = LoadTimings.now() - decoding
    }
    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
        LoadTimings.add("图片 ${result.dataSource} · 解码 ${decoded}ms · 就绪 ${LoadTimings.now()-start}ms")
    }
}
