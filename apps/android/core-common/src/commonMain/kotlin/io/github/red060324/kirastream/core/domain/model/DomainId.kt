package io.github.red060324.kirastream.core.domain.model

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

/**
 * Open, business-agnostic domain identifier safe for file paths, DB keys, and preference prefixes.
 * Replaces closed domain enums so future vertical domain plugins require zero edits to `:core-common`.
 */
@Serializable
@JvmInline
value class DomainId(val value: String) {
    init {
        require(PATTERN.matches(value)) {
            "Invalid DomainId '$value': must match ${PATTERN.pattern}"
        }
    }

    companion object {
        private val PATTERN = Regex("^[a-z0-9_]+$")
    }
}
