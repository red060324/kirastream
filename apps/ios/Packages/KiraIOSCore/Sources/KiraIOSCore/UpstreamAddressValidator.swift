import Darwin
import Foundation

public enum ValidatedIPAddress: Equatable, Hashable, Sendable {
    case ipv4(String)
    case ipv6(String)

    public var literal: String {
        switch self {
        case .ipv4(let s), .ipv6(let s):
            return s
        }
    }
}

public enum UpstreamSecurityError: Error, LocalizedError, Equatable, Sendable {
    case invalidURL(String)
    case crlfInjectionDetected
    case blockedAddress(String)
    case dnsResolutionFailed(String)
    case tooManyRedirects(Int)
    case tlsVerificationFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let msg): return "非法上游地址: \(msg)"
        case .crlfInjectionDetected: return "拒绝包含非法换行符的请求头或路径"
        case .blockedAddress(let reason): return "安全策略拦截受限目标地址: \(reason)"
        case .dnsResolutionFailed(let host): return "域名解析失败: \(host)"
        case .tooManyRedirects(let count): return "重定向次数超过上限 (\(count))"
        case .tlsVerificationFailed(let msg): return "TLS 证书校验失败: \(msg)"
        }
    }
}

/// Resolves and validates EVERY IP address returned for an upstream host to prevent
/// SSRF, loopback self-calls, dual-record bypasses, NAT64 embedded IPv4, and DNS rebinding.
public protocol UpstreamAddressValidating: Sendable {
    func resolveAndValidate(host: String, port: UInt16) throws -> [ValidatedIPAddress]
}

public final class DefaultUpstreamAddressValidator: UpstreamAddressValidating, @unchecked Sendable {
    private let proxyPortProvider: @Sendable () -> UInt16
    private let dnsResolver: @Sendable (String) throws -> [ValidatedIPAddress]

    public init(
        proxyPortProvider: @escaping @Sendable () -> UInt16 = { 0 },
        dnsResolver: (@Sendable (String) throws -> [ValidatedIPAddress])? = nil
    ) {
        self.proxyPortProvider = proxyPortProvider
        self.dnsResolver = dnsResolver ?? { try Self.systemResolve(host: $0) }
    }

    public func resolveAndValidate(host: String, port: UInt16) throws -> [ValidatedIPAddress] {
        let cleaned = Self.stripIPv6Brackets(host.trimmingCharacters(in: .whitespacesAndNewlines)).lowercased()
        guard !cleaned.isEmpty else {
            throw UpstreamSecurityError.invalidURL("空主机名")
        }
        if Self.hasCRLFOrNull(cleaned) {
            throw UpstreamSecurityError.crlfInjectionDetected
        }
        if cleaned == "localhost" || cleaned.hasSuffix(".localhost") || cleaned.hasSuffix(".local") {
            throw UpstreamSecurityError.blockedAddress(cleaned)
        }
        let proxyPort = proxyPortProvider()
        if proxyPort != 0 && port == proxyPort && (cleaned == "127.0.0.1" || cleaned == "::1" || cleaned == "0.0.0.0") {
            throw UpstreamSecurityError.blockedAddress("proxy self port \(port)")
        }

        let resolved: [ValidatedIPAddress]
        if let literal = Self.parseLiteralIP(cleaned) {
            resolved = [literal]
        } else {
            resolved = try dnsResolver(cleaned)
        }

        guard !resolved.isEmpty else {
            throw UpstreamSecurityError.dnsResolutionFailed(cleaned)
        }

        // Validate ALL returned addresses so dual-record [publicIP, 127.0.0.1] cannot slip past.
        for addr in resolved {
            if Self.isRestricted(addr) {
                throw UpstreamSecurityError.blockedAddress(addr.literal)
            }
            if proxyPort != 0 && port == proxyPort && Self.isLoopback(addr) {
                throw UpstreamSecurityError.blockedAddress("proxy self port \(port)")
            }
        }
        return resolved
    }

    public static func hasCRLFOrNull(_ raw: String) -> Bool {
        raw.utf8.contains { $0 == 0x0D || $0 == 0x0A || $0 == 0x00 }
    }

    public static func validateUrlSyntax(_ raw: String) throws -> URL {
        if hasCRLFOrNull(raw) {
            throw UpstreamSecurityError.crlfInjectionDetected
        }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty else {
            throw UpstreamSecurityError.invalidURL(trimmed)
        }
        if url.user != nil || url.password != nil {
            throw UpstreamSecurityError.invalidURL("禁止包含 userinfo 凭据")
        }
        return url
    }

    public static func validateHeaderPair(name: String, value: String) throws {
        if name.isEmpty || name.contains(":") || hasCRLFOrNull(name) || hasCRLFOrNull(value) {
            throw UpstreamSecurityError.crlfInjectionDetected
        }
    }

    public static func isRestricted(_ address: ValidatedIPAddress) -> Bool {
        switch address {
        case .ipv4(let literal):
            guard let bytes = parseIPv4Bytes(literal) else { return true }
            return isRestrictedIPv4(bytes)
        case .ipv6(let literal):
            guard let bytes = parseIPv6Bytes(literal) else { return true }
            return isRestrictedIPv6(bytes)
        }
    }

    public static func isLoopback(_ address: ValidatedIPAddress) -> Bool {
        switch address {
        case .ipv4(let literal):
            guard let b = parseIPv4Bytes(literal) else { return false }
            return b.0 == 127
        case .ipv6(let literal):
            guard let b = parseIPv6Bytes(literal), b.count == 16 else { return false }
            return b.prefix(15).allSatisfy { $0 == 0 } && b[15] == 1
        }
    }

    public static func isRestrictedIPv4(_ b: (UInt8, UInt8, UInt8, UInt8)) -> Bool {
        switch b.0 {
        case 0: return true                                    // 0.0.0.0/8 (this host)
        case 10: return true                                   // 10.0.0.0/8 (RFC1918)
        case 100: return (b.1 & 0xC0) == 64                    // 100.64.0.0/10 (CGNAT RFC6598)
        case 127: return true                                  // 127.0.0.0/8 (loopback)
        case 169: return b.1 == 254                            // 169.254.0.0/16 (link-local / metadata)
        case 172: return b.1 >= 16 && b.1 <= 31                // 172.16.0.0/12 (RFC1918)
        case 192:
            if b.1 == 168 { return true }                      // 192.168.0.0/16 (RFC1918)
            if b.1 == 0 && (b.2 == 0 || b.2 == 2) { return true } // 192.0.0.0/24, 192.0.2.0/24
            return false
        case 198:
            if b.1 == 18 || b.1 == 19 { return true }          // 198.18.0.0/15 (benchmark)
            if b.1 == 51 && b.2 == 100 { return true }         // 198.51.100.0/24 (TEST-NET-2)
            return false
        case 203: return b.1 == 0 && b.2 == 113                // 203.0.113.0/24 (TEST-NET-3)
        case 224...255: return true                            // Multicast + Reserved + Broadcast
        default: return false
        }
    }

    public static func isRestrictedIPv6(_ b: [UInt8]) -> Bool {
        guard b.count == 16 else { return true }
        // :: unspecified or ::1 loopback
        if b.prefix(15).allSatisfy({ $0 == 0 }) && (b[15] == 0 || b[15] == 1) {
            return true
        }
        // fc00::/7 Unique Local Address (ULA)
        if (b[0] & 0xFE) == 0xFC { return true }
        // fe80::/10 Link-local, fec0::/10 deprecated site-local
        if b[0] == 0xFE && (b[1] & 0xC0) == 0x80 { return true }
        if b[0] == 0xFE && (b[1] & 0xC0) == 0xC0 { return true }
        // ff00::/8 Multicast
        if b[0] == 0xFF { return true }
        // ::ffff:0:0/96 IPv4-mapped IPv6 -> inspect embedded IPv4
        if b.prefix(10).allSatisfy({ $0 == 0 }) && b[10] == 0xFF && b[11] == 0xFF {
            return isRestrictedIPv4((b[12], b[13], b[14], b[15]))
        }
        // 64:ff9b::/96 (RFC 6052 Well-Known NAT64) -> inspect embedded IPv4
        if b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B &&
            b[4...11].allSatisfy({ $0 == 0 }) {
            return isRestrictedIPv4((b[12], b[13], b[14], b[15]))
        }
        // 64:ff9b:1::/48 (RFC 8215 Local-Use NAT64) -> inspect embedded IPv4
        if b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B &&
            b[4] == 0x00 && b[5] == 0x01 {
            return isRestrictedIPv4((b[12], b[13], b[14], b[15]))
        }
        // 2002::/16 6to4 -> inspect embedded IPv4 in bytes 2..5
        if b[0] == 0x20 && b[1] == 0x02 {
            return isRestrictedIPv4((b[2], b[3], b[4], b[5]))
        }
        // 2001:db8::/32 documentation
        if b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0D && b[3] == 0xB8 {
            return true
        }
        return false
    }

    public static func systemResolve(host: String) throws -> [ValidatedIPAddress] {
        var hints = addrinfo()
        hints.ai_family = AF_UNSPEC
        hints.ai_socktype = SOCK_STREAM
        var resultPtr: UnsafeMutablePointer<addrinfo>?
        let status = getaddrinfo(host, nil, &hints, &resultPtr)
        guard status == 0, let first = resultPtr else {
            throw UpstreamSecurityError.dnsResolutionFailed(host)
        }
        defer { freeaddrinfo(first) }

        var results: [ValidatedIPAddress] = []
        var seen = Set<ValidatedIPAddress>()
        var current: UnsafeMutablePointer<addrinfo>? = first
        while let ptr = current {
            let info = ptr.pointee
            if info.ai_family == AF_INET, let sa = info.ai_addr {
                var sin = sockaddr_in()
                memcpy(&sin, sa, MemoryLayout<sockaddr_in>.size)
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addr = sin.sin_addr
                if inet_ntop(AF_INET, &addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil {
                    let ip = ValidatedIPAddress.ipv4(String(cString: buf))
                    if seen.insert(ip).inserted { results.append(ip) }
                }
            } else if info.ai_family == AF_INET6, let sa = info.ai_addr {
                var sin6 = sockaddr_in6()
                memcpy(&sin6, sa, MemoryLayout<sockaddr_in6>.size)
                var buf = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
                var addr6 = sin6.sin6_addr
                if inet_ntop(AF_INET6, &addr6, &buf, socklen_t(INET6_ADDRSTRLEN)) != nil {
                    let ip = ValidatedIPAddress.ipv6(String(cString: buf))
                    if seen.insert(ip).inserted { results.append(ip) }
                }
            }
            current = info.ai_next
        }
        return results
    }

    public static func parseLiteralIP(_ host: String) -> ValidatedIPAddress? {
        let clean = stripIPv6Brackets(host)
        var in4 = in_addr()
        if inet_pton(AF_INET, clean, &in4) == 1 {
            return .ipv4(clean)
        }
        var in6 = in6_addr()
        if inet_pton(AF_INET6, clean, &in6) == 1 {
            return .ipv6(clean)
        }
        return nil
    }

    private static func stripIPv6Brackets(_ host: String) -> String {
        if host.hasPrefix("[") && host.hasSuffix("]") {
            return String(host.dropFirst().dropLast())
        }
        return host
    }

    private static func parseIPv4Bytes(_ literal: String) -> (UInt8, UInt8, UInt8, UInt8)? {
        var addr = in_addr()
        guard inet_pton(AF_INET, literal, &addr) == 1 else { return nil }
        let raw = UInt32(bigEndian: addr.s_addr)
        return (
            UInt8((raw >> 24) & 0xFF),
            UInt8((raw >> 16) & 0xFF),
            UInt8((raw >> 8) & 0xFF),
            UInt8(raw & 0xFF)
        )
    }

    private static func parseIPv6Bytes(_ literal: String) -> [UInt8]? {
        var addr = in6_addr()
        guard inet_pton(AF_INET6, literal, &addr) == 1 else { return nil }
        return withUnsafeBytes(of: &addr) { Array($0) }
    }
}
