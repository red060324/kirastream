import Foundation
import KiraIOSCore
import KiraStreamKit

/// Adapts pure-Swift `Libxml2HtmlNode` to KMP `:core-anime` `HtmlNode`.
final class Libxml2HtmlNodeBridge: NSObject, HtmlNode {
    private let underlying: Libxml2HtmlNode

    init(_ underlying: Libxml2HtmlNode) {
        self.underlying = underlying
    }

    func text() -> String {
        underlying.text()
    }

    func attr(name: String) -> String {
        underlying.attr(name)
    }

    func id() -> String {
        underlying.id()
    }

    func selectXpath(xpath: String) -> [HtmlNode] {
        underlying.selectXpath(xpath).map { Libxml2HtmlNodeBridge($0) }
    }

    func selectCss(css: String) -> [HtmlNode] {
        underlying.selectCss(css).map { Libxml2HtmlNodeBridge($0) }
    }

    func hasAncestorMatching(css: String) -> Bool {
        underlying.hasAncestorMatching(css)
    }

    func isolate(baseUri: String) -> HtmlNode {
        Libxml2HtmlNodeBridge(underlying.isolate(baseUri: baseUri))
    }
}

final class Libxml2HtmlBackendBridge: NSObject, IosHtmlParserBackend {
    func parse(html: String, baseUri: String) -> HtmlNode {
        Libxml2HtmlNodeBridge(Libxml2HtmlNode.parse(html: html, baseUri: baseUri))
    }
}

/// Adapts pure-Swift `ThreadSafeCookieJar` to KMP `:core-common` `PlatformCookieStore`.
final class ThreadSafeCookieStoreBridge: NSObject, PlatformCookieStore {
    let jar: ThreadSafeCookieJar

    init(jar: ThreadSafeCookieJar = ThreadSafeCookieJar()) {
        self.jar = jar
    }

    func loadCookieHeader(url: String) -> String? {
        let header = jar.loadCookieHeader(for: url)
        return header.isEmpty ? nil : header
    }

    func saveSetCookies(url: String, setCookieHeaders: [String]) {
        jar.saveSetCookies(setCookieHeaders, for: url)
    }

    func getVerifiedUserAgent(url: String) -> String? {
        jar.getVerifiedUserAgent(for: url)
    }

    func recordVerifiedUserAgent(url: String, userAgent: String) {
        jar.setVerifiedUserAgent(userAgent, for: url)
    }
}

/// Pure-String CRUD delegate bridging `SQLiteLocalStore` to `:shared-ios` `IosOfflineDownloadStoreAdapter`.
final class SQLiteOfflineDownloadBridge: NSObject, IosOfflineDownloadCrudDelegate {
    private let store: SQLiteLocalStore

    init(store: SQLiteLocalStore) {
        self.store = store
    }

    func loadAllItemsJson() -> String {
        store.loadAllOfflineItemsJson()
    }

    func upsertItemJson(itemJson: String) {
        try? store.upsertOfflineItemJson(itemJson)
    }

    func deleteById(id: String) {
        try? store.deleteOfflineItem(id: id)
    }
}

/// Pure-String CRUD delegate bridging `SQLiteLocalStore` to `:shared-ios` `IosMusicPlaylistStoreAdapter`.
final class SQLiteMusicPlaylistBridge: NSObject, IosMusicPlaylistCrudDelegate {
    private let store: SQLiteLocalStore

    init(store: SQLiteLocalStore) {
        self.store = store
    }

    func loadAllPlaylistsJson() -> String {
        store.loadAllPlaylistsJson()
    }

    func ensureSystemFavorites() {
        try? store.ensureSystemFavorites()
    }

    func savePlaylistJson(playlistJson: String) {
        try? store.savePlaylistJson(playlistJson)
    }

    func deletePlaylist(playlistId: String) {
        try? store.deletePlaylist(id: playlistId)
    }

    func addTrackJson(playlistId: String, trackJson: String) {
        try? store.addTrackJson(playlistId: playlistId, trackJson: trackJson)
    }

    func removeTrack(playlistId: String, trackKeySerialized: String) {
        try? store.removeTrack(playlistId: playlistId, trackKeySerialized: trackKeySerialized)
    }
}

/// Pure-String CRUD delegate bridging `SQLiteLocalStore` to `:shared-ios` `IosLxScriptStoreAdapter`.
final class SQLiteLxScriptBridge: NSObject, IosLxScriptCrudDelegate {
    private let store: SQLiteLocalStore

    init(store: SQLiteLocalStore) {
        self.store = store
    }

    func loadAllScriptsJson() -> String {
        store.loadAllScriptsJson()
    }

    func saveScriptJson(scriptJson: String, activate: Bool) {
        try? store.saveScriptJson(scriptJson, activate: activate)
    }

    func setActiveScript(scriptId: String?) {
        try? store.setActiveScript(id: scriptId)
    }

    func deleteScript(scriptId: String) {
        try? store.deleteScript(id: scriptId)
    }
}

/// Pure-String delegate bridging `DomainStorageLayout` to `:shared-ios` `IosDomainStoragePortAdapter`.
final class DomainStorageLayoutBridge: NSObject, IosDomainStorageDelegate {
    private let layout: DomainStorageLayout
    private let offlineItemCounter: (String) -> Int

    init(layout: DomainStorageLayout, offlineItemCounter: @escaping (String) -> Int) {
        self.layout = layout
        self.offlineItemCounter = offlineItemCounter
    }

    func inspectUsageJson(domainId: String) -> String {
        layout.inspectUsageJson(domainId: domainId, offlineItemCount: offlineItemCounter(domainId))
    }

    func clearTemporaryCache(domainId: String, tierName: String) -> Int64 {
        guard let tier = StorageTierKind(rawValue: tierName) else { return 0 }
        return (try? layout.clearTemporaryCache(domainId: domainId, tier: tier)) ?? 0
    }

    func clearTemporaryCacheResultJson(domainId: String, tierName: String) -> String {
        guard let tier = StorageTierKind(rawValue: tierName) else {
            return #"{"status":"CLEARED","freedBytes":0,"remainingBytes":0,"reason":""}"#
        }
        return layout.clearTemporaryCacheResultJson(domainId: domainId, tier: tier)
    }

    func getStreamQuotaBytes(domainId: String) -> Int64 {
        layout.getStreamQuotaBytes(domainId: domainId)
    }

    func updateStreamQuotaBytes(domainId: String, maxBytes: Int64) {
        layout.updateStreamQuotaBytes(domainId: domainId, maxBytes: maxBytes)
    }
}
