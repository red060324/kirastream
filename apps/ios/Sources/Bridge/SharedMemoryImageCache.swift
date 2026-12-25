import Foundation
import KiraIOSCore
import UIKit

/// Process-wide dual-domain image cache:
/// - Shares a SINGLE process-level `NSCache` memory pool capped at 25% of physical memory (max 128 MB)
///   so anime and music covers never double-allocate RAM.
/// - Physically segregates disk directories per `domainId` (`Caches/KiraStream/meta_cover/<domain>/covers`),
///   ensuring OST previews and music player cover extraction write ONLY to the `"music"` domain directory.
public final class SharedMemoryImageCache: @unchecked Sendable {
    public let memoryCache: NSCache<NSString, UIImage>
    public let memoryLimitBytes: Int
    private let layout: DomainStorageLayout
    private let session: URLSession
    private let lock = NSLock()
    private var diskCaches: [String: LruDiskCache] = [:]

    public init(
        layout: DomainStorageLayout,
        memoryLimitBytes: Int? = nil,
        session: URLSession? = nil
    ) {
        self.layout = layout
        let quarterRam = Int(min(ProcessInfo.processInfo.physicalMemory / 4, 128 * 1024 * 1024))
        let effectiveLimit = max(memoryLimitBytes ?? quarterRam, 4 * 1024 * 1024)
        self.memoryLimitBytes = effectiveLimit

        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = effectiveLimit
        self.memoryCache = cache

        if let provided = session {
            self.session = provided
        } else {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.httpShouldSetCookies = false
            cfg.httpCookieAcceptPolicy = .never
            cfg.httpCookieStorage = nil
            cfg.urlCache = nil
            cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
            cfg.timeoutIntervalForRequest = 15
            self.session = URLSession(configuration: cfg)
        }
    }

    private func diskCache(for domainId: String) -> LruDiskCache {
        lock.lock()
        defer { lock.unlock() }
        if let existing = diskCaches[domainId] {
            return existing
        }
        let dir = layout.metaCoverDir(domainId: domainId)
        let cache = LruDiskCache(directoryURL: dir, maxBytes: 100 * 1024 * 1024)
        diskCaches[domainId] = cache
        return cache
    }

    private func cacheKey(urlString: String, domainId: String) -> String {
        "\(domainId)::\(urlString)"
    }

    public func storeInMemoryAndDisk(data: Data, urlString: String, domainId: String) -> UIImage? {
        guard !urlString.isEmpty, let image = UIImage(data: data) else { return nil }
        _ = try? diskCache(for: domainId).write(key: urlString, data: data)
        let cost = estimateImageCostBytes(image)
        memoryCache.setObject(image, forKey: cacheKey(urlString: urlString, domainId: domainId) as NSString, cost: cost)
        return image
    }

    public func cachedImage(urlString: String, domainId: String) -> UIImage? {
        guard !urlString.isEmpty else { return nil }
        let key = cacheKey(urlString: urlString, domainId: domainId) as NSString
        if let hit = memoryCache.object(forKey: key) {
            return hit
        }
        if let data = diskCache(for: domainId).read(key: urlString), let img = UIImage(data: data) {
            memoryCache.setObject(img, forKey: key, cost: estimateImageCostBytes(img))
            return img
        }
        return nil
    }

    public func loadImageData(urlString: String, domainId: String) async -> Data? {
        guard !urlString.isEmpty else { return nil }
        let disk = diskCache(for: domainId)
        if let existing = disk.read(key: urlString) {
            return existing
        }
        guard let url = URL(string: urlString) else { return nil }
        var req = URLRequest(url: url)
        req.cachePolicy = .reloadIgnoringLocalCacheData
        req.setValue(
            "kirastream/kirastream-ios/1.7.0 (https://github.com/red060324/kirastream)",
            forHTTPHeaderField: "User-Agent"
        )
        do {
            let (data, response) = try await session.data(for: req)
            if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                return nil
            }
            guard !data.isEmpty else { return nil }
            _ = try? disk.write(key: urlString, data: data)
            if let img = UIImage(data: data) {
                let key = cacheKey(urlString: urlString, domainId: domainId) as NSString
                memoryCache.setObject(img, forKey: key, cost: estimateImageCostBytes(img))
            }
            return data
        } catch {
            return nil
        }
    }

    public func loadImage(urlString: String, domainId: String) async -> UIImage? {
        if let cached = cachedImage(urlString: urlString, domainId: domainId) {
            return cached
        }
        guard let data = await loadImageData(urlString: urlString, domainId: domainId) else {
            return nil
        }
        return UIImage(data: data)
    }

    public func clearMemory() {
        memoryCache.removeAllObjects()
    }

    private func estimateImageCostBytes(_ image: UIImage) -> Int {
        guard let cg = image.cgImage else { return 64 * 1024 }
        return max(cg.bytesPerRow * cg.height, 4096)
    }
}
