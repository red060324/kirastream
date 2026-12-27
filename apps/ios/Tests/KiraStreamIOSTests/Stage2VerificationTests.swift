import Foundation
import KiraIOSCore
import KiraStreamKit
import Network
import SwiftUI
import UIKit
import WebKit
import XCTest
@testable import KiraStreamIOS

@MainActor
extension Stage2TestCase {
    func activeHost() throws -> UIView {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        let window = try XCTUnwrap(windows.first(where: \.isKeyWindow) ?? windows.first { !$0.isHidden })
        let parent = try XCTUnwrap(window.rootViewController)
        let host = UIView(frame: CGRect(x: 0, y: 0, width: 320, height: 480))
        parent.view.addSubview(host)
        return host
    }

    func attach(_ view: AnyView, in host: UIView) throws -> UIHostingController<AnyView> {
        let parent = try XCTUnwrap(host.window?.rootViewController)
        let hosting = UIHostingController(rootView: view)
        parent.addChild(hosting)
        hosting.view.frame = host.bounds
        host.addSubview(hosting.view)
        hosting.didMove(toParent: parent)
        return hosting
    }

    func detach(_ hosting: UIHostingController<AnyView>) {
        hosting.willMove(toParent: nil)
        hosting.view.removeFromSuperview()
        hosting.removeFromParent()
    }

    func findView<T: UIView>(_ type: T.Type, in view: UIView) -> T? {
        if let result = view as? T { return result }
        for child in view.subviews {
            if let result = findView(type, in: child) { return result }
        }
        return nil
    }
}

/// Keep transient SwiftUI values and strong page references out of the awaiting test.
@MainActor
private final class VerificationSheetMount {
    private var hosting: UIHostingController<AnyView>?
    private(set) weak var page: WKWebView?
    private(set) var cancellations = 0

    func mount(in host: UIView, using test: Stage2TestCase, container: KiraIOSContainer, rule: KazumiRule) throws {
        try autoreleasepool {
            let sheet = SiteVerificationSheet(container: container, rule: rule, keyword: "Frieren") { [weak self] outcome in
                guard case .cancelled = outcome else { return XCTFail("Unexpected verification result") }
                self?.cancellations += 1
            }
            hosting = try test.attach(AnyView(sheet), in: host)
        }
    }

    func hasVisiblePage(using test: Stage2TestCase) -> Bool {
        autoreleasepool {
            guard let hosting else { return false }
            page = test.findView(WKWebView.self, in: hosting.view)
            return page?.window != nil
        }
    }

    func removeSheet() {
        autoreleasepool { hosting?.rootView = AnyView(EmptyView()) }
    }

    func unmount(using test: Stage2TestCase) {
        autoreleasepool {
            if let hosting { test.detach(hosting) }
            hosting = nil
        }
    }
}

@MainActor
final class Stage2VerificationTests: Stage2TestCase {
    // MARK: - V-7.a, V-8.a, V-8.b, V-9.a: WKWebView Sniffer, CookieMirror, VerificationSheet & Dealloc

    func testV8CookieMirrorAndMediaScope() async throws {
        let container = makeContainer()

        // 1. V-8.b: WebKitCookieMirror hostOnly / Secure / HttpOnly round-trip + 16 concurrent background reads!
        await container.cookieMirror.clearWebKitCookies()
        container.cookieJar.clearAll()
        container.cookieJar.saveSetCookies(
            [
                "cf_host=H99; Path=/; Secure; HttpOnly",
                "shared_dom=D77; Domain=example.com; Path=/",
            ],
            for: "https://a.example.com/search"
        )
        await container.cookieMirror.syncToWebKit()
        container.cookieJar.clearAll()
        await container.cookieMirror.syncFromWebKit()

        XCTAssertTrue(container.cookieJar.loadCookieHeader(for: "https://a.example.com/q").contains("cf_host=H99"))
        XCTAssertFalse(container.cookieJar.loadCookieHeader(for: "https://sub.a.example.com/q").contains("cf_host=H99"))
        XCTAssertFalse(container.cookieJar.loadCookieHeader(for: "http://a.example.com/q").contains("cf_host=H99"))
        XCTAssertTrue(container.cookieJar.loadCookieHeader(for: "https://sub.a.example.com/q").contains("shared_dom=D77"))
        let restoredHost = try XCTUnwrap(container.cookieJar.allStructuredCookies().first { $0.name == "cf_host" })
        XCTAssertTrue(restoredHost.hostOnly && restoredHost.secure && restoredHost.httpOnly)

        // 16 concurrent background threads reading cookieStore MUST NOT deadlock main thread!
        let cookieStore = container.facade.cookieStore
        let started = Date()
        await withTaskGroup(of: Bool.self) { group in
            for _ in 0..<16 {
                group.addTask {
                    for _ in 0..<25 {
                        let hdr = cookieStore.loadCookieHeader(url: "https://a.example.com/q") ?? ""
                        if !hdr.contains("cf_host=H99") { return false }
                    }
                    return true
                }
            }
            await container.cookieMirror.syncFromWebKit()
            for await ok in group {
                XCTAssertTrue(ok)
            }
        }

        XCTAssertLessThan(Date().timeIntervalSince(started), 10)
        let sniffer = container.streamSniffer
        let sameHost = try await sniffer.sniff(episodePageUrl: "https://a.example.com/media.mp4")
        XCTAssertTrue(sameHost.headers["Cookie"]?.contains("cf_host=H99") == true)
        for target in ["http://a.example.com/media.mp4", "https://sub.a.example.com/media.mp4", "https://cdn.example.org/media.mp4"] {
            let encoded = try XCTUnwrap(target.addingPercentEncoding(withAllowedCharacters: .alphanumerics))
            let stream = try await sniffer.sniff(episodePageUrl: "https://a.example.com/watch?url=\(encoded)")
            XCTAssertEqual(stream.streamUrl, target)
            XCTAssertFalse(stream.headers["Cookie"]?.contains("cf_host=H99") == true)
        }
        await container.cookieMirror.clearWebKitCookies()
    }

    private func mount(_ controller: SiteVerificationSessionController, in host: UIView) throws {
        let webView = try XCTUnwrap(controller.webView)
        webView.frame = host.bounds
        host.addSubview(webView)
        XCTAssertTrue(webView.configuration.userContentController.userScripts.isEmpty)
        XCTAssertNotNil(webView.window)
    }

    func testV7V8V9SnifferAndSessionIsolation() async throws {
        let container = makeContainer()
        // 2. V-7.a & V-8.a & V-9.a: Hidden WKWebViewStreamSniffer config, mounting, iframe/video/POST-m3u8 & nonce isolation
        let mockServer = try SimMockHttpServer { req in
            switch req.path {
            case "/watch_iframe":
                let html = """
                <html><body>
                <iframe src="https://embed.example.com/p?url=https%3A%2F%2Fcdn.example.com%2Fep1%2Findex.m3u8"></iframe>
                </body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/watch_video":
                let html = """
                <html><body><video src="https://cdn.example.com/direct_ep2.mp4"></video></body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/watch_post_m3u8":
                let html = """
                <html><body><script>
                fetch('/api/playlist', { method: 'POST' });
                </script></body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/api/playlist":
                let m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:2.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
                return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(m3u8.utf8))
            default:
                return .init(headers: ["Content-Type": "text/html"], body: Data("<html><body>blank</body></html>".utf8))
            }
        }
        defer { mockServer.stop() }
        let hostView = try activeHost()
        defer { hostView.removeFromSuperview() }
        container.streamSniffer.setHostContainerView(hostView)

        let iframeStream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_iframe",
            timeoutSeconds: 15.0
        )
        XCTAssertEqual(iframeStream.streamUrl, "https://cdn.example.com/ep1/index.m3u8")
        XCTAssertTrue(iframeStream.isHls)
        let cfg = try XCTUnwrap(container.streamSniffer.lastConfigSnapshot)
        XCTAssertEqual(cfg.mediaTypesRequiringUserActionForPlayback, .all)
        XCTAssertFalse(cfg.allowsInlineMediaPlayback)
        XCTAssertTrue(cfg.hadSuperviewDuringSniff)
        XCTAssertEqual(cfg.frameDuringSniff, CGRect(x: 0, y: 0, width: 1, height: 1))
        XCTAssertFalse(cfg.userInteractionEnabledDuringSniff)
        XCTAssertTrue(hostView.subviews.isEmpty, "Sniffer WebView must be removed from superview after hit")

        let videoStream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_video",
            timeoutSeconds: 10.0
        )
        XCTAssertEqual(videoStream.streamUrl, "https://cdn.example.com/direct_ep2.mp4")

        let postM3u8Stream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_post_m3u8",
            timeoutSeconds: 10.0
        )
        XCTAssertTrue(postM3u8Stream.isHls)
        XCTAssertTrue(postM3u8Stream.isLocalManifestFile)

        XCTAssertNil(postM3u8Stream.headers["Cookie"])
        let sniffer = container.streamSniffer
        let first = Task { try await sniffer.sniff(episodePageUrl: "http://127.0.0.1:\(mockServer.port)/a") }
        let firstMounted = await waitUntil { sniffer.activeSessionNonce != nil }
        XCTAssertTrue(firstMounted)
        let oldNonce = try XCTUnwrap(sniffer.activeSessionNonce)
        let second = Task { try await sniffer.sniff(episodePageUrl: "http://127.0.0.1:\(mockServer.port)/b") }
        let secondMounted = await waitUntil { sniffer.activeSessionNonce != nil && sniffer.activeSessionNonce != oldNonce }
        XCTAssertTrue(secondMounted)
        let nextNonce = try XCTUnwrap(sniffer.activeSessionNonce)
        do {
            _ = try await first.value
            XCTFail("The previous episode must be cancelled")
        } catch let error as StreamSniffError {
            XCTAssertEqual(error, .cancelled)
        }
        sniffer.handleScriptMessageBody(["nonce": oldNonce, "kind": "url", "url": "https://stale.example.com/old.m3u8"])
        XCTAssertEqual(sniffer.activeSessionNonce, nextNonce)
        sniffer.handleScriptMessageBody(["nonce": nextNonce, "kind": "url", "url": "https://cdn.example.com/new.m3u8"])
        let latest = try await second.value
        XCTAssertEqual(latest.streamUrl, "https://cdn.example.com/new.m3u8")

        // Hidden sniffer short timeout -> StreamSniffError.timeout + zero WebView leak (`V-9.a`)
        do {
            _ = try await container.streamSniffer.sniff(
                episodePageUrl: "http://127.0.0.1:\(mockServer.port)/blank_no_video",
                timeoutSeconds: 0.4
            )
            XCTFail("Expected StreamSniffError.timeout on blank page")
        } catch let err as StreamSniffError {
            XCTAssertEqual(err, .timeout)
        }

        // Verify strict OS TLS validation: sniffer navigationDelegate MUST return .performDefaultHandling, NEVER .useCredential (`V-9.a`)
        let fakeChallenge = URLAuthenticationChallenge()
        var snifferDisposition: URLSession.AuthChallengeDisposition?
        var snifferCred: URLCredential?
        let dummyWV = WKWebView(frame: .zero)
        container.streamSniffer.webView(dummyWV, didReceive: fakeChallenge) { disp, cred in
            snifferDisposition = disp
            snifferCred = cred
        }
        XCTAssertEqual(snifferDisposition, .performDefaultHandling)
        XCTAssertNil(snifferCred)

        let released = await waitUntil { container.streamSniffer.lastCreatedWebView == nil }
        XCTAssertTrue(released)
        XCTAssertTrue(hostView.subviews.isEmpty)
    }

    private static let resultHTML = """
        <html><body><div class="card"><a class="title" href="/detail/frieren">葬送的芙莉莲</a></div></body></html>
        """

    private func rule(origin: String, path: String, post: Bool = false) throws -> KazumiRule {
        // Distinct hosts make both verified User-Agent writes independently observable.
        let json = """
        {
          "name": "VerifySite",
          "version": "1.0",
          "useWebview": true,
          "usePost": \(post),
          "userAgent": "KiraVerifyUA/2.0",
          "baseURL": "https://base.example.org",
          "searchURL": "\(origin)/\(path)?wd=@keyword",
          "searchList": "//div[@class='card']",
          "searchName": ".//a[@class='title']",
          "searchResult": ".//a[@class='title']/@href",
          "chapterResult": "//a",
          "antiCrawlerConfig": {
            "enabled": true,
            "captchaDetectType": "2",
            "captchaDetectValue": "Verify you are human"
          }
        }
        """
        return try XCTUnwrap(KazumiRuleParser.shared.parseMany(rawInput: json).first)
    }

    func testV7GetRequiresMatchingLoadedPageAndCommitsOnce() async throws {
        let container = makeContainer()
        await container.cookieMirror.clearWebKitCookies()
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let results = Self.resultHTML
        let server = try SimMockHttpServer { request in
            let headers = ["Content-Type": "text/html; charset=utf-8"]
            switch request.path {
            case "/challenge?wd=Frieren":
                let challenge = "<html><body>Verify you are human</body></html>"
                return .init(status: 403, headers: headers, body: Data(challenge.utf8))
            case "/blank?wd=Frieren":
                return .init(headers: headers, body: Data("<html><body></body></html>".utf8))
            default:
                return .init(headers: ["Content-Type": "text/html; charset=utf-8", "Set-Cookie": "get_verified=1; Path=/; HttpOnly"],
                             body: Data(results.utf8))
            }
        }
        defer { server.stop() }
        let origin = "http://127.0.0.1:\(server.port)"
        let challengeRule = try rule(origin: origin, path: "challenge")
        let outcome = try await container.facade.searchRuleCandidatesResult(rule: challengeRule, keyword: "Frieren")
        XCTAssertEqual(outcome.status, .verificationRequired)
        for path in ["challenge", "blank"] {
            let testRule = try rule(origin: origin, path: path)
            var count = 0
            let session = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                             rule: testRule, keyword: "Frieren") { _ in count += 1 }
            session.start()
            try mount(session, in: host)
            let loaded = await waitUntil(timeout: 18) {
                !session.isLoading && session.webView?.url?.absoluteString == session.targetUrl
            }
            XCTAssertTrue(loaded, "\(path) must finish before checking a negative result: \(session.loadErrorMessage ?? "no error")")
            await session.attemptHarvestOnce()
            XCTAssertEqual(session.harvestCommitCount, 0)
            XCTAssertEqual(count, 0)
            if path == "blank" {
                let other = try XCTUnwrap(URL(string: "\(origin)/blank?wd=Other"))
                session.webView?.load(URLRequest(url: other))
                let otherLoaded = await waitUntil(timeout: 18) {
                    session.webView?.url == other && !session.isLoading && session.webView?.isLoading == false
                }
                XCTAssertTrue(otherLoaded)
                await session.attemptHarvestOnce()
                XCTAssertEqual(session.harvestCommitCount, 0, "Real results for another query must be ignored")
                XCTAssertEqual(count, 0)
            }
            session.cancelAndTeardown()
        }
        await container.cookieMirror.clearWebKitCookies()
        container.cookieJar.clearAll()
        let testRule = try rule(origin: origin, path: "search")
        let target = container.facade.buildVerificationTargetUrl(rule: testRule, keyword: "Frieren")
        var callbacks = 0
        var hits: [RuleSearchHit] = []
        let session = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                         rule: testRule, keyword: "Frieren") { outcome in
            callbacks += 1
            guard case .harvested(let values) = outcome else { return XCTFail("Expected a GET result") }
            hits = values
            XCTAssertTrue(container.cookieJar.loadCookieHeader(for: target).contains("get_verified=1"))
            XCTAssertEqual(container.cookieJar.getVerifiedUserAgent(for: target), "KiraVerifyUA/2.0")
            XCTAssertEqual(container.cookieJar.getVerifiedUserAgent(for: testRule.baseURL), "KiraVerifyUA/2.0")
        }
        session.start()
        defer { session.cancelAndTeardown() }
        try mount(session, in: host)
        weak var original = session.webView
        let requested = await waitUntil(timeout: 16) {
            server.requestCount(pathPrefix: "/search?wd=Frieren") > 0 || session.loadErrorMessage != nil
        }
        let settled = await waitUntil(timeout: 16) { callbacks > 0 || session.loadErrorMessage != nil }
        XCTAssertTrue(requested && settled, "requests=\(server.requests.map(\.path)), loading=\(session.isLoading), hits=\(session.harvestCommitCount)")
        XCTAssertNil(session.loadErrorMessage)
        await session.attemptHarvestOnce()
        session.submitManualCompletion()
        XCTAssertEqual(callbacks, 1)
        XCTAssertEqual(session.harvestCommitCount, 1)
        XCTAssertEqual(hits.map(\.title), ["葬送的芙莉莲"])
        XCTAssertNil(session.webView)
        XCTAssertTrue(host.subviews.isEmpty)
        let released = await waitUntil { original == nil }
        XCTAssertTrue(released, "WebKit retained the GET view after the session finished")
    }

    func testV7PostWaitsForCookiesAndHandlesSearchResults() async throws {
        let container = makeContainer()
        await container.cookieMirror.clearWebKitCookies()
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let server = try SimMockHttpServer { request in
            let headers = ["Content-Type": "text/html; charset=utf-8"]
            if request.method == "GET" {
                return .init(headers: ["Content-Type": "text/html; charset=utf-8", "Set-Cookie": "post_verified=1; Path=/; HttpOnly"],
                             body: Data("<html><body>Manual verification</body></html>".utf8))
            }
            switch request.path {
            case "/challenge":
                let challenge = "<html><body>Verify you are human</body></html>"
                return .init(status: 403, headers: headers, body: Data(challenge.utf8))
            case "/empty": return .init(headers: headers, body: Data("<html><body>No hits</body></html>".utf8))
            default: return .init(status: 500, headers: headers)
            }
        }
        defer { server.stop() }
        let origin = "http://127.0.0.1:\(server.port)"
        let post = try rule(origin: origin, path: "challenge", post: true)
        var manualCallbacks = 0
        let session = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                         rule: post, keyword: "Frieren") { outcome in
            guard case .manualReSearch = outcome else { return XCTFail("Expected a manual retry") }
            XCTAssertTrue(container.cookieJar.loadCookieHeader(for: origin).contains("post_verified=1"))
            XCTAssertEqual(container.cookieJar.getVerifiedUserAgent(for: origin), "KiraVerifyUA/2.0")
            XCTAssertEqual(container.cookieJar.getVerifiedUserAgent(for: post.baseURL), "KiraVerifyUA/2.0")
            manualCallbacks += 1
        }
        XCTAssertFalse(session.canAutoHarvest)
        session.start()
        defer { session.cancelAndTeardown() }
        try mount(session, in: host)
        let loaded = await waitUntil(timeout: 18) { !session.isLoading }
        XCTAssertTrue(loaded)
        XCTAssertNil(session.loadErrorMessage)
        XCTAssertEqual(manualCallbacks, 0)
        session.submitManualCompletion()
        session.submitManualCompletion()
        let completed = await waitUntil(timeout: 8) { manualCallbacks > 0 }
        XCTAssertTrue(completed)
        XCTAssertEqual(manualCallbacks, 1)
        XCTAssertNil(session.webView)
        for path in ["challenge", "empty", "error"] {
            let variant = try rule(origin: origin, path: path, post: true)
            let response = try await container.facade.searchRuleCandidatesResult(rule: variant, keyword: "Frieren")
            switch path {
            case "challenge": XCTAssertEqual(response.status, .verificationRequired)
            case "empty":
                XCTAssertEqual(response.status, .success)
                XCTAssertTrue(response.hits.isEmpty)
            default: XCTAssertEqual(response.status, .error)
            }
            let request = try XCTUnwrap(server.requests.last)
            XCTAssertEqual(request.method, "POST")
            XCTAssertEqual(String(decoding: request.body, as: UTF8.self), "wd=Frieren")
            XCTAssertTrue(request.headers["cookie"]?.contains("post_verified=1") == true)
        }
    }

    func testV9TimeoutRetryAndCancellationInvalidateLateResults() async throws {
        let container = makeContainer()
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let gate = DispatchSemaphore(value: 0)
        let server = try SimMockHttpServer { _ in
            _ = gate.wait(timeout: .now() + 10)
            return .init(headers: ["Content-Type": "text/html"], body: Data("<html><body>late</body></html>".utf8))
        }
        defer { gate.signal(); gate.signal(); server.stop() }
        let testRule = try rule(origin: "http://127.0.0.1:\(server.port)", path: "slow")
        var cancellations = 0
        var staleResults = 0
        let session = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                         rule: testRule, keyword: "Frieren", loadTimeoutSeconds: 1) { outcome in
            if case .cancelled = outcome { cancellations += 1 } else { staleResults += 1 }
        }
        session.start()
        try mount(session, in: host)
        weak var first = session.webView
        let generation = session.sessionGeneration
        let expired = await waitUntil(timeout: 6) { session.loadErrorMessage != nil }
        XCTAssertTrue(expired)
        XCTAssertTrue(session.loadErrorMessage?.contains("超时") == true)
        XCTAssertGreaterThan(session.sessionGeneration, generation)
        XCTAssertNil(session.webView)
        XCTAssertTrue(host.subviews.isEmpty)
        session.submitManualCompletion()
        XCTAssertFalse(session.hasCommitted)
        let released = await waitUntil { first == nil }
        XCTAssertTrue(released)
        XCTAssertEqual(cancellations, 0)
        session.reloadPage()
        try mount(session, in: host)
        XCTAssertNil(session.loadErrorMessage)
        weak var retry = session.webView
        session.cancelAndTeardown()
        session.cancelAndTeardown()
        XCTAssertEqual(cancellations, 1)
        XCTAssertNil(session.webView)
        let retryReleased = await waitUntil { retry == nil }
        XCTAssertTrue(retryReleased)
        let switched = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                          rule: testRule, keyword: "Frieren") { _ in staleResults += 1 }
        switched.start()
        try mount(switched, in: host)
        switched.submitManualCompletion()
        switched.cancelAndTeardown()
        gate.signal()
        await Task.yield()
        XCTAssertEqual(staleResults, 0)
        XCTAssertNil(container.cookieJar.getVerifiedUserAgent(for: switched.targetUrl))
        XCTAssertNil(container.cookieJar.getVerifiedUserAgent(for: testRule.baseURL))
    }

    func testV9RemovingVerificationSheetTearsDownWebView() async throws {
        let container = makeContainer()
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let server = try SimMockHttpServer { _ in
            .init(headers: ["Content-Type": "text/html"], body: Data("Waiting for verification".utf8))
        }
        defer { server.stop() }
        let site = try rule(origin: "http://127.0.0.1:\(server.port)", path: "visible", post: true)
        let sheet = VerificationSheetMount()
        try sheet.mount(in: host, using: self, container: container, rule: site)
        defer { sheet.unmount(using: self) }
        let mounted = await waitUntil(timeout: 15) {
            sheet.hasVisiblePage(using: self) && server.requestCount(pathPrefix: "/visible") > 0
        }
        XCTAssertTrue(mounted, "Expected a visible WebView that requested the verification page")
        XCTAssertEqual(sheet.cancellations, 0)
        // Remove the view while keeping its parent alive, exercising SwiftUI's onDisappear.
        sheet.removeSheet()
        let released = await waitUntil(timeout: 10) { sheet.cancellations == 1 && sheet.page == nil }
        XCTAssertTrue(released, "Expected onDisappear to cancel the session and release its WebView")
        XCTAssertEqual(sheet.cancellations, 1)
        XCTAssertNil(sheet.page)
    }

    func testV9BothWebViewsRejectUntrustedLoopbackTLS() async throws {
        let identity = try XCTUnwrap(Bundle(for: Stage2VerificationTests.self).url(forResource: "localhost", withExtension: "p12"))
        let connections = LoopbackTLS.ConnectionCount()
        let server = try await LoopbackTLS.start(identityURL: identity, connections: connections)
        defer { server.cancel() }
        let started = await waitUntil { LoopbackTLS.readyPort(server) != nil }
        XCTAssertTrue(started)
        let port = try XCTUnwrap(LoopbackTLS.readyPort(server))
        let container = makeContainer()
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        container.streamSniffer.setHostContainerView(host)
        let origin = "https://127.0.0.1:\(port.rawValue)"
        let testRule = try rule(origin: origin, path: "tls")
        let session = SiteVerificationSessionController(facade: container.facade, cookieMirror: container.cookieMirror,
                                                         rule: testRule, keyword: "Frieren") { result in
            if case .cancelled = result { return }
            XCTFail("An untrusted page cannot provide results")
        }
        session.start()
        defer { session.cancelAndTeardown() }
        try mount(session, in: host)
        let failed = await waitUntil(timeout: 18) { !session.isLoading }
        XCTAssertTrue(failed)
        XCTAssertTrue(session.loadErrorMessage?.hasPrefix("页面加载失败") == true, session.loadErrorMessage ?? "Unexpected TLS success")
        XCTAssertEqual(session.harvestCommitCount, 0)
        let visibleConnections = connections.value
        XCTAssertGreaterThan(visibleConnections, 0, "The visible WebView must reach the TLS endpoint")
        XCTAssertEqual(connections.requestCount, 0)
        session.cancelAndTeardown()
        do {
            _ = try await container.streamSniffer.sniff(episodePageUrl: origin + "/watch")
            XCTFail("The sniffer must reject the same certificate")
        } catch StreamSniffError.navigationFailed {
            XCTAssertNil(container.streamSniffer.activeSessionNonce)
        }
        XCTAssertGreaterThan(connections.value, visibleConnections, "The hidden WebView must establish its own connection")
        XCTAssertEqual(connections.requestCount, 0)
    }
}
