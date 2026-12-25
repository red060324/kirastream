package io.github.red060324.kirastream.desktop.shared.proxy

import okhttp3.Dns
import okhttp3.HttpUrl
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path

class SsrfBlockedException(message: String) : IOException(message)

/**
 * Validates upstream URLs and DNS resolutions inside OkHttp's single-resolution [Dns] hook,
 * eliminating DNS Rebinding TOCTOU windows while allowing unit tests to inject a narrow allowlist
 * without any test-only production branches.
 */
interface UpstreamAddressValidator : Dns {
    @Throws(SsrfBlockedException::class)
    fun validateUrl(url: HttpUrl, proxyPort: Int)

    @Throws(SsrfBlockedException::class)
    fun validateAddress(address: InetAddress, port: Int, proxyPort: Int)

    companion object {
        fun isCrossOrigin(from: HttpUrl, to: HttpUrl): Boolean {
            val hostDiffers = !from.host.equals(to.host, ignoreCase = true)
            val portDiffers = from.port != to.port
            val schemeDowngrade = from.scheme.equals("https", ignoreCase = true) &&
                !to.scheme.equals("https", ignoreCase = true)
            return hostDiffers || portDiffers || schemeDowngrade
        }

        fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> =
            headers.filterKeys { key ->
                !key.equals("Cookie", ignoreCase = true) &&
                    !key.equals("Authorization", ignoreCase = true) &&
                    !key.equals("Proxy-Authorization", ignoreCase = true)
            }

        /**
         * Resolves [candidate] via [Path.toRealPath] and verifies it is strictly contained inside
         * at least one canonical root in [allowedRoots] (blocking `../`, UNC escapes, and symlinks
         * pointing outside allowed roots).
         */
        @Throws(SsrfBlockedException::class)
        fun validateLocalFile(candidate: Path, allowedRoots: List<Path>): Path {
            if (allowedRoots.isEmpty()) {
                throw SsrfBlockedException("未配置允许访问的本地媒体根目录")
            }
            val rawStr = candidate.toString()
            if (rawStr.startsWith("\\\\") || rawStr.startsWith("//")) {
                throw SsrfBlockedException("禁止访问 UNC 网络路径")
            }
            if (!Files.exists(candidate) || !Files.isRegularFile(candidate)) {
                throw SsrfBlockedException("本地媒体文件不存在或不可读")
            }
            val realCandidate = try {
                candidate.toRealPath()
            } catch (e: IOException) {
                throw SsrfBlockedException("无法解析本地媒体真实路径: ${e.message}")
            }
            val permitted = allowedRoots.any { root ->
                if (!Files.exists(root)) return@any false
                val realRoot = runCatching { root.toRealPath() }.getOrNull() ?: return@any false
                realCandidate.startsWith(realRoot)
            }
            if (!permitted) {
                throw SsrfBlockedException("本地文件路径超出允许的目录边界")
            }
            return realCandidate
        }
    }
}

/**
 * Production SSRF & DNS-rebinding validator mounted directly as OkHttp's [Dns].
 * Rejects non-http(s) schemes, proxy self-port, loopback, unspecified (`0.0.0.0/8`, `::`),
 * RFC1918 private ranges, CGNAT (`100.64.0.0/10`), link-local (`169.254.0.0/16`, `fe80::/10`),
 * multicast, IPv6 ULA (`fc00::/7`), and IPv4-mapped IPv6 encodings of any blocked range.
 */
class DefaultUpstreamAddressValidator(
    private val proxyPortProvider: () -> Int = { -1 },
    private val delegateDns: Dns = Dns.SYSTEM,
) : UpstreamAddressValidator {

    override fun validateUrl(url: HttpUrl, proxyPort: Int) {
        val scheme = url.scheme.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw SsrfBlockedException("仅允许 http/https 媒体地址（已拦截 $scheme）")
        }
        val host = url.host.trim().lowercase()
        if (host.isBlank()) {
            throw SsrfBlockedException("媒体地址缺少有效主机名")
        }
        if (host == "localhost" || host.endsWith(".localhost")) {
            throw SsrfBlockedException("已拒绝访问本机回环地址: $host")
        }
        if (proxyPort > 0 && url.port == proxyPort && isLoopbackHostnameOrLiteral(host)) {
            throw SsrfBlockedException("已拒绝代理自身端口自环访问")
        }
        // Check literal IP immediately before even issuing DNS lookup
        parseIpLiteralOrNull(host)?.let { addr ->
            validateAddress(addr, url.port, proxyPort)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val clean = hostname.trim().lowercase()
        if (clean == "localhost" || clean.endsWith(".localhost")) {
            throw SsrfBlockedException("已拒绝解析本机回环域名: $hostname")
        }
        val resolved = try {
            delegateDns.lookup(hostname)
        } catch (e: UnknownHostException) {
            throw e
        }
        if (resolved.isEmpty()) {
            throw UnknownHostException("未能解析主机名: $hostname")
        }
        val proxyPort = proxyPortProvider()
        for (addr in resolved) {
            validateAddress(addr, port = -1, proxyPort = proxyPort)
        }
        return resolved
    }

    override fun validateAddress(address: InetAddress, port: Int, proxyPort: Int) {
        if (isBlockedAddress(address)) {
            throw SsrfBlockedException("已拒绝访问受限私网或回环地址: ${address.hostAddress}")
        }
        if (proxyPort > 0 && port == proxyPort && address.isLoopbackAddress) {
            throw SsrfBlockedException("已拒绝代理自身端口自环访问")
        }
    }

    companion object {
        fun isBlockedAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val bytes = address.address
            return when (address) {
                is Inet4Address -> isBlockedIpv4(bytes)
                is Inet6Address -> isBlockedIpv6(bytes)
                else -> true
            }
        }

        private fun isBlockedIpv4(b: ByteArray): Boolean {
            if (b.size != 4) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return when {
                b0 == 0 -> true // 0.0.0.0/8 unspecified
                b0 == 10 -> true // 10.0.0.0/8 RFC1918
                b0 == 127 -> true // 127.0.0.0/8 loopback
                b0 == 100 && (b1 and 0xC0) == 64 -> true // 100.64.0.0/10 CGNAT
                b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local
                b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12 RFC1918
                b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 RFC1918
                b0 >= 224 -> true // multicast / reserved
                else -> false
            }
        }

        private fun isBlockedIpv6(b: ByteArray): Boolean {
            if (b.size != 16) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // fc00::/7 Unique Local Addresses (ULA)
            if ((b0 and 0xFE) == 0xFC) return true
            // fe80::/10 Link-Local
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
            // fec0::/10 deprecated Site-Local
            if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return true
            // ::ffff:0:0/96 IPv4-mapped IPv6
            val isV4Mapped = (0 until 10).all { b[it] == 0.toByte() } &&
                b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
            if (isV4Mapped) {
                return isBlockedIpv4(byteArrayOf(b[12], b[13], b[14], b[15]))
            }
            return false
        }

        private fun isLoopbackHostnameOrLiteral(host: String): Boolean {
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]") return true
            val parsed = parseIpLiteralOrNull(host) ?: return false
            return parsed.isLoopbackAddress
        }

        private fun parseIpLiteralOrNull(host: String): InetAddress? {
            val trimmed = host.removePrefix("[").removeSuffix("]")
            val looksIpv4 = trimmed.all { it in '0'..'9' || it == '.' } && trimmed.contains('.')
            val looksIpv6 = trimmed.contains(':')
            if (!looksIpv4 && !looksIpv6) return null
            return runCatching { InetAddress.getByName(trimmed) }.getOrNull()
        }
    }
}
