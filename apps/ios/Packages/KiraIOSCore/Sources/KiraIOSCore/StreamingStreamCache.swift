import CryptoKit
import Foundation

public struct ClearCacheOutcome: Codable, Equatable, Sendable {
    public let status: String          // "CLEARED" | "PARTIAL_FAILURE"
    public let freedBytes: Int64
    public let remainingBytes: Int64
    public let skippedCount: Int
    public let reason: String

    public init(
        status: String,
        freedBytes: Int64,
        remainingBytes: Int64 = 0,
        skippedCount: Int = 0,
        reason: String = ""
    ) {
        self.status = status
        self.freedBytes = max(freedBytes, 0)
        self.remainingBytes = max(remainingBytes, 0)
        self.skippedCount = max(skippedCount, 0)
        self.reason = reason
    }

    public var isPartialFailure: Bool {
        status == "PARTIAL_FAILURE"
    }

    public func toJsonString() -> String {
        if let data = try? JSONEncoder().encode(self), let s = String(data: data, encoding: .utf8) {
            return s
        }
        return "{\"status\":\"CLEARED\",\"freedBytes\":\(freedBytes),\"remainingBytes\":0,\"skippedCount\":0,\"reason\":\"\"}"
    }
}

public struct StreamingCacheEntryMeta: Codable, Equatable, Sendable {
    public let key: String
    public let contentType: String
    public let totalLength: Int64
    public let complete: Bool
}

/// Active pinned reader holding a dedicated `FileHandle` for lock-free chunked range reads
/// (`<= 64 KB` per chunk) while preventing eviction or clear-cache from deleting the in-use file.
public final class PinnedStreamCacheReader: @unchecked Sendable {
    public let cacheKey: String
    public let meta: StreamingCacheEntryMeta
    private let fileURL: URL
    private let handle: FileHandle
    private let onRelease: () -> Void
    private let closeLock = NSLock()
    private var closed = false
    public var onChunkRead: ((Int) -> Void)?

    init(
        cacheKey: String,
        meta: StreamingCacheEntryMeta,
        fileURL: URL,
        handle: FileHandle,
        onRelease: @escaping () -> Void
    ) {
        self.cacheKey = cacheKey
        self.meta = meta
        self.fileURL = fileURL
        self.handle = handle
        self.onRelease = onRelease
    }

    deinit {
        close()
    }

    public func readRange(offset: Int64, length: Int, chunkSize: Int = 65_536) throws -> [Data] {
        guard !isClosed(), offset >= 0, length > 0 else { return [] }
        let boundedChunk = min(max(chunkSize, 1), 65_536)
        try handle.seek(toOffset: UInt64(offset))
        var chunks: [Data] = []
        var remaining = length
        while remaining > 0 {
            let toRead = min(remaining, boundedChunk)
            guard let part = try handle.read(upToCount: toRead), !part.isEmpty else {
                break
            }
            onChunkRead?(part.count)
            chunks.append(part)
            remaining -= part.count
        }
        return chunks
    }

    public func streamRange(offset: Int64, length: Int64, chunkSize: Int = 65_536, _ consumer: (Data) throws -> Void) throws {
        guard !isClosed(), offset >= 0, length > 0 else { return }
        let boundedChunk = min(max(chunkSize, 1), 65_536)
        try handle.seek(toOffset: UInt64(offset))
        var remaining = length
        while remaining > 0 {
            let toRead = Int(min(remaining, Int64(boundedChunk)))
            guard let part = try handle.read(upToCount: toRead), !part.isEmpty else {
                break
            }
            onChunkRead?(part.count)
            try consumer(part)
            remaining -= Int64(part.count)
        }
    }

    public func close() {
        closeLock.lock()
        let shouldClose = !closed
        closed = true
        closeLock.unlock()
        if shouldClose {
            try? handle.close()
            onRelease()
        }
    }

    private func isClosed() -> Bool {
        closeLock.lock()
        defer { closeLock.unlock() }
        return closed
    }
}

/// Streaming `.tmp` writer that writes chunks directly to disk without buffering up to 64 MB in RAM.
/// Atomically renames `.tmp -> .bin` and writes `.meta` on commit; deletes `.tmp` on abort/error.
public final class StreamingCacheWriter: @unchecked Sendable {
    public let cacheKey: String
    private let hashId: String
    private let contentType: String
    private let maxEntryBytes: Int64
    private let tmpURL: URL
    private let finalBinURL: URL
    private let finalMetaURL: URL
    private let handle: FileHandle
    private let onCommit: (String) -> Void
    private let lock = NSLock()
    private var writtenBytes: Int64 = 0
    private var finished = false

    init(
        cacheKey: String,
        hashId: String,
        contentType: String,
        maxEntryBytes: Int64,
        tmpURL: URL,
        finalBinURL: URL,
        finalMetaURL: URL,
        handle: FileHandle,
        onCommit: @escaping (String) -> Void
    ) {
        self.cacheKey = cacheKey
        self.hashId = hashId
        self.contentType = contentType
        self.maxEntryBytes = maxEntryBytes
        self.tmpURL = tmpURL
        self.finalBinURL = finalBinURL
        self.finalMetaURL = finalMetaURL
        self.handle = handle
        self.onCommit = onCommit
    }

    deinit {
        abort()
    }

    /// Appends a chunk directly to the `.tmp` file. Returns `false` and deletes `.tmp` if cap exceeded.
    @discardableResult
    public func append(_ data: Data) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !finished else { return false }
        if writtenBytes + Int64(data.count) > maxEntryBytes {
            abortUnlocked()
            return false
        }
        do {
            try handle.write(contentsOf: data)
            writtenBytes += Int64(data.count)
            return true
        } catch {
            abortUnlocked()
            return false
        }
    }

    @discardableResult
    public func commit(expectedTotalLength: Int64? = nil) -> Bool {
        lock.lock()
        guard !finished else {
            lock.unlock()
            return false
        }
        if let expected = expectedTotalLength, expected != writtenBytes {
            abortUnlocked()
            lock.unlock()
            return false
        }
        finished = true
        let finalSize = writtenBytes
        try? handle.close()
        lock.unlock()

        let fm = FileManager.default
        do {
            if fm.fileExists(atPath: finalBinURL.path) {
                try? fm.removeItem(at: finalBinURL)
            }
            try fm.moveItem(at: tmpURL, to: finalBinURL)
            let meta = StreamingCacheEntryMeta(
                key: cacheKey,
                contentType: contentType,
                totalLength: finalSize,
                complete: true
            )
            let metaData = try JSONEncoder().encode(meta)
            try metaData.write(to: finalMetaURL, options: .atomic)
            onCommit(hashId)
            return true
        } catch {
            try? fm.removeItem(at: tmpURL)
            try? fm.removeItem(at: finalBinURL)
            try? fm.removeItem(at: finalMetaURL)
            return false
        }
    }

    public func abort() {
        lock.lock()
        abortUnlocked()
        lock.unlock()
    }

    private func abortUnlocked() {
        guard !finished else { return }
        finished = true
        try? handle.close()
        try? FileManager.default.removeItem(at: tmpURL)
    }
}

/// File-handle streaming disk cache with lock-free chunked reads (`<= 64 KB`),
/// streaming `.tmp` writes, 64 MB per-entry cap, dynamic LRU quota eviction,
/// and active-file refcount pinning (`ClearCacheOutcome.PARTIAL_FAILURE`).
public final class StreamingStreamCache: @unchecked Sendable {
    public static let defaultMaxEntryBytes: Int64 = 64 * 1024 * 1024

    public let directoryURL: URL
    public let maxEntryBytes: Int64
    private let lock = NSLock()
    private var maxBytes: Int64
    private var activePins: [String: Int] = [:] // hashId -> refcount
    private let fm = FileManager.default

    public init(
        directoryURL: URL,
        maxBytes: Int64 = StreamCacheQuotaPolicy.defaultBytes,
        maxEntryBytes: Int64 = StreamingStreamCache.defaultMaxEntryBytes
    ) {
        self.directoryURL = directoryURL
        self.maxBytes = max(maxBytes, 1)
        self.maxEntryBytes = max(maxEntryBytes, 1)
        try? fm.createDirectory(at: directoryURL, withIntermediateDirectories: true)
    }

    public func currentQuotaBytes() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return maxBytes
    }

    public func updateQuotaBytes(_ newMaxBytes: Int64) {
        lock.lock()
        self.maxBytes = max(newMaxBytes, 1)
        evictIfNeededUnlocked()
        lock.unlock()
    }

    public func beginWrite(key: String, contentType: String, expectedLength: Int64? = nil) -> StreamingCacheWriter? {
        if let expected = expectedLength, expected > maxEntryBytes {
            return nil
        }
        try? fm.createDirectory(at: directoryURL, withIntermediateDirectories: true)
        let hashId = Self.hashKey(key)
        let tmpURL = directoryURL.appendingPathComponent("\(hashId).\(UUID().uuidString).tmp", isDirectory: false)
        let binURL = directoryURL.appendingPathComponent("\(hashId).bin", isDirectory: false)
        let metaURL = directoryURL.appendingPathComponent("\(hashId).meta", isDirectory: false)

        guard fm.createFile(atPath: tmpURL.path, contents: nil),
              let handle = try? FileHandle(forWritingTo: tmpURL) else {
            return nil
        }
        return StreamingCacheWriter(
            cacheKey: key,
            hashId: hashId,
            contentType: contentType,
            maxEntryBytes: maxEntryBytes,
            tmpURL: tmpURL,
            finalBinURL: binURL,
            finalMetaURL: metaURL,
            handle: handle
        ) { [weak self] _ in
            self?.lock.lock()
            self?.evictIfNeededUnlocked()
            self?.lock.unlock()
        }
    }

    public func openReader(key: String) -> PinnedStreamCacheReader? {
        let hashId = Self.hashKey(key)
        let binURL = directoryURL.appendingPathComponent("\(hashId).bin", isDirectory: false)
        let metaURL = directoryURL.appendingPathComponent("\(hashId).meta", isDirectory: false)

        lock.lock()
        guard fm.fileExists(atPath: binURL.path),
              let metaData = try? Data(contentsOf: metaURL),
              let meta = try? JSONDecoder().decode(StreamingCacheEntryMeta.self, from: metaData),
              meta.complete else {
            lock.unlock()
            return nil
        }
        // Increment pin refcount BEFORE releasing lock so clear/evict cannot delete file!
        activePins[hashId, default: 0] += 1
        try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: binURL.path)
        lock.unlock()

        guard let handle = try? FileHandle(forReadingFrom: binURL) else {
            releasePin(hashId: hashId)
            return nil
        }
        return PinnedStreamCacheReader(
            cacheKey: key,
            meta: meta,
            fileURL: binURL,
            handle: handle
        ) { [weak self] in
            self?.releasePin(hashId: hashId)
        }
    }

    public func isPinned(key: String) -> Bool {
        let hashId = Self.hashKey(key)
        lock.lock()
        defer { lock.unlock() }
        return (activePins[hashId] ?? 0) > 0
    }

    public func totalSizeBytes() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return directorySizeUnlocked()
    }

    public func clearAllDetailed() -> ClearCacheOutcome {
        lock.lock()
        defer { lock.unlock() }
        let before = directorySizeUnlocked()
        var skippedHashIds = Set<String>()

        if let urls = try? fm.contentsOfDirectory(at: directoryURL, includingPropertiesForKeys: nil) {
            for url in urls {
                let ext = url.pathExtension.lowercased()
                let baseHash = url.deletingPathExtension().lastPathComponent
                if (ext == "bin" || ext == "meta"), (activePins[baseHash] ?? 0) > 0 {
                    skippedHashIds.insert(baseHash)
                    continue
                }
                if ext == "tmp" {
                    try? fm.removeItem(at: url)
                    continue
                }
                try? fm.removeItem(at: url)
            }
        }
        let after = directorySizeUnlocked()
        let freed = max(before - after, 0)
        if !skippedHashIds.isEmpty {
            return ClearCacheOutcome(
                status: "PARTIAL_FAILURE",
                freedBytes: freed,
                remainingBytes: after,
                skippedCount: skippedHashIds.count,
                reason: "部分正在播放的番剧流缓存受保护已跳过"
            )
        }
        return ClearCacheOutcome(
            status: "CLEARED",
            freedBytes: freed,
            remainingBytes: 0,
            skippedCount: 0,
            reason: ""
        )
    }

    private func releasePin(hashId: String) {
        lock.lock()
        if let cur = activePins[hashId] {
            if cur <= 1 {
                activePins.removeValue(forKey: hashId)
            } else {
                activePins[hashId] = cur - 1
            }
        }
        lock.unlock()
    }

    private func evictIfNeededUnlocked() {
        guard let urls = try? fm.contentsOfDirectory(
            at: directoryURL,
            includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return
        }
        var total = directorySizeUnlocked()
        guard total > maxBytes else { return }

        let binEntries: [(hashId: String, binURL: URL, metaURL: URL, size: Int64, mtime: Date)] = urls.compactMap { url in
            guard url.pathExtension.lowercased() == "bin" else { return nil }
            let hashId = url.deletingPathExtension().lastPathComponent
            let metaURL = directoryURL.appendingPathComponent("\(hashId).meta", isDirectory: false)
            let vals = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            let metaVals = try? metaURL.resourceValues(forKeys: [.fileSizeKey])
            let sz = Int64(vals?.fileSize ?? 0) + Int64(metaVals?.fileSize ?? 0)
            let mtime = vals?.contentModificationDate ?? Date.distantPast
            return (hashId, url, metaURL, sz, mtime)
        }.sorted { $0.mtime < $1.mtime }

        for entry in binEntries {
            if total <= maxBytes { break }
            if (activePins[entry.hashId] ?? 0) > 0 { continue }
            try? fm.removeItem(at: entry.binURL)
            try? fm.removeItem(at: entry.metaURL)
            total -= entry.size
        }
    }

    private func directorySizeUnlocked() -> Int64 {
        guard let urls = try? fm.contentsOfDirectory(
            at: directoryURL,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var sum: Int64 = 0
        for url in urls {
            if let vals = try? url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
               vals.isRegularFile == true {
                sum += Int64(vals.fileSize ?? 0)
            }
        }
        return sum
    }

    public static func hashKey(_ key: String) -> String {
        let digest = SHA256.hash(data: Data(key.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }
}
