import Foundation

public struct StoredCookie: Equatable, Hashable, Sendable {
    public let name: String
    public let value: String
    public let domain: String      // lowercase, leading dot stripped
    public let hostOnly: Bool
    public let path: String
    public let expiresAt: Date?
    public let secure: Bool
    public let httpOnly: Bool

    public init(
        name: String,
        value: String,
        domain: String,
        hostOnly: Bool,
        path: String = "/",
        expiresAt: Date? = nil,
        secure: Bool = false,
        httpOnly: Bool = false
    ) {
        self.name = name
        self.value = value
        self.domain = domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        self.hostOnly = hostOnly
        self.path = path.hasPrefix("/") ? path : "/"
        self.expiresAt = expiresAt
        self.secure = secure
        self.httpOnly = httpOnly
    }

    /// Serializes as RFC 6265 `Set-Cookie` preserving `hostOnly` (omitting `Domain=` when `hostOnly == true`),
    /// `Secure`, and `HttpOnly` so `HTTPCookie.cookies(withResponseHeaderFields:for:)` faithfully reconstructs
    /// all three attributes without widening host-only scope or dropping `HttpOnly`.
    public func toRfc6265SetCookieHeader() -> String {
        var parts = ["\(name)=\(value)", "Path=\(path)"]
        if !hostOnly && !domain.isEmpty {
            parts.append("Domain=\(domain)")
        }
        if let exp = expiresAt {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.timeZone = TimeZone(secondsFromGMT: 0)
            formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"
            parts.append("Expires=\(formatter.string(from: exp))")
        }
        if secure {
            parts.append("Secure")
        }
        if httpOnly {
            parts.append("HttpOnly")
        }
        return parts.joined(separator: "; ")
    }

    /// Canonical origin URL for feeding into `HTTPCookie.cookies(withResponseHeaderFields:for:)`.
    public var originURL: URL? {
        let scheme = secure ? "https" : "http"
        return URL(string: "\(scheme)://\(domain)\(path)")
    }
}

/// Pure-Swift thread-safe Cookie & verified User-Agent store with strict RFC 6265
/// `hostOnly`, `Secure`, `HttpOnly`, path, and expiry semantics.
/// Zero WebKit dependency; safe for concurrent access from KMP Darwin/IO threads and Swift UI.
public final class ThreadSafeCookieJar: @unchecked Sendable {
    private let lock = NSLock()
    private var cookies: [StoredCookie] = []
    private static let userAgentsKey = "kira.verifiedUserAgents"
    private let userAgentDefaults: UserDefaults?
    private var verifiedUserAgents: [String: String]

    /// Persist only the verified browser identity. Cookies stay in the WebKit cookie store.
    public init(userAgentDefaults: UserDefaults? = nil) {
        self.userAgentDefaults = userAgentDefaults
        self.verifiedUserAgents = userAgentDefaults?.dictionary(forKey: Self.userAgentsKey) as? [String: String] ?? [:]
    }

    public func loadCookieHeader(for urlString: String, now: Date = Date()) -> String {
        guard let url = URL(string: urlString), let rawHost = url.host?.lowercased() else {
            return ""
        }
        let isHttps = url.scheme?.lowercased() == "https"
        let reqPath = url.path.isEmpty ? "/" : url.path

        lock.lock()
        defer { lock.unlock() }

        pruneExpiredUnlocked(now: now)
        let matching = cookies.filter { c in
            (!c.secure || isHttps) &&
            domainMatches(requestHost: rawHost, cookieDomain: c.domain, hostOnly: c.hostOnly) &&
            pathMatches(requestPath: reqPath, cookiePath: c.path)
        }
        guard !matching.isEmpty else { return "" }
        return matching.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
    }

    public func saveSetCookies(_ setCookieHeaders: [String], for urlString: String, now: Date = Date()) {
        guard let url = URL(string: urlString), let rawHost = url.host?.lowercased() else {
            return
        }
        let defaultPath = defaultCookiePath(from: url.path)

        lock.lock()
        defer { lock.unlock() }

        for header in setCookieHeaders {
            guard let parsed = parseSetCookie(header, requestHost: rawHost, defaultPath: defaultPath, now: now) else {
                continue
            }
            upsertUnlocked(parsed, now: now)
        }
        pruneExpiredUnlocked(now: now)
    }

    public func upsertStructuredCookies(_ incoming: [StoredCookie], now: Date = Date()) {
        lock.lock()
        defer { lock.unlock() }
        for cookie in incoming where !cookie.name.isEmpty && !cookie.domain.isEmpty {
            upsertUnlocked(cookie, now: now)
        }
        pruneExpiredUnlocked(now: now)
    }

    public func allStructuredCookies(now: Date = Date()) -> [StoredCookie] {
        lock.lock()
        defer { lock.unlock() }
        pruneExpiredUnlocked(now: now)
        return cookies
    }

    public func setVerifiedUserAgent(_ userAgent: String, for urlString: String) {
        guard let host = URL(string: urlString)?.host?.lowercased(), !host.isEmpty else { return }
        let trimmed = userAgent.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        lock.lock()
        verifiedUserAgents[host] = trimmed
        userAgentDefaults?.set(verifiedUserAgents, forKey: Self.userAgentsKey)
        lock.unlock()
    }

    public func getVerifiedUserAgent(for urlString: String) -> String? {
        guard let host = URL(string: urlString)?.host?.lowercased(), !host.isEmpty else { return nil }
        lock.lock()
        defer { lock.unlock() }
        return verifiedUserAgents[host]
    }

    public func clearAll() {
        lock.lock()
        cookies.removeAll()
        verifiedUserAgents.removeAll()
        userAgentDefaults?.removeObject(forKey: Self.userAgentsKey)
        lock.unlock()
    }

    // MARK: - RFC 6265 helpers

    private func upsertUnlocked(_ parsed: StoredCookie, now: Date) {
        cookies.removeAll { existing in
            existing.name == parsed.name &&
            existing.domain == parsed.domain &&
            existing.path == parsed.path &&
            existing.hostOnly == parsed.hostOnly
        }
        if let exp = parsed.expiresAt, exp <= now {
            return
        }
        cookies.append(parsed)
    }

    private func pruneExpiredUnlocked(now: Date) {
        cookies.removeAll { cookie in
            if let exp = cookie.expiresAt, exp <= now { return true }
            return false
        }
    }

    private func domainMatches(requestHost: String, cookieDomain: String, hostOnly: Bool) -> Bool {
        if hostOnly {
            return requestHost == cookieDomain
        }
        if requestHost == cookieDomain { return true }
        return requestHost.hasSuffix(".\(cookieDomain)")
    }

    private func pathMatches(requestPath: String, cookiePath: String) -> Bool {
        if requestPath == cookiePath { return true }
        if requestPath.hasPrefix(cookiePath) {
            if cookiePath.hasSuffix("/") { return true }
            let idx = requestPath.index(requestPath.startIndex, offsetBy: cookiePath.count)
            return idx < requestPath.endIndex && requestPath[idx] == "/"
        }
        return false
    }

    private func defaultCookiePath(from path: String) -> String {
        guard path.hasPrefix("/") else { return "/" }
        if let lastSlash = path.lastIndex(of: "/"), lastSlash != path.startIndex {
            return String(path[..<lastSlash])
        }
        return "/"
    }

    private func parseSetCookie(
        _ header: String,
        requestHost: String,
        defaultPath: String,
        now: Date
    ) -> StoredCookie? {
        let parts = header.split(separator: ";", omittingEmptySubsequences: true)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        guard let first = parts.first, let eq = first.firstIndex(of: "=") else { return nil }
        let name = String(first[..<eq]).trimmingCharacters(in: .whitespaces)
        let value = String(first[first.index(after: eq)...]).trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return nil }

        var domain = requestHost
        var hostOnly = true
        var path = defaultPath
        var expiresAt: Date?
        var secure = false
        var httpOnly = false

        for attr in parts.dropFirst() {
            if let attrEq = attr.firstIndex(of: "=") {
                let key = String(attr[..<attrEq]).trimmingCharacters(in: .whitespaces).lowercased()
                let val = String(attr[attr.index(after: attrEq)...]).trimmingCharacters(in: .whitespaces)
                switch key {
                case "domain":
                    let cleaned = val.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
                    if !cleaned.isEmpty && (requestHost == cleaned || requestHost.hasSuffix(".\(cleaned)")) {
                        domain = cleaned
                        hostOnly = false
                    } else if !cleaned.isEmpty {
                        // Reject cross-domain cookie injection
                        return nil
                    }
                case "path":
                    if val.hasPrefix("/") {
                        path = val
                    }
                case "max-age":
                    if let seconds = TimeInterval(val) {
                        expiresAt = now.addingTimeInterval(seconds)
                    }
                case "expires":
                    if expiresAt == nil, let parsedDate = parseHttpDate(val) {
                        expiresAt = parsedDate
                    }
                default:
                    break
                }
            } else {
                switch attr.lowercased() {
                case "secure":
                    secure = true
                case "httponly":
                    httpOnly = true
                default:
                    break
                }
            }
        }

        return StoredCookie(
            name: name,
            value: value,
            domain: domain,
            hostOnly: hostOnly,
            path: path,
            expiresAt: expiresAt,
            secure: secure,
            httpOnly: httpOnly
        )
    }

    private func parseHttpDate(_ raw: String) -> Date? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        for format in [
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE, dd-MMM-yyyy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        ] {
            formatter.dateFormat = format
            if let date = formatter.date(from: raw) {
                return date
            }
        }
        return nil
    }
}
