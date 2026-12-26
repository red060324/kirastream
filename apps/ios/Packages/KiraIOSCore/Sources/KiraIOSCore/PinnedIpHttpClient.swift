import Foundation
import Network
import Security

public enum PinnedHttpError: Error, LocalizedError, Sendable {
    case cancelled
    case timeout
    case connectionFailed(String)
    case protocolError(String)
    case truncatedBody

    public var errorDescription: String? {
        switch self {
        case .cancelled: return "上游请求已取消"
        case .timeout: return "上游连接或读取超时"
        case .connectionFailed(let msg): return "上游连接失败: \(msg)"
        case .protocolError(let msg): return "上游 HTTP 协议异常: \(msg)"
        case .truncatedBody: return "上游响应体提前截断"
        }
    }
}

public final class HttpCancelToken: @unchecked Sendable {
    private let lock = NSLock()
    private var _isCancelled = false
    private var onCancelCallbacks: [() -> Void] = []

    public init() {}

    public var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return _isCancelled
    }

    public func register(_ callback: @escaping () -> Void) {
        lock.lock()
        let already = _isCancelled
        if !already {
            onCancelCallbacks.append(callback)
        }
        lock.unlock()
        if already {
            callback()
        }
    }

    public func cancel() {
        lock.lock()
        if _isCancelled {
            lock.unlock()
            return
        }
        _isCancelled = true
        let callbacks = onCancelCallbacks
        onCancelCallbacks.removeAll()
        lock.unlock()
        for cb in callbacks {
            cb()
        }
    }
}

/// Pull-based HTTP/1.1 body reader backed by a single pinned-IP `NWConnection`.
/// Never reads ahead unconditionally, enforcing bounded 32 KB pull-based backpressure.
public final class PinnedHttpBodyReader: @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private let readTimeoutSeconds: TimeInterval
    private let isChunked: Bool
    private let expectedContentLength: Int64?
    private let onClose: () -> Void
    private var buffer: Data
    private var bytesDelivered: Int64 = 0
    private var chunkRemaining: Int = 0
    private var chunkNeedsTrailingCRLF: Bool = false
    private var chunkFinished: Bool = false
    private var closed: Bool = false
    private let closeLock = NSLock()

    init(
        connection: NWConnection,
        queue: DispatchQueue,
        initialBuffer: Data,
        expectedContentLength: Int64?,
        isChunked: Bool,
        readTimeoutSeconds: TimeInterval,
        onClose: @escaping () -> Void
    ) {
        self.connection = connection
        self.queue = queue
        self.buffer = initialBuffer
        self.expectedContentLength = expectedContentLength
        self.isChunked = isChunked
        self.readTimeoutSeconds = readTimeoutSeconds
        self.onClose = onClose
    }

    deinit {
        close()
    }

    public func close() {
        closeLock.lock()
        let shouldClose = !closed
        closed = true
        closeLock.unlock()
        if shouldClose {
            connection.cancel()
            onClose()
        }
    }

    public func readChunk(maxBytes: Int = 32_768) throws -> Data? {
        if isChunked && chunkFinished { return nil }
        if !isChunked, let expected = expectedContentLength, bytesDelivered >= expected {
            return nil
        }
        if isClosed() { throw PinnedHttpError.cancelled }
        if isChunked {
            return try readChunkedData(maxBytes: max(maxBytes, 1))
        }
        if let expected = expectedContentLength {
            if bytesDelivered >= expected {
                close()
                return nil
            }
            let remaining = Int(min(Int64(max(maxBytes, 1)), expected - bytesDelivered))
            if !buffer.isEmpty {
                let take = min(remaining, buffer.count)
                let out = buffer.prefix(take)
                buffer.removeFirst(take)
                bytesDelivered += Int64(take)
                if bytesDelivered >= expected { close() }
                return Data(out)
            }
            let chunk: Data?
            do {
                chunk = try receiveRaw(maxBytes: remaining)
            } catch PinnedHttpError.connectionFailed where bytesDelivered < expected {
                close()
                throw PinnedHttpError.truncatedBody
            }
            guard let chunk else {
                close()
                if bytesDelivered < expected {
                    throw PinnedHttpError.truncatedBody
                }
                return nil
            }
            bytesDelivered += Int64(chunk.count)
            if bytesDelivered >= expected { close() }
            return chunk
        }
        // Connection: close unbounded body
        if !buffer.isEmpty {
            let take = min(max(maxBytes, 1), buffer.count)
            let out = buffer.prefix(take)
            buffer.removeFirst(take)
            bytesDelivered += Int64(take)
            return Data(out)
        }
        guard let chunk = try receiveRaw(maxBytes: max(maxBytes, 1)) else {
            close()
            return nil
        }
        bytesDelivered += Int64(chunk.count)
        return chunk
    }

    public func readAll(maxBytes: Int) throws -> Data {
        var out = Data()
        while let chunk = try readChunk(maxBytes: 32_768) {
            if out.count + chunk.count > maxBytes {
                close()
                throw PinnedHttpError.protocolError("响应体积超出上限 \(maxBytes) 字节")
            }
            out.append(chunk)
        }
        return out
    }

    private func readChunkedData(maxBytes: Int) throws -> Data? {
        while true {
            if chunkFinished {
                close()
                return nil
            }
            if chunkNeedsTrailingCRLF {
                try ensureBufferHas(atLeast: 2)
                guard buffer.count >= 2, buffer[buffer.startIndex] == 0x0D, buffer[buffer.startIndex + 1] == 0x0A else {
                    close()
                    throw PinnedHttpError.protocolError("chunk 尾随 CRLF 畸形")
                }
                buffer.removeFirst(2)
                chunkNeedsTrailingCRLF = false
            }
            if chunkRemaining == 0 {
                guard let line = try readLineCRLF() else {
                    close()
                    throw PinnedHttpError.truncatedBody
                }
                let sizeToken = line.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false)
                    .first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? ""
                guard !sizeToken.isEmpty, let chunkSize = Int(sizeToken, radix: 16), chunkSize >= 0 else {
                    close()
                    throw PinnedHttpError.protocolError("非法 chunk 大小: \(line)")
                }
                if chunkSize == 0 {
                    // Consume optional trailer headers until empty line
                    while let trailer = try readLineCRLF() {
                        if trailer.isEmpty { break }
                    }
                    chunkFinished = true
                    close()
                    return nil
                }
                chunkRemaining = chunkSize
            }
            let takeMax = min(maxBytes, chunkRemaining)
            if buffer.isEmpty {
                guard let fresh = try receiveRaw(maxBytes: max(takeMax, 4096)) else {
                    close()
                    throw PinnedHttpError.truncatedBody
                }
                buffer.append(fresh)
            }
            let take = min(takeMax, buffer.count)
            let out = Data(buffer.prefix(take))
            buffer.removeFirst(take)
            chunkRemaining -= take
            if chunkRemaining == 0 {
                chunkNeedsTrailingCRLF = true
            }
            return out
        }
    }

    private func readLineCRLF() throws -> String? {
        let crlf = Data([0x0D, 0x0A])
        while true {
            if let range = buffer.range(of: crlf) {
                let lineData = buffer.subdata(in: buffer.startIndex..<range.lowerBound)
                buffer.removeSubrange(buffer.startIndex..<range.upperBound)
                return String(data: lineData, encoding: .isoLatin1) ?? ""
            }
            if buffer.count > 16_384 {
                throw PinnedHttpError.protocolError("chunk 行过长")
            }
            guard let more = try receiveRaw(maxBytes: 4096) else {
                return nil
            }
            buffer.append(more)
        }
    }

    private func ensureBufferHas(atLeast count: Int) throws {
        while buffer.count < count {
            guard let more = try receiveRaw(maxBytes: 4096) else {
                throw PinnedHttpError.truncatedBody
            }
            buffer.append(more)
        }
    }

    private func isClosed() -> Bool {
        closeLock.lock()
        defer { closeLock.unlock() }
        return closed
    }

    private func receiveRaw(maxBytes: Int) throws -> Data? {
        if isClosed() { throw PinnedHttpError.cancelled }
        let sem = DispatchSemaphore(value: 0)
        var received: Data?
        var receiveErr: Error?
        var isCompleteFlag = false

        connection.receive(minimumIncompleteLength: 1, maximumLength: maxBytes) { data, _, isComplete, err in
            received = data
            isCompleteFlag = isComplete
            if let err {
                receiveErr = err
            }
            sem.signal()
        }

        let waitResult = sem.wait(timeout: .now() + readTimeoutSeconds)
        if waitResult == .timedOut {
            close()
            throw PinnedHttpError.timeout
        }
        if isClosed() { throw PinnedHttpError.cancelled }
        if let data = received, !data.isEmpty {
            return data
        }
        if isCompleteFlag {
            return nil
        }
        if let err = receiveErr {
            throw PinnedHttpError.connectionFailed(err.localizedDescription)
        }
        return nil
    }
}

public struct PinnedHttpResponse: @unchecked Sendable {
    public let statusCode: Int
    public let reasonPhrase: String
    public let headers: [String: String]
    public let finalURL: URL
    let requestHeaders: [String: String]
    public let contentLength: Int64?
    public let isChunked: Bool
    public let bodyReader: PinnedHttpBodyReader

    public func header(_ lowercasedName: String) -> String? {
        headers[lowercasedName.lowercased()]
    }
}

/// Zero-TOCTOU HTTP/1.1 streaming client built on `Network.framework` (`NWConnection` + `NWProtocolTLS`).
/// Connects directly to the validated literal IP address while enforcing original-host TLS SNI,
/// ALPN `http/1.1`, default OS trust anchors + hostname verification, bounded redirects, and
/// sticky cross-origin stripping of `Cookie` and `Authorization`.
public final class PinnedIpHttpClient: @unchecked Sendable {
    public static let maxRedirects = 5

    private let validator: UpstreamAddressValidating
    private let connectTimeoutSeconds: TimeInterval
    private let readTimeoutSeconds: TimeInterval
    private let trustAnchors: [SecCertificate]?
    private let nwQueue = DispatchQueue(label: "kira.pinned.http.nw", attributes: .concurrent)
    private let verifyQueue = DispatchQueue(label: "kira.pinned.http.tls.verify", attributes: .concurrent)
    private let activeLock = NSLock()
    private var _activeConnections: Int = 0

    public convenience init(
        validator: UpstreamAddressValidating = DefaultUpstreamAddressValidator(),
        connectTimeoutSeconds: TimeInterval = 10.0,
        readTimeoutSeconds: TimeInterval = 15.0
    ) {
        self.init(validator: validator, connectTimeoutSeconds: connectTimeoutSeconds,
                  readTimeoutSeconds: readTimeoutSeconds, trustAnchors: nil)
    }

    init(
        validator: UpstreamAddressValidating,
        connectTimeoutSeconds: TimeInterval,
        readTimeoutSeconds: TimeInterval,
        trustAnchors: [SecCertificate]?
    ) {
        self.validator = validator
        self.connectTimeoutSeconds = connectTimeoutSeconds
        self.readTimeoutSeconds = readTimeoutSeconds
        self.trustAnchors = trustAnchors
    }

    public var activeConnectionCount: Int {
        activeLock.lock()
        defer { activeLock.unlock() }
        return _activeConnections
    }

    public func execute(
        method: String = "GET",
        url initialURL: URL,
        headers: [String: String] = [:],
        cancelToken: HttpCancelToken? = nil
    ) throws -> PinnedHttpResponse {
        var currentURL = try DefaultUpstreamAddressValidator.validateUrlSyntax(initialURL.absoluteString)
        var crossOrigin = false
        let cleanMethod = method.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard cleanMethod == "GET" || cleanMethod == "HEAD" else {
            throw PinnedHttpError.protocolError("不支持的代理上游方法: \(cleanMethod)")
        }

        for (k, v) in headers {
            try DefaultUpstreamAddressValidator.validateHeaderPair(name: k, value: v)
        }

        for hop in 0...Self.maxRedirects {
            if cancelToken?.isCancelled == true { throw PinnedHttpError.cancelled }

            let scheme = (currentURL.scheme ?? "http").lowercased()
            let host = currentURL.host ?? ""
            let port = UInt16(currentURL.port ?? (scheme == "https" ? 443 : 80))
            let validatedIPs = try validator.resolveAndValidate(host: host, port: port)
            guard let targetIP = validatedIPs.first else {
                throw UpstreamSecurityError.dnsResolutionFailed(host)
            }

            let effectiveHeaders = crossOrigin ? Self.removingCredentials(headers) : headers
            let response = try performSingleHop(
                method: cleanMethod,
                url: currentURL,
                scheme: scheme,
                originalHost: host,
                port: port,
                pinnedIP: targetIP,
                headers: effectiveHeaders,
                cancelToken: cancelToken
            )

            if Self.isRedirectStatus(response.statusCode),
               let location = response.header("location"),
               !location.isEmpty {
                response.bodyReader.close()
                if hop >= Self.maxRedirects {
                    throw UpstreamSecurityError.tooManyRedirects(Self.maxRedirects)
                }
                let nextURL = try resolveRedirect(location: location, relativeTo: currentURL)
                if !Self.isSameOrigin(currentURL, nextURL) ||
                    (currentURL.scheme?.lowercased() == "https" && nextURL.scheme?.lowercased() == "http") {
                    crossOrigin = true
                }
                currentURL = nextURL
                continue
            }

            return response
        }

        throw UpstreamSecurityError.tooManyRedirects(Self.maxRedirects)
    }

    private func performSingleHop(
        method: String,
        url: URL,
        scheme: String,
        originalHost: String,
        port: UInt16,
        pinnedIP: ValidatedIPAddress,
        headers: [String: String],
        cancelToken: HttpCancelToken?
    ) throws -> PinnedHttpResponse {
        let params: NWParameters
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = max(Int(connectTimeoutSeconds), 1)
        if scheme == "https" {
            let tls = NWProtocolTLS.Options()
            let secOpts = tls.securityProtocolOptions
            sec_protocol_options_set_tls_server_name(secOpts, originalHost)
            sec_protocol_options_add_tls_application_protocol(secOpts, "http/1.1")
            let additionalAnchors = self.trustAnchors
            sec_protocol_options_set_verify_block(secOpts, { _, secTrust, complete in
                let trust = sec_trust_copy_ref(secTrust).takeRetainedValue()
                let policy = SecPolicyCreateSSL(true, originalHost as CFString)
                SecTrustSetPolicies(trust, policy)
                if let anchors = additionalAnchors, !anchors.isEmpty {
                    SecTrustSetAnchorCertificates(trust, anchors as CFArray)
                    SecTrustSetAnchorCertificatesOnly(trust, true)
                }
                var cfError: CFError?
                let ok = SecTrustEvaluateWithError(trust, &cfError)
                complete(ok)
            }, verifyQueue)
            params = NWParameters(tls: tls, tcp: tcp)
        } else {
            params = NWParameters(tls: nil, tcp: tcp)
        }

        let nwHost: NWEndpoint.Host
        switch pinnedIP {
        case .ipv4(let s):
            guard let ip4 = IPv4Address(s) else { throw UpstreamSecurityError.blockedAddress(s) }
            nwHost = .ipv4(ip4)
        case .ipv6(let s):
            guard let ip6 = IPv6Address(s) else { throw UpstreamSecurityError.blockedAddress(s) }
            nwHost = .ipv6(ip6)
        }
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw UpstreamSecurityError.invalidURL("非法端口 \(port)")
        }

        let conn = NWConnection(to: .hostPort(host: nwHost, port: nwPort), using: params)
        incrementActive()
        let closedOnceLock = NSLock()
        var closedOnce = false
        let releaseActive: () -> Void = { [weak self] in
            closedOnceLock.lock()
            let shouldDec = !closedOnce
            closedOnce = true
            closedOnceLock.unlock()
            if shouldDec {
                self?.decrementActive()
            }
        }

        cancelToken?.register {
            conn.cancel()
        }

        do {
            try waitUntilReady(conn: conn, cancelToken: cancelToken)
            let reqData = try buildHttp11Request(method: method, url: url, originalHost: originalHost, scheme: scheme, port: port, headers: headers)
            try sendAll(conn: conn, data: reqData, cancelToken: cancelToken)

            let parsed = try readResponseHead(conn: conn, method: method, cancelToken: cancelToken)
            let reader = PinnedHttpBodyReader(
                connection: conn,
                queue: nwQueue,
                initialBuffer: method == "HEAD" ? Data() : parsed.leftover,
                expectedContentLength: method == "HEAD" ? 0 : parsed.contentLength,
                isChunked: method == "HEAD" ? false : parsed.isChunked,
                readTimeoutSeconds: readTimeoutSeconds,
                onClose: releaseActive
            )
            if method == "HEAD" {
                reader.close()
            }
            return PinnedHttpResponse(
                statusCode: parsed.statusCode,
                reasonPhrase: parsed.reasonPhrase,
                headers: parsed.headers,
                finalURL: url,
                requestHeaders: headers,
                contentLength: parsed.contentLength,
                isChunked: parsed.isChunked,
                bodyReader: reader
            )
        } catch {
            conn.cancel()
            releaseActive()
            throw error
        }
    }

    private func waitUntilReady(conn: NWConnection, cancelToken: HttpCancelToken?) throws {
        let sem = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var settled = false
        var failure: Error?

        let finish: (Error?) -> Void = { err in
            lock.lock()
            if !settled {
                settled = true
                failure = err
                sem.signal()
            }
            lock.unlock()
        }

        cancelToken?.register {
            finish(PinnedHttpError.cancelled)
        }

        conn.stateUpdateHandler = { state in
            switch state {
            case .ready:
                finish(nil)
            case .failed(let err):
                finish(Self.classifyNWError(err))
            case .waiting(let err):
                if case .tls = err {
                    finish(UpstreamSecurityError.tlsVerificationFailed(err.localizedDescription))
                } else {
                    finish(PinnedHttpError.connectionFailed(err.localizedDescription))
                }
            case .cancelled:
                finish(PinnedHttpError.cancelled)
            default:
                break
            }
        }
        conn.start(queue: nwQueue)

        if sem.wait(timeout: .now() + connectTimeoutSeconds) == .timedOut {
            conn.cancel()
            throw PinnedHttpError.timeout
        }
        if let err = failure {
            throw err
        }
    }

    private func sendAll(conn: NWConnection, data: Data, cancelToken: HttpCancelToken?) throws {
        if cancelToken?.isCancelled == true { throw PinnedHttpError.cancelled }
        let sem = DispatchSemaphore(value: 0)
        var sendError: Error?
        conn.send(content: data, completion: .contentProcessed { err in
            if let err {
                sendError = Self.classifyNWError(err)
            }
            sem.signal()
        })
        if sem.wait(timeout: .now() + readTimeoutSeconds) == .timedOut {
            throw PinnedHttpError.timeout
        }
        if cancelToken?.isCancelled == true { throw PinnedHttpError.cancelled }
        if let err = sendError {
            throw err
        }
    }

    private struct ParsedHead {
        let statusCode: Int
        let reasonPhrase: String
        let headers: [String: String]
        let contentLength: Int64?
        let isChunked: Bool
        let leftover: Data
    }

    private func readResponseHead(conn: NWConnection, method: String, cancelToken: HttpCancelToken?) throws -> ParsedHead {
        var acc = Data()
        let delimiter = Data([0x0D, 0x0A, 0x0D, 0x0A])

        while true {
            if let range = acc.range(of: delimiter) {
                let headData = acc.subdata(in: acc.startIndex..<range.lowerBound)
                let leftover = Data(acc[range.upperBound...])
                let parsed = try parseHeaderBlock(headData, leftover: leftover)
                // Skip 1xx interim responses (RFC 9110 §15.2)
                if parsed.statusCode >= 100 && parsed.statusCode < 200 {
                    acc = leftover
                    continue
                }
                return parsed
            }
            if acc.count > 65_536 {
                throw PinnedHttpError.protocolError("响应头超出 64 KB 上限")
            }
            if cancelToken?.isCancelled == true { throw PinnedHttpError.cancelled }

            let sem = DispatchSemaphore(value: 0)
            var chunk: Data?
            var recvErr: Error?
            var isComplete = false
            conn.receive(minimumIncompleteLength: 1, maximumLength: 8192) { data, _, complete, err in
                chunk = data
                isComplete = complete
                if let err { recvErr = Self.classifyNWError(err) }
                sem.signal()
            }
            if sem.wait(timeout: .now() + readTimeoutSeconds) == .timedOut {
                throw PinnedHttpError.timeout
            }
            if cancelToken?.isCancelled == true { throw PinnedHttpError.cancelled }
            if let data = chunk, !data.isEmpty {
                acc.append(data)
            } else if let err = recvErr {
                throw err
            } else if isComplete {
                throw PinnedHttpError.protocolError("服务端未发送完整 HTTP 响应头即关闭连接")
            }
        }
    }

    private func parseHeaderBlock(_ headData: Data, leftover: Data) throws -> ParsedHead {
        guard let text = String(data: headData, encoding: .isoLatin1) else {
            throw PinnedHttpError.protocolError("响应头编码非法")
        }
        let lines = text.components(separatedBy: "\r\n")
        guard let statusLine = lines.first, !statusLine.isEmpty else {
            throw PinnedHttpError.protocolError("空状态行")
        }
        let parts = statusLine.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count >= 2,
              parts[0].uppercased().hasPrefix("HTTP/"),
              let code = Int(parts[1]) else {
            throw PinnedHttpError.protocolError("非法状态行: \(statusLine)")
        }
        let reason = parts.count >= 3 ? String(parts[2]) : ""

        var headers: [String: String] = [:]
        var contentLengths: [Int64] = []
        for line in lines.dropFirst() {
            guard !line.isEmpty, let colon = line.firstIndex(of: ":") else { continue }
            let key = String(line[..<colon]).trimmingCharacters(in: .whitespaces).lowercased()
            let val = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces)
            if key == "content-length" {
                for token in val.split(separator: ",") {
                    guard let len = Int64(token.trimmingCharacters(in: .whitespaces)), len >= 0 else {
                        throw PinnedHttpError.protocolError("非法 Content-Length: \(val)")
                    }
                    contentLengths.append(len)
                }
            }
            if let existing = headers[key], key != "location", key != "content-type" {
                headers[key] = "\(existing), \(val)"
            } else {
                headers[key] = val
            }
        }

        if Set(contentLengths).count > 1 {
            throw PinnedHttpError.protocolError("响应包含冲突的多个 Content-Length")
        }

        let te = (headers["transfer-encoding"] ?? "").lowercased()
        let isChunked = te.contains("chunked")
        let contentLength: Int64? = isChunked ? nil : contentLengths.first

        return ParsedHead(
            statusCode: code,
            reasonPhrase: reason,
            headers: headers,
            contentLength: contentLength,
            isChunked: isChunked,
            leftover: leftover
        )
    }

    private func buildHttp11Request(
        method: String,
        url: URL,
        originalHost: String,
        scheme: String,
        port: UInt16,
        headers: [String: String]
    ) throws -> Data {
        var target = url.path.isEmpty ? "/" : url.path
        if let comps = URLComponents(url: url, resolvingAgainstBaseURL: false) {
            target = comps.percentEncodedPath.isEmpty ? "/" : comps.percentEncodedPath
            if let q = comps.percentEncodedQuery, !q.isEmpty {
                target += "?\(q)"
            }
        }
        if DefaultUpstreamAddressValidator.hasCRLFOrNull(target) || target.contains(" ") {
            throw UpstreamSecurityError.crlfInjectionDetected
        }

        let isDefaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        let hostFormatted = originalHost.contains(":") ? "[\(originalHost)]" : originalHost
        let hostHeader = isDefaultPort ? hostFormatted : "\(hostFormatted):\(port)"

        var raw = "\(method) \(target) HTTP/1.1\r\n"
        raw += "Host: \(hostHeader)\r\n"
        raw += "Accept-Encoding: identity\r\n"
        raw += "Connection: close\r\n"

        var hasUA = false
        for (k, v) in headers {
            let lk = k.lowercased()
            if lk == "host" || lk == "connection" || lk == "accept-encoding" || lk == "transfer-encoding" || lk == "content-length" {
                continue
            }
            try DefaultUpstreamAddressValidator.validateHeaderPair(name: k, value: v)
            if lk == "user-agent" { hasUA = true }
            raw += "\(k): \(v)\r\n"
        }
        if !hasUA {
            raw += "User-Agent: Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15\r\n"
        }
        raw += "\r\n"
        guard let data = raw.data(using: .isoLatin1) else {
            throw UpstreamSecurityError.invalidURL("请求头编码失败")
        }
        return data
    }

    static func removingCredentials(_ headers: [String: String]) -> [String: String] {
        var out: [String: String] = [:]
        for (k, v) in headers {
            let lk = k.lowercased()
            if lk == "cookie" || lk == "authorization" || lk == "proxy-authorization" {
                continue
            }
            out[k] = v
        }
        return out
    }

    private func resolveRedirect(location: String, relativeTo current: URL) throws -> URL {
        if DefaultUpstreamAddressValidator.hasCRLFOrNull(location) {
            throw UpstreamSecurityError.crlfInjectionDetected
        }
        let trimmed = location.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolved: URL?
        if trimmed.hasPrefix("//"), let scheme = current.scheme {
            resolved = URL(string: "\(scheme):\(trimmed)")
        } else {
            resolved = URL(string: trimmed, relativeTo: current)?.absoluteURL
        }
        guard let target = resolved else {
            throw UpstreamSecurityError.invalidURL(trimmed)
        }
        return try DefaultUpstreamAddressValidator.validateUrlSyntax(target.absoluteString)
    }

    public static func isSameOrigin(_ a: URL, _ b: URL) -> Bool {
        let sa = (a.scheme ?? "http").lowercased()
        let sb = (b.scheme ?? "http").lowercased()
        let ha = (a.host ?? "").lowercased()
        let hb = (b.host ?? "").lowercased()
        let pa = a.port ?? (sa == "https" ? 443 : 80)
        let pb = b.port ?? (sb == "https" ? 443 : 80)
        return sa == sb && ha == hb && pa == pb
    }

    private static func isRedirectStatus(_ code: Int) -> Bool {
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308
    }

    private static func classifyNWError(_ err: NWError) -> Error {
        switch err {
        case .tls:
            return UpstreamSecurityError.tlsVerificationFailed(err.localizedDescription)
        default:
            return PinnedHttpError.connectionFailed(err.localizedDescription)
        }
    }

    private func incrementActive() {
        activeLock.lock()
        _activeConnections += 1
        activeLock.unlock()
    }

    private func decrementActive() {
        activeLock.lock()
        _activeConnections = max(_activeConnections - 1, 0)
        activeLock.unlock()
    }
}
