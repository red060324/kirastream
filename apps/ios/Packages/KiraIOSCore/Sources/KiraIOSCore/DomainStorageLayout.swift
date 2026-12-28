import Foundation

public enum StorageTierKind: String, Codable, CaseIterable, Sendable {
    case userLibrary = "USER_LIBRARY"
    case offlineMedia = "OFFLINE_MEDIA"
    case streamCache = "STREAM_CACHE"
    case metaCoverCache = "META_COVER_CACHE"
}

public enum DomainStorageError: Error, LocalizedError, Equatable {
    case protectedTier(StorageTierKind)

    public var errorDescription: String? {
        switch self {
        case .protectedTier(let tier):
            return "Storage tier \(tier.rawValue) is protected and cannot be cleared as temporary cache"
        }
    }
}

public struct DomainUsageReport: Codable, Equatable, Sendable {
    public let domainId: String
    public let offlineBytes: Int64
    public let streamCacheBytes: Int64
    public let metaCoverBytes: Int64
    public let offlineItemCount: Int

    public init(
        domainId: String,
        offlineBytes: Int64 = 0,
        streamCacheBytes: Int64 = 0,
        metaCoverBytes: Int64 = 0,
        offlineItemCount: Int = 0
    ) {
        self.domainId = domainId
        self.offlineBytes = offlineBytes
        self.streamCacheBytes = streamCacheBytes
        self.metaCoverBytes = metaCoverBytes
        self.offlineItemCount = offlineItemCount
    }
}

public enum StreamCacheQuotaPolicy {
    public static let minBytes: Int64 = 128 * 1024 * 1024
    public static let defaultBytes: Int64 = 256 * 1024 * 1024
    public static let maxBytes: Int64 = 1024 * 1024 * 1024

    public static func clamp(_ bytes: Int64) -> Int64 {
        if bytes < minBytes || bytes > maxBytes {
            return defaultBytes
        }
        return bytes
    }
}

/// Thread-safe file-backed LRU disk cache with dynamic quota clamping and immediate eviction.
public final class LruDiskCache: @unchecked Sendable {
    public let directoryURL: URL
    private let lock = NSLock()
    private var maxBytes: Int64
    private let fm = FileManager.default

    public init(directoryURL: URL, maxBytes: Int64 = StreamCacheQuotaPolicy.defaultBytes) {
        self.directoryURL = directoryURL
        self.maxBytes = max(maxBytes, 1)
        try? fm.createDirectory(at: directoryURL, withIntermediateDirectories: true)
    }

    public func currentQuotaBytes() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return maxBytes
    }

    public func updateQuotaBytes(_ newMaxBytes: Int64) {
        lock.lock()
        defer { lock.unlock() }
        self.maxBytes = max(newMaxBytes, 1)
        evictIfNeededUnlocked()
    }

    public func fileURL(forKey key: String) -> URL {
        let safe = Self.safeFileName(forKey: key)
        return directoryURL.appendingPathComponent(safe, isDirectory: false)
    }

    public func read(key: String) -> Data? {
        lock.lock()
        defer { lock.unlock() }
        let url = fileURL(forKey: key)
        guard let data = try? Data(contentsOf: url) else { return nil }
        // Touch mtime for LRU recency
        try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return data
    }

    @discardableResult
    public func write(key: String, data: Data, timestamp: Date? = nil) throws -> URL {
        lock.lock()
        defer { lock.unlock() }
        try fm.createDirectory(at: directoryURL, withIntermediateDirectories: true)
        let url = fileURL(forKey: key)
        try data.write(to: url, options: .atomic)
        if let ts = timestamp {
            try? fm.setAttributes([.modificationDate: ts], ofItemAtPath: url.path)
        }
        evictIfNeededUnlocked()
        return url
    }

    public func totalSizeBytes() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return directorySizeUnlocked(directoryURL)
    }

    @discardableResult
    public func clearAll() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        let before = directorySizeUnlocked(directoryURL)
        if let items = try? fm.contentsOfDirectory(at: directoryURL, includingPropertiesForKeys: nil) {
            for item in items {
                try? fm.removeItem(at: item)
            }
        }
        let after = directorySizeUnlocked(directoryURL)
        return max(before - after, 0)
    }

    private func evictIfNeededUnlocked() {
        guard let urls = try? fm.contentsOfDirectory(
            at: directoryURL,
            includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return
        }
        struct Entry {
            let url: URL
            let size: Int64
            let mtime: Date
        }
        var entries: [Entry] = []
        var total: Int64 = 0
        for url in urls {
            guard let vals = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]),
                  vals.isRegularFile == true else {
                continue
            }
            let sz = Int64(vals.fileSize ?? 0)
            let dt = vals.contentModificationDate ?? Date.distantPast
            entries.append(Entry(url: url, size: sz, mtime: dt))
            total += sz
        }
        guard total > maxBytes else { return }
        // Evict oldest modified files first until total <= maxBytes
        entries.sort { $0.mtime < $1.mtime }
        for entry in entries {
            if total <= maxBytes { break }
            if (try? fm.removeItem(at: entry.url)) != nil {
                total = max(total - entry.size, 0)
            }
        }
    }

    private func directorySizeUnlocked(_ dir: URL) -> Int64 {
        guard let enumerator = fm.enumerator(
            at: dir,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var sum: Int64 = 0
        for case let fileURL as URL in enumerator {
            if let vals = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
               vals.isRegularFile == true {
                sum += Int64(vals.fileSize ?? 0)
            }
        }
        return sum
    }

    static func safeFileName(forKey key: String) -> String {
        // Stable deterministic FNV-1a 64-bit hex + sanitized suffix to avoid path traversal
        var hash: UInt64 = 14695981039346656037
        for byte in key.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 1099511628211
        }
        let cleanTail = key.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) }
        let suffix = String(String.UnicodeScalarView(cleanTail).suffix(16))
        return String(format: "%016llx_%@.cache", hash, suffix)
    }
}

/// Symmetrical per-domain iOS storage layout matching Android's 4-tier storage contract:
/// - `USER_LIBRARY` & `OFFLINE_MEDIA` live under `Application Support/KiraStream/` (protected; `offline/` excludes iCloud backup)
/// - `STREAM_CACHE` & `META_COVER_CACHE` live under `Caches/KiraStream/` (clearable temporary tiers)
public final class DomainStorageLayout: @unchecked Sendable {
    public let appSupportRoot: URL
    public let cachesRoot: URL

    private let fm = FileManager.default
    private let lock = NSLock()
    private var streamCaches: [String: LruDiskCache] = [:]
    private var streamingCaches: [String: StreamingStreamCache] = [:]
    private var streamingDomainIds: Set<String> = ["anime"]
    private var quotaBytesByDomain: [String: Int64] = [:]
    private let quotaStoreRead: (String) -> Int64?
    private let quotaStoreWrite: (String, Int64) -> Void

    public init(
        appSupportRoot: URL,
        cachesRoot: URL,
        quotaStoreRead: @escaping (String) -> Int64? = { _ in nil },
        quotaStoreWrite: @escaping (String, Int64) -> Void = { _, _ in }
    ) {
        self.appSupportRoot = appSupportRoot
        self.cachesRoot = cachesRoot
        self.quotaStoreRead = quotaStoreRead
        self.quotaStoreWrite = quotaStoreWrite
        ensureBaseDirectories()
    }

    public var sqliteDatabasePath: String {
        appSupportRoot.appendingPathComponent("kira_local.sqlite", isDirectory: false).path
    }

    public var libraryJsonPath: String {
        appSupportRoot.appendingPathComponent("kirastream_library_v1.json", isDirectory: false).path
    }

    public var ruleSnapshotJsonPath: String {
        appSupportRoot.appendingPathComponent("kazumi_rules_v1.json", isDirectory: false).path
    }

    public var offlineRootDir: URL {
        appSupportRoot.appendingPathComponent("offline", isDirectory: true)
    }

    public func offlineDir(domainId: String) -> URL {
        let dir = offlineRootDir.appendingPathComponent(sanitizeDomain(domainId), isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        markExcludedFromBackup(offlineRootDir)
        markExcludedFromBackup(dir)
        return dir
    }

    public func streamCacheDir(domainId: String) -> URL {
        let dir = cachesRoot
            .appendingPathComponent("stream_cache", isDirectory: true)
            .appendingPathComponent(sanitizeDomain(domainId), isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    public func metaCoverDir(domainId: String) -> URL {
        let dir = cachesRoot
            .appendingPathComponent("meta_cover", isDirectory: true)
            .appendingPathComponent(sanitizeDomain(domainId), isDirectory: true)
            .appendingPathComponent("covers", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    public func catalogTtlCacheDir() -> URL {
        let dir = cachesRoot
            .appendingPathComponent("meta_cover", isDirectory: true)
            .appendingPathComponent("anime", isDirectory: true)
            .appendingPathComponent("catalog_ttl", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    public func lyricsCacheDir() -> URL {
        let dir = cachesRoot
            .appendingPathComponent("meta_cover", isDirectory: true)
            .appendingPathComponent("music", isDirectory: true)
            .appendingPathComponent("lyrics", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    public func streamCache(domainId: String) -> LruDiskCache {
        let key = sanitizeDomain(domainId)
        lock.lock()
        defer { lock.unlock() }
        if let existing = streamCaches[key] {
            return existing
        }
        let quota = quotaBytesByDomain[key]
            ?? quotaStoreRead(key).map(StreamCacheQuotaPolicy.clamp)
            ?? StreamCacheQuotaPolicy.defaultBytes
        quotaBytesByDomain[key] = quota
        let cache = LruDiskCache(directoryURL: streamCacheDir(domainId: key), maxBytes: quota)
        streamCaches[key] = cache
        return cache
    }

    public func streamingStreamCache(domainId: String) -> StreamingStreamCache {
        let key = sanitizeDomain(domainId)
        lock.lock()
        defer { lock.unlock() }
        streamingDomainIds.insert(key)
        if let existing = streamingCaches[key] {
            return existing
        }
        let quota = quotaBytesByDomain[key]
            ?? quotaStoreRead(key).map(StreamCacheQuotaPolicy.clamp)
            ?? StreamCacheQuotaPolicy.defaultBytes
        quotaBytesByDomain[key] = quota
        let cache = StreamingStreamCache(directoryURL: streamCacheDir(domainId: key), maxBytes: quota)
        streamingCaches[key] = cache
        return cache
    }

    public func getStreamQuotaBytes(domainId: String) -> Int64 {
        let key = sanitizeDomain(domainId)
        lock.lock()
        let isStreaming = streamingDomainIds.contains(key)
        lock.unlock()
        if isStreaming {
            return streamingStreamCache(domainId: key).currentQuotaBytes()
        }
        return streamCache(domainId: key).currentQuotaBytes()
    }

    public func updateStreamQuotaBytes(domainId: String, maxBytes: Int64) {
        let key = sanitizeDomain(domainId)
        let clamped = StreamCacheQuotaPolicy.clamp(maxBytes)
        lock.lock()
        quotaBytesByDomain[key] = clamped
        let isStreaming = streamingDomainIds.contains(key)
        let cache = streamCaches[key]
        lock.unlock()
        quotaStoreWrite(key, clamped)
        if isStreaming {
            streamingStreamCache(domainId: key).updateQuotaBytes(clamped)
        } else if let cache {
            cache.updateQuotaBytes(clamped)
        } else {
            streamCache(domainId: key).updateQuotaBytes(clamped)
        }
    }

    public func inspectUsage(domainId: String, offlineItemCount: Int = 0) -> DomainUsageReport {
        let key = sanitizeDomain(domainId)
        let offlineBytes = directorySize(offlineDir(domainId: key))
        let streamBytes = directorySize(streamCacheDir(domainId: key))
        let metaRoot = cachesRoot
            .appendingPathComponent("meta_cover", isDirectory: true)
            .appendingPathComponent(key, isDirectory: true)
        let metaBytes = directorySize(metaRoot)
        return DomainUsageReport(
            domainId: key,
            offlineBytes: offlineBytes,
            streamCacheBytes: streamBytes,
            metaCoverBytes: metaBytes,
            offlineItemCount: offlineItemCount
        )
    }

    public func inspectUsageJson(domainId: String, offlineItemCount: Int = 0) -> String {
        let report = inspectUsage(domainId: domainId, offlineItemCount: offlineItemCount)
        if let data = try? JSONEncoder().encode(report), let str = String(data: data, encoding: .utf8) {
            return str
        }
        return "{}"
    }

    @discardableResult
    public func clearTemporaryCache(domainId: String, tier: StorageTierKind) throws -> Int64 {
        try clearTemporaryCacheDetailed(domainId: domainId, tier: tier).freedBytes
    }

    public func clearTemporaryCacheDetailed(domainId: String, tier: StorageTierKind) throws -> ClearCacheOutcome {
        switch tier {
        case .userLibrary, .offlineMedia:
            throw DomainStorageError.protectedTier(tier)
        case .streamCache:
            let key = sanitizeDomain(domainId)
            lock.lock()
            let isStreaming = streamingDomainIds.contains(key)
            lock.unlock()
            if isStreaming {
                return streamingStreamCache(domainId: key).clearAllDetailed()
            }
            let freed = streamCache(domainId: key).clearAll()
            return ClearCacheOutcome(status: "CLEARED", freedBytes: freed)
        case .metaCoverCache:
            let key = sanitizeDomain(domainId)
            let metaRoot = cachesRoot
                .appendingPathComponent("meta_cover", isDirectory: true)
                .appendingPathComponent(key, isDirectory: true)
            let before = directorySize(metaRoot)
            if let children = try? fm.contentsOfDirectory(at: metaRoot, includingPropertiesForKeys: nil) {
                for child in children {
                    try? fm.removeItem(at: child)
                }
            }
            try? fm.createDirectory(at: metaCoverDir(domainId: key), withIntermediateDirectories: true)
            let after = directorySize(metaRoot)
            return ClearCacheOutcome(status: "CLEARED", freedBytes: max(before - after, 0))
        }
    }

    public func clearTemporaryCacheResultJson(domainId: String, tier: StorageTierKind) -> String {
        guard let outcome = try? clearTemporaryCacheDetailed(domainId: domainId, tier: tier) else {
            return ClearCacheOutcome(status: "CLEARED", freedBytes: 0).toJsonString()
        }
        return outcome.toJsonString()
    }

    public func ensureBaseDirectories() {
        try? fm.createDirectory(at: appSupportRoot, withIntermediateDirectories: true)
        try? fm.createDirectory(at: cachesRoot, withIntermediateDirectories: true)
        try? fm.createDirectory(at: offlineRootDir, withIntermediateDirectories: true)
        markExcludedFromBackup(offlineRootDir)
    }

    public func isExcludedFromBackup(url: URL) -> Bool {
        (try? url.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup) == true
    }

    private func markExcludedFromBackup(_ url: URL) {
        var mutableUrl = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? mutableUrl.setResourceValues(values)
    }

    private func sanitizeDomain(_ raw: String) -> String {
        let clean = raw.lowercased().filter { $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" }
        return clean.isEmpty ? "unknown" : clean
    }

    private func directorySize(_ dir: URL) -> Int64 {
        guard let enumerator = fm.enumerator(
            at: dir,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var sum: Int64 = 0
        for case let fileURL as URL in enumerator {
            if let vals = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
               vals.isRegularFile == true {
                sum += Int64(vals.fileSize ?? 0)
            }
        }
        return sum
    }
}
