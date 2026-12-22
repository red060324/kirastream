package io.github.red060324.kirastream.core

interface KeyValueStore {
    fun getString(key: String, default: String? = null): String?
    fun putString(key: String, value: String)
    fun getInt(key: String, default: Int = 0): Int
    fun putInt(key: String, value: Int)
    fun getFloat(key: String, default: Float = 0f): Float
    fun putFloat(key: String, value: Float)
    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

interface PlatformCookieStore {
    fun loadCookieHeader(url: String): String?
    fun saveSetCookies(url: String, setCookieHeaders: List<String>)
    fun getVerifiedUserAgent(url: String): String?
    fun recordVerifiedUserAgent(url: String, userAgent: String)
}

object NoOpPlatformCookieStore : PlatformCookieStore {
    override fun loadCookieHeader(url: String): String? = null
    override fun saveSetCookies(url: String, setCookieHeaders: List<String>) = Unit
    override fun getVerifiedUserAgent(url: String): String? = null
    override fun recordVerifiedUserAgent(url: String, userAgent: String) = Unit
}
