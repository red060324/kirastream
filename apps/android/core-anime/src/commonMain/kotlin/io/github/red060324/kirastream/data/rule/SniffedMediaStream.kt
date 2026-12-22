package io.github.red060324.kirastream.data.rule

data class SniffedMediaStream(
    val streamUrl: String,
    val referer: String,
    val userAgent: String,
    val cookie: String? = null,
    val isHls: Boolean = false,
)
