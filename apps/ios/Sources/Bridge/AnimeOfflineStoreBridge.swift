import Foundation
import KiraIOSCore
import KiraStreamKit

/// Single-source-of-truth adapter bridging `KiraIOSCore.AnimeOfflineManager` directly to
/// `:shared-ios` `IosAppFacade`'s `PlatformLock`-protected synchronous JSON store methods.
///
/// Every `upsert` / `deleteById` persists to SQLite AND refreshes `IosOfflineDownloadStoreAdapter.itemsFlow`
/// atomically so `watchAnimeOfflineDownloads` emits live state updates to SwiftUI without duplicate caches
/// or non-`@Throws` Kotlin `suspend` `SIGABRT` hazards.
public final class AnimeOfflineStoreBridge: AnimeOfflineStorePort, @unchecked Sendable {
    private let facade: IosAppFacade

    public init(facade: IosAppFacade) {
        self.facade = facade
    }

    public func loadAll(domainId: String) -> [StoredOfflineItem] {
        let raw = facade.loadOfflineItemsJson(domainId: domainId)
        guard let data = raw.data(using: .utf8), !data.isEmpty else { return [] }
        return (try? JSONDecoder().decode([StoredOfflineItem].self, from: data)) ?? []
    }

    public func findById(_ id: String) -> StoredOfflineItem? {
        guard let raw = facade.findOfflineItemJson(id: id),
              let data = raw.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(StoredOfflineItem.self, from: data)
    }

    @discardableResult
    public func upsert(_ item: StoredOfflineItem) -> Bool {
        guard let data = try? JSONEncoder().encode(item),
              let raw = String(data: data, encoding: .utf8) else {
            return false
        }
        return facade.upsertOfflineItemJson(itemJson: raw)
    }

    public func deleteById(_ id: String) {
        facade.deleteOfflineItemSync(id: id)
    }
}
