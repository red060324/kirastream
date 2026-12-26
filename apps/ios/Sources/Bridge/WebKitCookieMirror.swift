import Foundation
import KiraIOSCore
import WebKit

/// Main-actor bidirectional cookie mirror between `ThreadSafeCookieJar` (read synchronously by
/// background Ktor / Kazumi rule coroutines without touching WebKit) and
/// `WKWebsiteDataStore.default().httpCookieStore`.
///
/// Uses RFC 6265 `Set-Cookie` parsing via `HTTPCookie.cookies(withResponseHeaderFields:for:)`
/// so `hostOnly` (omitted `Domain=`), `Secure`, and `HttpOnly` attributes survive round-trips intact.
@MainActor
public final class WebKitCookieMirror {
    public let cookieJar: ThreadSafeCookieJar
    private let cookieStore: WKHTTPCookieStore

    public convenience init(cookieJar: ThreadSafeCookieJar) {
        self.init(cookieJar: cookieJar, cookieStore: WKWebsiteDataStore.default().httpCookieStore)
    }

    public init(cookieJar: ThreadSafeCookieJar, cookieStore: WKHTTPCookieStore) {
        self.cookieJar = cookieJar
        self.cookieStore = cookieStore
    }

    /// Pushes all valid cookies from `ThreadSafeCookieJar` into `WKHTTPCookieStore`.
    /// Must be awaited BEFORE calling `WKWebView.load(_:)` for sniffing or site verification.
    public func syncToWebKit() async {
        let stored = cookieJar.allStructuredCookies()
        for cookie in stored {
            guard let originURL = cookie.originURL else { continue }
            let header = cookie.toRfc6265SetCookieHeader()
            let parsed = HTTPCookie.cookies(
                withResponseHeaderFields: ["Set-Cookie": header],
                for: originURL
            )
            for httpCookie in parsed {
                await setWebKitCookie(httpCookie)
            }
        }
    }

    /// Pulls all cookies from `WKHTTPCookieStore` into `ThreadSafeCookieJar`, preserving
    /// `hostOnly` (absence of leading dot in `HTTPCookie.domain`), `isSecure`, and `isHTTPOnly`.
    public func syncFromWebKit() async {
        await syncFromWebKit(ifCurrent: { true })
    }

    /// Cancellation can invalidate the verification page while WebKit fetches the cookies.
    func syncFromWebKit(ifCurrent: () -> Bool) async {
        let webCookies = await getAllWebKitCookies()
        guard ifCurrent() else { return }
        let mapped: [StoredCookie] = webCookies.compactMap { cookie in
            let rawDomain = cookie.domain.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !rawDomain.isEmpty, !cookie.name.isEmpty else { return nil }
            let hostOnly = !rawDomain.hasPrefix(".")
            let cleanDomain = hostOnly ? rawDomain.lowercased() : String(rawDomain.dropFirst()).lowercased()
            guard !cleanDomain.isEmpty else { return nil }
            return StoredCookie(
                name: cookie.name,
                value: cookie.value,
                domain: cleanDomain,
                hostOnly: hostOnly,
                path: cookie.path.isEmpty ? "/" : cookie.path,
                expiresAt: cookie.expiresDate,
                secure: cookie.isSecure,
                httpOnly: cookie.isHTTPOnly
            )
        }
        if !mapped.isEmpty {
            cookieJar.upsertStructuredCookies(mapped)
        }
    }

    /// Removes all cookies from `WKHTTPCookieStore` (useful for clean test teardown).
    public func clearWebKitCookies() async {
        let existing = await getAllWebKitCookies()
        for c in existing {
            await deleteWebKitCookie(c)
        }
    }

    private func setWebKitCookie(_ cookie: HTTPCookie) async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            cookieStore.setCookie(cookie) {
                cont.resume()
            }
        }
    }

    private func deleteWebKitCookie(_ cookie: HTTPCookie) async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            cookieStore.delete(cookie) {
                cont.resume()
            }
        }
    }

    private func getAllWebKitCookies() async -> [HTTPCookie] {
        await withCheckedContinuation { (cont: CheckedContinuation<[HTTPCookie], Never>) in
            cookieStore.getAllCookies { cookies in
                cont.resume(returning: cookies)
            }
        }
    }
}
