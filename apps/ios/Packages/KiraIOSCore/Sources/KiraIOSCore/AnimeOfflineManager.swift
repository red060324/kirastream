import CryptoKit
import Foundation

/// Single-source-of-truth synchronous store port for `AnimeOfflineManager`.
/// Production (`KiraIOSBridge`) forwards to `IosOfflineDownloadStoreAdapter` synchronous JSON methods
/// so Kotlin `itemsFlow` stays synchronized; local `KiraIOSCoreTests` uses `SQLiteAnimeOfflineStoreAdapter`.
public protocol AnimeOfflineStorePort: Sendable {
    func loadAll(domainId: String) -> [StoredOfflineItem]
    func findById(_ id: String) -> StoredOfflineItem?
    @discardableResult
    func upsert(_ item: StoredOfflineItem) -> Bool
    func deleteById(_ id: String)
}

public final class SQLiteAnimeOfflineStoreAdapter: AnimeOfflineStorePort, @unchecked Sendable {
    private let store: SQLiteLocalStore

    public init(store: SQLiteLocalStore) {
        self.store = store
    }

    public func loadAll(domainId: String) -> [StoredOfflineItem] {
        (try? store.loadAllOfflineItems())?.filter { $0.domainId == domainId } ?? []
    }

    public func findById(_ id: String) -> StoredOfflineItem? {
        (try? store.loadAllOfflineItems())?.first { $0.id == id }
    }

    @discardableResult
    public func upsert(_ item: StoredOfflineItem) -> Bool {
        (try? store.upsertOfflineItem(item)) != nil
    }

    public func deleteById(_ id: String) {
        try? store.deleteOfflineItem(id: id)
    }
}

/// Wire-compatible mirror of `:core-anime` `AnimeOfflinePayload` storing pure relative `manifestPath`
/// under `DomainStorageLayout.offlineDir(domainId: "anime")` to stay immune to iOS upgrade UUID drift.
public struct AnimeOfflinePayloadModel: Codable, Equatable, Sendable {
    public let bgmId: Int64
    public let episodeId: String
    public let episodeIndex: Int
    public let episodeTitle: String
    public let ruleName: String
    public let detailUrl: String
    public let episodePageUrl: String
    public var requestUri: String
    public let customCacheKey: String
    public var isHls: Bool
    public var mimeType: String
    public var manifestPath: String
    public var headers: [String: String]

    public init(
        bgmId: Int64,
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        ruleName: String,
        detailUrl: String,
        episodePageUrl: String,
        requestUri: String = "",
        customCacheKey: String = "",
        isHls: Bool = false,
        mimeType: String = "",
        manifestPath: String = "",
        headers: [String: String] = [:]
    ) {
        self.bgmId = bgmId
        self.episodeId = episodeId
        self.episodeIndex = episodeIndex
        self.episodeTitle = episodeTitle
        self.ruleName = ruleName
        self.detailUrl = detailUrl
        self.episodePageUrl = episodePageUrl
        self.requestUri = requestUri
        self.customCacheKey = customCacheKey
        self.isHls = isHls
        self.mimeType = mimeType
        self.manifestPath = manifestPath
        self.headers = headers
    }

    public func toJsonString() -> String {
        if let data = try? JSONEncoder().encode(self), let s = String(data: data, encoding: .utf8) {
            return s
        }
        return "{}"
    }

    public static func fromJsonString(_ raw: String) -> AnimeOfflinePayloadModel? {
        guard let data = raw.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(AnimeOfflinePayloadModel.self, from: data)
    }
}

public struct AnimeOfflineEnqueueRequest: Sendable {
    public let bgmId: Int64
    public let animeTitle: String
    public let coverUrl: String
    public let episodeId: String
    public let episodeIndex: Int
    public let episodeTitle: String
    public let ruleName: String
    public let detailUrl: String
    public let episodePageUrl: String

    public init(
        bgmId: Int64,
        animeTitle: String,
        coverUrl: String,
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        ruleName: String,
        detailUrl: String,
        episodePageUrl: String
    ) {
        self.bgmId = bgmId
        self.animeTitle = animeTitle
        self.coverUrl = coverUrl
        self.episodeId = episodeId
        self.episodeIndex = episodeIndex
        self.episodeTitle = episodeTitle
        self.ruleName = ruleName
        self.detailUrl = detailUrl
        self.episodePageUrl = episodePageUrl
    }
}

public struct AnimeOfflineSniffedSource: Sendable {
    public let streamUrl: String
    public let isHls: Bool
    public let headers: [String: String]
    public let mimeType: String

    public init(streamUrl: String, isHls: Bool, headers: [String: String] = [:], mimeType: String = "") {
        self.streamUrl = streamUrl
        self.isHls = isHls
        self.headers = headers
        self.mimeType = mimeType
    }
}

public enum AnimeOfflineError: Error, LocalizedError, Equatable, Sendable {
    case ruleNotFound(String)
    case unsupportedHlsFeature(String)
    case expiredStreamHttp(Int)
    case httpStatus(Int)
    case invalidRangeResponse(String)
    case truncatedStream
    case invalidManifest(String)
    case cancelled

    public var errorDescription: String? {
        switch self {
        case .ruleNotFound(let name): return "关联规则「\(name)」已删除，无法重新嗅探片源"
        case .unsupportedHlsFeature(let msg): return msg
        case .expiredStreamHttp(let code): return "片源链接已失效 (HTTP \(code))"
        case .httpStatus(let code): return "下载请求失败 (HTTP \(code))"
        case .invalidRangeResponse(let msg): return "断点续传响应异常: \(msg)"
        case .truncatedStream: return "下载流提前中断，未完整写入"
        case .invalidManifest(let msg): return "HLS 清单解析失败: \(msg)"
        case .cancelled: return "下载已取消"
        }
    }
}

public enum OfflinePlaybackIntegrity: Equatable, Sendable {
    case ready(fileURL: URL, isHls: Bool, payload: AnimeOfflinePayloadModel)
    case corrupted(reason: String, payload: AnimeOfflinePayloadModel?)
}

/// Pure-Swift symmetric Anime Offline Download Engine (`domainId = "anime"`).
///
/// Guarantees:
/// - Zero SQLite schema migration; single-source-of-truth persistence via `AnimeOfflineStorePort`.
/// - One-time serialized `ensureReconciled()` barrier reconciling ONLY `domainId == "anime"` rows
///   and orphan anime episode directories (NEVER touches `music` rows/files).
/// - All HTTP traffic runs through `PinnedIpHttpClient` (anti-SSRF + sticky cross-origin stripping).
/// - Pure relative `manifestPath` under `offlineDir("anime")` immune to iOS App upgrade UUID drift.
/// - MP4 Range resume (`206` offset/total validation, `200 OK` truncate rewrite, EOF completeness guard).
/// - Mainstream HLS (Master highest-bandwidth selection, POST/Blob local `file:///` `.m3u8` input,
///   `#EXT-X-MAP`, `AES-128` `#EXT-X-KEY` preserving `#EXT-X-MEDIA-SEQUENCE`, per-segment atomic `.part`
///   checkpoints; explicit rejection for `SAMPLE-AES`/DRM, separate `#EXT-X-MEDIA:TYPE=AUDIO`, and `#EXT-X-BYTERANGE`).
/// - Bounded 403/410 re-sniff (`maxReSniffCount = 1`), `>= 350ms` progress write throttling,
///   foreground preemption via `SniffPriorityCoordinator`, and cancellation barrier on `remove(id:)`.
public final class AnimeOfflineManager: @unchecked Sendable {
    public static let domainId = "anime"
    public static let maxReSniffCount = 1
    public static let progressThrottleMs: Int64 = 350

    public typealias SniffResolver = @Sendable (_ ruleName: String, _ episodePageUrl: String) async throws -> AnimeOfflineSniffedSource
    public typealias RuleExistenceCheck = @Sendable (_ ruleName: String) -> Bool

    private let store: AnimeOfflineStorePort
    private let layout: DomainStorageLayout
    private let httpClient: PinnedIpHttpClient
    private let sniffCoordinator: SniffPriorityCoordinator
    private let sniffResolver: SniffResolver
    private let ruleExists: RuleExistenceCheck
    private let fm = FileManager.default

    private let stateLock = NSLock()
    private let reconciliationLock = NSLock()
    private var reconciled = false
    private let enqueueLock = NSLock()
    private var queueRevision: UInt64 = 0
    private var cancelledIds: Set<String> = []
    private var pausedIds: Set<String> = []
    private var activeTaskId: String?
    private var activeHttpCancel: HttpCancelToken?
    private var workerTask: Task<Void, Never>?
    private var activeItemDoneWaiters: [String: [CheckedContinuation<Void, Never>]] = [:]

    public init(
        store: AnimeOfflineStorePort,
        layout: DomainStorageLayout,
        httpClient: PinnedIpHttpClient,
        sniffCoordinator: SniffPriorityCoordinator = SniffPriorityCoordinator(),
        ruleExists: @escaping RuleExistenceCheck = { _ in true },
        sniffResolver: @escaping SniffResolver
    ) {
        self.store = store
        self.layout = layout
        self.httpClient = httpClient
        self.sniffCoordinator = sniffCoordinator
        self.ruleExists = ruleExists
        self.sniffResolver = sniffResolver
    }

    public static func itemId(bgmId: Int64, episodeId: String) -> String {
        let hash = StreamingStreamCache.hashKey("\(bgmId):\(episodeId)")
        return "anime:\(bgmId):\(String(hash.prefix(16)))"
    }

    public static func episodeFolderName(bgmId: Int64, episodeId: String) -> String {
        let hash = StreamingStreamCache.hashKey("\(bgmId):\(episodeId)")
        return "ep_\(bgmId)_\(String(hash.prefix(20)))"
    }

    /// One-time serialized cold-start reconciliation for `domainId == "anime"` ONLY.
    /// Converts stale `RESOLVING`/`DOWNLOADING` rows to `PAUSED` and cleans orphan anime directories,
    /// NEVER touching `music` rows or files.
    public func ensureReconciled() {
        // Publish completion only after the stale snapshot can no longer overwrite live rows
        // or remove newly created folders. Never hold the worker lock across filesystem I/O.
        reconciliationLock.lock()
        defer { reconciliationLock.unlock() }
        guard !reconciled else { return }

        let animeDir = layout.offlineDir(domainId: Self.domainId)
        let items = store.loadAll(domainId: Self.domainId)
        var validFolders = Set<String>()

        for var item in items {
            if let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef) {
                let folder = Self.episodeFolderName(bgmId: payload.bgmId, episodeId: payload.episodeId)
                validFolders.insert(folder)
                if !payload.manifestPath.isEmpty {
                    let topComp = payload.manifestPath.split(separator: "/").first.map(String.init) ?? ""
                    if !topComp.isEmpty { validFolders.insert(topComp) }
                }
            }
            if item.state == "RESOLVING" || item.state == "DOWNLOADING" {
                item.state = "PAUSED"
                item.updatedAtEpochMs = Self.nowMs()
                store.upsert(item)
            }
        }

        if let entries = try? fm.contentsOfDirectory(at: animeDir, includingPropertiesForKeys: nil) {
            for entry in entries {
                if !validFolders.contains(entry.lastPathComponent) {
                    try? fm.removeItem(at: entry)
                }
            }
        }
        reconciled = true
    }

    @discardableResult
    public func enqueue(_ request: AnimeOfflineEnqueueRequest) -> Bool {
        ensureReconciled()
        enqueueLock.lock()
        defer { enqueueLock.unlock() }
        let id = Self.itemId(bgmId: request.bgmId, episodeId: request.episodeId)
        if let existing = store.findById(id),
           ["QUEUED", "RESOLVING", "DOWNLOADING", "COMPLETED"].contains(existing.state) {
            return false
        }

        let payload = AnimeOfflinePayloadModel(
            bgmId: request.bgmId,
            episodeId: request.episodeId,
            episodeIndex: request.episodeIndex,
            episodeTitle: request.episodeTitle,
            ruleName: request.ruleName,
            detailUrl: request.detailUrl,
            episodePageUrl: request.episodePageUrl
        )
        let item = StoredOfflineItem(
            id: id,
            domainId: Self.domainId,
            groupId: String(request.bgmId),
            groupTitle: request.animeTitle,
            itemKey: request.episodeId,
            title: request.episodeTitle,
            subtitle: "第 \(request.episodeIndex) 话",
            coverUrl: request.coverUrl,
            state: "QUEUED",
            downloadedBytes: 0,
            totalBytes: 0,
            localRef: payload.toJsonString(),
            errorReason: nil,
            updatedAtEpochMs: Self.nowMs()
        )
        stateLock.lock()
        cancelledIds.remove(id)
        pausedIds.remove(id)
        stateLock.unlock()

        guard store.upsert(item) else { return false }
        scheduleWorkerIfNeeded()
        return true
    }

    @discardableResult
    public func enqueueBatch(_ requests: [AnimeOfflineEnqueueRequest]) -> Int {
        ensureReconciled()
        var added = 0
        for req in requests {
            if enqueue(req) { added += 1 }
        }
        return added
    }

    public func pause(id: String) {
        ensureReconciled()
        stateLock.lock()
        pausedIds.insert(id)
        let cancelToken = (activeTaskId == id) ? activeHttpCancel : nil
        stateLock.unlock()

        cancelToken?.cancel()
        if var item = store.findById(id), ["QUEUED", "RESOLVING", "DOWNLOADING"].contains(item.state) {
            item.state = "PAUSED"
            item.updatedAtEpochMs = Self.nowMs()
            store.upsert(item)
        }
    }

    public func pauseActiveDownloadsForBackgroundSuspension() {
        ensureReconciled()
        let activeItems = store.loadAll(domainId: Self.domainId).filter {
            ["RESOLVING", "DOWNLOADING"].contains($0.state)
        }
        for item in activeItems {
            pause(id: item.id)
        }
    }

    public func resume(id: String) {
        ensureReconciled()
        guard var item = store.findById(id), ["PAUSED", "FAILED"].contains(item.state) else { return }
        stateLock.lock()
        pausedIds.remove(id)
        cancelledIds.remove(id)
        stateLock.unlock()
        item.state = "QUEUED"
        item.errorReason = nil
        item.updatedAtEpochMs = Self.nowMs()
        store.upsert(item)
        scheduleWorkerIfNeeded()
    }

    public func retry(id: String) {
        resume(id: id)
    }

    /// Cancellation-barrier delete: marks `id` cancelled, aborts active HTTP/sniff work,
    /// waits until the active worker exits the item, and wipes both episode files and store record
    /// so late coroutines can NEVER resurrect a deleted item or leave stray `.part`/segments.
    public func remove(id: String) async {
        ensureReconciled()
        let itemBefore = store.findById(id)

        let (cancelToken, isCurrentlyActive) = stateLock.withLock { () -> (HttpCancelToken?, Bool) in
            cancelledIds.insert(id)
            pausedIds.remove(id)
            let token = (activeTaskId == id) ? activeHttpCancel : nil
            return (token, activeTaskId == id)
        }

        cancelToken?.cancel()

        if isCurrentlyActive {
            await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
                let shouldResumeNow = stateLock.withLock { () -> Bool in
                    if activeTaskId == id {
                        activeItemDoneWaiters[id, default: []].append(cont)
                        return false
                    }
                    return true
                }
                if shouldResumeNow {
                    cont.resume()
                }
            }
        }

        if let payload = itemBefore.flatMap({ AnimeOfflinePayloadModel.fromJsonString($0.localRef) }) {
            let folder = episodeDirectory(bgmId: payload.bgmId, episodeId: payload.episodeId)
            try? fm.removeItem(at: folder)
        }
        store.deleteById(id)
    }

    @discardableResult
    public func redownload(id: String) async -> Bool {
        ensureReconciled()
        guard let existing = store.findById(id) else { return false }
        return await redownload(item: existing, animeTitle: existing.groupTitle, coverUrl: existing.coverUrl)
    }

    @discardableResult
    public func redownload(item: StoredOfflineItem, animeTitle: String, coverUrl: String) async -> Bool {
        guard let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef) else { return false }
        await remove(id: item.id)
        return enqueue(AnimeOfflineEnqueueRequest(
            bgmId: payload.bgmId,
            animeTitle: animeTitle.isEmpty ? item.groupTitle : animeTitle,
            coverUrl: coverUrl.isEmpty ? item.coverUrl : coverUrl,
            episodeId: payload.episodeId,
            episodeIndex: payload.episodeIndex,
            episodeTitle: payload.episodeTitle,
            ruleName: payload.ruleName,
            detailUrl: payload.detailUrl,
            episodePageUrl: payload.episodePageUrl
        ))
    }

    /// Resolves relative `manifestPath` dynamically against current `offlineDir("anime")` (immune to iOS UUID drift)
    /// and verifies integrity of MP4 or HLS manifest + ALL referenced relative keys/maps/segments.
    public func resolvePlayableOfflineFile(item: StoredOfflineItem) -> OfflinePlaybackIntegrity {
        guard item.state == "COMPLETED" else {
            return .corrupted(reason: "该集尚未完成离线下载", payload: AnimeOfflinePayloadModel.fromJsonString(item.localRef))
        }
        guard let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef),
              !payload.manifestPath.isEmpty else {
            return .corrupted(reason: "离线元信息损坏，请重新下载", payload: nil)
        }
        if payload.manifestPath.hasPrefix("/") || payload.manifestPath.contains("..") {
            return .corrupted(reason: "离线文件路径异常，请重新下载", payload: payload)
        }

        let animeDir = layout.offlineDir(domainId: Self.domainId)
        let targetURL = animeDir.appendingPathComponent(payload.manifestPath, isDirectory: false)
        guard isFileNonEmpty(targetURL) else {
            return .corrupted(reason: "本地离线文件已缺失或损坏，请重新下载", payload: payload)
        }

        if payload.isHls || targetURL.pathExtension.lowercased() == "m3u8" {
            guard let text = try? String(contentsOf: targetURL, encoding: .utf8) else {
                return .corrupted(reason: "本地 HLS 清单不可读，请重新下载", payload: payload)
            }
            let baseDir = targetURL.deletingLastPathComponent()
            let refs = Self.extractHlsRelativeRefs(from: text)
            if refs.isEmpty {
                return .corrupted(reason: "本地 HLS 清单不含有效分片，请重新下载", payload: payload)
            }
            for ref in refs {
                if ref.lowercased().hasPrefix("http://") || ref.lowercased().hasPrefix("https://") || ref.contains("..") || ref.hasPrefix("/") {
                    return .corrupted(reason: "本地 HLS 清单包含非法外部引用，请重新下载", payload: payload)
                }
                let childURL = baseDir.appendingPathComponent(ref, isDirectory: false)
                guard isFileNonEmpty(childURL) else {
                    return .corrupted(reason: "离线分片或密钥文件缺失（\(ref)），请重新下载", payload: payload)
                }
            }
            return .ready(fileURL: targetURL, isHls: true, payload: payload)
        }

        return .ready(fileURL: targetURL, isHls: false, payload: payload)
    }

    public func waitUntilIdle() async {
        let task = stateLock.withLock { workerTask }
        await task?.value
    }

    // MARK: - Worker Queue

    private func scheduleWorkerIfNeeded() {
        stateLock.lock()
        queueRevision &+= 1
        if workerTask != nil {
            stateLock.unlock()
            return
        }
        workerTask = Task.detached(priority: .utility) { [weak self] in
            await self?.runWorkerLoop()
        }
        stateLock.unlock()
    }

    private func runWorkerLoop() async {
        while true {
            let snapshotRevision = stateLock.withLock { queueRevision }
            let next = store.loadAll(domainId: Self.domainId)
                .filter { $0.state == "QUEUED" && !isCancelledOrPaused($0.id) }
                .sorted { $0.updatedAtEpochMs < $1.updatedAtEpochMs }
                .first

            guard let item = next else {
                // A concurrent enqueue may have observed this worker before its idle transition.
                let finished = stateLock.withLock {
                    guard snapshotRevision == queueRevision else { return false }
                    workerTask = nil
                    return true
                }
                if finished { return }
                continue
            }

            await processSingleItem(item)
        }
    }

    private func processSingleItem(_ initialItem: StoredOfflineItem) async {
        var item = initialItem
        let id = item.id
        guard var payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef) else {
            item.state = "FAILED"
            item.errorReason = "离线任务参数损坏"
            item.updatedAtEpochMs = Self.nowMs()
            persistIfNotCancelled(item)
            return
        }

        let httpCancel = HttpCancelToken()
        let canProceed = stateLock.withLock { () -> Bool in
            if cancelledIds.contains(id) || pausedIds.contains(id) {
                return false
            }
            activeTaskId = id
            activeHttpCancel = httpCancel
            return true
        }
        guard canProceed else { return }

        defer {
            httpCancel.cancel()
            let waiters = stateLock.withLock { () -> [CheckedContinuation<Void, Never>] in
                if activeTaskId == id {
                    activeTaskId = nil
                    activeHttpCancel = nil
                }
                return activeItemDoneWaiters.removeValue(forKey: id) ?? []
            }
            for w in waiters { w.resume() }
        }

        var reSniffAttempts = 0

        while true {
            if isCancelled(id) { return }
            if isPaused(id) {
                item.state = "PAUSED"
                item.updatedAtEpochMs = Self.nowMs()
                persistIfNotCancelled(item)
                return
            }

            // 1. Sniff stream URL if empty (initial download or cold-start empty requestUri)
            if payload.requestUri.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                guard ruleExists(payload.ruleName) else {
                    markFailed(&item, reason: AnimeOfflineError.ruleNotFound(payload.ruleName).localizedDescription)
                    return
                }
                do {
                    let targetRuleName = payload.ruleName
                    let targetPageUrl = payload.episodePageUrl
                    let queuedItem = item
                    let sniffed = try await sniffCoordinator.withBackgroundSniff {
                        // The worker can select a preempted row again while the foreground
                        // still owns WebKit. Publish RESOLVING only after acquiring the slot.
                        try Task.checkCancellation()
                        guard !self.isCancelledOrPaused(id) else { throw CancellationError() }
                        var resolving = queuedItem
                        resolving.state = "RESOLVING"
                        resolving.updatedAtEpochMs = Self.nowMs()
                        self.persistIfNotCancelled(resolving)
                        return try await self.sniffResolver(targetRuleName, targetPageUrl)
                    }
                    if isCancelled(id) { return }
                    if isPaused(id) {
                        item.state = "PAUSED"
                        item.updatedAtEpochMs = Self.nowMs()
                        persistIfNotCancelled(item)
                        return
                    }
                    payload.requestUri = sniffed.streamUrl
                    payload.isHls = sniffed.isHls || sniffed.streamUrl.lowercased().contains(".m3u8")
                    payload.headers = sniffed.headers
                    payload.mimeType = sniffed.mimeType
                    item.localRef = payload.toJsonString()
                } catch SniffPriorityError.preemptedByForeground {
                    // Yield cleanly back to QUEUED so worker picks it up after foreground finishes
                    if !isCancelledOrPaused(id) {
                        item.state = "QUEUED"
                        item.updatedAtEpochMs = Self.nowMs()
                        persistIfNotCancelled(item)
                    }
                    return
                } catch {
                    if isCancelled(id) { return }
                    if isPaused(id) {
                        item.state = "PAUSED"
                        item.updatedAtEpochMs = Self.nowMs()
                        persistIfNotCancelled(item)
                        return
                    }
                    markFailed(&item, reason: error.localizedDescription)
                    return
                }
            }

            // 2. Execute MP4 or HLS download
            item.state = "DOWNLOADING"
            item.errorReason = nil
            item.updatedAtEpochMs = Self.nowMs()
            persistIfNotCancelled(item)

            do {
                let relPath: String
                if payload.isHls || payload.requestUri.lowercased().contains(".m3u8") {
                    relPath = try await downloadHls(item: &item, payload: &payload, cancelToken: httpCancel)
                    payload.isHls = true
                } else {
                    relPath = try await downloadMp4(item: &item, payload: &payload, cancelToken: httpCancel)
                    payload.isHls = false
                }
                if isCancelled(id) { return }
                payload.manifestPath = relPath
                item.localRef = payload.toJsonString()
                item.state = "COMPLETED"
                item.errorReason = nil
                if item.totalBytes <= 0 && item.downloadedBytes > 0 {
                    item.totalBytes = item.downloadedBytes
                }
                item.updatedAtEpochMs = Self.nowMs()
                persistIfNotCancelled(item)
                return
            } catch AnimeOfflineError.expiredStreamHttp(let code) {
                if isCancelled(id) { return }
                if reSniffAttempts < Self.maxReSniffCount {
                    guard ruleExists(payload.ruleName) else {
                        markFailed(&item, reason: AnimeOfflineError.ruleNotFound(payload.ruleName).localizedDescription)
                        return
                    }
                    reSniffAttempts += 1
                    payload.requestUri = ""
                    item.localRef = payload.toJsonString()
                    item.state = "QUEUED"
                    item.updatedAtEpochMs = Self.nowMs()
                    persistIfNotCancelled(item)
                    continue
                }
                markFailed(&item, reason: "片源链接多次过期 (HTTP \(code))，请稍后重试或更换规则")
                return
            } catch AnimeOfflineError.cancelled, PinnedHttpError.cancelled {
                if isCancelled(id) { return }
                item.state = "PAUSED"
                item.updatedAtEpochMs = Self.nowMs()
                persistIfNotCancelled(item)
                return
            } catch PinnedHttpError.connectionFailed, PinnedHttpError.timeout {
                if isCancelled(id) { return }
                // Background suspension / transient socket drop -> gracefully PAUSED preserving checkpoints
                item.state = "PAUSED"
                item.errorReason = "网络中断或后台挂起，已保留断点可继续下载"
                item.updatedAtEpochMs = Self.nowMs()
                persistIfNotCancelled(item)
                return
            } catch {
                if isCancelled(id) { return }
                if isPaused(id) {
                    item.state = "PAUSED"
                    item.updatedAtEpochMs = Self.nowMs()
                    persistIfNotCancelled(item)
                    return
                }
                markFailed(&item, reason: error.localizedDescription)
                return
            }
        }
    }

    // MARK: - MP4 Range Resume Downloader

    private func downloadMp4(
        item: inout StoredOfflineItem,
        payload: inout AnimeOfflinePayloadModel,
        cancelToken: HttpCancelToken
    ) async throws -> String {
        let epDir = episodeDirectory(bgmId: payload.bgmId, episodeId: payload.episodeId)
        try fm.createDirectory(at: epDir, withIntermediateDirectories: true)
        let partURL = epDir.appendingPathComponent("media.mp4.part", isDirectory: false)
        let finalURL = epDir.appendingPathComponent("media.mp4", isDirectory: false)
        let relPath = "\(epDir.lastPathComponent)/media.mp4"

        let remoteURL = try DefaultUpstreamAddressValidator.validateUrlSyntax(payload.requestUri)
        let existingSize = fileSize(partURL)
        var headers = payload.headers
        if existingSize > 0 {
            headers["Range"] = "bytes=\(existingSize)-"
        }

        let response = try httpClient.execute(method: "GET", url: remoteURL, headers: headers, cancelToken: cancelToken)
        defer { response.bodyReader.close() }

        if response.statusCode == 403 || response.statusCode == 410 {
            throw AnimeOfflineError.expiredStreamHttp(response.statusCode)
        }
        guard response.statusCode == 200 || response.statusCode == 206 else {
            throw AnimeOfflineError.httpStatus(response.statusCode)
        }

        var written: Int64 = 0
        var expectedTotal: Int64? = nil

        if response.statusCode == 206 {
            guard existingSize > 0,
                  let cr = response.header("content-range"),
                  let parsed = Self.parseContentRange(cr) else {
                throw AnimeOfflineError.invalidRangeResponse("缺少或非法 Content-Range")
            }
            guard parsed.start == existingSize else {
                throw AnimeOfflineError.invalidRangeResponse("返回起点 \(parsed.start) 与本地断点 \(existingSize) 错位")
            }
            if item.totalBytes > 0, let total = parsed.total, total != item.totalBytes {
                throw AnimeOfflineError.invalidRangeResponse("远端总长度变更 (\(total) != \(item.totalBytes))")
            }
            expectedTotal = parsed.total ?? (response.contentLength.map { existingSize + $0 })
            written = existingSize
        } else {
            // 200 OK: MUST truncate `.part` and rewrite from offset 0!
            try? fm.removeItem(at: partURL)
            fm.createFile(atPath: partURL.path, contents: nil)
            expectedTotal = response.contentLength
            written = 0
        }

        if !fm.fileExists(atPath: partURL.path) {
            fm.createFile(atPath: partURL.path, contents: nil)
        }
        let handle = try FileHandle(forWritingTo: partURL)
        defer { try? handle.close() }
        if response.statusCode == 206 {
            try handle.seekToEnd()
        } else {
            try handle.truncate(atOffset: 0)
        }

        if let total = expectedTotal, total > 0 {
            item.totalBytes = total
        }
        var lastPersistMs = Self.nowMs()

        while let chunk = try response.bodyReader.readChunk(maxBytes: 32_768) {
            if isCancelled(item.id) || isPaused(item.id) || cancelToken.isCancelled {
                throw AnimeOfflineError.cancelled
            }
            try handle.write(contentsOf: chunk)
            written += Int64(chunk.count)
            item.downloadedBytes = written
            let now = Self.nowMs()
            if now - lastPersistMs >= Self.progressThrottleMs {
                lastPersistMs = now
                item.updatedAtEpochMs = now
                persistIfNotCancelled(item)
            }
        }

        if isCancelled(item.id) || isPaused(item.id) {
            throw AnimeOfflineError.cancelled
        }
        if let expected = expectedTotal, written != expected {
            throw AnimeOfflineError.truncatedStream
        }
        if written == 0 {
            throw AnimeOfflineError.truncatedStream
        }

        try? handle.close()
        if fm.fileExists(atPath: finalURL.path) {
            try? fm.removeItem(at: finalURL)
        }
        try fm.moveItem(at: partURL, to: finalURL)
        item.downloadedBytes = written
        item.totalBytes = written
        return relPath
    }

    // MARK: - Mainstream HLS Downloader

    private func downloadHls(
        item: inout StoredOfflineItem,
        payload: inout AnimeOfflinePayloadModel,
        cancelToken: HttpCancelToken
    ) async throws -> String {
        let epDir = episodeDirectory(bgmId: payload.bgmId, episodeId: payload.episodeId)
        try fm.createDirectory(at: epDir, withIntermediateDirectories: true)
        let finalManifestURL = epDir.appendingPathComponent("index.m3u8", isDirectory: false)
        let relPath = "\(epDir.lastPathComponent)/index.m3u8"

        // Support BOTH remote HTTP(S) `.m3u8` and POST/Blob local `file:///` `.m3u8` input
        let (initialText, initialBaseURL, initialHeaders) = try fetchOrReadManifest(
            uri: payload.requestUri,
            headers: payload.headers,
            cancelToken: cancelToken
        )

        var mediaText = initialText
        var mediaBaseURL = initialBaseURL
        var mediaHeaders = initialHeaders

        // 1. Handle Master Playlist: reject separate `#EXT-X-MEDIA:TYPE=AUDIO,...,URI="..."` and pick highest BANDWIDTH
        if mediaText.contains("#EXT-X-STREAM-INF") {
            if Self.hasSeparateAudioRendition(mediaText) {
                throw AnimeOfflineError.unsupportedHlsFeature("暂不支持分离音轨 HLS 清单离线下载，请切换其他片源")
            }
            guard let bestVariant = Self.selectHighestBandwidthVariant(from: mediaText) else {
                throw AnimeOfflineError.invalidManifest("主清单未找到有效视频变体")
            }
            let variantURL = try resolveHlsURL(rawUri: bestVariant, relativeTo: initialBaseURL)
            let (variantBody, variantFinalURL, variantHeaders) = try fetchRemoteManifest(
                url: variantURL,
                headers: Self.scopedHeaders(initialHeaders, origin: initialBaseURL, target: variantURL),
                cancelToken: cancelToken
            )
            mediaText = variantBody
            mediaBaseURL = variantFinalURL
            mediaHeaders = variantHeaders
        }

        // 2. Reject unsupported HLS features cleanly (`SAMPLE-AES`/DRM, `#EXT-X-BYTERANGE`, separate audio)
        if Self.hasUnsupportedEncryption(mediaText) {
            throw AnimeOfflineError.unsupportedHlsFeature("不支持 DRM / SAMPLE-AES 加密流离线下载，请切换其他片源")
        }
        if mediaText.contains("#EXT-X-BYTERANGE") {
            throw AnimeOfflineError.unsupportedHlsFeature("暂不支持 #EXT-X-BYTERANGE 分片清单离线下载，请切换其他片源")
        }
        if Self.hasSeparateAudioRendition(mediaText) {
            throw AnimeOfflineError.unsupportedHlsFeature("暂不支持分离音轨 HLS 清单离线下载，请切换其他片源")
        }

        let lines = mediaText.replacingOccurrences(of: "\r\n", with: "\n")
            .split(separator: "\n", omittingEmptySubsequences: false)
            .map(String.init)

        // Count segments for progress estimation
        let segmentCount = lines.filter { l in
            let t = l.trimmingCharacters(in: .whitespaces)
            return !t.isEmpty && !t.hasPrefix("#")
        }.count
        guard segmentCount > 0 else {
            throw AnimeOfflineError.invalidManifest("媒体清单不含可下载分片")
        }

        var rewrittenLines: [String] = []
        rewrittenLines.reserveCapacity(lines.count)
        var downloadedKeyMap: [String: String] = [:] // remote URL -> local relative filename
        var downloadedMapMap: [String: String] = [:]
        var keyCounter = 0
        var mapCounter = 0
        var segCounter = 0
        var totalDownloadedBytes: Int64 = 0
        var lastPersistMs = Self.nowMs()

        for line in lines {
            if isCancelled(item.id) || isPaused(item.id) || cancelToken.isCancelled {
                throw AnimeOfflineError.cancelled
            }
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                rewrittenLines.append(line)
                continue
            }
            if trimmed.hasPrefix("#") {
                if trimmed.hasPrefix("#EXT-X-KEY"), let rawKeyUri = Self.extractUriAttribute(trimmed) {
                    let keyURL = try resolveHlsURL(rawUri: rawKeyUri, relativeTo: mediaBaseURL)
                    let localKeyName: String
                    if let cached = downloadedKeyMap[keyURL.absoluteString] {
                        localKeyName = cached
                    } else {
                        localKeyName = "key_\(keyCounter).bin"
                        keyCounter += 1
                        let keyFile = epDir.appendingPathComponent(localKeyName, isDirectory: false)
                        let bytes = try downloadSingleAssetAtomically(
                            url: keyURL,
                            destURL: keyFile,
                            headers: Self.scopedHeaders(mediaHeaders, origin: mediaBaseURL, target: keyURL),
                            cancelToken: cancelToken
                        )
                        totalDownloadedBytes += bytes
                        downloadedKeyMap[keyURL.absoluteString] = localKeyName
                    }
                    rewrittenLines.append(Self.replaceUriAttribute(trimmed, with: localKeyName))
                } else if trimmed.hasPrefix("#EXT-X-MAP"), let rawMapUri = Self.extractUriAttribute(trimmed) {
                    let mapURL = try resolveHlsURL(rawUri: rawMapUri, relativeTo: mediaBaseURL)
                    let localMapName: String
                    if let cached = downloadedMapMap[mapURL.absoluteString] {
                        localMapName = cached
                    } else {
                        let ext = mapURL.pathExtension.lowercased().isEmpty ? "mp4" : mapURL.pathExtension.lowercased()
                        localMapName = "init_\(mapCounter).\(ext)"
                        mapCounter += 1
                        let mapFile = epDir.appendingPathComponent(localMapName, isDirectory: false)
                        let bytes = try downloadSingleAssetAtomically(
                            url: mapURL,
                            destURL: mapFile,
                            headers: Self.scopedHeaders(mediaHeaders, origin: mediaBaseURL, target: mapURL),
                            cancelToken: cancelToken
                        )
                        totalDownloadedBytes += bytes
                        downloadedMapMap[mapURL.absoluteString] = localMapName
                    }
                    rewrittenLines.append(Self.replaceUriAttribute(trimmed, with: localMapName))
                } else {
                    // Preserves #EXT-X-MEDIA-SEQUENCE, #EXT-X-VERSION, #EXT-X-DISCONTINUITY, #EXT-X-TARGETDURATION, #EXTINF, etc.
                    rewrittenLines.append(line)
                }
                continue
            }

            // Media segment line
            let segURL = try resolveHlsURL(rawUri: trimmed, relativeTo: mediaBaseURL)
            let segExt = mediaText.contains("#EXT-X-MAP") && segURL.pathExtension.lowercased() == "m4s" ? "m4s" : "ts"
            let localSegName = String(format: "seg_%06d.%@", segCounter, segExt)
            segCounter += 1
            let segFile = epDir.appendingPathComponent(localSegName, isDirectory: false)

            if isCancelled(item.id) || isPaused(item.id) || cancelToken.isCancelled {
                throw AnimeOfflineError.cancelled
            }

            // Per-segment atomic checkpoint: skip already completed segments on resume!
            let segBytes: Int64
            if isFileNonEmpty(segFile) {
                segBytes = fileSize(segFile)
            } else {
                segBytes = try downloadSingleAssetAtomically(
                    url: segURL,
                    destURL: segFile,
                    headers: Self.scopedHeaders(mediaHeaders, origin: mediaBaseURL, target: segURL),
                    cancelToken: cancelToken
                )
            }
            totalDownloadedBytes += segBytes
            rewrittenLines.append(localSegName)

            item.downloadedBytes = totalDownloadedBytes
            if segCounter > 0 {
                let estimatedTotal = (totalDownloadedBytes * Int64(segmentCount)) / Int64(segCounter)
                item.totalBytes = max(estimatedTotal, totalDownloadedBytes)
            }
            let now = Self.nowMs()
            if now - lastPersistMs >= Self.progressThrottleMs {
                lastPersistMs = now
                item.updatedAtEpochMs = now
                persistIfNotCancelled(item)
            }
        }

        let finalManifestText = rewrittenLines.joined(separator: "\n")
        let manifestTmp = epDir.appendingPathComponent("index.m3u8.part", isDirectory: false)
        try Data(finalManifestText.utf8).write(to: manifestTmp, options: .atomic)
        if fm.fileExists(atPath: finalManifestURL.path) {
            try? fm.removeItem(at: finalManifestURL)
        }
        try fm.moveItem(at: manifestTmp, to: finalManifestURL)

        item.downloadedBytes = totalDownloadedBytes
        item.totalBytes = totalDownloadedBytes
        return relPath
    }

    private func fetchOrReadManifest(
        uri: String,
        headers: [String: String],
        cancelToken: HttpCancelToken
    ) throws -> (String, URL, [String: String]) {
        if uri.lowercased().hasPrefix("file://"), let fileURL = URL(string: uri) {
            let data = try Data(contentsOf: fileURL)
            guard data.count <= LocalMediaProxyServer.maxManifestBytes,
                  let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
                throw AnimeOfflineError.invalidManifest("本地嗅探清单过大或编码错误")
            }
            return (text, fileURL, PinnedIpHttpClient.removingCredentials(headers))
        }
        let remoteURL = try DefaultUpstreamAddressValidator.validateUrlSyntax(uri)
        return try fetchRemoteManifest(url: remoteURL, headers: headers, cancelToken: cancelToken)
    }

    private func fetchRemoteManifest(
        url: URL,
        headers: [String: String],
        cancelToken: HttpCancelToken
    ) throws -> (String, URL, [String: String]) {
        let resp = try httpClient.execute(method: "GET", url: url, headers: headers, cancelToken: cancelToken)
        defer { resp.bodyReader.close() }
        if resp.statusCode == 403 || resp.statusCode == 410 {
            throw AnimeOfflineError.expiredStreamHttp(resp.statusCode)
        }
        guard resp.statusCode >= 200 && resp.statusCode < 300 else {
            throw AnimeOfflineError.httpStatus(resp.statusCode)
        }
        let data = try resp.bodyReader.readAll(maxBytes: LocalMediaProxyServer.maxManifestBytes)
        guard let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            throw AnimeOfflineError.invalidManifest("远端清单编码异常")
        }
        return (text, resp.finalURL, resp.requestHeaders)
    }

    private func downloadSingleAssetAtomically(
        url: URL,
        destURL: URL,
        headers: [String: String],
        cancelToken: HttpCancelToken
    ) throws -> Int64 {
        let resp = try httpClient.execute(method: "GET", url: url, headers: headers, cancelToken: cancelToken)
        defer { resp.bodyReader.close() }
        if resp.statusCode == 403 || resp.statusCode == 410 {
            throw AnimeOfflineError.expiredStreamHttp(resp.statusCode)
        }
        guard resp.statusCode >= 200 && resp.statusCode < 300 else {
            throw AnimeOfflineError.httpStatus(resp.statusCode)
        }
        let partURL = destURL.appendingPathExtension("part")
        try? fm.removeItem(at: partURL)
        fm.createFile(atPath: partURL.path, contents: nil)
        let handle = try FileHandle(forWritingTo: partURL)
        var written: Int64 = 0
        do {
            while let chunk = try resp.bodyReader.readChunk(maxBytes: 32_768) {
                if cancelToken.isCancelled {
                    try? handle.close()
                    try? fm.removeItem(at: partURL)
                    throw AnimeOfflineError.cancelled
                }
                try handle.write(contentsOf: chunk)
                written += Int64(chunk.count)
            }
            try handle.close()
        } catch {
            try? handle.close()
            try? fm.removeItem(at: partURL)
            throw error
        }
        if let expected = resp.contentLength, written != expected {
            try? fm.removeItem(at: partURL)
            throw AnimeOfflineError.truncatedStream
        }
        guard written > 0 else {
            try? fm.removeItem(at: partURL)
            throw AnimeOfflineError.truncatedStream
        }
        if fm.fileExists(atPath: destURL.path) {
            try? fm.removeItem(at: destURL)
        }
        try fm.moveItem(at: partURL, to: destURL)
        return written
    }

    // MARK: - Helpers

    private func episodeDirectory(bgmId: Int64, episodeId: String) -> URL {
        layout.offlineDir(domainId: Self.domainId)
            .appendingPathComponent(Self.episodeFolderName(bgmId: bgmId, episodeId: episodeId), isDirectory: true)
    }

    private func markFailed(_ item: inout StoredOfflineItem, reason: String) {
        item.state = "FAILED"
        item.errorReason = reason
        item.updatedAtEpochMs = Self.nowMs()
        persistIfNotCancelled(item)
    }

    private func persistIfNotCancelled(_ item: StoredOfflineItem) {
        if isCancelled(item.id) { return }
        store.upsert(item)
    }

    private func isCancelled(_ id: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return cancelledIds.contains(id)
    }

    private func isPaused(_ id: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return pausedIds.contains(id)
    }

    private func isCancelledOrPaused(_ id: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return cancelledIds.contains(id) || pausedIds.contains(id)
    }

    private func resolveHlsURL(rawUri: String, relativeTo baseURL: URL) throws -> URL {
        let trimmed = rawUri.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("//"), let scheme = baseURL.scheme, scheme.hasPrefix("http") {
            return try DefaultUpstreamAddressValidator.validateUrlSyntax("\(scheme):\(trimmed)")
        }
        if trimmed.lowercased().hasPrefix("http://") || trimmed.lowercased().hasPrefix("https://") {
            return try DefaultUpstreamAddressValidator.validateUrlSyntax(trimmed)
        }
        guard let resolved = URL(string: trimmed, relativeTo: baseURL)?.absoluteURL else {
            throw AnimeOfflineError.invalidManifest("无法解析 HLS 子地址: \(trimmed)")
        }
        return try DefaultUpstreamAddressValidator.validateUrlSyntax(resolved.absoluteString)
    }

    private static func scopedHeaders(_ originHeaders: [String: String], origin: URL, target: URL) -> [String: String] {
        PinnedIpHttpClient.isSameOrigin(origin, target) ? originHeaders : PinnedIpHttpClient.removingCredentials(originHeaders)
    }

    private static func hasSeparateAudioRendition(_ manifest: String) -> Bool {
        for line in manifest.components(separatedBy: .newlines) {
            let t = line.trimmingCharacters(in: .whitespaces).uppercased()
            if t.hasPrefix("#EXT-X-MEDIA:") && t.contains("TYPE=AUDIO") && t.contains("URI=\"") {
                return true
            }
        }
        return false
    }

    private static func hasUnsupportedEncryption(_ manifest: String) -> Bool {
        for line in manifest.components(separatedBy: .newlines) {
            let t = line.trimmingCharacters(in: .whitespaces).uppercased()
            guard t.hasPrefix("#EXT-X-KEY:") else { continue }
            if t.contains("METHOD=SAMPLE-AES") || t.contains("METHOD=SAMPLE-AES-CTR") || t.contains("COM.APPLE.STREAMINGKEYDELIVERY") {
                return true
            }
            if !t.contains("METHOD=NONE") && !t.contains("METHOD=AES-128") {
                return true
            }
        }
        return false
    }

    public static func selectHighestBandwidthVariant(from masterManifest: String) -> String? {
        let lines = masterManifest.replacingOccurrences(of: "\r\n", with: "\n")
            .split(separator: "\n", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespaces) }
        var bestBandwidth: Int64 = -1
        var bestUri: String?
        var idx = 0
        while idx < lines.count {
            let line = lines[idx]
            if line.hasPrefix("#EXT-X-STREAM-INF:") {
                let bw = parseBandwidth(line) ?? 0
                var j = idx + 1
                while j < lines.count && (lines[j].isEmpty || lines[j].hasPrefix("#")) {
                    j += 1
                }
                if j < lines.count, !lines[j].isEmpty {
                    if bw > bestBandwidth {
                        bestBandwidth = bw
                        bestUri = lines[j]
                    }
                }
                idx = j
            }
            idx += 1
        }
        return bestUri
    }

    private static func parseBandwidth(_ streamInfLine: String) -> Int64? {
        let upper = streamInfLine.uppercased()
        guard let range = upper.range(of: "BANDWIDTH=") else { return nil }
        let tail = upper[range.upperBound...]
        let digits = tail.prefix { $0.isNumber }
        return Int64(digits)
    }

    private static func extractUriAttribute(_ line: String) -> String? {
        guard let start = line.range(of: "URI=\"") else { return nil }
        let rest = line[start.upperBound...]
        guard let end = rest.firstIndex(of: "\"") else { return nil }
        return String(rest[..<end])
    }

    private static func replaceUriAttribute(_ line: String, with newUri: String) -> String {
        guard let start = line.range(of: "URI=\"") else { return line }
        let rest = line[start.upperBound...]
        guard let end = rest.firstIndex(of: "\"") else { return line }
        return String(line[..<start.upperBound]) + newUri + String(line[end...])
    }

    private static func extractHlsRelativeRefs(from manifest: String) -> [String] {
        var refs: [String] = []
        for raw in manifest.components(separatedBy: .newlines) {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty { continue }
            if line.hasPrefix("#") {
                if (line.hasPrefix("#EXT-X-KEY") || line.hasPrefix("#EXT-X-MAP")),
                   let uri = extractUriAttribute(line), !uri.isEmpty {
                    refs.append(uri)
                }
            } else {
                refs.append(line)
            }
        }
        return refs
    }

    private static func parseContentRange(_ header: String) -> (start: Int64, end: Int64, total: Int64?)? {
        let trimmed = header.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.lowercased().hasPrefix("bytes ") else { return nil }
        let spec = String(trimmed.dropFirst(6))
        let slashParts = spec.split(separator: "/", maxSplits: 1)
        guard slashParts.count == 2 else { return nil }
        let rangeParts = slashParts[0].split(separator: "-", maxSplits: 1)
        guard rangeParts.count == 2,
              let start = Int64(rangeParts[0]),
              let end = Int64(rangeParts[1]),
              end >= start else { return nil }
        let totalStr = String(slashParts[1]).trimmingCharacters(in: .whitespaces)
        let total = totalStr == "*" ? nil : Int64(totalStr)
        return (start, end, total)
    }

    private func fileSize(_ url: URL) -> Int64 {
        (try? fm.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
    }

    private func isFileNonEmpty(_ url: URL) -> Bool {
        fileSize(url) > 0
    }

    private static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }
}
