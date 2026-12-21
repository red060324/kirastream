package io.github.red060324.kirastream.data.rule

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun sameQueryPage(expected: String, actual: String): Boolean {
    val url = expected.toHttpUrlOrNull() ?: return false
    val loaded = actual.toHttpUrlOrNull() ?: return false
    return url.newBuilder().fragment(null).build() == loaded.newBuilder().fragment(null).build()
}
