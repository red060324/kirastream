import Foundation

/// Pure-Swift thread-safe Cookie & verified User-Agent store with strict domain/path/expiry scoping.
/// Zero WKWebView dependency; safe for concurrent access from KMP Darwin/IO threads and Swift UI.
public final class ThreadSafeCookieJar: @unchecked Sendable {
    private struct StoredCookie {
        let name: String
        let value: String
        let domain: String      // lowercase, leading dot stripped
        let hostOnly: Bool
        let path: String
        let expiresAt: Date?
    }

    private let lock = NSLock()
    private var cookies: [StoredCookie] = []
    private var verifiedUserAgents: [String: String] = [:]

    public init() {}

    public func loadCookieHeader(for urlString: String, now: Date = Date()) -> String {
        guard let url = URL(string: urlString), let rawHost = url.host?.lowercased() else {
            return ""
        }
        let reqPath = url.path.isEmpty ? "/" : url.path

        lock.lock()
        defer { lock.unlock() }

        pruneExpiredUnlocked(now: now)
        let matching = cookies.filter { c in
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
            cookies.removeAll { existing in
                existing.name == parsed.name &&
                existing.domain == parsed.domain &&
                existing.path == parsed.path
            }
            if let exp = parsed.expiresAt, exp <= now {
                continue
            }
            cookies.append(parsed)
        }
        pruneExpiredUnlocked(now: now)
    }

    public func setVerifiedUserAgent(_ userAgent: String, for urlString: String) {
        guard let host = URL(string: urlString)?.host?.lowercased(), !host.isEmpty else { return }
        let trimmed = userAgent.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        lock.lock()
        verifiedUserAgents[host] = trimmed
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
        lock.unlock()
    }

    // MARK: - RFC 6265 helpers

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
            }
        }

        return StoredCookie(
            name: name,
            value: value,
            domain: domain,
            hostOnly: hostOnly,
            path: path,
            expiresAt: expiresAt
        )
    }

    private func parseHttpDate(_ raw: String) -> Date? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        for fmt in [
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd-MMM-yyyy HH:mm:ss zzz",
            "EEE, dd-MMM-yy HH:mm:ss zzz",
        ] {
            formatter.dateFormat = fmt
            if let date = formatter.date(from: raw) {
                return date
            }
        }
        return nil
    }
}
