import Foundation
import KiraIOSCore
import KiraStreamKit
import Observation
import SwiftUI
import WebKit

public enum SiteVerificationOutcome {
    case harvested([RuleSearchHit])
    case manualReSearch
    case cancelled
}

/// Controller for the visible manual site-verification `WKWebView` sheet (`AC-3`, `V-7.a`, `V-9.a`).
///
/// Security & Anti-Bypass Guarantees:
/// - Creates `WKWebView` with ZERO `WKUserScript`s and ZERO sniffer `WKScriptMessageHandler`s.
/// - NEVER automates, solves, or clicks CAPTCHAs/challenges; user interacts manually.
/// - Strictly enforces OS TLS trust validation (NEVER `.useCredential`).
/// - GET rules with `canAutoHarvestVerification == true` poll lightly every 1200ms ONLY when
///   `isSameQueryPage(expected, actual)` holds, slicing DOM to `<= 512 KB`, and commit at most once.
/// - Strict async commit barrier: awaits `cookieMirror.syncFromWebKit()` and dual-writes verified UA
///   to BOTH `targetUrl` AND `rule.baseURL`, checking `sessionGeneration` unchanged before callback.
/// - Cancel, swipe-down dismiss (`onDisappear`), or timeout immediately bumps `sessionGeneration`
///   and tears down `WKWebView`.
@Observable
@MainActor
public final class SiteVerificationSessionController {
    public let rule: KazumiRule
    public let keyword: String
    public let targetUrl: String
    public let canAutoHarvest: Bool

    private let facade: IosAppFacade
    private let cookieMirror: WebKitCookieMirror
    private let loadTimeoutSeconds: TimeInterval

    public private(set) var webView: WKWebView?
    public private(set) weak var lastCreatedWebView: WKWebView?
    public private(set) var isLoading: Bool = false
    public private(set) var loadErrorMessage: String?
    public private(set) var sessionGeneration: UInt64 = 0
    public private(set) var hasCommitted: Bool = false
    public private(set) var harvestCommitCount: Int = 0

    private var onOutcome: ((SiteVerificationOutcome) -> Void)?
    private var pollTask: Task<Void, Never>?
    private var timeoutTask: Task<Void, Never>?
    private var resolvedUserAgent: String = ""
    private var navigationGeneration: UInt64 = 0
    private let navDelegateProxy = VerificationNavigationDelegateProxy()

    public init(
        facade: IosAppFacade,
        cookieMirror: WebKitCookieMirror,
        rule: KazumiRule,
        keyword: String,
        loadTimeoutSeconds: TimeInterval = 15.0,
        onOutcome: @escaping (SiteVerificationOutcome) -> Void
    ) {
        self.facade = facade
        self.cookieMirror = cookieMirror
        self.rule = rule
        self.keyword = keyword
        self.targetUrl = facade.buildVerificationTargetUrl(rule: rule, keyword: keyword)
        self.canAutoHarvest = facade.canAutoHarvestVerification(rule: rule)
        self.loadTimeoutSeconds = max(loadTimeoutSeconds, 0.5)
        self.onOutcome = onOutcome
        self.navDelegateProxy.owner = self
    }

    /// Creates a clean visible `WKWebView` (zero injected scripts, zero message handlers),
    /// syncs cookies, and navigates to `targetUrl`.
    public func start() {
        guard !hasCommitted, onOutcome != nil else { return }
        invalidatePage()
        let gen = sessionGeneration
        loadErrorMessage = nil
        guard let url = URL(string: targetUrl) else {
            loadErrorMessage = "验证页面地址无效"
            return
        }

        // Clean WKWebViewConfiguration with ZERO WKUserScript and ZERO sniffer handlers!
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.userContentController = WKUserContentController()

        let wv = WKWebView(frame: .zero, configuration: config)
        wv.navigationDelegate = navDelegateProxy
        let ua = facade.resolveUserAgentFor(rule: rule, url: targetUrl)
        resolvedUserAgent = ua
        if !ua.isEmpty {
            wv.customUserAgent = ua
        }
        self.webView = wv
        self.lastCreatedWebView = wv

        isLoading = true
        startLoadTimeout(generation: gen)

        Task { @MainActor [weak self] in
            guard let self, self.sessionGeneration == gen, !self.hasCommitted else { return }
            await self.cookieMirror.syncToWebKit()
            guard self.sessionGeneration == gen, !self.hasCommitted else { return }
            var req = URLRequest(url: url)
            req.cachePolicy = .reloadIgnoringLocalCacheData
            self.webView?.load(req)
            if self.canAutoHarvest {
                self.startAutoHarvestLoop(generation: gen)
            }
        }
    }

    public func reloadPage() {
        start()
    }

    /// Triggered by user tapping 「我已完成，重新检索」 (POST/API rules or GET fallback).
    public func submitManualCompletion() {
        let gen = sessionGeneration
        guard !hasCommitted, webView != nil, loadErrorMessage == nil else { return }
        hasCommitted = true
        Task { @MainActor [weak self] in
            await self?.commitAndFinish(generation: gen, outcome: .manualReSearch)
        }
    }

    /// Triggered by user tapping 「取消」, swipe-down dismiss (`onDisappear`), or anime switch.
    public func cancelAndTeardown() {
        let shouldNotify = !hasCommitted && onOutcome != nil
        hasCommitted = true
        invalidatePage()
        let callback = onOutcome
        onOutcome = nil
        if shouldNotify {
            callback?(.cancelled)
        }
    }

    /// A navigation can replace the document while WebKit reads its DOM.
    public func attemptHarvestOnce() async {
        let gen = sessionGeneration
        let navigation = navigationGeneration
        guard canAutoHarvest, !hasCommitted, !isLoading, loadErrorMessage == nil,
              let wv = webView, !wv.isLoading else { return }
        let currentUrl = wv.url?.absoluteString ?? ""
        guard !currentUrl.isEmpty,
              facade.isSameQueryPage(expected: targetUrl, actual: currentUrl) else {
            return
        }
        let html: String? = await withCheckedContinuation { cont in
            wv.evaluateJavaScript("document.documentElement ? document.documentElement.outerHTML.slice(0, 524288) : ''") { result, _ in
                cont.resume(returning: result as? String)
            }
        }
        guard sessionGeneration == gen, navigationGeneration == navigation,
              !hasCommitted, !isLoading, loadErrorMessage == nil, webView === wv, !wv.isLoading,
              facade.isSameQueryPage(expected: targetUrl, actual: wv.url?.absoluteString ?? ""),
              let html, !html.isEmpty else {
            return
        }
        if let hits = facade.tryParseHarvestedSearch(rule: rule, html: html), !hits.isEmpty {
            hasCommitted = true
            harvestCommitCount += 1
            await commitAndFinish(generation: gen, outcome: .harvested(hits))
        }
    }

    private func startLoadTimeout(generation: UInt64) {
        timeoutTask?.cancel()
        let timeout = loadTimeoutSeconds
        timeoutTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(timeout))
            guard let self, !Task.isCancelled, self.sessionGeneration == generation,
                  self.isLoading, !self.hasCommitted else { return }
            // Keep the sheet's callback for retry, but never reuse the timed-out page.
            self.invalidatePage()
            self.loadErrorMessage = "验证页面加载超时，请重新加载或取消"
        }
    }

    private func startAutoHarvestLoop(generation: UInt64) {
        pollTask?.cancel()
        pollTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_200_000_000)
                guard let self, !Task.isCancelled, self.sessionGeneration == generation, !self.hasCommitted else { break }
                await self.attemptHarvestOnce()
            }
        }
    }

    private func commitAndFinish(generation: UInt64, outcome: SiteVerificationOutcome) async {
        // Strict commit barrier: sync WebKit cookies & dual-write verified UA BEFORE invoking callback!
        guard sessionGeneration == generation else { return }
        let liveUA = await resolveEffectiveUserAgent()
        guard sessionGeneration == generation else { return }
        await cookieMirror.syncFromWebKit(ifCurrent: { self.sessionGeneration == generation })
        guard sessionGeneration == generation else { return }

        if !liveUA.isEmpty {
            facade.recordVerifiedUserAgent(url: targetUrl, userAgent: liveUA)
            facade.recordVerifiedUserAgent(url: rule.baseURL, userAgent: liveUA)
        }

        guard sessionGeneration == generation else { return }
        invalidatePage()
        let callback = onOutcome
        onOutcome = nil
        callback?(outcome)
    }

    private func resolveEffectiveUserAgent() async -> String {
        if let wv = webView {
            let jsUA: String? = await withCheckedContinuation { cont in
                wv.evaluateJavaScript("navigator.userAgent") { result, _ in
                    cont.resume(returning: result as? String)
                }
            }
            if let jsUA, !jsUA.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return jsUA
            }
            if let custom = wv.customUserAgent, !custom.isEmpty {
                return custom
            }
        }
        return resolvedUserAgent
    }

    private func invalidatePage() {
        sessionGeneration &+= 1
        isLoading = false
        pollTask?.cancel()
        pollTask = nil
        timeoutTask?.cancel()
        timeoutTask = nil
        if let wv = webView {
            wv.navigationDelegate = nil
            wv.stopLoading()
            wv.removeFromSuperview()
            webView = nil
        }
    }
    internal func handleNavigationStarted() {
        guard !hasCommitted else { return }
        navigationGeneration &+= 1
        if !isLoading { startLoadTimeout(generation: sessionGeneration) }
        isLoading = true
        loadErrorMessage = nil
    }

    internal func handleNavigationFinished() {
        guard !hasCommitted else { return }
        isLoading = false
        timeoutTask?.cancel()
        if canAutoHarvest {
            let gen = sessionGeneration
            Task { @MainActor [weak self] in
                guard let self, self.sessionGeneration == gen else { return }
                await self.attemptHarvestOnce()
            }
        }
    }

    internal func handleNavigationFailed(_ error: Error) {
        guard !hasCommitted else { return }
        let nsErr = error as NSError
        if nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled { return }
        isLoading = false
        timeoutTask?.cancel()
        loadErrorMessage = "页面加载失败：\(nsErr.localizedDescription)"
    }
}

@MainActor
private final class VerificationNavigationDelegateProxy: NSObject, WKNavigationDelegate {
    weak var owner: SiteVerificationSessionController?

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        guard owner?.webView === webView else { return }
        owner?.handleNavigationStarted()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard owner?.webView === webView else { return }
        owner?.handleNavigationFinished()
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        guard owner?.webView === webView else { return }
        owner?.handleNavigationFailed(error)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        guard owner?.webView === webView else { return }
        owner?.handleNavigationFailed(error)
    }

    func webView(
        _ webView: WKWebView,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        // Strictly enforce OS TLS trust validation; NEVER pass .useCredential.
        completionHandler(.performDefaultHandling, nil)
    }
}

/// Visible manual site-verification sheet presented when a Kazumi rule returns `VerificationRequired`.
struct SiteVerificationSheet: View {
    @Bindable var container: KiraIOSContainer
    let rule: KazumiRule
    let keyword: String
    let onOutcome: (SiteVerificationOutcome) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var controller: SiteVerificationSessionController?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Image(systemName: "hand.raised.fill")
                        .foregroundStyle(.orange)
                    Text(rule.usePost || rule.searchMode == "api"
                        ? "请手动完成站点验证后，点击右下角「我已完成，重新检索」。"
                        : "请手动完成站点验证；验证通过后将自动识别结果，也可随时点击「我已完成，重新检索」。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.secondary.opacity(0.08))

                ZStack {
                    if let wv = controller?.webView {
                        VerificationWebViewContainer(webView: wv)
                    } else if controller?.loadErrorMessage == nil {
                        ProgressView("准备验证页面…")
                    }

                    if let err = controller?.loadErrorMessage {
                        VStack(spacing: 12) {
                            Image(systemName: "wifi.exclamationmark")
                                .font(.largeTitle)
                                .foregroundStyle(.orange)
                            Text(err)
                                .font(.footnote)
                                .multilineTextAlignment(.center)
                            Button("重新加载") {
                                controller?.reloadPage()
                            }
                            .buttonStyle(.borderedProminent)
                        }
                        .padding(20)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .padding()
                    } else if controller?.isLoading == true {
                        ProgressView()
                            .padding(14)
                            .background(.regularMaterial, in: Circle())
                    }
                }
            }
            .navigationTitle("网站验证 · \(rule.name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        controller?.cancelAndTeardown()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("我已完成，重新检索") {
                        controller?.submitManualCompletion()
                    }
                    .disabled(controller?.webView == nil || controller?.hasCommitted == true || controller?.loadErrorMessage != nil)
                }
            }
            .onAppear {
                if controller == nil {
                    let session = SiteVerificationSessionController(
                        facade: container.facade,
                        cookieMirror: container.cookieMirror,
                        rule: rule,
                        keyword: keyword
                    ) { outcome in
                        onOutcome(outcome)
                        // The cancel button or interactive dismissal already removes the sheet.
                        if case .cancelled = outcome { return }
                        dismiss()
                    }
                    controller = session
                    session.start()
                }
            }
            .onDisappear {
                // Interactive swipe-down dismiss MUST immediately cancel & tear down WKWebView!
                controller?.cancelAndTeardown()
            }
        }
    }
}

private struct VerificationWebViewContainer: UIViewRepresentable {
    let webView: WKWebView

    func makeUIView(context: Context) -> UIView {
        let host = UIView()
        attach(webView, to: host)
        return host
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        attach(webView, to: uiView)
    }

    private func attach(_ webView: WKWebView, to host: UIView) {
        guard webView.superview !== host else { return }
        webView.translatesAutoresizingMaskIntoConstraints = false
        host.addSubview(webView)
        NSLayoutConstraint.activate([
            webView.leadingAnchor.constraint(equalTo: host.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: host.trailingAnchor),
            webView.topAnchor.constraint(equalTo: host.topAnchor),
            webView.bottomAnchor.constraint(equalTo: host.bottomAnchor),
        ])
    }
}
