package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.core.monotonicTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

object LoadTimings {
    val lines = MutableStateFlow<List<String>>(emptyList())
    fun add(line: String) = lines.update { (listOf(line) + it).take(40) }
    fun now(): Long = monotonicTimeMillis()
}
