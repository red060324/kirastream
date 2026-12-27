import AVFoundation
import Foundation
import KiraIOSCore

/// `AVAssetResourceLoaderDelegate` for progressive online audio streams (MP3/M4A/FLAC/WAV/AIFF):
/// - Injects isolated per-track custom headers without leaking cookies
/// - Supplies exact Apple UTI (including `org.xiph.flac`)
/// - Supports `206 Partial Content` byte-range delivery + music `LruDiskCache` write-through,
///   and safely degrades to sequential delivery when upstream returns `200 OK` or omits `Content-Length`
/// - Immediately cancels the underlying `URLSessionDataTask` on `resourceLoader(_:didCancel:)`
final class ProgressiveAssetResourceLoader: NSObject, AVAssetResourceLoaderDelegate, URLSessionDataDelegate {
    private let headers: [String: String]
    private let cacheKey: String?
    private let streamCache: LruDiskCache?
    private let fallbackUti: String
    private let queue = DispatchQueue(label: "io.github.red060324.kirastream.audio.loader")
    private let delegateQueue: OperationQueue
    private var session: URLSession!

    private final class ActiveRequest {
        let loadingRequest: AVAssetResourceLoadingRequest
        let task: URLSessionDataTask
        var responseBuffer = Data()
        var isFullRangeFromZero = false
        var expectedTotalLength: Int64?
        var bytesDeliveredToDataRequest: Int64 = 0
        var ignoredRangeWith200 = false

        init(loadingRequest: AVAssetResourceLoadingRequest, task: URLSessionDataTask) {
            self.loadingRequest = loadingRequest
            self.task = task
        }
    }

    private var activeRequests: [Int: ActiveRequest] = [:]
    private var loadingToTaskId: [ObjectIdentifier: Int] = [:]

    /// Diagnostic hook incremented whenever `didCancel` cancels an in-flight upstream task.
    var onUpstreamTaskCancelled: (() -> Void)?

    init(
        headers: [String: String],
        cacheKey: String?,
        streamCache: LruDiskCache?,
        uti: String,
        urlSessionConfiguration: URLSessionConfiguration? = nil
    ) {
        self.headers = headers
        self.cacheKey = cacheKey
        self.streamCache = streamCache
        self.fallbackUti = uti

        let opQueue = OperationQueue()
        opQueue.maxConcurrentOperationCount = 1
        opQueue.underlyingQueue = queue
        self.delegateQueue = opQueue

        super.init()

        let cfg = urlSessionConfiguration ?? {
            let c = URLSessionConfiguration.ephemeral
            c.httpShouldSetCookies = false
            c.httpCookieAcceptPolicy = .never
            c.httpCookieStorage = nil
            c.urlCache = nil
            c.requestCachePolicy = .reloadIgnoringLocalCacheData
            return c
        }()
        self.session = URLSession(configuration: cfg, delegate: self, delegateQueue: opQueue)
    }

    var loaderQueue: DispatchQueue { queue }

    func invalidateAndCancelAll() {
        queue.async { [weak self] in
            guard let self else { return }
            for (_, req) in self.activeRequests {
                req.task.cancel()
            }
            self.activeRequests.removeAll()
            self.loadingToTaskId.removeAll()
            self.session.invalidateAndCancel()
        }
    }

    // MARK: - AVAssetResourceLoaderDelegate

    func resourceLoader(
        _ resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest
    ) -> Bool {
        guard let customUrl = loadingRequest.request.url,
              let originalUrl = ProgressiveAudioPolicy.restoreOriginalUrl(from: customUrl) else {
            return false
        }

        // 1. Fast path: serve completely cached file from music STREAM_CACHE
        if let cacheKey, let cachedData = streamCache?.read(key: cacheKey), !cachedData.isEmpty {
            if let info = loadingRequest.contentInformationRequest {
                info.contentType = fallbackUti
                info.contentLength = Int64(cachedData.count)
                info.isByteRangeAccessSupported = true
            }
            if let dataReq = loadingRequest.dataRequest {
                let start = Int(max(dataReq.currentOffset, dataReq.requestedOffset))
                if start < cachedData.count {
                    let end = dataReq.requestsAllDataToEndOfResource
                        ? cachedData.count
                        : min(start + dataReq.requestedLength, cachedData.count)
                    if end > start {
                        dataReq.respond(with: cachedData.subdata(in: start..<end))
                    }
                }
            }
            loadingRequest.finishLoading()
            return true
        }

        // 2. Upstream streaming request with per-track isolated headers
        var urlRequest = URLRequest(url: originalUrl)
        urlRequest.cachePolicy = .reloadIgnoringLocalCacheData
        for (k, v) in headers {
            urlRequest.setValue(v, forHTTPHeaderField: k)
        }

        var isFullFromZero = false
        if let dataReq = loadingRequest.dataRequest {
            let offset = max(dataReq.currentOffset, dataReq.requestedOffset)
            if dataReq.requestsAllDataToEndOfResource {
                urlRequest.setValue("bytes=\(offset)-", forHTTPHeaderField: "Range")
                isFullFromZero = (offset == 0)
            } else if dataReq.requestedLength > 0 {
                let end = offset + Int64(dataReq.requestedLength) - 1
                urlRequest.setValue("bytes=\(offset)-\(end)", forHTTPHeaderField: "Range")
            }
        }

        let task = session.dataTask(with: urlRequest)
        let active = ActiveRequest(loadingRequest: loadingRequest, task: task)
        active.isFullRangeFromZero = isFullFromZero
        activeRequests[task.taskIdentifier] = active
        loadingToTaskId[ObjectIdentifier(loadingRequest)] = task.taskIdentifier
        task.resume()
        return true
    }

    func resourceLoader(
        _ resourceLoader: AVAssetResourceLoader,
        didCancel loadingRequest: AVAssetResourceLoadingRequest
    ) {
        let key = ObjectIdentifier(loadingRequest)
        if let taskId = loadingToTaskId.removeValue(forKey: key),
           let active = activeRequests.removeValue(forKey: taskId) {
            active.task.cancel()
            onUpstreamTaskCancelled?()
        }
    }

    // MARK: - URLSessionDataDelegate

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let active = activeRequests[dataTask.taskIdentifier] else {
            completionHandler(.cancel)
            return
        }

        let http = response as? HTTPURLResponse
        let status = http?.statusCode ?? 200
        if !(200...299).contains(status) {
            let err = NSError(
                domain: "KiraProgressiveAudio",
                code: status,
                userInfo: [NSLocalizedDescriptionKey: "音频源返回状态码 HTTP \(status)"]
            )
            active.loadingRequest.finishLoading(with: err)
            cleanup(taskId: dataTask.taskIdentifier)
            completionHandler(.cancel)
            return
        }

        let contentRange = http?.value(forHTTPHeaderField: "Content-Range")
        let acceptRanges = http?.value(forHTTPHeaderField: "Accept-Ranges")
        let expectedLen = response.expectedContentLength > 0 ? response.expectedContentLength : nil
        let decision = ProgressiveAudioPolicy.decideDelivery(
            statusCode: status,
            contentRangeHeader: contentRange,
            contentLengthHeader: expectedLen,
            acceptRangesHeader: acceptRanges
        )

        let resolvedUti: String
        switch ProgressiveAudioPolicy.inspectFormat(
            urlString: response.url?.absoluteString ?? "",
            mimeType: response.mimeType
        ) {
        case .supported(let uti, _):
            resolvedUti = uti
        case .unsupported(_, let msg):
            let err = NSError(
                domain: "KiraProgressiveAudio",
                code: -415,
                userInfo: [NSLocalizedDescriptionKey: msg]
            )
            active.loadingRequest.finishLoading(with: err)
            cleanup(taskId: dataTask.taskIdentifier)
            completionHandler(.cancel)
            return
        }

        if let info = active.loadingRequest.contentInformationRequest {
            info.contentType = resolvedUti
            switch decision {
            case .byteRangeCached(let totalLength):
                info.isByteRangeAccessSupported = true
                info.contentLength = totalLength
                active.expectedTotalLength = totalLength
            case .sequentialStreamFallback(let knownLength):
                info.isByteRangeAccessSupported = false
                active.ignoredRangeWith200 = (status == 200)
                if let knownLength {
                    info.contentLength = knownLength
                    active.expectedTotalLength = knownLength
                }
            }
        } else if status == 200 {
            active.ignoredRangeWith200 = true
        }

        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let active = activeRequests[dataTask.taskIdentifier] else { return }
        if active.isFullRangeFromZero && cacheKey != nil && streamCache != nil {
            // Cap in-memory write-through buffer at 64 MB per track for safety
            if active.responseBuffer.count + data.count <= 64 * 1024 * 1024 {
                active.responseBuffer.append(data)
            }
        }
        guard let dataReq = active.loadingRequest.dataRequest else { return }
        if !dataReq.requestsAllDataToEndOfResource {
            let remaining = Int64(dataReq.requestedLength) - active.bytesDeliveredToDataRequest
            guard remaining > 0 else { return }
            let slice = data.count > Int(remaining) ? data.prefix(Int(remaining)) : data
            dataReq.respond(with: slice)
            active.bytesDeliveredToDataRequest += Int64(slice.count)
            if active.bytesDeliveredToDataRequest >= Int64(dataReq.requestedLength) && active.ignoredRangeWith200 {
                active.loadingRequest.finishLoading()
                cleanup(taskId: dataTask.taskIdentifier)
                dataTask.cancel()
            }
        } else {
            dataReq.respond(with: data)
            active.bytesDeliveredToDataRequest += Int64(data.count)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let active = activeRequests[task.taskIdentifier] else { return }
        defer { cleanup(taskId: task.taskIdentifier) }

        if let error = error as NSError? {
            if error.domain == NSURLErrorDomain && error.code == NSURLErrorCancelled {
                return
            }
            active.loadingRequest.finishLoading(with: error)
            return
        }

        if active.isFullRangeFromZero,
           let cacheKey,
           let streamCache,
           !active.responseBuffer.isEmpty,
           (active.expectedTotalLength == nil || Int64(active.responseBuffer.count) == active.expectedTotalLength) {
            _ = try? streamCache.write(key: cacheKey, data: active.responseBuffer)
        }
        active.loadingRequest.finishLoading()
    }

    private func cleanup(taskId: Int) {
        if let active = activeRequests.removeValue(forKey: taskId) {
            loadingToTaskId.removeValue(forKey: ObjectIdentifier(active.loadingRequest))
        }
    }
}
