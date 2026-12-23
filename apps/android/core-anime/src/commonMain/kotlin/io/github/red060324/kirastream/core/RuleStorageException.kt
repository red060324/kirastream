package io.github.red060324.kirastream.core

class RuleStorageException(
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
