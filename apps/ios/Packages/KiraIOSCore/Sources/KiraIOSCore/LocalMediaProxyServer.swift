import Darwin
import Foundation
import Security

public enum ProxySecurityError: Error, LocalizedError, Equatable, Sendable {
    case bindFailed(String)
    case pathTraversalBlocked(String)
    case invalidTargetURL(String)

    public var errorDescription: String? {
        switch self {
        case .bindFailed(let msg): return "本地媒体回环代理启动失败: \(msg)"
        case .pathTraversalBlocked(let path): return "拒绝越界本地媒体路径: \(path)"
        case .invalidTargetURL(let raw): return "非法媒体目标地址: \(raw)"
        }
    }
}

public struct RegisteredProxyMedia: Equatable, Sendable {
    public let mediaId: String
    public let fileExtension: String
    public let url: URL

    public init(mediaId: String, fileExtension: String, url: URL) {
        self.mediaId = mediaId
        self.fileExtension = fileExtension
        self.url = url
    }
}

public enum ProxyRebindResult: Equatable, Sendable {
    case alive(port: UInt16)
    case rebound(oldPort: UInt16, newPort: UInt16)
}

/// Pure-Swift controlled `127.0.0.1:0` loopback HTTP 206 & HLS `.m3u8` media proxy.
///
/// Security & lifecycle invariants:
/// - Listens strictly on `127.0.0.1:0` with `SO_NOSIGPIPE = 1` on listening and client FDs.
/// - Constant-time 256-bit `sessionToken` validation on `/stream/<token>/<mediaId>.<ext>`.
/// - Bounded LRU `targetRegistry` (default 4,096 entries).
/// - Upstream traffic runs exclusively through `PinnedIpHttpClient` (zero-TOCTOU anti-SSRF/DNS-rebinding).
/// - Recursive `.m3u8` rewrite (`<= 2 MB` cap, never cached in `StreamingStreamCache` so dynamic port rebind
///   always yields current port URLs); pure offline files enforce `allowRemoteChildUris == false`.
/// - Pull-based 32 KB streaming backpressure, half-close-safe (`shutdown(SHUT_WR)`) client disconnect
///   detection cancelling upstream within `<= 500ms`, and `ensureAliveOrRebind()` foreground socket recovery.
public final class LocalMediaProxyServer: @unchecked Sendable {
    public static let defaultMaxEntries = 4_096
    public static let maxManifestBytes = 2 * 1024 * 1024
    private static let streamChunkBytes = 32_768

    private enum ProxyTarget {
        case remote(
            domainId: String,
            url: URL,
            headers: [String: String],
            cacheKey: String?,
            fileExtension: String,
            contentType: String
        )
        case localFile(
            domainId: String,
            canonicalFileURL: URL,
            headers: [String: String],
            allowRemoteChildUris: Bool,
            fileExtension: String,
            contentType: String
        )
    }

    private let streamCacheProvider: @Sendable (String) -> StreamingStreamCache?
    private let maxEntries: Int
    private let stateLock = NSLock()
    private let registryLock = NSLock()
    private let rootsLock = NSLock()
    private let workerQueue = DispatchQueue(label: "kira.local.proxy.worker", attributes: .concurrent)

    private var allowedCanonicalRoots: [String] = []
    private var listeningFD: Int32 = -1
    private var currentPort: UInt16 = 0
    private var listenerGeneration: UInt64 = 0
    private var stopped: Bool = false
    private var activeCancelTokens: [UUID: (token: HttpCancelToken, fd: Int32)] = [:]

    private let sessionTokenBytes: [UInt8]
    public let sessionToken: String

    private var mediaIdSeq: UInt64 = 0
    private var targetMap: [String: ProxyTarget] = [:]
    private var lruOrder: [String] = [] // oldest at index 0, newest at end

    private var validator: UpstreamAddressValidating!
    public private(set) var httpClient: PinnedIpHttpClient!
    public var onPortRebound: (@Sendable (UInt16) -> Void)?

    public init(
        streamCacheProvider: @escaping @Sendable (String) -> StreamingStreamCache? = { _ in nil },
        allowedLocalRoots: [URL] = [],
        addressValidator: UpstreamAddressValidating? = nil,
        trustAnchorsForTest: [SecCertificate]? = nil,
        readTimeoutSeconds: TimeInterval = 15.0,
        maxEntries: Int = LocalMediaProxyServer.defaultMaxEntries
    ) throws {
        self.streamCacheProvider = streamCacheProvider
        self.maxEntries = max(maxEntries, 1)

        var tokenRaw = [UInt8](repeating: 0, count: 32)
        let rc = SecRandomCopyBytes(kSecRandomDefault, tokenRaw.count, &tokenRaw)
        if rc != errSecSuccess {
            for i in 0..<tokenRaw.count { tokenRaw[i] = UInt8.random(in: 0...255) }
        }
        self.sessionTokenBytes = tokenRaw
        self.sessionToken = tokenRaw.map { String(format: "%02x", $0) }.joined()

        for root in allowedLocalRoots {
            if let canonical = Self.canonicalizePath(root.path) {
                self.allowedCanonicalRoots.append(canonical)
            }
        }

        try bindNewListeningSocketLocked()

        let portProvider: @Sendable () -> UInt16 = { [weak self] in
            self?.port ?? 0
        }
        let resolvedValidator = addressValidator ?? DefaultUpstreamAddressValidator(proxyPortProvider: portProvider)
        self.validator = resolvedValidator
        self.httpClient = PinnedIpHttpClient(
            validator: resolvedValidator,
            connectTimeoutSeconds: 10.0,
            readTimeoutSeconds: readTimeoutSeconds,
            trustAnchorsForTest: trustAnchorsForTest
        )
        startAcceptLoop(fd: listeningFD, generation: listenerGeneration)
    }

    deinit {
        stop()
    }

    public var port: UInt16 {
        stateLock.lock()
        defer { stateLock.unlock() }
        return currentPort
    }

    public var activeUpstreamCount: Int {
        httpClient.activeConnectionCount
    }

    public func addAllowedLocalRoot(_ url: URL) {
        guard let canonical = Self.canonicalizePath(url.path) else { return }
        rootsLock.lock()
        if !allowedCanonicalRoots.contains(canonical) {
            allowedCanonicalRoots.append(canonical)
        }
        rootsLock.unlock()
    }

    public func url(forMediaId mediaId: String, fileExtension: String) -> URL {
        let cleanExt = Self.sanitizeExtension(fileExtension)
        let current = port
        return URL(string: "http://127.0.0.1:\(current)/stream/\(sessionToken)/\(mediaId).\(cleanExt)")!
    }

    @discardableResult
    public func registerRemote(
        domainId: String,
        url remoteURL: URL,
        headers: [String: String] = [:],
        cacheKey: String? = nil,
        preferredExtension: String? = nil,
        contentType: String? = nil
    ) throws -> RegisteredProxyMedia {
        let validated = try DefaultUpstreamAddressValidator.validateUrlSyntax(remoteURL.absoluteString)
        let inferredExt = preferredExtension.map(Self.sanitizeExtension)
            ?? Self.inferExtension(from: validated, contentType: contentType, defaultExt: "mp4")
        let resolvedMime = contentType ?? Self.defaultContentType(forExtension: inferredExt)
        let mediaId = putTarget(.remote(
            domainId: domainId,
            url: validated,
            headers: headers,
            cacheKey: cacheKey,
            fileExtension: inferredExt,
            contentType: resolvedMime
        ))
        return RegisteredProxyMedia(
            mediaId: mediaId,
            fileExtension: inferredExt,
            url: self.url(forMediaId: mediaId, fileExtension: inferredExt)
        )
    }

    @discardableResult
    public func registerLocalFile(
        domainId: String,
        fileURL: URL,
        headers: [String: String] = [:],
        allowRemoteChildUris: Bool = false,
        preferredExtension: String? = nil,
        contentType: String? = nil
    ) throws -> RegisteredProxyMedia {
        let canonicalURL = try validateLocalSandboxPath(fileURL.path)
        let ext = preferredExtension.map(Self.sanitizeExtension)
            ?? Self.inferExtension(from: canonicalURL, contentType: contentType, defaultExt: "mp4")
        let mime = contentType ?? Self.defaultContentType(forExtension: ext)
        let mediaId = putTarget(.localFile(
            domainId: domainId,
            canonicalFileURL: canonicalURL,
            headers: headers,
            allowRemoteChildUris: allowRemoteChildUris,
            fileExtension: ext,
            contentType: mime
        ))
        return RegisteredProxyMedia(
            mediaId: mediaId,
            fileExtension: ext,
            url: self.url(forMediaId: mediaId, fileExtension: ext)
        )
    }

    /// Probes real TCP connectivity to `127.0.0.1:<currentPort>` on foreground resume.
    /// If the OS reclaimed the listening socket during suspension, atomically rebinds a fresh
    /// `127.0.0.1:0` port while preserving `sessionToken` and `targetRegistry`.
    @discardableResult
    public func ensureAliveOrRebind() throws -> ProxyRebindResult {
        stateLock.lock()
        if stopped {
            stateLock.unlock()
            throw ProxySecurityError.bindFailed("代理服务已关闭")
        }
        let oldPort = currentPort
        let oldFD = listeningFD
        stateLock.unlock()

        if oldFD >= 0 && Self.probeLoopbackConnect(port: oldPort) {
            return .alive(port: oldPort)
        }

        stateLock.lock()
        if stopped {
            stateLock.unlock()
            throw ProxySecurityError.bindFailed("代理服务已关闭")
        }
        if listeningFD >= 0 {
            Darwin.shutdown(listeningFD, SHUT_RDWR)
            Darwin.close(listeningFD)
            listeningFD = -1
        }
        try bindNewListeningSocketLocked()
        let newPort = currentPort
        let newFD = listeningFD
        let gen = listenerGeneration
        let reboundCallback = onPortRebound
        stateLock.unlock()

        startAcceptLoop(fd: newFD, generation: gen)
        reboundCallback?(newPort)
        return .rebound(oldPort: oldPort, newPort: newPort)
    }

    /// Test hook simulating iOS background suspension reclaiming the POSIX listening socket.
    public func simulateInvalidateListeningSocketForTesting() {
        stateLock.lock()
        if listeningFD >= 0 {
            Darwin.shutdown(listeningFD, SHUT_RDWR)
            Darwin.close(listeningFD)
            listeningFD = -1
        }
        stateLock.unlock()
    }

    public func stop() {
        stateLock.lock()
        if stopped {
            stateLock.unlock()
            return
        }
        stopped = true
        listenerGeneration &+= 1
        if listeningFD >= 0 {
            Darwin.shutdown(listeningFD, SHUT_RDWR)
            Darwin.close(listeningFD)
            listeningFD = -1
        }
        let actives = activeCancelTokens
        activeCancelTokens.removeAll()
        stateLock.unlock()

        for (_, entry) in actives {
            entry.token.cancel()
            Darwin.shutdown(entry.fd, SHUT_RDWR)
        }
    }

    // MARK: - Socket Lifecycle

    private func bindNewListeningSocketLocked() throws {
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            throw ProxySecurityError.bindFailed("socket() failed: errno=\(errno)")
        }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let bindRc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                Darwin.bind(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindRc == 0 else {
            let err = errno
            Darwin.close(fd)
            throw ProxySecurityError.bindFailed("bind(127.0.0.1:0) failed: errno=\(err)")
        }
        guard Darwin.listen(fd, 64) == 0 else {
            let err = errno
            Darwin.close(fd)
            throw ProxySecurityError.bindFailed("listen() failed: errno=\(err)")
        }

        var bound = sockaddr_in()
        var boundLen = socklen_t(MemoryLayout<sockaddr_in>.size)
        let nameRc = withUnsafeMutablePointer(to: &bound) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                Darwin.getsockname(fd, sa, &boundLen)
            }
        }
        guard nameRc == 0 else {
            let err = errno
            Darwin.close(fd)
            throw ProxySecurityError.bindFailed("getsockname() failed: errno=\(err)")
        }

        self.listeningFD = fd
        self.currentPort = UInt16(bigEndian: bound.sin_port)
        self.listenerGeneration &+= 1
    }

    private func startAcceptLoop(fd: Int32, generation: UInt64) {
        let acceptThread = Thread { [weak self] in
            while let self {
                var clientAddr = sockaddr_in()
                var clientLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let clientFD = withUnsafeMutablePointer(to: &clientAddr) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        Darwin.accept(fd, sa, &clientLen)
                    }
                }
                if clientFD < 0 {
                    let err = errno
                    if err == EINTR { continue }
                    if !self.isCurrentListener(generation: generation) { break }
                    if err == EBADF || err == EINVAL { break }
                    continue
                }
                var one: Int32 = 1
                setsockopt(clientFD, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
                let connThread = Thread { [weak self] in
                    self?.handleClientConnection(clientFD: clientFD)
                }
                connThread.name = "kira.local.proxy.conn"
                connThread.qualityOfService = .userInitiated
                connThread.start()
            }
        }
        acceptThread.name = "kira.local.proxy.accept.\(generation)"
        acceptThread.qualityOfService = .userInitiated
        acceptThread.start()
    }

    private func isCurrentListener(generation: UInt64) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return !stopped && listenerGeneration == generation
    }

    private static func probeLoopbackConnect(port: UInt16) -> Bool {
        guard port != 0 else { return false }
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return false }
        defer { Darwin.close(fd) }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        let flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let rc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                Darwin.connect(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc == 0 { return true }
        guard errno == EINPROGRESS else { return false }

        var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
        guard Darwin.poll(&pfd, 1, 250) > 0 else { return false }
        var soErr: Int32 = 0
        var len = socklen_t(MemoryLayout<Int32>.size)
        guard getsockopt(fd, SOL_SOCKET, SO_ERROR, &soErr, &len) == 0 else { return false }
        return soErr == 0
    }

    // MARK: - HTTP Request Handling

    private func handleClientConnection(clientFD: Int32) {
        let connId = UUID()
        let cancelToken = HttpCancelToken()
        stateLock.lock()
        activeCancelTokens[connId] = (cancelToken, clientFD)
        stateLock.unlock()

        defer {
            cancelToken.cancel()
            stateLock.lock()
            activeCancelTokens.removeValue(forKey: connId)
            stateLock.unlock()
            Darwin.close(clientFD)
        }

        // Apply 10s read timeout for initial request header only
        var tv = timeval(tv_sec: 10, tv_usec: 0)
        setsockopt(clientFD, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        guard let request = readClientRequest(clientFD: clientFD) else {
            return
        }
        let method = request.method.uppercased()
        guard method == "GET" || method == "HEAD" else {
            sendSimpleError(clientFD: clientFD, code: 405, reason: "Method Not Allowed")
            return
        }

        // Parse /stream/<token>/<mediaId>.<ext>
        let pathOnly = request.target.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? request.target
        let segments = pathOnly.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
        guard segments.count == 3, segments[0] == "stream" else {
            sendSimpleError(clientFD: clientFD, code: 404, reason: "Not Found")
            return
        }
        guard constantTimeEquals(segments[1], sessionToken) else {
            sendSimpleError(clientFD: clientFD, code: 403, reason: "Forbidden")
            return
        }
        let filePart = segments[2]
        let mediaId = filePart.split(separator: ".", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? filePart
        guard let target = getTarget(mediaId: mediaId) else {
            sendSimpleError(clientFD: clientFD, code: 404, reason: "Not Found")
            return
        }

        let rangeHeader = request.headers["range"]
        switch target {
        case .localFile(let domainId, let canonicalFileURL, let headers, let allowRemoteChildUris, let ext, let contentType):
            serveLocalFile(
                clientFD: clientFD,
                method: method,
                domainId: domainId,
                canonicalFileURL: canonicalFileURL,
                headers: headers,
                allowRemoteChildUris: allowRemoteChildUris,
                fileExtension: ext,
                contentType: contentType,
                rangeHeader: rangeHeader
            )
        case .remote(let domainId, let url, let headers, let cacheKey, let ext, let contentType):
            serveRemote(
                clientFD: clientFD,
                method: method,
                domainId: domainId,
                url: url,
                headers: headers,
                cacheKey: cacheKey,
                fileExtension: ext,
                contentType: contentType,
                rangeHeader: rangeHeader,
                cancelToken: cancelToken
            )
        }
    }

    // MARK: - Local File Serving

    private func serveLocalFile(
        clientFD: Int32,
        method: String,
        domainId: String,
        canonicalFileURL: URL,
        headers: [String: String],
        allowRemoteChildUris: Bool,
        fileExtension: String,
        contentType: String,
        rangeHeader: String?
    ) {
        // Re-validate sandbox at serve time to eliminate symlink swap TOCTOU
        guard let verifiedURL = try? validateLocalSandboxPath(canonicalFileURL.path),
              let attrs = try? FileManager.default.attributesOfItem(atPath: verifiedURL.path),
              let fileSize = (attrs[.size] as? NSNumber)?.int64Value else {
            sendSimpleError(clientFD: clientFD, code: 403, reason: "Forbidden")
            return
        }

        if fileExtension == "m3u8" || contentType.lowercased().contains("mpegurl") {
            guard fileSize <= Int64(Self.maxManifestBytes) else {
                sendSimpleError(clientFD: clientFD, code: 502, reason: "Playlist Too Large")
                return
            }
            guard let rawData = try? Data(contentsOf: verifiedURL),
                  let rawText = String(data: rawData, encoding: .utf8) ?? String(data: rawData, encoding: .isoLatin1) else {
                sendSimpleError(clientFD: clientFD, code: 502, reason: "Unreadable Playlist")
                return
            }
            do {
                let rewritten = try rewriteLocalM3u8(
                    content: rawText,
                    playlistFileURL: verifiedURL,
                    domainId: domainId,
                    headers: headers,
                    allowRemoteChildUris: allowRemoteChildUris
                )
                let body = Data(rewritten.utf8)
                var header = "HTTP/1.1 200 OK\r\n"
                header += "Content-Type: application/vnd.apple.mpegurl\r\n"
                header += "Content-Length: \(body.count)\r\n"
                header += "Cache-Control: no-store\r\n"
                header += "Connection: close\r\n\r\n"
                _ = writeAll(clientFD: clientFD, data: Data(header.utf8))
                if method != "HEAD" {
                    _ = writeAll(clientFD: clientFD, data: body)
                }
            } catch ProxySecurityError.pathTraversalBlocked {
                sendSimpleError(clientFD: clientFD, code: 403, reason: "Forbidden")
            } catch {
                sendSimpleError(clientFD: clientFD, code: 502, reason: "Playlist Rewrite Error")
            }
            return
        }

        guard let handle = try? FileHandle(forReadingFrom: verifiedURL) else {
            sendSimpleError(clientFD: clientFD, code: 404, reason: "Not Found")
            return
        }
        defer { try? handle.close() }

        let byteRange: (start: Int64, end: Int64, isPartial: Bool)
        if let rangeHeader {
            guard let parsed = Self.parseByteRange(rangeHeader, totalLength: fileSize) else {
                sendRangeNotSatisfiable(clientFD: clientFD, totalLength: fileSize)
                return
            }
            byteRange = (parsed.start, parsed.end, true)
        } else {
            byteRange = (0, max(fileSize - 1, 0), false)
        }

        let length = fileSize == 0 ? 0 : (byteRange.end - byteRange.start + 1)
        var resp = byteRange.isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        resp += "Content-Type: \(contentType)\r\n"
        resp += "Accept-Ranges: bytes\r\n"
        if byteRange.isPartial {
            resp += "Content-Range: bytes \(byteRange.start)-\(byteRange.end)/\(fileSize)\r\n"
        }
        resp += "Content-Length: \(length)\r\n"
        resp += "Connection: close\r\n\r\n"
        guard writeAll(clientFD: clientFD, data: Data(resp.utf8)) else { return }
        if method == "HEAD" || length == 0 { return }

        do {
            try handle.seek(toOffset: UInt64(byteRange.start))
            var remaining = length
            while remaining > 0 {
                let toRead = Int(min(remaining, Int64(Self.streamChunkBytes)))
                guard let chunk = try handle.read(upToCount: toRead), !chunk.isEmpty else { break }
                guard writeAll(clientFD: clientFD, data: chunk) else { break }
                remaining -= Int64(chunk.count)
            }
        } catch {
            return
        }
    }

    // MARK: - Remote Serving

    private func serveRemote(
        clientFD: Int32,
        method: String,
        domainId: String,
        url: URL,
        headers: [String: String],
        cacheKey: String?,
        fileExtension: String,
        contentType: String,
        rangeHeader: String?,
        cancelToken: HttpCancelToken
    ) {
        let isLikelyPlaylist = fileExtension == "m3u8" || contentType.lowercased().contains("mpegurl")

        // 1. StreamingStreamCache hit path (never used for `.m3u8` playlists so dynamic port stays fresh)
        if !isLikelyPlaylist,
           let cacheKey,
           let cache = streamCacheProvider(domainId),
           let reader = cache.openReader(key: cacheKey) {
            defer { reader.close() }
            serveFromStreamCache(clientFD: clientFD, method: method, reader: reader, rangeHeader: rangeHeader)
            return
        }

        // 2. Start disconnect monitor for slow/stalled upstreams (half-close safe!)
        let monitorStop = HttpCancelToken()
        startDisconnectMonitor(clientFD: clientFD, upstreamCancel: cancelToken, monitorStop: monitorStop)
        defer { monitorStop.cancel() }

        var upstreamHeaders = headers
        if let rangeHeader, !isLikelyPlaylist {
            upstreamHeaders["Range"] = rangeHeader
        }

        let response: PinnedHttpResponse
        do {
            response = try httpClient.execute(
                method: isLikelyPlaylist ? "GET" : method,
                url: url,
                headers: upstreamHeaders,
                cancelToken: cancelToken
            )
        } catch UpstreamSecurityError.blockedAddress, UpstreamSecurityError.crlfInjectionDetected {
            sendSimpleError(clientFD: clientFD, code: 403, reason: "Forbidden")
            return
        } catch PinnedHttpError.cancelled {
            return
        } catch {
            sendSimpleError(clientFD: clientFD, code: 502, reason: "Bad Gateway")
            return
        }
        defer { response.bodyReader.close() }

        let upstreamContentType = response.header("content-type") ?? contentType
        let responseIsPlaylist = isLikelyPlaylist || upstreamContentType.lowercased().contains("mpegurl")

        // 3. Playlist rewrite path (<= 2 MB cap, no cache)
        if responseIsPlaylist && response.statusCode >= 200 && response.statusCode < 300 {
            do {
                let rawData = try response.bodyReader.readAll(maxBytes: Self.maxManifestBytes)
                guard let rawText = String(data: rawData, encoding: .utf8) ?? String(data: rawData, encoding: .isoLatin1) else {
                    sendSimpleError(clientFD: clientFD, code: 502, reason: "Invalid Playlist Encoding")
                    return
                }
                let rewritten = try rewriteRemoteM3u8(
                    content: rawText,
                    playlistURL: response.finalURL,
                    domainId: domainId,
                    originHeaders: headers
                )
                let body = Data(rewritten.utf8)
                var header = "HTTP/1.1 200 OK\r\n"
                header += "Content-Type: application/vnd.apple.mpegurl\r\n"
                header += "Content-Length: \(body.count)\r\n"
                header += "Cache-Control: no-store\r\n"
                header += "Connection: close\r\n\r\n"
                _ = writeAll(clientFD: clientFD, data: Data(header.utf8))
                if method != "HEAD" {
                    _ = writeAll(clientFD: clientFD, data: body)
                }
            } catch {
                sendSimpleError(clientFD: clientFD, code: 502, reason: "Playlist Too Large Or Invalid")
            }
            return
        }

        // 4. Faithful response status & headers forwarding (never forge 206 when upstream returns 200!)
        let statusPhrase = response.reasonPhrase.isEmpty ? Self.defaultReasonPhrase(response.statusCode) : response.reasonPhrase
        var respHeader = "HTTP/1.1 \(response.statusCode) \(statusPhrase)\r\n"
        let effectiveContentType = Self.resolveForwardedContentType(
            fileExtension: fileExtension,
            upstreamContentType: response.header("content-type"),
            fallbackContentType: contentType
        )
        respHeader += "Content-Type: \(effectiveContentType)\r\n"
        if let acceptRanges = response.header("accept-ranges") {
            respHeader += "Accept-Ranges: \(acceptRanges)\r\n"
        }
        if let contentRange = response.header("content-range") {
            respHeader += "Content-Range: \(contentRange)\r\n"
        }
        if let cl = response.contentLength {
            respHeader += "Content-Length: \(cl)\r\n"
        }
        respHeader += "Connection: close\r\n\r\n"

        guard writeAll(clientFD: clientFD, data: Data(respHeader.utf8)) else {
            cancelToken.cancel()
            return
        }
        if method == "HEAD" { return }

        // Only write-through to StreamingStreamCache on full GET 200 (NEVER on Range: bytes=0-1 probe!)
        let cacheWriter: StreamingCacheWriter?
        if method == "GET",
           rangeHeader == nil,
           response.statusCode == 200,
           let cacheKey,
           let cache = streamCacheProvider(domainId) {
            cacheWriter = cache.beginWrite(
                key: cacheKey,
                contentType: effectiveContentType,
                expectedLength: response.contentLength
            )
        } else {
            cacheWriter = nil
        }

        var cacheWriteAlive = cacheWriter != nil
        var streamSucceeded = false
        do {
            while let chunk = try response.bodyReader.readChunk(maxBytes: Self.streamChunkBytes) {
                if !writeAll(clientFD: clientFD, data: chunk) {
                    cancelToken.cancel()
                    cacheWriter?.abort()
                    return
                }
                if cacheWriteAlive, let writer = cacheWriter {
                    if !writer.append(chunk) {
                        cacheWriteAlive = false
                    }
                }
            }
            streamSucceeded = true
        } catch {
            cacheWriter?.abort()
            return
        }

        if streamSucceeded && cacheWriteAlive {
            cacheWriter?.commit(expectedTotalLength: response.contentLength)
        } else {
            cacheWriter?.abort()
        }
    }

    private func serveFromStreamCache(
        clientFD: Int32,
        method: String,
        reader: PinnedStreamCacheReader,
        rangeHeader: String?
    ) {
        let total = reader.meta.totalLength
        let byteRange: (start: Int64, end: Int64, isPartial: Bool)
        if let rangeHeader {
            guard let parsed = Self.parseByteRange(rangeHeader, totalLength: total) else {
                sendRangeNotSatisfiable(clientFD: clientFD, totalLength: total)
                return
            }
            byteRange = (parsed.start, parsed.end, true)
        } else {
            byteRange = (0, max(total - 1, 0), false)
        }

        let length = total == 0 ? 0 : (byteRange.end - byteRange.start + 1)
        var resp = byteRange.isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        resp += "Content-Type: \(reader.meta.contentType)\r\n"
        resp += "Accept-Ranges: bytes\r\n"
        if byteRange.isPartial {
            resp += "Content-Range: bytes \(byteRange.start)-\(byteRange.end)/\(total)\r\n"
        }
        resp += "Content-Length: \(length)\r\n"
        resp += "Connection: close\r\n\r\n"
        guard writeAll(clientFD: clientFD, data: Data(resp.utf8)) else { return }
        if method == "HEAD" || length == 0 { return }

        try? reader.streamRange(offset: byteRange.start, length: length, chunkSize: Self.streamChunkBytes) { chunk in
            if !writeAll(clientFD: clientFD, data: chunk) {
                throw PinnedHttpError.cancelled
            }
        }
    }

    // MARK: - Recursive M3U8 Rewriting

    private func rewriteRemoteM3u8(
        content: String,
        playlistURL: URL,
        domainId: String,
        originHeaders: [String: String]
    ) throws -> String {
        let hasExtXMap = content.contains("#EXT-X-MAP")
        let lines = content.replacingOccurrences(of: "\r\n", with: "\n").split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        var out: [String] = []
        out.reserveCapacity(lines.count)

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                out.append(line)
                continue
            }
            if trimmed.hasPrefix("#") {
                if trimmed.contains("URI=\"") {
                    let rewrittenTag = try rewriteUriAttributeInTag(trimmed) { rawUri in
                        try registerRemoteChildUri(
                            rawUri: rawUri,
                            baseURL: playlistURL,
                            domainId: domainId,
                            originHeaders: originHeaders,
                            isMediaSegment: false,
                            hasExtXMap: hasExtXMap,
                            tagLine: trimmed
                        )
                    }
                    out.append(rewrittenTag)
                } else {
                    out.append(line)
                }
                continue
            }
            let rewrittenSeg = try registerRemoteChildUri(
                rawUri: trimmed,
                baseURL: playlistURL,
                domainId: domainId,
                originHeaders: originHeaders,
                isMediaSegment: !trimmed.lowercased().contains(".m3u8"),
                hasExtXMap: hasExtXMap,
                tagLine: nil
            )
            out.append(rewrittenSeg)
        }
        return out.joined(separator: "\n")
    }

    private func rewriteLocalM3u8(
        content: String,
        playlistFileURL: URL,
        domainId: String,
        headers: [String: String],
        allowRemoteChildUris: Bool
    ) throws -> String {
        let baseDir = playlistFileURL.deletingLastPathComponent()
        let hasExtXMap = content.contains("#EXT-X-MAP")
        let lines = content.replacingOccurrences(of: "\r\n", with: "\n").split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        var out: [String] = []
        out.reserveCapacity(lines.count)

        let resolveChild: (String, Bool, String?) throws -> String = { rawUri, isMediaSegment, tagLine in
            let clean = rawUri.trimmingCharacters(in: .whitespaces)
            let lower = clean.lowercased()
            if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("//") {
                guard allowRemoteChildUris else {
                    throw ProxySecurityError.pathTraversalBlocked("纯离线清单禁止外部网络地址: \(clean)")
                }
                let fullStr = lower.hasPrefix("//") ? "https:\(clean)" : clean
                let childURL = try DefaultUpstreamAddressValidator.validateUrlSyntax(fullStr)
                let (ext, mime) = Self.classifyHlsChild(url: childURL, isMediaSegment: isMediaSegment, hasExtXMap: hasExtXMap, tagLine: tagLine)
                let registered = try self.registerRemote(
                    domainId: domainId,
                    url: childURL,
                    headers: headers,
                    cacheKey: nil,
                    preferredExtension: ext,
                    contentType: mime
                )
                return registered.url.absoluteString
            }
            let childPath: URL
            if lower.hasPrefix("file://"), let parsed = URL(string: clean) {
                childPath = parsed
            } else {
                childPath = baseDir.appendingPathComponent(clean)
            }
            let (ext, mime) = Self.classifyHlsChild(url: childPath, isMediaSegment: isMediaSegment, hasExtXMap: hasExtXMap, tagLine: tagLine)
            let registered = try self.registerLocalFile(
                domainId: domainId,
                fileURL: childPath,
                headers: headers,
                allowRemoteChildUris: allowRemoteChildUris,
                preferredExtension: ext,
                contentType: mime
            )
            return registered.url.absoluteString
        }

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                out.append(line)
                continue
            }
            if trimmed.hasPrefix("#") {
                if trimmed.contains("URI=\"") {
                    let rewrittenTag = try rewriteUriAttributeInTag(trimmed) { rawUri in
                        try resolveChild(rawUri, false, trimmed)
                    }
                    out.append(rewrittenTag)
                } else {
                    out.append(line)
                }
                continue
            }
            out.append(try resolveChild(trimmed, !trimmed.lowercased().contains(".m3u8"), nil))
        }
        return out.joined(separator: "\n")
    }

    private func registerRemoteChildUri(
        rawUri: String,
        baseURL: URL,
        domainId: String,
        originHeaders: [String: String],
        isMediaSegment: Bool,
        hasExtXMap: Bool,
        tagLine: String?
    ) throws -> String {
        let trimmed = rawUri.trimmingCharacters(in: .whitespaces)
        let resolved: URL?
        if trimmed.hasPrefix("//"), let scheme = baseURL.scheme {
            resolved = URL(string: "\(scheme):\(trimmed)")
        } else {
            resolved = URL(string: trimmed, relativeTo: baseURL)?.absoluteURL
        }
        guard let targetURL = resolved else {
            throw ProxySecurityError.invalidTargetURL(trimmed)
        }
        let validated = try DefaultUpstreamAddressValidator.validateUrlSyntax(targetURL.absoluteString)
        let sameOrigin = PinnedIpHttpClient.isSameOrigin(baseURL, validated)
        let childHeaders: [String: String] = sameOrigin ? originHeaders : originHeaders.filter { k, _ in
            let lk = k.lowercased()
            return lk != "cookie" && lk != "authorization" && lk != "proxy-authorization"
        }
        let (ext, mime) = Self.classifyHlsChild(url: validated, isMediaSegment: isMediaSegment, hasExtXMap: hasExtXMap, tagLine: tagLine)
        let cacheKey: String? = (ext == "m3u8" || tagLine?.hasPrefix("#EXT-X-KEY") == true) ? nil : "hls:\(validated.absoluteString)"
        let registered = try registerRemote(
            domainId: domainId,
            url: validated,
            headers: childHeaders,
            cacheKey: cacheKey,
            preferredExtension: ext,
            contentType: mime
        )
        return registered.url.absoluteString
    }

    private func rewriteUriAttributeInTag(_ line: String, transform: (String) throws -> String) throws -> String {
        let pattern = #"URI="([^"]+)""#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return line }
        let ns = line as NSString
        let matches = regex.matches(in: line, range: NSRange(location: 0, length: ns.length))
        guard !matches.isEmpty else { return line }

        var mutable = line
        for match in matches.reversed() {
            guard match.numberOfRanges >= 2 else { continue }
            let uriRange = match.range(at: 1)
            let rawUri = ns.substring(with: uriRange)
            let replaced = try transform(rawUri)
            if let swiftRange = Range(uriRange, in: mutable) {
                mutable.replaceSubrange(swiftRange, with: replaced)
            }
        }
        return mutable
    }

    private static func classifyHlsChild(
        url: URL,
        isMediaSegment: Bool,
        hasExtXMap: Bool,
        tagLine: String?
    ) -> (ext: String, mime: String) {
        let pathExt = url.pathExtension.lowercased()
        if let tag = tagLine?.uppercased() {
            if tag.hasPrefix("#EXT-X-KEY") {
                return ("key", "application/octet-stream")
            }
            if tag.hasPrefix("#EXT-X-MAP") {
                let mapExt = pathExt.isEmpty ? "mp4" : sanitizeExtension(pathExt)
                return (mapExt, mapExt == "m4s" ? "video/iso.segment" : "video/mp4")
            }
            if tag.hasPrefix("#EXT-X-MEDIA") || tag.hasPrefix("#EXT-X-I-FRAME-STREAM-INF") {
                return ("m3u8", "application/vnd.apple.mpegurl")
            }
        }
        if pathExt == "m3u8" {
            return ("m3u8", "application/vnd.apple.mpegurl")
        }
        if pathExt == "m4s" {
            return hasExtXMap ? ("m4s", "video/iso.segment") : ("m4s", "video/mp4")
        }
        if pathExt == "mp4" || pathExt == "m4v" {
            return ("mp4", "video/mp4")
        }
        if pathExt == "m4a" || pathExt == "aac" {
            return (pathExt, "audio/mp4")
        }
        if pathExt == "ts" {
            return ("ts", "video/mp2t")
        }
        if pathExt == "vtt" || pathExt == "webvtt" {
            return ("vtt", "text/vtt")
        }
        // Disguised/unknown HLS media segments without #EXT-X-MAP (e.g. .jpg/.png/empty) normalize to .ts (video/mp2t)
        if isMediaSegment && !hasExtXMap {
            return ("ts", "video/mp2t")
        }
        return ("mp4", "video/mp4")
    }

    // MARK: - Low-level Socket & Protocol Helpers

    private struct ClientHttpRequest {
        let method: String
        let target: String
        let headers: [String: String]
    }

    private func readClientRequest(clientFD: Int32) -> ClientHttpRequest? {
        var acc = Data()
        var scratch = [UInt8](repeating: 0, count: 4096)
        let delimiter = Data([0x0D, 0x0A, 0x0D, 0x0A])

        while acc.count < 16_384 {
            let n = Darwin.recv(clientFD, &scratch, scratch.count, 0)
            if n <= 0 {
                if n < 0 && errno == EINTR { continue }
                break
            }
            acc.append(scratch, count: n)
            if let range = acc.range(of: delimiter) {
                let headData = acc.subdata(in: acc.startIndex..<range.lowerBound)
                guard let text = String(data: headData, encoding: .isoLatin1) else { return nil }
                let lines = text.components(separatedBy: "\r\n")
                guard let reqLine = lines.first else { return nil }
                let parts = reqLine.split(separator: " ", omittingEmptySubsequences: true)
                guard parts.count >= 2 else { return nil }
                var headers: [String: String] = [:]
                for line in lines.dropFirst() {
                    guard let colon = line.firstIndex(of: ":") else { continue }
                    let k = String(line[..<colon]).trimmingCharacters(in: .whitespaces).lowercased()
                    let v = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces)
                    headers[k] = v
                }
                return ClientHttpRequest(method: String(parts[0]), target: String(parts[1]), headers: headers)
            }
        }
        return nil
    }

    /// Half-close-safe client disconnect monitor:
    /// Detects peer RST/error (`POLLERR`/`POLLNVAL`) while upstream is slow/silent without cancelling
    /// legitimate HTTP/1.1 half-closed (`shutdown(SHUT_WR)`) clients where `recv() == 0` is clean EOF.
    private func startDisconnectMonitor(clientFD: Int32, upstreamCancel: HttpCancelToken, monitorStop: HttpCancelToken) {
        workerQueue.async {
            while !monitorStop.isCancelled && !upstreamCancel.isCancelled {
                var pfd = pollfd(fd: clientFD, events: Int16(POLLERR | POLLHUP), revents: 0)
                let rc = Darwin.poll(&pfd, 1, 50)
                if monitorStop.isCancelled || upstreamCancel.isCancelled { break }
                if rc > 0 {
                    let rev = Int32(pfd.revents)
                    if (rev & (POLLERR | POLLNVAL)) != 0 {
                        upstreamCancel.cancel()
                        break
                    }
                    if (rev & POLLHUP) != 0 {
                        // Distinguish clean half-close (SO_ERROR == 0) from RST/broken socket!
                        var soErr: Int32 = 0
                        var len = socklen_t(MemoryLayout<Int32>.size)
                        let got = getsockopt(clientFD, SOL_SOCKET, SO_ERROR, &soErr, &len)
                        if got != 0 || soErr != 0 {
                            upstreamCancel.cancel()
                            break
                        }
                        // On macOS/iOS loopback, peer full close() before server writes sets POLLHUP;
                        // avoid spinning CPU if peer half-closed by waiting slightly between checks.
                        usleep(40_000)
                    }
                }
            }
        }
    }

    @discardableResult
    private func writeAll(clientFD: Int32, data: Data) -> Bool {
        guard !data.isEmpty else { return true }
        return data.withUnsafeBytes { rawBuf -> Bool in
            guard let base = rawBuf.baseAddress else { return true }
            var sent = 0
            while sent < data.count {
                let ptr = base.advanced(by: sent)
                let n = Darwin.send(clientFD, ptr, data.count - sent, 0)
                if n > 0 {
                    sent += n
                } else if n < 0 && errno == EINTR {
                    continue
                } else {
                    return false
                }
            }
            return true
        }
    }

    private func sendSimpleError(clientFD: Int32, code: Int, reason: String) {
        let body = Data(reason.utf8)
        let header = "HTTP/1.1 \(code) \(reason)\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        _ = writeAll(clientFD: clientFD, data: Data(header.utf8))
        _ = writeAll(clientFD: clientFD, data: body)
    }

    private func sendRangeNotSatisfiable(clientFD: Int32, totalLength: Int64) {
        let header = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */\(totalLength)\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        _ = writeAll(clientFD: clientFD, data: Data(header.utf8))
    }

    // MARK: - Registry, Sandbox & Parsing Utilities

    private func putTarget(_ target: ProxyTarget) -> String {
        registryLock.lock()
        defer { registryLock.unlock() }
        mediaIdSeq &+= 1
        let id = "m\(mediaIdSeq)"
        targetMap[id] = target
        lruOrder.append(id)
        while targetMap.count > maxEntries, !lruOrder.isEmpty {
            let evicted = lruOrder.removeFirst()
            targetMap.removeValue(forKey: evicted)
        }
        return id
    }

    private func getTarget(mediaId: String) -> ProxyTarget? {
        registryLock.lock()
        defer { registryLock.unlock() }
        guard let target = targetMap[mediaId] else { return nil }
        if let idx = lruOrder.firstIndex(of: mediaId) {
            lruOrder.remove(at: idx)
            lruOrder.append(mediaId)
        }
        return target
    }

    private func validateLocalSandboxPath(_ path: String) throws -> URL {
        guard let canonical = Self.canonicalizePath(path) else {
            throw ProxySecurityError.pathTraversalBlocked(path)
        }
        rootsLock.lock()
        let roots = allowedCanonicalRoots
        rootsLock.unlock()
        guard !roots.isEmpty else {
            throw ProxySecurityError.pathTraversalBlocked(path)
        }
        let allowed = roots.contains { root in
            canonical == root || canonical.hasPrefix(root.hasSuffix("/") ? root : "\(root)/")
        }
        guard allowed else {
            throw ProxySecurityError.pathTraversalBlocked(path)
        }
        return URL(fileURLWithPath: canonical)
    }

    private static func canonicalizePath(_ rawPath: String) -> String? {
        guard let resolved = realpath(rawPath, nil) else { return nil }
        defer { free(resolved) }
        return String(cString: resolved)
    }

    private func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let ab = Array(a.utf8)
        let bb = Array(b.utf8)
        guard ab.count == bb.count, !ab.isEmpty else { return false }
        var diff: UInt8 = 0
        for i in 0..<ab.count {
            diff |= ab[i] ^ bb[i]
        }
        return diff == 0
    }

    public static func parseByteRange(_ header: String, totalLength: Int64) -> (start: Int64, end: Int64)? {
        guard totalLength > 0 else { return nil }
        let trimmed = header.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.lowercased().hasPrefix("bytes=") else { return nil }
        let spec = String(trimmed.dropFirst(6)).split(separator: ",", maxSplits: 1).first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? ""
        let parts = spec.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 2 else { return nil }
        let startStr = parts[0].trimmingCharacters(in: .whitespaces)
        let endStr = parts[1].trimmingCharacters(in: .whitespaces)

        if startStr.isEmpty {
            guard let suffix = Int64(endStr), suffix > 0 else { return nil }
            let start = max(totalLength - suffix, 0)
            return (start, totalLength - 1)
        }
        guard let start = Int64(startStr), start >= 0, start < totalLength else { return nil }
        if endStr.isEmpty {
            return (start, totalLength - 1)
        }
        guard let end = Int64(endStr), end >= start else { return nil }
        return (start, min(end, totalLength - 1))
    }

    private static func sanitizeExtension(_ raw: String) -> String {
        let clean = raw.lowercased().filter { $0.isLetter || $0.isNumber }
        return clean.isEmpty ? "mp4" : clean
    }

    private static func inferExtension(from url: URL, contentType: String?, defaultExt: String) -> String {
        let pathExt = url.pathExtension.lowercased()
        if !pathExt.isEmpty { return sanitizeExtension(pathExt) }
        let ct = (contentType ?? "").lowercased()
        if ct.contains("mpegurl") { return "m3u8" }
        if ct.contains("mp2t") { return "ts" }
        if ct.contains("audio/mp4") { return "m4a" }
        if ct.contains("video/mp4") { return "mp4" }
        return defaultExt
    }

    private static func defaultContentType(forExtension ext: String) -> String {
        switch ext.lowercased() {
        case "m3u8": return "application/vnd.apple.mpegurl"
        case "ts": return "video/mp2t"
        case "m4s": return "video/iso.segment"
        case "m4a", "aac": return "audio/mp4"
        case "key": return "application/octet-stream"
        case "vtt": return "text/vtt"
        default: return "video/mp4"
        }
    }

    private static func resolveForwardedContentType(
        fileExtension: String,
        upstreamContentType: String?,
        fallbackContentType: String
    ) -> String {
        if fileExtension == "ts" { return "video/mp2t" }
        if fileExtension == "m4s" { return "video/iso.segment" }
        if let up = upstreamContentType?.trimmingCharacters(in: .whitespacesAndNewlines), !up.isEmpty {
            return up
        }
        return fallbackContentType
    }

    private static func defaultReasonPhrase(_ code: Int) -> String {
        switch code {
        case 200: return "OK"
        case 206: return "Partial Content"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 416: return "Range Not Satisfiable"
        case 502: return "Bad Gateway"
        default: return "Response"
        }
    }
}
