import Darwin
import Foundation
import Security
import Testing
@testable import KiraIOSCore

/// Test-only validator allowing explicit `127.0.0.1` loopback mock upstreams inside unit tests.
private final class LoopbackAllowValidator: UpstreamAddressValidating, @unchecked Sendable {
    let resolvedIP: ValidatedIPAddress
    init(ip: ValidatedIPAddress = .ipv4("127.0.0.1")) {
        self.resolvedIP = ip
    }
    func resolveAndValidate(host: String, port: UInt16) throws -> [ValidatedIPAddress] {
        [resolvedIP]
    }
}

/// Minimal embedded POSIX HTTP/1.1 mock server for deterministic loopback proxy & offline tests.
private final class LocalMockHttpServer: @unchecked Sendable {
    struct MockRequest {
        let method: String
        let path: String
        let headers: [String: String]
    }

    struct MockResponse {
        let status: Int
        let reason: String
        let headers: [String: String]
        let body: Data
        let chunked: Bool
        let slowInfiniteStream: Bool
        let truncateChunkedEOF: Bool

        init(
            status: Int = 200,
            reason: String = "OK",
            headers: [String: String] = [:],
            body: Data = Data(),
            chunked: Bool = false,
            slowInfiniteStream: Bool = false,
            truncateChunkedEOF: Bool = false
        ) {
            self.status = status
            self.reason = reason
            self.headers = headers
            self.body = body
            self.chunked = chunked
            self.slowInfiniteStream = slowInfiniteStream
            self.truncateChunkedEOF = truncateChunkedEOF
        }
    }

    private let handler: @Sendable (MockRequest) -> MockResponse
    private let lock = NSLock()
    private var listenFD: Int32 = -1
    private var stopped = false
    public private(set) var port: UInt16 = 0
    private var _requests: [MockRequest] = []
    private var _slowStreamCancelledCount = 0

    init(handler: @escaping @Sendable (MockRequest) -> MockResponse) throws {
        self.handler = handler
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw NSError(domain: "MockServer", code: 1) }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        let rc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        guard rc == 0, Darwin.listen(fd, 64) == 0 else {
            Darwin.close(fd)
            throw NSError(domain: "MockServer", code: 2)
        }
        var bound = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &bound) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.getsockname(fd, $0, &len) }
        }
        self.listenFD = fd
        self.port = UInt16(bigEndian: bound.sin_port)

        let acceptThread = Thread { [weak self] in
            while let self {
                var caddr = sockaddr_in()
                var clen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let cfd = withUnsafeMutablePointer(to: &caddr) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.accept(fd, $0, &clen) }
                }
                if cfd < 0 { break }
                var one2: Int32 = 1
                setsockopt(cfd, SOL_SOCKET, SO_NOSIGPIPE, &one2, socklen_t(MemoryLayout<Int32>.size))
                let serveThread = Thread {
                    self.serve(cfd: cfd)
                }
                serveThread.name = "kira.test.mock.serve"
                serveThread.start()
            }
        }
        acceptThread.name = "kira.test.mock.accept"
        acceptThread.start()
    }

    deinit { stop() }

    func stop() {
        lock.withLock {
            if stopped { return }
            stopped = true
            if listenFD >= 0 {
                Darwin.shutdown(listenFD, SHUT_RDWR)
                Darwin.close(listenFD)
                listenFD = -1
            }
        }
    }

    var requests: [MockRequest] {
        lock.withLock { _requests }
    }

    func requestCount(path: String) -> Int {
        lock.withLock { _requests.filter { $0.path == path }.count }
    }

    var slowStreamCancelledCount: Int {
        lock.withLock { _slowStreamCancelledCount }
    }

    private func serve(cfd: Int32) {
        defer {
            Darwin.shutdown(cfd, SHUT_WR)
            Darwin.close(cfd)
        }
        var acc = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        let delim = Data([0x0D, 0x0A, 0x0D, 0x0A])
        while acc.count < 16_384 {
            let n = Darwin.recv(cfd, &buf, buf.count, 0)
            if n <= 0 { return }
            acc.append(buf, count: n)
            if let r = acc.range(of: delim) {
                let head = String(data: acc.subdata(in: acc.startIndex..<r.lowerBound), encoding: .isoLatin1) ?? ""
                let lines = head.components(separatedBy: "\r\n")
                guard let first = lines.first else { return }
                let parts = first.split(separator: " ")
                guard parts.count >= 2 else { return }
                var hdrs: [String: String] = [:]
                for l in lines.dropFirst() {
                    if let c = l.firstIndex(of: ":") {
                        hdrs[String(l[..<c]).trimmingCharacters(in: .whitespaces).lowercased()] =
                            String(l[l.index(after: c)...]).trimmingCharacters(in: .whitespaces)
                    }
                }
                let req = MockRequest(method: String(parts[0]), path: String(parts[1]), headers: hdrs)
                lock.withLock { _requests.append(req) }
                let resp = handler(req)
                writeResponse(cfd: cfd, method: req.method, resp: resp)
                return
            }
        }
    }

    private func writeResponse(cfd: Int32, method: String, resp: MockResponse) {
        var raw = "HTTP/1.1 \(resp.status) \(resp.reason)\r\n"
        for (k, v) in resp.headers {
            raw += "\(k): \(v)\r\n"
        }
        if resp.chunked {
            raw += "Transfer-Encoding: chunked\r\n"
        } else if !resp.slowInfiniteStream && resp.headers.keys.allSatisfy({ $0.lowercased() != "content-length" }) {
            raw += "Content-Length: \(resp.body.count)\r\n"
        }
        raw += "Connection: close\r\n\r\n"
        _ = sendAll(cfd, Data(raw.utf8))
        if method == "HEAD" { return }

        if resp.slowInfiniteStream {
            let chunk = Data(repeating: 0xAB, count: 4096)
            for _ in 0..<200 {
                if !sendAll(cfd, chunk) {
                    lock.withLock { _slowStreamCancelledCount += 1 }
                    return
                }
                usleep(25_000)
            }
            return
        }

        if resp.chunked {
            let half = max(resp.body.count / 2, 1)
            let p1 = resp.body.prefix(half)
            let p2 = resp.body.dropFirst(half)
            let c1 = Data("\(String(p1.count, radix: 16));ext=1\r\n".utf8) + p1 + Data("\r\n".utf8)
            _ = sendAll(cfd, c1)
            if !p2.isEmpty {
                let c2 = Data("\(String(p2.count, radix: 16))\r\n".utf8) + p2 + Data("\r\n".utf8)
                _ = sendAll(cfd, c2)
            }
            if !resp.truncateChunkedEOF {
                _ = sendAll(cfd, Data("0\r\nX-Trailer: ok\r\n\r\n".utf8))
            }
            return
        }

        _ = sendAll(cfd, resp.body)
    }

    private func sendAll(_ fd: Int32, _ data: Data) -> Bool {
        data.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return true }
            var off = 0
            while off < data.count {
                let n = Darwin.send(fd, base.advanced(by: off), data.count - off, 0)
                if n <= 0 { return false }
                off += n
            }
            return true
        }
    }
}

/// Raw POSIX HTTP client helper for testing exact wire status/headers, `shutdown(SHUT_WR)` half-close, and RST.
private func rawHttpExchange(
    port: UInt16,
    requestLine: String,
    headers: [String: String] = [:],
    halfCloseWrite: Bool = false,
    abortAfterBytes: Int? = nil
) throws -> (status: Int, headers: [String: String], body: Data) {
    let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
    guard fd >= 0 else { throw NSError(domain: "RawClient", code: 1) }
    defer { Darwin.close(fd) }
    var one: Int32 = 1
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
    var tv = timeval(tv_sec: 5, tv_usec: 0)
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

    var addr = sockaddr_in()
    addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
    addr.sin_family = sa_family_t(AF_INET)
    addr.sin_port = port.bigEndian
    addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
    let rc = withUnsafePointer(to: &addr) { ptr in
        ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
    }
    guard rc == 0 else { throw NSError(domain: "RawClient", code: 2) }

    var raw = "\(requestLine) HTTP/1.1\r\nHost: 127.0.0.1:\(port)\r\nConnection: close\r\n"
    for (k, v) in headers { raw += "\(k): \(v)\r\n" }
    raw += "\r\n"
    let reqData = Data(raw.utf8)
    _ = reqData.withUnsafeBytes { ptr in
        Darwin.send(fd, ptr.baseAddress, reqData.count, 0)
    }
    if halfCloseWrite {
        Darwin.shutdown(fd, SHUT_WR)
    }

    var all = Data()
    var scratch = [UInt8](repeating: 0, count: 8192)
    while true {
        let n = Darwin.recv(fd, &scratch, scratch.count, 0)
        if n <= 0 { break }
        all.append(scratch, count: n)
        if let limit = abortAfterBytes, all.count >= limit {
            var ling = linger(l_onoff: 1, l_linger: 0)
            setsockopt(fd, SOL_SOCKET, SO_LINGER, &ling, socklen_t(MemoryLayout<linger>.size))
            break
        }
    }

    let delim = Data([0x0D, 0x0A, 0x0D, 0x0A])
    guard let split = all.range(of: delim) else {
        return (0, [:], all)
    }
    let headStr = String(data: all.subdata(in: all.startIndex..<split.lowerBound), encoding: .isoLatin1) ?? ""
    let body = Data(all[split.upperBound...])
    let lines = headStr.components(separatedBy: "\r\n")
    let status = lines.first?.split(separator: " ").dropFirst().first.flatMap { Int($0) } ?? 0
    var respHdrs: [String: String] = [:]
    for l in lines.dropFirst() {
        if let c = l.firstIndex(of: ":") {
            respHdrs[String(l[..<c]).trimmingCharacters(in: .whitespaces).lowercased()] =
                String(l[l.index(after: c)...]).trimmingCharacters(in: .whitespaces)
        }
    }
    return (status, respHdrs, body)
}

/// Runs a synchronous blocking closure on a dedicated OS thread so Swift's cooperative
/// thread pool is never starved on low-core-count CI runners (e.g., 3-core `macos-15`).
private func runBlockingOnThread<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
    try await withCheckedThrowingContinuation { cont in
        let t = Thread {
            do {
                cont.resume(returning: try work())
            } catch {
                cont.resume(throwing: error)
            }
        }
        t.name = "kira.test.blocking"
        t.start()
    }
}

@Suite("KiraIOSCore Stage 2 Verification Suite", .serialized)
struct Stage2CoreTests {
    private func withTempDir(_ prefix: String, _ body: (URL) async throws -> Void) async throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(prefix)_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        try await body(dir)
    }

    // MARK: - V-3.a: AnimePlaybackPolicy & VideoSourceUrlDecoder

    @Test("V-3.a: AnimePlaybackPolicy containers, MIME, paused speed, resume guards & VideoSourceUrlDecoder")
    func animePlaybackPolicy_and_videoSourceUrlDecoder() {
        // Unsupported containers by extension AND extensionless MIME
        for url in ["https://cdn.example/v.flv", "https://cdn.example/v.mkv", "https://cdn.example/v.webm"] {
            if case .unsupported(_, let msg) = AnimePlaybackPolicy.inspectContainer(urlString: url) {
                #expect(msg.contains("切换"))
            } else {
                Issue.record("Expected unsupported for \(url)")
            }
        }
        for mime in ["video/x-flv", "video/x-matroska", "video/webm"] {
            if case .unsupported = AnimePlaybackPolicy.inspectContainer(urlString: "https://cdn.example/stream", mimeType: mime) {
                // ok
            } else {
                Issue.record("Expected unsupported for extensionless MIME \(mime)")
            }
        }
        // Supported containers (hvc1 MP4 & HLS) must pass
        if case .supported(let ext, _) = AnimePlaybackPolicy.inspectContainer(urlString: "https://cdn.example/hvc1.mp4", mimeType: "video/mp4") {
            #expect(ext == "mp4")
        } else {
            Issue.record("Expected mp4 supported")
        }
        if case .supported(let ext, _) = AnimePlaybackPolicy.inspectContainer(urlString: "https://cdn.example/ep1", mimeType: "application/vnd.apple.mpegurl") {
            #expect(ext == "m3u8")
        } else {
            Issue.record("Expected HLS supported")
        }
        #expect(AnimePlaybackPolicy.classifyPlaybackError(domain: "AVFoundationErrorDomain", code: -11828).contains("切换"))

        // Paused speed change MUST NOT auto-resume playback
        let pausedUpdate = AnimePlaybackPolicy.computeSpeedUpdate(selectedSpeed: 1.5, isCurrentlyPlaying: false)
        #expect(pausedUpdate.defaultRate == 1.5)
        #expect(pausedUpdate.immediateRate == nil)
        let playingUpdate = AnimePlaybackPolicy.computeSpeedUpdate(selectedSpeed: 2.0, isCurrentlyPlaying: true)
        #expect(playingUpdate.defaultRate == 2.0)
        #expect(playingUpdate.immediateRate == 2.0)

        // Single-record-per-anime resume checks & load-failure protection
        #expect(AnimePlaybackPolicy.resolveResumePositionMs(savedEpisodeIndex: 3, targetEpisodeIndex: 3, savedPositionMs: 420_000, savedDurationMs: 1_440_000) == 420_000)
        #expect(AnimePlaybackPolicy.resolveResumePositionMs(savedEpisodeIndex: 4, targetEpisodeIndex: 3, savedPositionMs: 420_000, savedDurationMs: 1_440_000) == nil)
        #expect(AnimePlaybackPolicy.shouldPersistWatchProgress(isPlayerReady: false, hasPendingResumeSeek: false, positionMs: 0) == false)
        #expect(AnimePlaybackPolicy.shouldPersistWatchProgress(isPlayerReady: true, hasPendingResumeSeek: true, positionMs: 10_000) == false)
        #expect(AnimePlaybackPolicy.shouldPersistWatchProgress(isPlayerReady: true, hasPendingResumeSeek: false, positionMs: 420_000) == true)

        // VideoSourceUrlDecoder iframe unwrapping & ad filtering
        let wrapped = "https://player.example.com/embed?url=https%3A%2F%2Fcdn.example.com%2Fep3%2Findex.m3u8%3Ftok%3D1"
        #expect(VideoSourceUrlDecoder.decodeVideoSource(iframeURL: wrapped) == "https://cdn.example.com/ep3/index.m3u8?tok=1")
        #expect(VideoSourceUrlDecoder.decodeVideoSource(iframeURL: "https://googleads.g.doubleclick.net/prestrain.html?url=https://x.com/a.mp4") == nil)
    }

    // MARK: - V-4.a, V-5.a, V-5.b: LocalMediaProxyServer Range/HLS/Offline/HalfClose/Disconnect/LRU/Rebind

    @Test("V-4.a / V-5.a / V-5.b: LocalMediaProxyServer Range, 200 passthrough, bytes=0-1 no-poison, HLS rewrite, pure offline, half-close, 500ms cancel, LRU & rebind")
    func localMediaProxyServer_fullProtocolAndLifecycle() async throws {
        try await runBlockingOnThread {
            let root = FileManager.default.temporaryDirectory
                .appendingPathComponent("kira_proxy_\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: root) }
            let layout = DomainStorageLayout(
                appSupportRoot: root.appendingPathComponent("Support"),
                cachesRoot: root.appendingPathComponent("Caches")
            )
            let mp4Bytes = Data((0..<98_304).map { UInt8($0 & 0xFF) }) // 96 KB deterministic
            let tsBytes = Data(repeating: 0x47, count: 188 * 10)
            let m4sBytes = Data("ftypiso5m4sdata".utf8)
            let keyBytes = Data(repeating: 0x5A, count: 16)

            let mock = try LocalMockHttpServer { req in
                switch req.path {
                case "/movie.mp4":
                    if let rng = req.headers["range"],
                       let parsed = LocalMediaProxyServer.parseByteRange(rng, totalLength: Int64(mp4Bytes.count)) {
                        let slice = mp4Bytes.subdata(in: Int(parsed.start)..<Int(parsed.end + 1))
                        return .init(
                            status: 206,
                            reason: "Partial Content",
                            headers: [
                                "Content-Type": "video/mp4",
                                "Accept-Ranges": "bytes",
                                "Content-Range": "bytes \(parsed.start)-\(parsed.end)/\(mp4Bytes.count)",
                            ],
                            body: slice
                        )
                    }
                    return .init(status: 200, headers: ["Content-Type": "video/mp4", "Accept-Ranges": "bytes"], body: mp4Bytes)
                case "/no_range.mp4":
                    // Upstream ignores Range and returns 200 OK
                    return .init(status: 200, headers: ["Content-Type": "video/mp4"], body: mp4Bytes)
                case "/hls/master.m3u8":
                    let text = """
                    #EXTM3U
                    #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="ZH",URI="subs/zh.m3u8"
                    #EXT-X-STREAM-INF:BANDWIDTH=1200000
                    sub/media.m3u8
                    """
                    return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(text.utf8))
                case "/hls/sub/media.m3u8":
                    let text = """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-KEY:METHOD=AES-128,URI="../key.bin"
                    #EXTINF:2.0,
                    ../disguised.jpg
                    #EXT-X-ENDLIST
                    """
                    return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(text.utf8))
                case "/hls/fmp4.m3u8":
                    let text = """
                    #EXTM3U
                    #EXT-X-VERSION:7
                    #EXT-X-MAP:URI="init.mp4"
                    #EXTINF:2.0,
                    seg0.m4s
                    #EXT-X-ENDLIST
                    """
                    return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(text.utf8))
                case "/hls/key.bin":
                    return .init(status: 200, headers: ["Content-Type": "application/octet-stream"], body: keyBytes)
                case "/hls/disguised.jpg":
                    return .init(status: 200, headers: ["Content-Type": "image/jpeg"], body: tsBytes)
                case "/hls/seg0.m4s":
                    return .init(status: 200, headers: ["Content-Type": "video/iso.segment"], body: m4sBytes)
                case "/slow":
                    return .init(status: 200, headers: ["Content-Type": "video/mp4"], slowInfiniteStream: true)
                case "/oversized.m3u8":
                    return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(repeating: 0x41, count: 2 * 1024 * 1024 + 64))
                default:
                    return .init(status: 404, reason: "Not Found")
                }
            }
            defer { mock.stop() }

            let offlineDir = layout.offlineDir(domainId: "anime")
            let proxy = try LocalMediaProxyServer(
                streamCacheProvider: { layout.streamingStreamCache(domainId: $0) },
                allowedLocalRoots: [offlineDir],
                addressValidator: LoopbackAllowValidator(),
                maxEntries: 64
            )
            defer { proxy.stop() }

            // 1. bytes=0-1 probe MUST NOT poison full 96 KB cache!
            let regMp4 = try proxy.registerRemote(
                domainId: "anime",
                url: URL(string: "http://127.0.0.1:\(mock.port)/movie.mp4")!,
                headers: ["Referer": "https://origin.example/"],
                cacheKey: "mp4_96k"
            )
            let probe01 = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regMp4.url.path)", headers: ["Range": "bytes=0-1"])
            #expect(probe01.status == 206)
            #expect(probe01.body == mp4Bytes.prefix(2))

            let fullResp = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regMp4.url.path)", halfCloseWrite: true)
            #expect(fullResp.status == 200)
            #expect(fullResp.body == mp4Bytes) // Proves BOTH half-close success AND zero bytes=0-1 cache poison!

            // 2. Subsequent Range slices served from cache byte-exact without repeating offset 0
            let r1 = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regMp4.url.path)", headers: ["Range": "bytes=0-16383"])
            let r2 = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regMp4.url.path)", headers: ["Range": "bytes=16384-32767"])
            #expect(r1.status == 206 && r1.body == mp4Bytes.subdata(in: 0..<16_384))
            #expect(r2.status == 206 && r2.body == mp4Bytes.subdata(in: 16_384..<32_768))

            // 3. HEAD & faithful 200 OK passthrough (no forged 206!)
            let headResp = try rawHttpExchange(port: proxy.port, requestLine: "HEAD \(regMp4.url.path)")
            #expect(headResp.status == 200 && headResp.body.isEmpty && headResp.headers["content-length"] == "\(mp4Bytes.count)")

            let regNoRange = try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/no_range.mp4")!)
            let pass200 = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regNoRange.url.path)", headers: ["Range": "bytes=100-200"])
            #expect(pass200.status == 200)
            #expect(pass200.body == mp4Bytes)

            // 4. Multi-level HLS: #EXT-X-MEDIA + #EXT-X-KEY + disguised .jpg -> .ts (video/mp2t) vs #EXT-X-MAP .m4s preserved!
            let regMaster = try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/hls/master.m3u8")!, preferredExtension: "m3u8")
            let masterRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regMaster.url.path)")
            let masterBody = String(data: masterRes.body, encoding: .utf8) ?? ""
            #expect(masterRes.status == 200)
            #expect(masterBody.contains("http://127.0.0.1:\(proxy.port)/stream/\(proxy.sessionToken)/"))
            let subMediaURLStr = masterBody.components(separatedBy: .newlines).first { $0.hasPrefix("http://127.0.0.1:") }!
            let subMediaRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(URL(string: subMediaURLStr)!.path)")
            let subMediaBody = String(data: subMediaRes.body, encoding: .utf8) ?? ""
            #expect(subMediaBody.contains(".key\""))
            let segLine = subMediaBody.components(separatedBy: .newlines).first { $0.hasPrefix("http://127.0.0.1:") }!
            #expect(segLine.hasSuffix(".ts"))
            let segRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(URL(string: segLine)!.path)")
            #expect(segRes.status == 200 && segRes.headers["content-type"] == "video/mp2t" && segRes.body == tsBytes)

            let regFmp4 = try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/hls/fmp4.m3u8")!, preferredExtension: "m3u8")
            let fmp4Body = String(data: try rawHttpExchange(port: proxy.port, requestLine: "GET \(regFmp4.url.path)").body, encoding: .utf8) ?? ""
            #expect(fmp4Body.contains("#EXT-X-MAP:URI=\"http://127.0.0.1:\(proxy.port)/stream/"))
            let m4sLine = fmp4Body.components(separatedBy: .newlines).first { $0.hasPrefix("http://127.0.0.1:") }!
            #expect(m4sLine.hasSuffix(".m4s"))

            // 5. Pure offline local file (allowRemoteChildUris = false) serves local segments AND blocks injected https:// child
            let localDir = offlineDir.appendingPathComponent("ep_clean", isDirectory: true)
            try FileManager.default.createDirectory(at: localDir, withIntermediateDirectories: true)
            try tsBytes.write(to: localDir.appendingPathComponent("seg_0.ts"))
            let cleanLocalM3u8 = localDir.appendingPathComponent("index.m3u8")
            try Data("#EXTM3U\n#EXTINF:2.0,\nseg_0.ts\n#EXT-X-ENDLIST\n".utf8).write(to: cleanLocalM3u8)
            let regLocal = try proxy.registerLocalFile(domainId: "anime", fileURL: cleanLocalM3u8, allowRemoteChildUris: false)
            let localRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regLocal.url.path)")
            #expect(localRes.status == 200)

            let taintedM3u8 = localDir.appendingPathComponent("tainted.m3u8")
            try Data("#EXTM3U\n#EXTINF:2.0,\nhttps://evil.example/leak.ts\n#EXT-X-ENDLIST\n".utf8).write(to: taintedM3u8)
            let regTainted = try proxy.registerLocalFile(domainId: "anime", fileURL: taintedM3u8, allowRemoteChildUris: false)
            let taintedRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regTainted.url.path)")
            #expect(taintedRes.status == 403)

            // 6. Oversized > 2 MB playlist -> 502
            let regBig = try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/oversized.m3u8")!, preferredExtension: "m3u8")
            let bigRes = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regBig.url.path)")
            #expect(bigRes.status == 502)

            // 7. Client disconnect on slow stream cancels upstream <= 500ms & activeUpstreamCount returns to 0
            let regSlow = try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/slow")!)
            let t0 = Date()
            _ = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regSlow.url.path)", abortAfterBytes: 128)
            var cancelledInTime = false
            while Date().timeIntervalSince(t0) < 0.5 {
                if proxy.activeUpstreamCount == 0 {
                    cancelledInTime = true
                    break
                }
                usleep(20_000)
            }
            #expect(cancelledInTime)
            #expect(proxy.activeUpstreamCount == 0)

            // 8. Foreground socket invalidation -> ensureAliveOrRebind() preserves token & registry, updates dynamic port!
            let reboundBox = Box<UInt16>(0)
            proxy.onPortRebound = { newPort in reboundBox.set(newPort) }
            let oldPort = proxy.port
            #expect(try proxy.ensureAliveOrRebind() == .alive(port: oldPort))
            proxy.listener.close()
            #expect(throws: ProxySecurityError.self) {
                _ = try proxy.ensureAliveOrRebind { throw ProxySecurityError.bindFailed("temporary failure") }
            }
            #expect(proxy.port == oldPort)
            let rebindResult = try proxy.ensureAliveOrRebind()
            if case .rebound(let old, let newPort) = rebindResult {
                #expect(old == oldPort && newPort != 0)
                #expect(reboundBox.get() == newPort)
                let rebuiltURL = proxy.url(forMediaId: regMaster.mediaId, fileExtension: "m3u8")
                let postRebind = try rawHttpExchange(port: newPort, requestLine: "GET \(rebuiltURL.path)")
                let postText = String(data: postRebind.body, encoding: .utf8) ?? ""
                #expect(postRebind.status == 200)
                #expect(postText.contains("127.0.0.1:\(newPort)/stream/\(proxy.sessionToken)/"))
            } else {
                Issue.record("Expected .rebound after socket invalidation")
            }

            // 9. Bounded LRU eviction (maxEntries = 4)
            let smallProxy = try LocalMediaProxyServer(addressValidator: LoopbackAllowValidator(), maxEntries: 4)
            defer { smallProxy.stop() }
            let first = try smallProxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/movie.mp4?i=1")!)
            for i in 2...5 {
                _ = try smallProxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(mock.port)/movie.mp4?i=\(i)")!)
            }
            let evictedRes = try rawHttpExchange(port: smallProxy.port, requestLine: "GET \(first.url.path)")
            #expect(evictedRes.status == 404)
        }
    }

    // MARK: - V-4.b & V-5.c: StreamingStreamCache chunked <=64KB reads, streaming .tmp, >64MB cap & Pin PartialFailure

    @Test("V-4.b / V-5.c: StreamingStreamCache <=64KB chunked read, streaming .tmp write, >64MB cap & active Pin PartialFailure")
    func streamingStreamCache_chunkedRead_streamingWrite_andActivePinPartialFailure() async throws {
        try await withTempDir("kira_stream_cache") { root in
            let layout = DomainStorageLayout(
                appSupportRoot: root.appendingPathComponent("Support"),
                cachesRoot: root.appendingPathComponent("Caches")
            )
            let cache = layout.streamingStreamCache(domainId: "anime")

            // 1. > 64 MB entry rejected for pass-through
            #expect(cache.beginWrite(key: "giant", contentType: "video/mp4", expectedLength: 65 * 1024 * 1024) == nil)

            // 2. Streaming write >= 8 MB in 64 KB chunks
            let writerA = try #require(cache.beginWrite(key: "file_a", contentType: "video/mp4", expectedLength: 8 * 1024 * 1024))
            let chunk64k = Data(repeating: 0x33, count: 65_536)
            for _ in 0..<128 {
                #expect(writerA.append(chunk64k))
            }
            #expect(writerA.commit(expectedTotalLength: 8 * 1024 * 1024))

            // 3. Aborted write cleans up .tmp file
            let aborted = try #require(cache.beginWrite(key: "file_abort", contentType: "video/mp4"))
            #expect(aborted.append(Data(repeating: 0x11, count: 4096)))
            aborted.abort()
            let tmpFiles = (try FileManager.default.contentsOfDirectory(at: cache.directoryURL, includingPropertiesForKeys: nil))
                .filter { $0.pathExtension == "tmp" }
            #expect(tmpFiles.isEmpty)

            // 4. Write unpinned file B
            let writerB = try #require(cache.beginWrite(key: "file_b", contentType: "video/mp4"))
            #expect(writerB.append(Data(repeating: 0x77, count: 131_072)))
            #expect(writerB.commit())

            // 5. Open pinned reader on 8 MB file A: verify <= 64 KB per read AND total read == 64 KB (NOT 8 MB!)
            let readerA = try #require(cache.openReader(key: "file_a"))
            var chunks: [Int] = []
            try readerA.streamRange(offset: 1_048_576, length: 65_536, chunkSize: 131_072) { part in
                chunks.append(part.count)
                #expect(part == chunk64k)
            }
            #expect(chunks == [65_536])
            chunks.removeAll()
            try readerA.streamRange(offset: 0, length: 131_073, chunkSize: 131_072) { chunks.append($0.count) }
            #expect(chunks == [65_536, 65_536, 1])

            // 6. Clear anime stream cache while file A is pinned -> PARTIAL_FAILURE, file B gone, file A intact!
            let partial = try layout.clearTemporaryCacheDetailed(domainId: "anime", tier: .streamCache)
            #expect(partial.status == "PARTIAL_FAILURE")
            #expect(partial.freedBytes >= 131_072)
            #expect(partial.remainingBytes >= 8 * 1024 * 1024)
            #expect(partial.skippedCount == 1)
            #expect(cache.openReader(key: "file_b") == nil)
            // File A still readable!
            let stillReadable = try readerA.readRange(offset: 0, length: 1024)
            #expect(stillReadable.first?.count == 1024)

            // 7. Release pin -> clear succeeds completely
            readerA.close()
            let fullClear = try layout.clearTemporaryCacheDetailed(domainId: "anime", tier: .streamCache)
            #expect(fullClear.status == "CLEARED")
            #expect(fullClear.remainingBytes == 0)
            #expect(cache.openReader(key: "file_a") == nil)
        }
    }

    @Test("V-4.b: a slow reader does not block writes or quota eviction")
    func concurrentReadAndEviction() async throws {
        try await withTempDir("kira_quota") { root in
            let cache = StreamingStreamCache(directoryURL: root, maxBytes: 1_048_576)
            let block = Data(repeating: 0x62, count: 65_536)
            for key in ["pinned", "old"] {
                let writer = try #require(cache.beginWrite(key: key, contentType: "video/mp4"))
                try #require(writer.append(block) && writer.commit())
            }
            let old = root.appendingPathComponent(StreamingStreamCache.hashKey("old") + ".bin")
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1)], ofItemAtPath: old.path)
            let reader = try #require(cache.openReader(key: "pinned"))
            defer { reader.close() }
            let committed = try await runBlockingOnThread {
                let done = DispatchSemaphore(value: 0)
                let ok = Box(false)
                try reader.streamRange(offset: 0, length: 65_536) { _ in
                    // A reader still inside its consumer must not hold the cache lock.
                    Thread.detachNewThread {
                        defer { done.signal() }
                        guard let w = cache.beginWrite(key: "new", contentType: "video/mp4"),
                              w.append(block), w.commit() else { return }
                        cache.updateQuotaBytes(140_000)
                        ok.set(true)
                    }
                    if done.wait(timeout: .now() + 5) != .success { return }
                }
                return ok.get()
            }
            try #require(committed)
            #expect(cache.openReader(key: "old") == nil)
            let fresh = try #require(cache.openReader(key: "new"))
            defer { fresh.close() }
            #expect(try fresh.readRange(offset: 0, length: 65_536) == [block])
            #expect(try reader.readRange(offset: 0, length: 65_536) == [block])
        }
    }

    // MARK: - V-6.a, V-6.b, V-6.c: Security (Token/Path/SSRF/NAT64/DualDNS/Chunked/Redirects/CrossOrigin/CRLF)

    @Test("V-6.a / V-6.b / V-6.c: Security guards against SSRF, NAT64, dual-record DNS, CRLF, path traversal, 416, chunked, >5 redirects & cross-origin headers")
    func proxyAndPinnedHttp_securityGuards() async throws {
        try await runBlockingOnThread {
            let root = FileManager.default.temporaryDirectory
                .appendingPathComponent("kira_sec_\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: root) }
            // 1. UpstreamAddressValidator blocks private, loopback, ULA, v4-mapped, NAT64 & dual-record [public, 127.0.0.1]
            let validator = DefaultUpstreamAddressValidator(
                proxyPortProvider: { 54321 },
                dnsResolver: { host in
                    if host == "dual.evil.test" {
                        return [.ipv4("93.184.216.34"), .ipv4("127.0.0.1")]
                    }
                    if host == "nat64.evil.test" {
                        return [.ipv6("64:ff9b::10.0.0.1")]
                    }
                    if host == "v4map.evil.test" {
                        return [.ipv6("::ffff:192.168.1.5")]
                    }
                    return [.ipv4("93.184.216.34")]
                }
            )
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "127.0.0.1", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "10.0.0.1", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "169.254.169.254", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "fc00::1", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "dual.evil.test", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "nat64.evil.test", port: 80) }
            #expect(throws: UpstreamSecurityError.self) { _ = try validator.resolveAndValidate(host: "v4map.evil.test", port: 80) }
            #expect(try validator.resolveAndValidate(host: "safe.example.com", port: 443) == [.ipv4("93.184.216.34")])

            // CRLF & userinfo rejection
            #expect(throws: UpstreamSecurityError.crlfInjectionDetected) {
                _ = try DefaultUpstreamAddressValidator.validateUrlSyntax("https://safe.example/a\r\nX-Inject: 1")
            }
            #expect(throws: UpstreamSecurityError.self) {
                _ = try DefaultUpstreamAddressValidator.validateUrlSyntax("https://user:pass@safe.example/a")
            }

            // 2. Wrong token 403, symlink escape 403, out-of-range 416
            let sandboxDir = root.appendingPathComponent("sandbox", isDirectory: true)
            let outsideDir = root.appendingPathComponent("outside", isDirectory: true)
            try FileManager.default.createDirectory(at: sandboxDir, withIntermediateDirectories: true)
            try FileManager.default.createDirectory(at: outsideDir, withIntermediateDirectories: true)
            let secretFile = outsideDir.appendingPathComponent("secret.txt")
            try Data("topsecret".utf8).write(to: secretFile)
            let escapingLink = sandboxDir.appendingPathComponent("escape.mp4")
            try FileManager.default.createSymbolicLink(at: escapingLink, withDestinationURL: secretFile)

            let proxy = try LocalMediaProxyServer(allowedLocalRoots: [sandboxDir], addressValidator: LoopbackAllowValidator())
            defer { proxy.stop() }
            #expect(throws: ProxySecurityError.self) {
                _ = try proxy.registerLocalFile(domainId: "anime", fileURL: escapingLink)
            }
            let validFile = sandboxDir.appendingPathComponent("ok.mp4")
            try Data("0123456789".utf8).write(to: validFile)
            let regOk = try proxy.registerLocalFile(domainId: "anime", fileURL: validFile)
            let badTok = try rawHttpExchange(port: proxy.port, requestLine: "GET /stream/deadbeef/\(regOk.mediaId).mp4")
            #expect(badTok.status == 403)
            let badRange = try rawHttpExchange(port: proxy.port, requestLine: "GET \(regOk.url.path)", headers: ["Range": "bytes=999-1000"])
            #expect(badRange.status == 416)

            // 3b. Local TLS server: default OS trust anchor rejects self-signed cert; test anchor accepts matching SNI and rejects mismatched hostname!
            #if os(macOS)
            try Self.verifyLocalTlsSniAndTrustAnchors(tempDir: root)
            #endif

            // 3c. Double-resolution DNS rebinding on redirect hop (hop 1 safe, hop 2 switches to 127.0.0.1) -> blocked!
            let dnsResolveCalls = Box<Int>(0)
            let rebindValidator = DefaultUpstreamAddressValidator(
                proxyPortProvider: { 0 },
                dnsResolver: { host in
                    if host == "rebind.evil.test" {
                        let c = dnsResolveCalls.get() + 1
                        dnsResolveCalls.set(c)
                        return c == 1 ? [.ipv4("93.184.216.34")] : [.ipv4("127.0.0.1")]
                    }
                    return [.ipv4("93.184.216.34")]
                }
            )
            #expect(try rebindValidator.resolveAndValidate(host: "rebind.evil.test", port: 80) == [.ipv4("93.184.216.34")])
            #expect(throws: UpstreamSecurityError.self) {
                _ = try rebindValidator.resolveAndValidate(host: "rebind.evil.test", port: 80)
            }

            // 3. Sticky cross-origin/cross-port redirect strips mixed-case cookie/AUTHORIZATION (even A -> B -> A!), >5 redirects rejected, chunked decoded!
            let portABox = Box<UInt16>(0)
            let serverB = try LocalMockHttpServer { req in
                if req.path == "/hopB" {
                    return .init(status: 302, reason: "Found", headers: ["Location": "http://127.0.0.1:\(portABox.get())/finalA"])
                }
                return .init(status: 200, body: Data("okB".utf8))
            }
            defer { serverB.stop() }

            let serverA = try LocalMockHttpServer { req in
                switch req.path {
                case "/startA":
                    return .init(status: 302, reason: "Found", headers: ["Location": "http://127.0.0.1:\(serverB.port)/hopB"])
                case "/finalA":
                    return .init(status: 200, body: Data("done".utf8))
                case "/loop":
                    return .init(status: 302, reason: "Found", headers: ["Location": "/loop"])
                case "/chunked":
                    return .init(status: 200, body: Data("HelloChunkedWorld123456".utf8), chunked: true)
                case "/chunked_trunc":
                    return .init(status: 200, body: Data("PartialChunk".utf8), chunked: true, truncateChunkedEOF: true)
                default:
                    return .init(status: 404)
                }
            }
            defer { serverA.stop() }
            portABox.set(serverA.port)

            let client = PinnedIpHttpClient(validator: LoopbackAllowValidator())
            let respABA = try client.execute(
                url: URL(string: "http://127.0.0.1:\(serverA.port)/startA")!,
                headers: ["cOoKiE": "sid=secret", "AUTHORIZATION": "Bearer xyz", "Referer": "https://ref.example"]
            )
            #expect(respABA.statusCode == 200)
            _ = try respABA.bodyReader.readAll(maxBytes: 1024)
            let bReq = try #require(serverB.requests.first { $0.path == "/hopB" })
            #expect(bReq.headers["cookie"] == nil && bReq.headers["authorization"] == nil)
            let finalAReq = try #require(serverA.requests.first { $0.path == "/finalA" })
            #expect(finalAReq.headers["cookie"] == nil && finalAReq.headers["authorization"] == nil) // Sticky A->B->A!

            // > 5 redirects rejected
            #expect(throws: UpstreamSecurityError.tooManyRedirects(5)) {
                _ = try client.execute(url: URL(string: "http://127.0.0.1:\(serverA.port)/loop")!)
            }

            // Transfer-Encoding: chunked byte-exact & truncated EOF error
            let chunkedResp = try client.execute(url: URL(string: "http://127.0.0.1:\(serverA.port)/chunked")!)
            #expect(try chunkedResp.bodyReader.readAll(maxBytes: 1024) == Data("HelloChunkedWorld123456".utf8))
            let truncResp = try client.execute(url: URL(string: "http://127.0.0.1:\(serverA.port)/chunked_trunc")!)
            #expect(throws: PinnedHttpError.self) {
                _ = try truncResp.bodyReader.readAll(maxBytes: 1024)
            }
        }
    }

    // MARK: - V-8.a & V-8.b: SniffPriorityCoordinator & ThreadSafeCookieJar hostOnly/Secure/HttpOnly

    @Test("V-8.a / V-8.b: SniffPriorityCoordinator foreground preemption & ThreadSafeCookieJar hostOnly/Secure/HttpOnly")
    func sniffPriorityCoordinator_and_structuredCookieJar() async throws {
        // 1. SniffPriorityCoordinator foreground preempts background sniff
        let coordinator = SniffPriorityCoordinator()
        let bgStarted = AsyncSignal()
        let bgPreempted = Box<Bool>(false)

        let bgTask = Task {
            do {
                _ = try await coordinator.withBackgroundSniff(onPreempted: {
                    bgPreempted.set(true)
                }) {
                    bgStarted.signal()
                    try await Task.sleep(nanoseconds: 5_000_000_000)
                    return "bg_done"
                }
                return "unexpected_success"
            } catch SniffPriorityError.preemptedByForeground {
                return "preempted"
            } catch {
                return "other:\(error)"
            }
        }

        await bgStarted.wait()
        let fgVal = try await coordinator.withForegroundPriority {
            "fg_won"
        }
        #expect(fgVal == "fg_won")
        #expect(await bgTask.value == "preempted")
        #expect(bgPreempted.get() == true)

        // Two simultaneous background requests must wait for the foreground to
        // release the slot, then execute one at a time across a suspension.
        let fgStarted = AsyncSignal()
        let fgRelease = AsyncSignal()
        let foreground = Task {
            try await coordinator.withForegroundPriority {
                fgStarted.signal()
                await fgRelease.wait()
            }
        }
        await fgStarted.wait()
        let attempts = [AsyncSignal(), AsyncSignal()]
        let events = Box<[Int]>([])
        let waiting = attempts.enumerated().map { index, signal in
            Task {
                signal.signal()
                try await coordinator.withBackgroundSniff {
                    events.modify { $0.append(index) }
                    try await Task.sleep(nanoseconds: 25_000_000)
                    events.modify { $0.append(index) }
                }
            }
        }
        for attempt in attempts { await attempt.wait() }
        #expect(events.get().isEmpty)
        fgRelease.signal()
        try await foreground.value
        for task in waiting { try await task.value }
        let order = events.get()
        #expect(order == [0, 0, 1, 1] || order == [1, 1, 0, 0])

        // 2. ThreadSafeCookieJar hostOnly / Secure / HttpOnly + RFC 6265 round-trip
        let jar = ThreadSafeCookieJar()
        jar.saveSetCookies(
            [
                "host_tok=H1; Path=/; Secure; HttpOnly",
                "dom_tok=D1; Domain=example.com; Path=/",
            ],
            for: "https://a.example.com/search"
        )
        #expect(jar.loadCookieHeader(for: "https://a.example.com/detail").contains("host_tok=H1"))
        #expect(jar.loadCookieHeader(for: "https://a.example.com/detail").contains("dom_tok=D1"))
        // hostOnly MUST NOT leak to sub.a.example.com!
        #expect(!jar.loadCookieHeader(for: "https://sub.a.example.com/detail").contains("host_tok=H1"))
        #expect(jar.loadCookieHeader(for: "https://sub.a.example.com/detail").contains("dom_tok=D1"))
        // Secure MUST NOT leak over plaintext http://!
        #expect(!jar.loadCookieHeader(for: "http://a.example.com/detail").contains("host_tok=H1"))

        let suiteName = "kira.ua.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let saved = ThreadSafeCookieJar(userAgentDefaults: defaults)
        saved.setVerifiedUserAgent("verified", for: "https://a.example.com/search")
        saved.saveSetCookies(["session=private; Secure"], for: "https://a.example.com/")
        let restored = ThreadSafeCookieJar(userAgentDefaults: defaults)
        #expect(restored.getVerifiedUserAgent(for: "https://a.example.com/detail") == "verified")
        #expect(restored.getVerifiedUserAgent(for: "https://sub.a.example.com") == nil)
        #expect(restored.allStructuredCookies().isEmpty)
        restored.clearAll()
        #expect(ThreadSafeCookieJar(userAgentDefaults: defaults).getVerifiedUserAgent(for: "https://a.example.com") == nil)

        let structured = jar.allStructuredCookies()
        let hostCookie = try #require(structured.first { $0.name == "host_tok" })
        #expect(hostCookie.hostOnly == true && hostCookie.secure == true && hostCookie.httpOnly == true)
        let rfcHeader = hostCookie.toRfc6265SetCookieHeader()
        #expect(!rfcHeader.contains("Domain="))
        #expect(rfcHeader.contains("Secure") && rfcHeader.contains("HttpOnly"))
        let parsedApple = HTTPCookie.cookies(withResponseHeaderFields: ["Set-Cookie": rfcHeader], for: hostCookie.originURL!)
        let appleCookie = try #require(parsedApple.first)
        #expect(appleCookie.isHTTPOnly == true && appleCookie.isSecure == true && appleCookie.domain == "a.example.com")
    }

    // MARK: - V-10.a, V-11.a, V-12.a: AnimeOfflineManager MP4+HLS, Resume, Reconcile, Barrier & Errors

    @Test("V-4.a / V-6.c: playlist children inherit only credentials still in scope")
    func playlistCredentialScope() async throws {
        try await withTempDir("kira_headers") { root in
            let local = root.appendingPathComponent("local.m3u8")
            let target = try LocalMockHttpServer { req in
                if req.path == "/index.m3u8" {
                    return .init(body: Data("#EXTM3U\n#EXTINF:1,\nnext.ts\n#EXT-X-ENDLIST\n".utf8))
                }
                return .init(body: Data("segment".utf8))
            }
            defer { target.stop() }
            let targetURL = "http://127.0.0.1:\(target.port)/index.m3u8"
            let redirect = try LocalMockHttpServer { _ in
                .init(status: 302, reason: "Found", headers: ["Location": targetURL])
            }
            defer { redirect.stop() }
            let proxy = try LocalMediaProxyServer(allowedLocalRoots: [root], addressValidator: LoopbackAllowValidator())
            defer { proxy.stop() }
            let headers = ["CoOkIe": "scope=origin", "Authorization": "example", "User-Agent": "scope-check"]
            let localText = "#EXTM3U\n#EXTINF:1,\nhttp://127.0.0.1:\(target.port)/local.ts\n#EXT-X-ENDLIST\n"
            try Data(localText.utf8).write(to: local)
            let sources = [
                try proxy.registerRemote(domainId: "anime", url: URL(string: targetURL)!, headers: headers),
                try proxy.registerRemote(domainId: "anime", url: URL(string: "http://127.0.0.1:\(redirect.port)/start.m3u8")!, headers: headers),
                try proxy.registerLocalFile(domainId: "anime", fileURL: local, headers: headers, allowRemoteChildUris: true),
            ]
            for (index, source) in sources.enumerated() {
                let response = try rawHttpExchange(port: proxy.port, requestLine: "GET \(source.url.path)")
                let lines = String(decoding: response.body, as: UTF8.self).components(separatedBy: .newlines)
                let line = try #require(lines.first { $0.hasPrefix("http://") })
                let child = try #require(URL(string: line))
                let result = try rawHttpExchange(port: proxy.port, requestLine: "GET \(child.path)")
                #expect(result.body == Data("segment".utf8))
                let request = try #require(target.requests.last)
                #expect(request.path == (index == 2 ? "/local.ts" : "/next.ts"))
                #expect(request.headers["cookie"] == (index == 0 ? "scope=origin" : nil))
                #expect(request.headers["authorization"] == (index == 0 ? "example" : nil))
                #expect(request.headers["user-agent"] == "scope-check")
            }
        }
    }

    @Test("V-8.a: a preempted offline episode stays queued while the foreground owns the sniffer")
    func preemptedEpisodeRemainsQueued() async throws {
        try await withTempDir("kira_preempt") { root in
            let layout = DomainStorageLayout(appSupportRoot: root, cachesRoot: root.appendingPathComponent("cache"))
            let store = SQLiteAnimeOfflineStoreAdapter(store: try SQLiteLocalStore(path: layout.sqliteDatabasePath))
            let mock = try LocalMockHttpServer { _ in .init(body: Data(repeating: 0x61, count: 2048)) }
            defer { mock.stop() }
            let coordinator = SniffPriorityCoordinator()
            let ruleChecks = Box(0)
            let attempts = Box(0)
            let manager = AnimeOfflineManager(
                store: store, layout: layout, httpClient: PinnedIpHttpClient(validator: LoopbackAllowValidator()),
                sniffCoordinator: coordinator,
                ruleExists: { _ in
                    ruleChecks.modify { $0 += 1 }
                    return true
                }
            ) { _, _ in
                attempts.modify { $0 += 1 }
                if attempts.get() == 1 { try await Task.sleep(nanoseconds: 10_000_000_000) }
                return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/episode.mp4", isHls: false)
            }
            let request = AnimeOfflineEnqueueRequest(bgmId: 8, animeTitle: "Show", coverUrl: "", episodeId: "ep",
                                                     episodeIndex: 1, episodeTitle: "ep", ruleName: "r", detailUrl: "",
                                                     episodePageUrl: "https://example.org/watch")
            let id = AnimeOfflineManager.itemId(bgmId: 8, episodeId: "ep")
            try #require(manager.enqueue(request))
            for _ in 0..<500 where attempts.get() == 0 { try await Task.sleep(nanoseconds: 10_000_000) }
            try #require(attempts.get() == 1)
            #expect(store.findById(id)?.state == "RESOLVING")
            try await coordinator.withForegroundPriority {
                // Wait until the worker has picked the same row a second time.
                for _ in 0..<500 where ruleChecks.get() < 2 { try await Task.sleep(nanoseconds: 10_000_000) }
                try #require(ruleChecks.get() == 2)
                try await Task.sleep(nanoseconds: 50_000_000)
                #expect(attempts.get() == 1)
                #expect(store.findById(id)?.state == "QUEUED")
            }
            await manager.waitUntilIdle()
            #expect(attempts.get() == 2)
            #expect(store.findById(id)?.state == "COMPLETED")
        }
    }

    @Test("V-11.a: a cold snapshot must finish before enqueue or deletion can change its rows")
    func coldStartBarrier() async throws {
        try await withTempDir("kira_cold") { root in
            let layout = DomainStorageLayout(appSupportRoot: root, cachesRoot: root.appendingPathComponent("cache"))
            let db = try SQLiteLocalStore(path: layout.sqliteDatabasePath)
            let store = PausedSnapshotStore(SQLiteAnimeOfflineStoreAdapter(store: db))
            let old = StoredOfflineItem(id: "old", domainId: "anime", groupId: "1", groupTitle: "A", itemKey: "1",
                                        title: "old", state: "DOWNLOADING")
            try db.upsertOfflineItem(old)
            let mock = try LocalMockHttpServer { _ in .init(body: Data(repeating: 0x61, count: 2048)) }
            defer { mock.stop() }
            let manager = AnimeOfflineManager(store: store, layout: layout,
                                              httpClient: PinnedIpHttpClient(validator: LoopbackAllowValidator())) { _, _ in
                AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/new.mp4", isHls: false)
            }
            let request = AnimeOfflineEnqueueRequest(bgmId: 2, animeTitle: "New", coverUrl: "", episodeId: "next",
                                                     episodeIndex: 2, episodeTitle: "next", ruleName: "r", detailUrl: "",
                                                     episodePageUrl: "https://example.org/next")
            let finished = DispatchGroup()
            let attempted = DispatchSemaphore(value: 0)
            let added = Box(false)
            finished.enter()
            Thread.detachNewThread {
                manager.ensureReconciled()
                finished.leave()
            }
            defer { store.release.signal() }
            let captured = try await runBlockingOnThread { store.captured.wait(timeout: .now() + 5) == .success }
            try #require(captured)
            finished.enter()
            Thread.detachNewThread {
                attempted.signal()
                added.set(manager.enqueue(request))
                finished.leave()
            }
            let removed = Task.detached {
                attempted.signal()
                await manager.remove(id: old.id)
            }
            let blocked = try await runBlockingOnThread {
                for _ in 0..<2 {
                    guard attempted.wait(timeout: .now() + 5) == .success else { return false }
                }
                return store.mutated.wait(timeout: .now() + 0.2) == .timedOut
            }
            store.release.signal()
            #expect(blocked, "A read-modify-write ran before cold reconciliation completed")
            let completed = try await runBlockingOnThread { finished.wait(timeout: .now() + 5) == .success }
            try #require(completed)
            await removed.value
            await manager.waitUntilIdle()
            #expect(added.get())
            #expect(store.findById(old.id) == nil)
            let fresh = try #require(store.findById(AnimeOfflineManager.itemId(bgmId: 2, episodeId: "next")))
            if case .ready(let url, _, _) = manager.resolvePlayableOfflineFile(item: fresh) {
                #expect(try Data(contentsOf: url).count == 2048)
            } else {
                Issue.record("The new episode was misclassified as an orphan")
            }
        }
    }

    @Test("V-10.a / V-11.a / V-12.a: AnimeOfflineManager HLS Master/AES-128/checkpoint, UUID-safe path, MP4 200/206/EOF, 403 cap, reconcile & delete barrier")
    func animeOfflineManager_endToEnd() async throws {
        try await withTempDir("kira_offline") { root in
            let support = root.appendingPathComponent("Support")
            let caches = root.appendingPathComponent("Caches")
            let layout = DomainStorageLayout(appSupportRoot: support, cachesRoot: caches)
            let db = try SQLiteLocalStore(path: support.appendingPathComponent("kira.sqlite").path)
            let storeAdapter = SQLiteAnimeOfflineStoreAdapter(store: db)

            // Pre-seed dual-domain zombies + orphan anime folder for cold-start isolation test (V-11.a)
            try db.upsertOfflineItem(StoredOfflineItem(
                id: "music:zombie:1", domainId: "music", groupId: "wy", groupTitle: "WY",
                itemKey: "lx_script:wy:1", title: "Music Track", state: "DOWNLOADING"
            ))
            try db.upsertOfflineItem(StoredOfflineItem(
                id: "anime:zombie:1", domainId: "anime", groupId: "99", groupTitle: "Old Anime",
                itemKey: "ep1", title: "EP 1", state: "DOWNLOADING",
                localRef: AnimeOfflinePayloadModel(bgmId: 99, episodeId: "ep1", episodeIndex: 1, episodeTitle: "EP 1", ruleName: "r", detailUrl: "", episodePageUrl: "").toJsonString()
            ))
            let orphanDir = layout.offlineDir(domainId: "anime").appendingPathComponent("ep_orphan_dead", isDirectory: true)
            try FileManager.default.createDirectory(at: orphanDir, withIntermediateDirectories: true)
            try Data("junk".utf8).write(to: orphanDir.appendingPathComponent("leftover.ts"))

            let seg0Data = Data(repeating: 0x47, count: 188 * 5)
            let seg1Data = Data(repeating: 0x48, count: 188 * 5)
            let keyData = Data(repeating: 0xAA, count: 16)
            let initData = Data("ftypinitmap".utf8)
            let mp4Full = Data((0..<4096).map { UInt8($0 & 0xFF) })
            let failOnceSeg1 = Box<Bool>(true)
            let force200OnResume = Box<Bool>(false)
            let forceBad206 = Box<Bool>(false)
            let forceTruncEOF = Box<Bool>(false)

            let mock = try LocalMockHttpServer { req in
                switch req.path {
                case "/master.m3u8":
                    // Low bandwidth FIRST, high bandwidth SECOND -> must pick /high/media.m3u8!
                    let m = """
                    #EXTM3U
                    #EXT-X-STREAM-INF:BANDWIDTH=800000
                    low/media.m3u8
                    #EXT-X-STREAM-INF:BANDWIDTH=2500000
                    high/media.m3u8
                    """
                    return .init(status: 200, body: Data(m.utf8))
                case "/high/media.m3u8":
                    let m = """
                    #EXTM3U
                    #EXT-X-VERSION:7
                    #EXT-X-MEDIA-SEQUENCE:42
                    #EXT-X-MAP:URI="init.mp4"
                    #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                    #EXTINF:2.0,
                    seg_0.m4s
                    #EXTINF:2.0,
                    seg_1.m4s
                    #EXT-X-ENDLIST
                    """
                    return .init(status: 200, body: Data(m.utf8))
                case "/high/init.mp4": return .init(status: 200, body: initData)
                case "/high/key.bin": return .init(status: 200, body: keyData)
                case "/high/seg_0.m4s": return .init(status: 200, body: seg0Data)
                case "/high/seg_1.m4s":
                    if failOnceSeg1.get() {
                        failOnceSeg1.set(false)
                        return .init(status: 503, reason: "Transient")
                    }
                    return .init(status: 200, body: seg1Data)
                case "/drm.m3u8":
                    return .init(status: 200, body: Data("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:2.0,\ns.ts\n".utf8))
                case "/byterange.m3u8":
                    return .init(status: 200, body: Data("#EXTM3U\n#EXT-X-BYTERANGE:100@0\n#EXTINF:2.0,\ns.ts\n".utf8))
                case "/sep_audio.m3u8":
                    return .init(status: 200, body: Data("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"JP\",URI=\"audio.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nv.m3u8\n".utf8))
                case "/streaming.mp4":
                    return .init(status: 200, headers: ["Content-Type": "video/mp4"], slowInfiniteStream: true)
                case "/always403.mp4":
                    return .init(status: 403, reason: "Forbidden")
                case "/mp4_ep.mp4":
                    if forceBad206.get() {
                        return .init(status: 206, headers: ["Content-Range": "bytes 999-2000/\(mp4Full.count)"], body: mp4Full.prefix(1002))
                    }
                    if forceTruncEOF.get() {
                        return .init(status: 200, headers: ["Content-Length": "\(mp4Full.count)"], body: mp4Full.prefix(500))
                    }
                    if let rng = req.headers["range"], !force200OnResume.get(),
                       let parsed = LocalMediaProxyServer.parseByteRange(rng, totalLength: Int64(mp4Full.count)) {
                        let slice = mp4Full.subdata(in: Int(parsed.start)..<Int(parsed.end + 1))
                        return .init(status: 206, headers: ["Content-Range": "bytes \(parsed.start)-\(parsed.end)/\(mp4Full.count)"], body: slice)
                    }
                    return .init(status: 200, body: mp4Full)
                default:
                    return .init(status: 404)
                }
            }
            defer { mock.stop() }

            let reSniffCounter = Box<Int>(0)
            let httpClient = PinnedIpHttpClient(validator: LoopbackAllowValidator())
            let manager = AnimeOfflineManager(
                store: storeAdapter,
                layout: layout,
                httpClient: httpClient,
                ruleExists: { $0 != "deleted_rule" }
            ) { ruleName, pageUrl in
                if pageUrl.contains("ep_hls") {
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/master.m3u8", isHls: true)
                }
                if pageUrl.contains("ep_drm") {
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/drm.m3u8", isHls: true)
                }
                if pageUrl.contains("ep_byterange") {
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/byterange.m3u8", isHls: true)
                }
                if pageUrl.contains("ep_sepaudio") {
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/sep_audio.m3u8", isHls: true)
                }
                if pageUrl.contains("ep_bgsuspend") || pageUrl.contains("ep_barrier") {
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/streaming.mp4", isHls: false)
                }
                if pageUrl.contains("ep_403loop") {
                    reSniffCounter.set(reSniffCounter.get() + 1)
                    return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/always403.mp4", isHls: false)
                }
                return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/mp4_ep.mp4", isHls: false)
            }

            // 1. Cold-start reconcile isolates anime vs music & cleans orphan dir
            manager.ensureReconciled()
            #expect(storeAdapter.findById("anime:zombie:1")?.state == "PAUSED")
            #expect(storeAdapter.findById("music:zombie:1")?.state == "DOWNLOADING") // Untouched!
            #expect(!FileManager.default.fileExists(atPath: orphanDir.path))
            #expect(layout.isExcludedFromBackup(url: layout.offlineDir(domainId: "anime")))

            // 2. HLS Master (picks high) + AES-128 + #EXT-X-MAP + #EXT-X-MEDIA-SEQUENCE + segment checkpoint resume!
            let hlsReq = AnimeOfflineEnqueueRequest(
                bgmId: 1001, animeTitle: "Test Anime", coverUrl: "", episodeId: "ep_hls",
                episodeIndex: 1, episodeTitle: "第1话", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_hls"
            )
            #expect(manager.enqueue(hlsReq) == true)
            #expect(manager.enqueue(hlsReq) == false) // Idempotent dedup!
            await manager.waitUntilIdle()
            let hlsId = AnimeOfflineManager.itemId(bgmId: 1001, episodeId: "ep_hls")
            // First attempt fails on seg_1 (503) AFTER seg_0 is checkpointed
            #expect(storeAdapter.findById(hlsId)?.state == "FAILED")
            #expect(mock.requestCount(path: "/high/seg_0.m4s") == 1)
            #expect(mock.requestCount(path: "/low/media.m3u8") == 0)

            // Retry resumes from seg_1 WITHOUT redownloading seg_0!
            manager.retry(id: hlsId)
            await manager.waitUntilIdle()
            let completedHls = try #require(storeAdapter.findById(hlsId))
            #expect(completedHls.state == "COMPLETED")
            #expect(mock.requestCount(path: "/high/seg_0.m4s") == 1) // Strictly 1!
            if case .ready(let manifestURL, let isHls, let payload) = manager.resolvePlayableOfflineFile(item: completedHls) {
                #expect(isHls)
                #expect(!payload.manifestPath.hasPrefix("/")) // Pure relative path!
                let mText = try String(contentsOf: manifestURL, encoding: .utf8)
                #expect(!mText.contains("http://") && !mText.contains("https://"))
                #expect(mText.contains("#EXT-X-MEDIA-SEQUENCE:42"))
                let missingSegment = manifestURL.deletingLastPathComponent().appendingPathComponent("seg_000001.m4s")
                try FileManager.default.removeItem(at: missingSegment)
                if case .ready = manager.resolvePlayableOfflineFile(item: completedHls) {
                    Issue.record("Missing media segment must prevent offline playback")
                }
                try seg1Data.write(to: missingSegment)
                // Corrupt a single referenced key -> must report .corrupted!
                try FileManager.default.removeItem(at: manifestURL.deletingLastPathComponent().appendingPathComponent("key_0.bin"))
                if case .corrupted = manager.resolvePlayableOfflineFile(item: completedHls) {
                    // ok
                } else {
                    Issue.record("Expected .corrupted after deleting key_0.bin")
                }
            } else {
                Issue.record("Expected .ready offline HLS")
            }

            // 3. Batch with 1 unsupported DRM + 1 valid MP4 -> DRM fails cleanly without blocking MP4!
            let batchCount = manager.enqueueBatch([
                AnimeOfflineEnqueueRequest(bgmId: 1002, animeTitle: "B", coverUrl: "", episodeId: "ep_drm", episodeIndex: 1, episodeTitle: "DRM", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_drm"),
                AnimeOfflineEnqueueRequest(bgmId: 1002, animeTitle: "B", coverUrl: "", episodeId: "ep_byterange", episodeIndex: 2, episodeTitle: "BR", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_byterange"),
                AnimeOfflineEnqueueRequest(bgmId: 1002, animeTitle: "B", coverUrl: "", episodeId: "ep_sepaudio", episodeIndex: 3, episodeTitle: "SEP", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_sepaudio"),
                AnimeOfflineEnqueueRequest(bgmId: 1002, animeTitle: "B", coverUrl: "", episodeId: "ep_mp4", episodeIndex: 4, episodeTitle: "MP4", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_mp4"),
            ])
            #expect(batchCount == 4)
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1002, episodeId: "ep_drm"))?.state == "FAILED")
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1002, episodeId: "ep_byterange"))?.state == "FAILED")
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1002, episodeId: "ep_sepaudio"))?.state == "FAILED")
            let mp4Item = try #require(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1002, episodeId: "ep_mp4")))
            #expect(mp4Item.state == "COMPLETED" && mp4Item.downloadedBytes == Int64(mp4Full.count))

            // 4. Relative manifestPath immunity to iOS upgrade container UUID drift!
            let movedSupport = root.appendingPathComponent("NewUUID_Support")
            try FileManager.default.moveItem(at: support, to: movedSupport)
            let movedLayout = DomainStorageLayout(appSupportRoot: movedSupport, cachesRoot: caches)
            let movedManager = AnimeOfflineManager(store: storeAdapter, layout: movedLayout, httpClient: httpClient) { _, _ in
                AnimeOfflineSniffedSource(streamUrl: "", isHls: false)
            }
            if case .ready(let movedFile, let isHls, _) = movedManager.resolvePlayableOfflineFile(item: mp4Item) {
                let movedBytes = try Data(contentsOf: movedFile)
                #expect(!isHls && movedBytes == mp4Full)
            } else {
                Issue.record("Expected relative manifestPath to survive container UUID change")
            }
            // Move back for remaining assertions
            try FileManager.default.moveItem(at: movedSupport, to: support)

            // 4b. POST/Blob local file:/// .m3u8 offline download
            let tempBlobM3u8 = root.appendingPathComponent("blob_sniffed.m3u8")
            let blobContent = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA-SEQUENCE:7
            #EXTINF:2.0,
            http://127.0.0.1:\(mock.port)/high/seg_0.m4s
            #EXT-X-ENDLIST
            """
            try Data(blobContent.utf8).write(to: tempBlobM3u8)
            let blobManager = AnimeOfflineManager(store: storeAdapter, layout: layout, httpClient: httpClient) { _, _ in
                AnimeOfflineSniffedSource(streamUrl: tempBlobM3u8.absoluteString, isHls: true, headers: ["CoOkIe": "page=only", "Authorization": "example"])
            }
            _ = blobManager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1006, animeTitle: "Blob", coverUrl: "", episodeId: "ep_blob", episodeIndex: 1, episodeTitle: "BlobEP", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/blob"))
            await blobManager.waitUntilIdle()
            let blobItem = try #require(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1006, episodeId: "ep_blob")))
            #expect(blobItem.state == "COMPLETED")
            #expect(mock.requests.last?.path == "/high/seg_0.m4s")
            #expect(mock.requests.last?.headers["cookie"] == nil)
            #expect(mock.requests.last?.headers["authorization"] == nil)
            if case .ready(_, let isHlsBlob, _) = blobManager.resolvePlayableOfflineFile(item: blobItem) {
                #expect(isHlsBlob)
            } else {
                Issue.record("Expected POST/Blob local file:/// .m3u8 offline item to be ready")
            }

            // 5b. Deleted rule on 403 -> fails clearly without re-sniffing
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1007, animeTitle: "DelRule", coverUrl: "", episodeId: "ep_delrule", episodeIndex: 1, episodeTitle: "Del", ruleName: "deleted_rule", detailUrl: "", episodePageUrl: "https://s/ep_403loop"))
            await manager.waitUntilIdle()
            let delRuleItem = try #require(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1007, episodeId: "ep_delrule")))
            #expect(delRuleItem.state == "FAILED" && (delRuleItem.errorReason ?? "").contains("已删除"))

            // 5. 403 continuous loop bounded to maxReSniffCount = 1 (initial sniff + 1 re-sniff = 2 total calls)
            reSniffCounter.set(0)
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1003, animeTitle: "C", coverUrl: "", episodeId: "ep_403", episodeIndex: 1, episodeTitle: "403", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_403loop"))
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1003, episodeId: "ep_403"))?.state == "FAILED")
            #expect(reSniffCounter.get() == 2) // 1 initial + 1 bounded re-sniff!

            // The expired response must not consume the checkpoint or force a full download.
            let refreshDir = layout.offlineDir(domainId: "anime")
                .appendingPathComponent(AnimeOfflineManager.episodeFolderName(bgmId: 1010, episodeId: "refresh"))
            let attempts = Box(0)
            let refresh = AnimeOfflineManager(store: storeAdapter, layout: layout, httpClient: httpClient) { _, _ in
                attempts.set(attempts.get() + 1)
                let path = attempts.get() == 1 ? "always403.mp4" : "mp4_ep.mp4"
                return AnimeOfflineSniffedSource(streamUrl: "http://127.0.0.1:\(mock.port)/\(path)", isHls: false)
            }
            refresh.ensureReconciled()
            try FileManager.default.createDirectory(at: refreshDir, withIntermediateDirectories: true)
            try mp4Full.prefix(768).write(to: refreshDir.appendingPathComponent("media.mp4.part"))
            refresh.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1010, animeTitle: "Refresh", coverUrl: "", episodeId: "refresh",
                                                      episodeIndex: 1, episodeTitle: "Refresh", ruleName: "r1", detailUrl: "",
                                                      episodePageUrl: "https://s/refresh"))
            await refresh.waitUntilIdle()
            #expect(attempts.get() == 2)
            #expect(mock.requests.last?.headers["range"] == "bytes=768-")
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1010, episodeId: "refresh"))?.state == "COMPLETED")
            #expect(try Data(contentsOf: refreshDir.appendingPathComponent("media.mp4")) == mp4Full)

            // 6. MP4 resume: 200 OK truncates .part to exact 100% bytes; misaligned 206 & truncated EOF reject COMPLETED!
            let mp4ResId = AnimeOfflineManager.itemId(bgmId: 1004, episodeId: "ep_mp4_200")
            let mp4ResDir = layout.offlineDir(domainId: "anime").appendingPathComponent(AnimeOfflineManager.episodeFolderName(bgmId: 1004, episodeId: "ep_mp4_200"), isDirectory: true)
            try FileManager.default.createDirectory(at: mp4ResDir, withIntermediateDirectories: true)
            try mp4Full.prefix(1500).write(to: mp4ResDir.appendingPathComponent("media.mp4.part"))
            force200OnResume.set(true)
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1004, animeTitle: "D", coverUrl: "", episodeId: "ep_mp4_200", episodeIndex: 1, episodeTitle: "200", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_mp4_200"))
            await manager.waitUntilIdle()
            let done200 = try #require(storeAdapter.findById(mp4ResId))
            #expect(done200.state == "COMPLETED" && done200.downloadedBytes == Int64(mp4Full.count))
            #expect(try Data(contentsOf: mp4ResDir.appendingPathComponent("media.mp4")) == mp4Full)
            force200OnResume.set(false)

            forceBad206.set(true)
            let bad206Dir = layout.offlineDir(domainId: "anime").appendingPathComponent(AnimeOfflineManager.episodeFolderName(bgmId: 1004, episodeId: "ep_bad206"), isDirectory: true)
            try FileManager.default.createDirectory(at: bad206Dir, withIntermediateDirectories: true)
            try mp4Full.prefix(500).write(to: bad206Dir.appendingPathComponent("media.mp4.part"))
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1004, animeTitle: "D", coverUrl: "", episodeId: "ep_bad206", episodeIndex: 2, episodeTitle: "Bad206", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_bad206"))
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1004, episodeId: "ep_bad206"))?.state == "FAILED")
            forceBad206.set(false)

            forceTruncEOF.set(true)
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1004, animeTitle: "D", coverUrl: "", episodeId: "ep_eof", episodeIndex: 3, episodeTitle: "EOF", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_eof"))
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(AnimeOfflineManager.itemId(bgmId: 1004, episodeId: "ep_eof"))?.state == "FAILED")
            forceTruncEOF.set(false)

            // 7. Background suspension pauses active download and preserves partial checkpoint
            func waitForCheckpoint(bgmId: Int64, episodeId: String) async throws -> URL {
                let folder = AnimeOfflineManager.episodeFolderName(bgmId: bgmId, episodeId: episodeId)
                let part = layout.offlineDir(domainId: "anime").appendingPathComponent(folder).appendingPathComponent("media.mp4.part")
                let deadline = Date().addingTimeInterval(5)
                while Date() < deadline {
                    // URL resource values can retain the zero length observed just after creation.
                    let size = try? FileManager.default.attributesOfItem(atPath: part.path)[.size] as? NSNumber
                    if let size, size.int64Value > 0 {
                        return part
                    }
                    try await Task.sleep(for: .milliseconds(10))
                }
                let id = AnimeOfflineManager.itemId(bgmId: bgmId, episodeId: episodeId)
                let state = storeAdapter.findById(id)?.state ?? "missing"
                throw NSError(domain: "Checkpoint", code: 1, userInfo: [
                    NSLocalizedDescriptionKey: "No nonempty checkpoint for \(episodeId) within 5s, state=\(state)"
                ])
            }
            let bgSuspendId = AnimeOfflineManager.itemId(bgmId: 1008, episodeId: "ep_bgsuspend")
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1008, animeTitle: "BG", coverUrl: "", episodeId: "ep_bgsuspend", episodeIndex: 1, episodeTitle: "Suspend", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_bgsuspend"))
            let partial = try await waitForCheckpoint(bgmId: 1008, episodeId: "ep_bgsuspend")
            manager.pauseActiveDownloadsForBackgroundSuspension()
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(bgSuspendId)?.state == "PAUSED")
            #expect(try !Data(contentsOf: partial).isEmpty)

            // 8. Remove during a real, incomplete transfer. Wait for the writer to exit before deleting.
            let barrierId = AnimeOfflineManager.itemId(bgmId: 1005, episodeId: "ep_barrier")
            _ = manager.enqueue(AnimeOfflineEnqueueRequest(bgmId: 1005, animeTitle: "E", coverUrl: "", episodeId: "ep_barrier", episodeIndex: 1, episodeTitle: "Barrier", ruleName: "r1", detailUrl: "", episodePageUrl: "https://s/ep_barrier"))
            _ = try await waitForCheckpoint(bgmId: 1005, episodeId: "ep_barrier")
            await manager.remove(id: barrierId)
            await manager.waitUntilIdle()
            #expect(storeAdapter.findById(barrierId) == nil)
            let barrierFolder = layout.offlineDir(domainId: "anime").appendingPathComponent(AnimeOfflineManager.episodeFolderName(bgmId: 1005, episodeId: "ep_barrier"))
            #expect(!FileManager.default.fileExists(atPath: barrierFolder.path))
        }
    }

    #if os(macOS)
    private static func verifyLocalTlsSniAndTrustAnchors(tempDir: URL) throws {
        let certPem = tempDir.appendingPathComponent("cert.pem")
        let keyPem = tempDir.appendingPathComponent("key.pem")
        let certDer = tempDir.appendingPathComponent("cert.der")
        let sniLog = tempDir.appendingPathComponent("sni.log")
        let portFile = tempDir.appendingPathComponent("tls_port.txt")

        let gen = Process()
        gen.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        gen.arguments = [
            "req", "-x509", "-newkey", "rsa:2048", "-nodes",
            "-keyout", keyPem.path, "-out", certPem.path,
            "-days", "1", "-subj", "/CN=pinned.kirastream.local",
            "-addext", "basicConstraints=critical,CA:TRUE",
            "-addext", "keyUsage=critical,digitalSignature,keyEncipherment,keyCertSign",
            "-addext", "extendedKeyUsage=serverAuth",
            "-addext", "subjectAltName=DNS:pinned.kirastream.local",
        ]
        gen.standardOutput = Pipe()
        gen.standardError = Pipe()
        try gen.run()
        gen.waitUntilExit()
        guard gen.terminationStatus == 0 else {
            Issue.record("openssl failed to generate self-signed test certificate")
            return
        }

        let derProc = Process()
        derProc.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        derProc.arguments = ["x509", "-in", certPem.path, "-outform", "DER", "-out", certDer.path]
        derProc.standardOutput = Pipe()
        derProc.standardError = Pipe()
        try derProc.run()
        derProc.waitUntilExit()
        let derData = try Data(contentsOf: certDer)
        let secCert = try #require(SecCertificateCreateWithData(nil, derData as CFData))

        let pyScript = """
        import socket, ssl, sys
        cert, key, port_path, sni_path = sys.argv[1:5]
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile=cert, keyfile=key)
        ctx.set_alpn_protocols(["http/1.1"])
        def on_sni(sock, server_name, _ctx):
            with open(sni_path, "a", encoding="utf-8") as f:
                f.write((server_name or "") + "\\n")
        ctx.sni_callback = on_sni
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("127.0.0.1", 0))
        srv.listen(8)
        with open(port_path, "w", encoding="utf-8") as f:
            f.write(str(srv.getsockname()[1]))
        srv.settimeout(8.0)
        for _ in range(3):
            try:
                conn, _ = srv.accept()
            except Exception:
                break
            try:
                with ctx.wrap_socket(conn, server_side=True) as tls:
                    tls.settimeout(2.0)
                    _ = tls.recv(4096)
                    tls.sendall(b"HTTP/1.1 200 OK\\r\\nContent-Length: 5\\r\\nConnection: close\\r\\n\\r\\nhello")
            except Exception:
                pass
            finally:
                try:
                    conn.close()
                except Exception:
                    pass
        srv.close()
        """
        let srvProc = Process()
        srvProc.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        srvProc.arguments = ["-c", pyScript, certPem.path, keyPem.path, portFile.path, sniLog.path]
        srvProc.standardOutput = Pipe()
        srvProc.standardError = Pipe()
        try srvProc.run()
        defer {
            if srvProc.isRunning { srvProc.terminate() }
        }

        var tlsPort: UInt16 = 0
        for _ in 0..<50 {
            if let s = try? String(contentsOf: portFile, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
               let p = UInt16(s), p > 0 {
                tlsPort = p
                break
            }
            usleep(40_000)
        }
        try #require(tlsPort > 0)

        // 1. Default OS trust anchor (nil) MUST reject self-signed certificate!
        let prodClient = PinnedIpHttpClient(validator: LoopbackAllowValidator(), connectTimeoutSeconds: 4, readTimeoutSeconds: 4)
        #expect(throws: Error.self) {
            _ = try prodClient.execute(url: URL(string: "https://pinned.kirastream.local:\(tlsPort)/tls")!)
        }

        // 2. Test anchor with MATCHING hostname succeeds & sends accurate SNI!
        let trustedClient = PinnedIpHttpClient(validator: LoopbackAllowValidator(), connectTimeoutSeconds: 4, readTimeoutSeconds: 4, trustAnchors: [secCert])
        let okResp = try trustedClient.execute(url: URL(string: "https://pinned.kirastream.local:\(tlsPort)/tls")!)
        #expect(okResp.statusCode == 200)
        #expect(try okResp.bodyReader.readAll(maxBytes: 64) == Data("hello".utf8))
        let capturedSni = (try? String(contentsOf: sniLog, encoding: .utf8)) ?? ""
        #expect(capturedSni.contains("pinned.kirastream.local"))

        // 3. Test anchor with MISMATCHED hostname MUST fail SSL hostname validation!
        #expect(throws: Error.self) {
            _ = try trustedClient.execute(url: URL(string: "https://evil.example.com:\(tlsPort)/tls")!)
        }
    }
    #endif
}

/// Freeze the first SQLite snapshot after its read transaction, without blocking later store calls.
private final class PausedSnapshotStore: AnimeOfflineStorePort, @unchecked Sendable {
    private let backing: AnimeOfflineStorePort
    private let lock = NSLock()
    private var first = true
    let captured = DispatchSemaphore(value: 0)
    let release = DispatchSemaphore(value: 0)
    let mutated = DispatchSemaphore(value: 0)

    init(_ backing: AnimeOfflineStorePort) { self.backing = backing }

    func loadAll(domainId: String) -> [StoredOfflineItem] {
        let rows = backing.loadAll(domainId: domainId)
        let hold = lock.withLock { defer { first = false }; return first }
        if hold {
            captured.signal()
            _ = release.wait(timeout: .now() + 15)
        }
        return rows
    }

    func findById(_ id: String) -> StoredOfflineItem? { backing.findById(id) }
    func upsert(_ item: StoredOfflineItem) -> Bool {
        mutated.signal()
        return backing.upsert(item)
    }
    func deleteById(_ id: String) {
        mutated.signal()
        backing.deleteById(id)
    }
}

private final class Box<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: T
    init(_ value: T) { self.value = value }
    func get() -> T { lock.withLock { value } }
    func set(_ v: T) { lock.withLock { value = v } }
    func modify(_ update: (inout T) -> Void) { lock.withLock { update(&value) } }
}

private final class AsyncSignal: @unchecked Sendable {
    private let lock = NSLock()
    private var signaled = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func signal() {
        let toResume = lock.withLock { () -> [CheckedContinuation<Void, Never>] in
            signaled = true
            let w = waiters
            waiters.removeAll()
            return w
        }
        for c in toResume { c.resume() }
    }

    func wait() async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            let immediate = lock.withLock { () -> Bool in
                if signaled { return true }
                waiters.append(cont)
                return false
            }
            if immediate { cont.resume() }
        }
    }
}
