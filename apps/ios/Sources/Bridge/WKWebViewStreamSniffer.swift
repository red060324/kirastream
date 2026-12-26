import Foundation
import KiraIOSCore
import Security
import UIKit
import WebKit

public struct SniffedVideoStream: Equatable, Sendable {
    public let streamUrl: String
    public let isHls: Bool
    public let headers: [String: String]
    public let mimeType: String
    public let isLocalManifestFile: Bool

    public init(
        streamUrl: String,
        isHls: Bool,
        headers: [String: String] = [:],
        mimeType: String = "",
        isLocalManifestFile: Bool = false
    ) {
        self.streamUrl = streamUrl
        self.isHls = isHls
        self.headers = headers
        self.mimeType = mimeType
        self.isLocalManifestFile = isLocalManifestFile
    }
}

public enum StreamSniffError: Error, LocalizedError, Equatable, Sendable {
    case invalidEpisodeUrl(String)
    case timeout
    case cancelled
    case navigationFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidEpisodeUrl(let url): return "无效的剧集播放页地址: \(url)"
        case .timeout: return "视频流嗅探超时，请点击重试或切换其他片源/线路"
        case .cancelled: return "嗅探已取消"
        case .navigationFailed(let msg): return "播放页加载失败: \(msg)"
        }
    }
}

public struct SnifferConfigSnapshot: Equatable, Sendable {
    public let mediaTypesRequiringUserActionForPlayback: WKAudiovisualMediaTypes
    public let allowsInlineMediaPlayback: Bool
    public let hadSuperviewDuringSniff: Bool
    public let frameDuringSniff: CGRect
    public let userInteractionEnabledDuringSniff: Bool
}

/// Hidden `WKWebView` stream sniffer for iOS 17.0+.
///
/// Security & Lifecycle Guarantees:
/// - Cross-iframe `WKUserScript(..., atDocumentStart, forMainFrameOnly: false)` with per-session
///   random 128-bit `sessionNonce` (late callbacks from superseded sessions are dropped).
/// - `WeakScriptMessageHandler` breaks the `WKUserContentController` retain cycle.
/// - Lock-protected `OnceContinuation` ensures `CheckedContinuation` is resumed at most once.
/// - Mounts hidden `1x1` (`alpha = 0.01`, `isUserInteractionEnabled = false`) in active window
///   so WebKit executes player JS reliably without capturing taps or auto-playing sound
///   (`mediaTypesRequiringUserActionForPlayback = .all`, `allowsInlineMediaPlayback = false`).
/// - Strict OS TLS trust validation (NEVER `.useCredential` bypass).
/// - Captures direct `.m3u8`/`.mp4`, `<iframe>` wrapper links, `<video>`/`<source>` elements,
///   and POST/Blob `#EXTM3U` responses (persisted into `tempManifestDirectory`).
@MainActor
public final class WKWebViewStreamSniffer: NSObject {
    public static let messageHandlerName = "kiraSniffer"

    private let cookieMirror: WebKitCookieMirror
    public let tempManifestDirectory: URL
    private weak var hostContainerView: UIView?

    private var activeWebView: WKWebView?
    private var activeTimeoutTask: Task<Void, Never>?
    private var activeSession: SniffSessionState?
    private var requestGeneration: UInt64 = 0

    /// Weak reference exposed for verifying clean `WKWebView` deallocation (`V-9.a`).
    public private(set) weak var lastCreatedWebView: WKWebView?
    public private(set) var lastConfigSnapshot: SnifferConfigSnapshot?
    public private(set) var activeSessionNonce: String?

    private final class SniffSessionState {
        let nonce: String
        let pageUrl: String
        let referer: String
        let userAgent: String
        let continuation: OnceThrowingContinuation<SniffedVideoStream>

        init(
            nonce: String,
            pageUrl: String,
            referer: String,
            userAgent: String,
            continuation: OnceThrowingContinuation<SniffedVideoStream>
        ) {
            self.nonce = nonce
            self.pageUrl = pageUrl
            self.referer = referer
            self.userAgent = userAgent
            self.continuation = continuation
        }
    }

    public init(
        cookieMirror: WebKitCookieMirror,
        tempManifestDirectory: URL,
        hostContainerView: UIView? = nil
    ) {
        self.cookieMirror = cookieMirror
        self.tempManifestDirectory = tempManifestDirectory
        self.hostContainerView = hostContainerView
        try? FileManager.default.createDirectory(at: tempManifestDirectory, withIntermediateDirectories: true)
        super.init()
    }

    public func setHostContainerView(_ view: UIView?) {
        self.hostContainerView = view
    }

    /// Cancels and tears down any in-flight hidden sniffer immediately.
    public func cancelCurrentSession() {
        requestGeneration &+= 1
        finishActiveSession(with: .failure(StreamSniffError.cancelled))
    }

    /// Sniffs a playable stream URL from `episodePageUrl` within `timeoutSeconds`.
    public func sniff(
        episodePageUrl: String,
        referer: String = "",
        userAgent: String = "",
        timeoutSeconds: TimeInterval = 15.0
    ) async throws -> SniffedVideoStream {
        let trimmed = episodePageUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            throw StreamSniffError.invalidEpisodeUrl(episodePageUrl)
        }

        guard !Task.isCancelled else { throw StreamSniffError.cancelled }
        cancelCurrentSession()
        let generation = requestGeneration

        // Direct media also supersedes an older page or an in-flight cookie sync.
        if VideoSourceUrlDecoder.isDirectMediaStreamURL(trimmed) {
            return makeStreamResult(urlString: trimmed, pageUrl: trimmed, referer: referer, userAgent: userAgent)
        }
        if let decoded = VideoSourceUrlDecoder.decodeVideoSource(iframeURL: trimmed) {
            return makeStreamResult(urlString: decoded, pageUrl: trimmed, referer: referer, userAgent: userAgent)
        }

        // Sync cookies from ThreadSafeCookieJar -> WKHTTPCookieStore BEFORE loading.
        await cookieMirror.syncToWebKit()
        guard !Task.isCancelled, generation == requestGeneration else { throw StreamSniffError.cancelled }

        let nonce = Self.generateSessionNonce()

        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (rawCont: CheckedContinuation<SniffedVideoStream, Error>) in
                let onceCont = OnceThrowingContinuation(rawCont)
                let session = SniffSessionState(
                    nonce: nonce,
                    pageUrl: trimmed,
                    referer: referer.isEmpty ? trimmed : referer,
                    userAgent: userAgent,
                    continuation: onceCont
                )
                self.startWebViewSession(session: session, url: url, timeoutSeconds: timeoutSeconds)
            }
        } onCancel: { [weak self] in
            Task { @MainActor [weak self] in
                self?.finishActiveSession(expectedNonce: nonce, with: .failure(StreamSniffError.cancelled))
            }
        }
    }

    private func startWebViewSession(
        session: SniffSessionState,
        url: URL,
        timeoutSeconds: TimeInterval
    ) {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.allowsInlineMediaPlayback = false

        let userContent = WKUserContentController()
        let script = WKUserScript(
            source: Self.buildHookScript(nonce: session.nonce),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: false
        )
        userContent.addUserScript(script)
        let weakProxy = WeakScriptMessageHandler(target: self)
        userContent.add(weakProxy, name: Self.messageHandlerName)
        config.userContentController = userContent

        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: config)
        webView.alpha = 0.01
        webView.isUserInteractionEnabled = false
        webView.navigationDelegate = self
        if !session.userAgent.isEmpty {
            webView.customUserAgent = session.userAgent
        }

        if let mountHost = resolveHostView() {
            mountHost.addSubview(webView)
        }

        self.activeSession = session
        self.activeSessionNonce = session.nonce
        self.activeWebView = webView
        self.lastCreatedWebView = webView
        self.lastConfigSnapshot = SnifferConfigSnapshot(
            mediaTypesRequiringUserActionForPlayback: config.mediaTypesRequiringUserActionForPlayback,
            allowsInlineMediaPlayback: config.allowsInlineMediaPlayback,
            hadSuperviewDuringSniff: webView.superview != nil,
            frameDuringSniff: webView.frame,
            userInteractionEnabledDuringSniff: webView.isUserInteractionEnabled
        )

        let clampedTimeout = max(timeoutSeconds, 0.2)
        activeTimeoutTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(clampedTimeout * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.finishActiveSession(
                expectedNonce: session.nonce,
                with: .failure(StreamSniffError.timeout)
            )
        }

        var req = URLRequest(url: url)
        req.cachePolicy = .reloadIgnoringLocalCacheData
        if !session.referer.isEmpty {
            req.setValue(session.referer, forHTTPHeaderField: "Referer")
        }
        webView.load(req)
    }

    private func resolveHostView() -> UIView? {
        if let explicit = hostContainerView {
            return explicit
        }
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        if let key = scenes.flatMap(\.windows).first(where: \.isKeyWindow) {
            return key
        }
        return scenes.flatMap(\.windows).first
    }

    private func finishActiveSession(
        expectedNonce: String? = nil,
        with result: Result<SniffedVideoStream, Error>
    ) {
        guard let session = activeSession else { return }
        if let expectedNonce, session.nonce != expectedNonce {
            return
        }

        activeSession = nil
        activeSessionNonce = nil
        activeTimeoutTask?.cancel()
        activeTimeoutTask = nil

        if let webView = activeWebView {
            webView.stopLoading()
            webView.navigationDelegate = nil
            webView.configuration.userContentController.removeScriptMessageHandler(forName: Self.messageHandlerName)
            webView.configuration.userContentController.removeAllUserScripts()
            webView.removeFromSuperview()
            activeWebView = nil
        }

        // Sync back any cookies acquired during sniffing without blocking continuation resolution.
        if case .success = result {
            Task { @MainActor [weak self] in
                await self?.cookieMirror.syncFromWebKit()
            }
        }

        switch result {
        case .success(let stream):
            session.continuation.resume(returning: stream)
        case .failure(let err):
            session.continuation.resume(throwing: err)
        }
    }

    /// Processes a JS hook message body; drops any message whose `nonce` does not match the active session.
    internal func handleScriptMessageBody(_ body: [String: Any]) {
        guard let session = activeSession,
              let incomingNonce = body["nonce"] as? String,
              incomingNonce == session.nonce else {
            return
        }

        let kind = (body["kind"] as? String) ?? "url"
        let rawUrl = ((body["url"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)

        if kind == "m3u8_text", let manifestText = body["content"] as? String, manifestText.contains("#EXTM3U") {
            let baseUrl = URL(string: rawUrl) ?? URL(string: session.pageUrl)
            if let localFile = persistLocalSniffedManifest(manifestText: manifestText, baseURL: baseUrl) {
                let headers = buildStreamHeaders(mediaURL: nil, referer: session.referer, userAgent: session.userAgent)
                let stream = SniffedVideoStream(
                    streamUrl: localFile.absoluteString,
                    isHls: true,
                    headers: headers,
                    mimeType: "application/vnd.apple.mpegurl",
                    isLocalManifestFile: true
                )
                finishActiveSession(expectedNonce: session.nonce, with: .success(stream))
            }
            return
        }

        guard !rawUrl.isEmpty, !VideoSourceUrlDecoder.isAdOrIgnoredURL(rawUrl) else { return }

        if let unwrapped = VideoSourceUrlDecoder.decodeVideoSource(iframeURL: rawUrl) {
            let stream = makeStreamResult(
                urlString: unwrapped,
                pageUrl: session.pageUrl,
                referer: session.referer,
                userAgent: session.userAgent
            )
            finishActiveSession(expectedNonce: session.nonce, with: .success(stream))
            return
        }

        if VideoSourceUrlDecoder.isDirectMediaStreamURL(rawUrl) {
            let stream = makeStreamResult(
                urlString: rawUrl,
                pageUrl: session.pageUrl,
                referer: session.referer,
                userAgent: session.userAgent
            )
            finishActiveSession(expectedNonce: session.nonce, with: .success(stream))
        }
    }

    private func makeStreamResult(
        urlString: String,
        pageUrl: String,
        referer: String,
        userAgent: String
    ) -> SniffedVideoStream {
        let lower = urlString.lowercased()
        let isHls = lower.contains(".m3u8")
        let headers = buildStreamHeaders(mediaURL: urlString, referer: referer.isEmpty ? pageUrl : referer, userAgent: userAgent)
        return SniffedVideoStream(
            streamUrl: urlString,
            isHls: isHls,
            headers: headers,
            mimeType: isHls ? "application/vnd.apple.mpegurl" : "",
            isLocalManifestFile: false
        )
    }

    private func buildStreamHeaders(mediaURL: String?, referer: String, userAgent: String) -> [String: String] {
        var headers: [String: String] = [:]
        if !referer.isEmpty {
            headers["Referer"] = referer
        }
        if !userAgent.isEmpty {
            headers["User-Agent"] = userAgent
        }
        // The embedding page and the media file can have different hosts, paths or schemes.
        let cookieHeader = mediaURL.map { cookieMirror.cookieJar.loadCookieHeader(for: $0) } ?? ""
        if !cookieHeader.isEmpty {
            headers["Cookie"] = cookieHeader
        }
        return headers
    }

    private func persistLocalSniffedManifest(manifestText: String, baseURL: URL?) -> URL? {
        let resolvedText = Self.resolveRelativeUrisInManifest(manifestText, baseURL: baseURL)
        try? FileManager.default.createDirectory(at: tempManifestDirectory, withIntermediateDirectories: true)
        let fileURL = tempManifestDirectory.appendingPathComponent("sniff_\(UUID().uuidString).m3u8")
        do {
            try Data(resolvedText.utf8).write(to: fileURL, options: .atomic)
            return fileURL
        } catch {
            return nil
        }
    }

    internal static func resolveRelativeUrisInManifest(_ text: String, baseURL: URL?) -> String {
        guard let baseURL else { return text }
        let normalized = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        var out: [String] = []
        for rawLine in normalized.split(separator: "\n", omittingEmptySubsequences: false) {
            let line = String(rawLine)
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                out.append(line)
                continue
            }
            if trimmed.hasPrefix("#") {
                if let range = line.range(of: #"URI="([^"]+)""#, options: .regularExpression) {
                    let matched = String(line[range])
                    let startIdx = matched.index(matched.startIndex, offsetBy: 5)
                    let endIdx = matched.index(before: matched.endIndex)
                    let inner = String(matched[startIdx..<endIdx])
                    if let resolved = URL(string: inner, relativeTo: baseURL)?.absoluteURL.absoluteString {
                        out.append(line.replacingCharacters(in: range, with: "URI=\"\(resolved)\""))
                        continue
                    }
                }
                out.append(line)
            } else if let resolved = URL(string: trimmed, relativeTo: baseURL)?.absoluteURL.absoluteString {
                out.append(resolved)
            } else {
                out.append(line)
            }
        }
        return out.joined(separator: "\n")
    }

    private static func generateSessionNonce() -> String {
        var bytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    private static func buildHookScript(nonce: String) -> String {
        """
        (function() {
          if (window.__kiraSnifferNonce === '\(nonce)') return;
          window.__kiraSnifferNonce = '\(nonce)';
          var NONCE = '\(nonce)';
          function emit(kind, url, content) {
            try {
              if (!window.webkit || !window.webkit.messageHandlers || !window.webkit.messageHandlers.\(messageHandlerName)) return;
              window.webkit.messageHandlers.\(messageHandlerName).postMessage({
                nonce: NONCE,
                kind: kind,
                url: url || String(window.location.href || ''),
                content: content || ''
              });
            } catch (e) {}
          }
          function looksLikeMedia(u) {
            if (!u || typeof u !== 'string') return false;
            var l = u.toLowerCase();
            return l.indexOf('.m3u8') !== -1 || l.indexOf('.mp4') !== -1 || l.indexOf('.m4s') !== -1 || l.indexOf('url=http') !== -1;
          }
          function checkUrl(u) {
            if (!u || typeof u !== 'string') return;
            try {
              var abs = new URL(u, window.location.href).href;
              if (looksLikeMedia(abs)) emit('url', abs, '');
            } catch (e) {
              if (looksLikeMedia(u)) emit('url', u, '');
            }
          }
          if (window.fetch) {
            var origFetch = window.fetch;
            window.fetch = function(input, init) {
              var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
              checkUrl(reqUrl);
              return origFetch.apply(this, arguments).then(function(resp) {
                try {
                  var finalUrl = (resp && resp.url) ? resp.url : reqUrl;
                  checkUrl(finalUrl);
                  var ct = (resp && resp.headers && resp.headers.get) ? (resp.headers.get('content-type') || '').toLowerCase() : '';
                  if (ct.indexOf('mpegurl') !== -1 || ct.indexOf('text') !== -1 || ct.indexOf('octet-stream') !== -1 || looksLikeMedia(finalUrl)) {
                    resp.clone().text().then(function(txt) {
                      if (txt && txt.indexOf('#EXTM3U') !== -1 && txt.length <= 2097152) {
                        emit('m3u8_text', finalUrl, txt);
                      }
                    }).catch(function() {});
                  }
                } catch (e) {}
                return resp;
              });
            };
          }
          if (window.XMLHttpRequest) {
            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(method, url) {
              this.__kiraUrl = url;
              checkUrl(url);
              return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function() {
              this.addEventListener('load', function() {
                try {
                  var u = this.responseURL || this.__kiraUrl || '';
                  checkUrl(u);
                  if ((!this.responseType || this.responseType === 'text') && typeof this.responseText === 'string') {
                    if (this.responseText.indexOf('#EXTM3U') !== -1 && this.responseText.length <= 2097152) {
                      emit('m3u8_text', u, this.responseText);
                    }
                  }
                } catch (e) {}
              });
              return origSend.apply(this, arguments);
            };
          }
          if (window.URL && URL.createObjectURL) {
            var origCreate = URL.createObjectURL;
            URL.createObjectURL = function(obj) {
              try {
                if (obj && typeof obj.text === 'function' && obj.size && obj.size <= 2097152) {
                  obj.text().then(function(txt) {
                    if (txt && txt.indexOf('#EXTM3U') !== -1) {
                      emit('m3u8_text', String(window.location.href || ''), txt);
                    }
                  }).catch(function() {});
                }
              } catch (e) {}
              return origCreate.apply(this, arguments);
            };
          }
          function scanDom() {
            try {
              var nodes = document.querySelectorAll('video, source, iframe');
              for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                if (n.currentSrc) checkUrl(n.currentSrc);
                if (n.src) checkUrl(n.src);
                var attr = n.getAttribute && n.getAttribute('src');
                if (attr) checkUrl(attr);
              }
            } catch (e) {}
          }
          window.__kiraScanDom = scanDom;
          if (typeof MutationObserver !== 'undefined') {
            var obs = new MutationObserver(scanDom);
            var startObs = function() {
              if (document.documentElement) {
                obs.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
                scanDom();
              }
            };
            if (document.readyState === 'loading') {
              document.addEventListener('DOMContentLoaded', startObs);
            } else {
              startObs();
            }
          }
          setTimeout(scanDom, 300);
        })();
        """
    }
}

extension WKWebViewStreamSniffer: WKScriptMessageHandler {
    public func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.name == Self.messageHandlerName,
              let body = message.body as? [String: Any] else {
            return
        }
        handleScriptMessageBody(body)
    }
}

extension WKWebViewStreamSniffer: WKNavigationDelegate {
    public func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
    ) {
        guard webView === activeWebView else {
            decisionHandler(.cancel)
            return
        }
        if let targetUrl = navigationAction.request.url?.absoluteString {
            if VideoSourceUrlDecoder.isAdOrIgnoredURL(targetUrl) {
                decisionHandler(.cancel)
                return
            }
            if let unwrapped = VideoSourceUrlDecoder.decodeVideoSource(iframeURL: targetUrl) {
                if let nonce = activeSessionNonce {
                    handleScriptMessageBody(["nonce": nonce, "kind": "url", "url": unwrapped])
                }
                decisionHandler(.cancel)
                return
            } else if VideoSourceUrlDecoder.isDirectMediaStreamURL(targetUrl) {
                if let nonce = activeSessionNonce {
                    handleScriptMessageBody(["nonce": nonce, "kind": "url", "url": targetUrl])
                }
                decisionHandler(.cancel)
                return
            }
        }
        decisionHandler(.allow)
    }

    public func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView === activeWebView else { return }
        webView.evaluateJavaScript("window.__kiraScanDom && window.__kiraScanDom();", completionHandler: nil)
    }

    public func webView(
        _ webView: WKWebView,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        // Strictly enforce OS TLS trust validation; NEVER bypass with .useCredential.
        completionHandler(.performDefaultHandling, nil)
    }

    public func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        guard webView === activeWebView else { return }
        let nsErr = error as NSError
        if nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled {
            return
        }
        // Fail fast on TLS certificate or fatal main-frame errors instead of hanging for 15s.
        if nsErr.domain == NSURLErrorDomain && (
            nsErr.code == NSURLErrorServerCertificateUntrusted ||
            nsErr.code == NSURLErrorServerCertificateHasUnknownRoot ||
            nsErr.code == NSURLErrorServerCertificateHasBadDate ||
            nsErr.code == NSURLErrorServerCertificateNotYetValid ||
            nsErr.code == NSURLErrorSecureConnectionFailed
        ) {
            finishActiveSession(with: .failure(StreamSniffError.navigationFailed(nsErr.localizedDescription)))
        }
    }
}

/// Breaks the `WKUserContentController` strong reference cycle to `WKScriptMessageHandler`.
@MainActor
private final class WeakScriptMessageHandler: NSObject, WKScriptMessageHandler {
    private weak var target: WKScriptMessageHandler?

    init(target: WKScriptMessageHandler) {
        self.target = target
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(userContentController, didReceive: message)
    }
}

/// Lock-protected wrapper guaranteeing a `CheckedContinuation` is resumed at most once.
private final class OnceThrowingContinuation<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<T, Error>?

    init(_ continuation: CheckedContinuation<T, Error>) {
        self.continuation = continuation
    }

    func resume(returning value: T) {
        let cont = lock.withLock { () -> CheckedContinuation<T, Error>? in
            let c = continuation
            continuation = nil
            return c
        }
        cont?.resume(returning: value)
    }

    func resume(throwing error: Error) {
        let cont = lock.withLock { () -> CheckedContinuation<T, Error>? in
            let c = continuation
            continuation = nil
            return c
        }
        cont?.resume(throwing: error)
    }
}
