package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.UrlUtils

fun sameQueryPage(expected: String, actual: String): Boolean {
    val url = UrlUtils.parseStrictHttpUrl(expected) ?: return false
    val loaded = UrlUtils.parseStrictHttpUrl(actual) ?: return false
    return url.canonicalWithoutFragment() == loaded.canonicalWithoutFragment()
}
