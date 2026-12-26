import AVFoundation
import AVKit
import CoreMedia
import Darwin
import Foundation
import KiraIOSCore
import KiraStreamKit
import MediaPlayer
import UIKit
import WebKit
import XCTest
@testable import KiraStreamIOS

/// Test-only validator allowing explicit `127.0.0.1` loopback mock upstreams inside Simulator XCTests.
private final class SimLoopbackValidator: UpstreamAddressValidating, @unchecked Sendable {
    func resolveAndValidate(host: String, port: UInt16) throws -> [ValidatedIPAddress] {
        [.ipv4("127.0.0.1")]
    }
}

/// Minimal POSIX HTTP/1.1 mock server for deterministic iOS Simulator XCTest verification.
private final class SimMockHttpServer: @unchecked Sendable {
    struct Request {
        let method: String
        let path: String
        let headers: [String: String]
    }

    struct Response {
        let status: Int
        let reason: String
        let headers: [String: String]
        let body: Data
        let slowStream: Bool

        init(
            status: Int = 200,
            reason: String = "OK",
            headers: [String: String] = [:],
            body: Data = Data(),
            slowStream: Bool = false
        ) {
            self.status = status
            self.reason = reason
            self.headers = headers
            self.body = body
            self.slowStream = slowStream
        }
    }

    private let handler: @Sendable (Request) -> Response
    private let lock = NSLock()
    private var listenFD: Int32 = -1
    private var stopped = false
    private var _requests: [Request] = []
    public private(set) var port: UInt16 = 0

    init(handler: @escaping @Sendable (Request) -> Response) throws {
        self.handler = handler
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw NSError(domain: "SimMockHttpServer", code: 1) }
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        let rc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard rc == 0, Darwin.listen(fd, 64) == 0 else {
            Darwin.close(fd)
            throw NSError(domain: "SimMockHttpServer", code: 2)
        }
        var bound = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &bound) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.getsockname(fd, $0, &len)
            }
        }
        self.listenFD = fd
        self.port = UInt16(bigEndian: bound.sin_port)

        let acceptThread = Thread { [weak self] in
            while let self {
                var caddr = sockaddr_in()
                var clen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let cfd = withUnsafeMutablePointer(to: &caddr) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.accept(fd, $0, &clen)
                    }
                }
                if cfd < 0 { break }
                var one2: Int32 = 1
                setsockopt(cfd, SOL_SOCKET, SO_NOSIGPIPE, &one2, socklen_t(MemoryLayout<Int32>.size))
                let serveThread = Thread {
                    self.serve(cfd: cfd)
                }
                serveThread.name = "kira.sim.mock.serve"
                serveThread.start()
            }
        }
        acceptThread.name = "kira.sim.mock.accept"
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

    var requests: [Request] { lock.withLock { _requests } }

    func requestCount(pathPrefix: String) -> Int {
        lock.withLock { _requests.filter { $0.path.hasPrefix(pathPrefix) }.count }
    }

    private func serve(cfd: Int32) {
        defer { Darwin.close(cfd) }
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
                let req = Request(method: String(parts[0]), path: String(parts[1]), headers: hdrs)
                lock.withLock { _requests.append(req) }
                let resp = handler(req)
                writeResponse(cfd: cfd, method: req.method, resp: resp)
                return
            }
        }
    }

    private func writeResponse(cfd: Int32, method: String, resp: Response) {
        var raw = "HTTP/1.1 \(resp.status) \(resp.reason)\r\n"
        for (k, v) in resp.headers { raw += "\(k): \(v)\r\n" }
        if resp.headers.keys.allSatisfy({ $0.lowercased() != "content-length" }) {
            raw += "Content-Length: \(resp.body.count)\r\n"
        }
        raw += "Connection: close\r\n\r\n"
        _ = sendAll(cfd, Data(raw.utf8))
        if method == "HEAD" { return }
        if !resp.body.isEmpty {
            _ = sendAll(cfd, resp.body)
        }
        if resp.slowStream {
            // Keep TCP socket open after initial payload so the client's URLSessionDataTask stays strictly in-flight until cancelled.
            for _ in 0..<150 {
                if lock.withLock({ stopped }) { return }
                usleep(20_000)
            }
        }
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

/// Generates a real Apple-decodable fast-start 5.0-second AAC MP4 fixture via `AVAssetWriter` for Simulator `AVPlayer` tests.
private func makeDecodableMp4Fixture(in dir: URL, filename: String = "fixture_5s.mp4") async throws -> Data {
    let url = dir.appendingPathComponent(filename)
    try? FileManager.default.removeItem(at: url)

    let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
    writer.shouldOptimizeForNetworkUse = true
    let outputSettings: [String: Any] = [
        AVFormatIDKey: kAudioFormatMPEG4AAC,
        AVSampleRateKey: 44_100.0,
        AVNumberOfChannelsKey: 1,
        AVEncoderBitRateKey: 64_000,
    ]
    let input = AVAssetWriterInput(mediaType: .audio, outputSettings: outputSettings)
    input.expectsMediaDataInRealTime = false
    writer.add(input)
    guard writer.startWriting() else {
        throw writer.error ?? NSError(domain: "Fixture", code: 1)
    }
    writer.startSession(atSourceTime: .zero)

    var asbd = AudioStreamBasicDescription(
        mSampleRate: 44_100.0,
        mFormatID: kAudioFormatLinearPCM,
        mFormatFlags: kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked,
        mBytesPerPacket: 2,
        mFramesPerPacket: 1,
        mBytesPerFrame: 2,
        mChannelsPerFrame: 1,
        mBitsPerChannel: 16,
        mReserved: 0
    )
    var formatDesc: CMAudioFormatDescription?
    let fmtRc = CMAudioFormatDescriptionCreate(
        allocator: kCFAllocatorDefault,
        asbd: &asbd,
        layoutSize: 0,
        layout: nil,
        magicCookieSize: 0,
        magicCookie: nil,
        extensions: nil,
        formatDescriptionOut: &formatDesc
    )
    guard fmtRc == noErr, let formatDesc else {
        throw NSError(domain: "Fixture", code: 2)
    }

    let totalFrames: Int64 = 44_100 * 5 // 5.0 seconds (exceeds 3s minResumePositionMs)
    let chunkFrames = 4_096
    var writtenFrames: Int64 = 0
    while writtenFrames < totalFrames {
        while !input.isReadyForMoreMediaData {
            try await Task.sleep(for: .milliseconds(5))
        }
        let framesNow = Int(min(Int64(chunkFrames), totalFrames - writtenFrames))
        let byteCount = framesNow * 2
        var blockBuffer: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault,
            memoryBlock: nil,
            blockLength: byteCount,
            blockAllocator: kCFAllocatorDefault,
            customBlockSource: nil,
            offsetToData: 0,
            dataLength: byteCount,
            flags: 0,
            blockBufferOut: &blockBuffer
        ) == kCMBlockBufferNoErr, let blockBuffer else {
            throw NSError(domain: "Fixture", code: 3)
        }
        _ = CMBlockBufferFillDataBytes(with: 0, blockBuffer: blockBuffer, offsetIntoDestination: 0, dataLength: byteCount)
        var sampleBuffer: CMSampleBuffer?
        let pts = CMTime(value: writtenFrames, timescale: 44_100)
        guard CMAudioSampleBufferCreateReadyWithPacketDescriptions(
            allocator: kCFAllocatorDefault,
            dataBuffer: blockBuffer,
            formatDescription: formatDesc,
            sampleCount: framesNow,
            presentationTimeStamp: pts,
            packetDescriptions: nil,
            sampleBufferOut: &sampleBuffer
        ) == noErr, let sampleBuffer else {
            throw NSError(domain: "Fixture", code: 4)
        }
        input.append(sampleBuffer)
        writtenFrames += Int64(framesNow)
    }

    input.markAsFinished()
    await writer.finishWriting()
    return try Data(contentsOf: url)
}

/// Generates a spec-compliant silent MPEG-1 Layer III MP3 stream (`audio/mpeg`) for sequential `200 OK` and progressive seek-cancel tests.
private func makeSilentMp3Fixture(frames: Int = 40) -> Data {
    // 128 kbps, 44.1 kHz, Stereo MPEG-1 Layer III frame = 417 bytes (0xFF 0xFB 0x90 0x00 + 413 bytes)
    var frame = Data([0xFF, 0xFB, 0x90, 0x00])
    frame.append(Data(repeating: 0x00, count: 413))
    var out = Data(capacity: 417 * frames)
    for _ in 0..<frames {
        out.append(frame)
    }
    return out
}

@MainActor
final class Stage2BridgeAndPlayerTests: XCTestCase {
    private var tempRoot: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("kira_stage2_xctest_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        if let tempRoot {
            try? FileManager.default.removeItem(at: tempRoot)
        }
        try super.tearDownWithError()
    }

    private func makeContainer() -> KiraIOSContainer {
        KiraIOSContainer(
            appSupportRoot: tempRoot.appendingPathComponent("Support", isDirectory: true),
            cachesRoot: tempRoot.appendingPathComponent("Caches", isDirectory: true),
            userDefaultsSuiteName: "kira.stage2.test.\(UUID().uuidString)",
            defaultApiBaseUrl: "https://api.example.com/",
            proxyAddressValidator: SimLoopbackValidator()
        )
    }

    private func waitUntil(timeout: TimeInterval = 5.0, _ predicate: @escaping @MainActor () -> Bool) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if predicate() { return true }
            try? await Task.sleep(for: .milliseconds(30))
        }
        return predicate()
    }

    // MARK: - V-1.a: Anime playback, player/ route hidden MiniPlayer, 5 speeds while paused, 420s history guard & switch road/ep

    func testV1_AnimePlayback_MiniPlayerRoute_PausedSpeeds_HistoryGuard_AndRoadSwitch() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { req in
            switch req.path {
            case "/ep3_road1.mp4", "/ep4_road2.mp4":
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
            case "/broken500.mp4":
                return .init(status: 500, reason: "Internal Server Error")
            default:
                return .init(status: 404, reason: "Not Found")
            }
        }
        defer { server.stop() }

        // 1. Route key "player/..." forces MiniPlayer Hidden EVEN IF isExclusiveForegroundActive == false
        XCTAssertEqual(KiraRoute.animePlayer(1001).policyRouteKey, "player/1001")
        XCTAssertEqual(
            container.facade.evaluateMiniPlayerMode(
                route: KiraRoute.animePlayer(1001).policyRouteKey,
                hasActiveTrack: true,
                isPlaying: true,
                dismissedWhilePlaying: false,
                isExclusiveForegroundActive: false
            ),
            .hidden
        )

        // 2. Pre-seed Episode 3 watch record at 420_000 ms; load failure MUST NOT overwrite 420_000 ms!
        container.facade.libraryStore.recordWatchProgress(
            bgmId: 1001,
            title: "Test Anime",
            coverUrl: "",
            episodeIndex: 3,
            episodeTitle: "第 3 话",
            positionMs: 420_000,
            durationMs: 1_440_000,
            ruleName: "Rule2",
            detailUrl: "https://r2.example/d/1",
            roadIndex: 0
        )

        let failPayload = AnimePlaybackLaunchPayload(
            bgmId: 1001,
            animeTitle: "Test Anime",
            episodeId: "r0_e3",
            episodeIndex: 3,
            episodeTitle: "第 3 话",
            ruleName: "Rule1",
            detailUrl: "https://r1.example/d/1",
            roadIndex: 0,
            directStreamUrl: "http://127.0.0.1:\(server.port)/broken500.mp4"
        )
        container.presentAnimePlayer(failPayload)
        let failedReached = await waitUntil(timeout: 4.0) {
            if case .failed = container.animePlayerController.phase { return true }
            return false
        }
        XCTAssertTrue(failedReached, "Expected HTTP 500 stream to reach .failed")
        container.animePlayerController.dismissFullScreenView()
        XCTAssertEqual(
            container.facade.libraryStore.getRecordForAnime(bgmId: 1001)?.positionMs,
            420_000,
            "Failed load must NEVER overwrite 420_000 ms history with 0"
        )

        // 3. Play valid Episode 3 fixture on Road 1 -> reaches playing, exclusive focus active
        let road1 = AnimeRoadOption(
            id: 0,
            name: "线路 1",
            episodes: [
                AnimeEpisodeOption(id: "r0_e3", episodeIndex: 3, title: "第 3 话", pageUrl: "http://127.0.0.1:\(server.port)/ep3_road1.mp4"),
                AnimeEpisodeOption(id: "r0_e4", episodeIndex: 4, title: "第 4 话", pageUrl: "http://127.0.0.1:\(server.port)/ep3_road1.mp4"),
            ]
        )
        let road2 = AnimeRoadOption(
            id: 1,
            name: "线路 2",
            episodes: [
                AnimeEpisodeOption(id: "r1_e3", episodeIndex: 3, title: "第 3 话", pageUrl: "http://127.0.0.1:\(server.port)/ep4_road2.mp4"),
                AnimeEpisodeOption(id: "r1_e4", episodeIndex: 4, title: "第 4 话", pageUrl: "http://127.0.0.1:\(server.port)/ep4_road2.mp4"),
            ]
        )
        let ep3Payload = AnimePlaybackLaunchPayload(
            bgmId: 1001,
            animeTitle: "Test Anime",
            episodeId: "r0_e3",
            episodeIndex: 3,
            episodeTitle: "第 3 话",
            ruleName: "Rule2",
            detailUrl: "https://r2.example/d/1",
            roadIndex: 0,
            directStreamUrl: "http://127.0.0.1:\(server.port)/ep3_road1.mp4",
            roads: [road1, road2]
        )
        container.presentAnimePlayer(ep3Payload)
        let ready = await waitUntil(timeout: 5.0) {
            container.animePlayerController.player.currentItem?.status == .readyToPlay &&
                container.animePlayerController.phase == .playing
        }
        XCTAssertTrue(ready, "Expected AVPlayerItem to reach .readyToPlay and playing")
        XCTAssertTrue(container.facade.isExclusiveForegroundActiveNow())

        // 4. Pause & cycle all 5 speeds: MUST stay paused (never auto-resume!), then play() applies 2.0x!
        container.animePlayerController.pause()
        XCTAssertFalse(container.animePlayerController.isPlaying)
        for speed in AnimePlaybackPolicy.supportedSpeeds {
            container.animePlayerController.setPlaybackSpeed(speed)
            XCTAssertFalse(container.animePlayerController.isPlaying, "Speed change while paused must NOT auto-resume")
            XCTAssertEqual(container.animePlayerController.player.rate, 0.0, accuracy: 0.001)
            XCTAssertEqual(container.animePlayerController.player.defaultRate, speed, accuracy: 0.001)
        }
        container.animePlayerController.play()
        XCTAssertTrue(container.animePlayerController.isPlaying)
        XCTAssertEqual(container.animePlayerController.player.defaultRate, 2.0, accuracy: 0.001)

        // 4b. Seek Ep 3 to 3_500ms, dismiss -> persists 3_500ms; re-enter Ep 3 -> resumes cleanly!
        container.animePlayerController.seek(toMs: 3_500)
        try await Task.sleep(for: .milliseconds(150))
        container.animePlayerController.dismissFullScreenView()
        let ep3Saved = container.facade.libraryStore.getRecordForAnime(bgmId: 1001)
        XCTAssertEqual(ep3Saved?.episodeIndex, 3)
        XCTAssertGreaterThanOrEqual(ep3Saved?.positionMs ?? 0, 3_000)

        container.presentAnimePlayer(ep3Payload)
        let ep3Resumed = await waitUntil(timeout: 5.0) {
            container.animePlayerController.player.currentItem?.status == .readyToPlay &&
                container.animePlayerController.phase == .playing &&
                container.animePlayerController.positionMs >= 3_000
        }
        XCTAssertTrue(ep3Resumed, "Re-entering Episode 3 must resume near saved 3_500 ms position")

        // 5. Switch to Episode 4 on Road 2 -> fetches /ep4_road2.mp4 & updates single-anime latest record to Ep 4!
        container.animePlayerController.switchEpisode(road2.episodes[1], roadIndex: 1)
        let ep4Ready = await waitUntil(timeout: 5.0) {
            container.animePlayerController.currentPayload?.episodeIndex == 4 &&
                container.animePlayerController.player.currentItem?.status == .readyToPlay &&
                container.animePlayerController.phase == .playing
        }
        XCTAssertTrue(ep4Ready)
        XCTAssertGreaterThan(server.requestCount(pathPrefix: "/ep4_road2.mp4"), 0)
        container.animePlayerController.seek(toMs: 1_100)
        try await Task.sleep(for: .milliseconds(150))
        container.animePlayerController.dismissFullScreenView()
        let latestRecord = container.facade.libraryStore.getRecordForAnime(bgmId: 1001)
        XCTAssertEqual(latestRecord?.episodeIndex, 4)
        XCTAssertEqual(latestRecord?.roadIndex, 1)
    }

    // MARK: - V-2.a: PiP delegate lifecycle, cross-tab root restore, direct PiP close & cross-anime switch

    func testV2_PiPLifecycle_RootRestore_DirectClose_AndCrossAnimeFocusSafety() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { _ in
            .init(status: 200, headers: ["Content-Type": "video/mp4", "Accept-Ranges": "bytes"], body: mp4Bytes)
        }
        defer { server.stop() }

        let payloadA = AnimePlaybackLaunchPayload(
            bgmId: 2001,
            animeTitle: "Anime A",
            episodeId: "ep1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            directStreamUrl: "http://127.0.0.1:\(server.port)/a.mp4"
        )
        container.presentAnimePlayer(payloadA)
        _ = await waitUntil(timeout: 4.0) {
            container.animePlayerController.player.currentItem?.status == .readyToPlay
        }

        // 1. Start PiP -> dismisses full-screen UI, strongly retains AVPlayerLayer & exclusive focus!
        if let pip = container.animePlayerController.pipController {
            container.animePlayerController.pipDelegate.pictureInPictureControllerWillStartPictureInPicture?(pip)
            container.animePlayerController.pipDelegate.pictureInPictureControllerDidStartPictureInPicture?(pip)
            try await Task.sleep(for: .milliseconds(80))
        } else {
            container.animePlayerController.handlePiPWillStart()
            container.animePlayerController.handlePiPDidStart()
        }
        XCTAssertTrue(container.animePlayerController.isPiPActive)
        XCTAssertNil(container.presentedFullScreenMedia)
        XCTAssertTrue(container.animePlayerController.playerLayer.player === container.animePlayerController.player)
        XCTAssertTrue(container.facade.isExclusiveForegroundActiveNow())

        // Switch to Music tab and tap a song -> shows PiP toast & keeps music paused
        container.selectTab(.music)
        let dummyTrack = AudioTrack(
            key: AudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "t1"),
            title: "Song",
            artist: "Artist",
            album: "Album",
            coverUrl: "",
            durationMs: 180_000,
            extra: [:]
        )
        container.requestMusicPlayback(track: dummyTrack, queue: [dummyTrack])
        XCTAssertEqual(container.toastMessage, "画中画播放中，请先关闭画中画")
        XCTAssertFalse(container.playbackState.isPlaying)

        // 2. Restore UI from PiP while on Music tab -> root presentedFullScreenMedia restores .anime(payloadA) & calls completion(true)
        var restoredFlag = false
        container.animePlayerController.handlePiPRestoreUI { ok in
            restoredFlag = ok
        }
        XCTAssertTrue(restoredFlag)
        XCTAssertEqual(container.presentedFullScreenMedia, .anime(payloadA))

        // 3. Re-enter PiP on Music tab and directly stop PiP -> releases currentItem, focus, lock screen, stays on Music tab!
        container.animePlayerController.handlePiPDidStart()
        XCTAssertNil(container.presentedFullScreenMedia)
        container.animePlayerController.handlePiPDidStop()
        XCTAssertFalse(container.animePlayerController.isPiPActive)
        XCTAssertNil(container.animePlayerController.player.currentItem)
        XCTAssertFalse(container.facade.isExclusiveForegroundActiveNow())
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo)
        XCTAssertEqual(container.activeTab, .music)

        // 4. Non-PiP direct exit clears currentItem & releases exclusive focus
        container.presentAnimePlayer(payloadA)
        XCTAssertTrue(container.facade.isExclusiveForegroundActiveNow())
        container.animePlayerController.dismissFullScreenView()
        XCTAssertNil(container.animePlayerController.player.currentItem)
        XCTAssertFalse(container.facade.isExclusiveForegroundActiveNow())

        // 5. PiP Anime A -> directly launch Anime B: stale teardown of A MUST NOT release B's exclusive focus!
        container.presentAnimePlayer(payloadA)
        let ownerA = container.animePlayerController.activeFocusOwnerId
        container.animePlayerController.handlePiPDidStart()
        let payloadB = AnimePlaybackLaunchPayload(
            bgmId: 2002,
            animeTitle: "Anime B",
            episodeId: "ep1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            directStreamUrl: "http://127.0.0.1:\(server.port)/b.mp4"
        )
        container.presentAnimePlayer(payloadB)
        XCTAssertNotEqual(container.animePlayerController.activeFocusOwnerId, ownerA)
        container.animePlayerController.stopAndReleaseSession(expectedSessionId: 1) // Stale session ID!
        XCTAssertTrue(container.facade.isExclusiveForegroundActiveNow(), "Stale session teardown must NEVER release Anime B focus")
        container.animePlayerController.dismissFullScreenView()
    }

    // MARK: - V-3.a: Unsupported container classification (.flv/.mkv/.webm) & switch-source recovery

    func testV3_UnsupportedContainerHint_AndSwitchSourceRecovery() async throws {
        let container = makeContainer()
        for ext in ["flv", "mkv", "webm"] {
            let p = AnimePlaybackLaunchPayload(
                bgmId: 3001,
                animeTitle: "FmtTest",
                episodeId: ext,
                episodeIndex: 1,
                episodeTitle: "EP1",
                directStreamUrl: "https://cdn.example.com/video.\(ext)"
            )
            container.presentAnimePlayer(p)
            let hitUnsupported = await waitUntil(timeout: 2.0) {
                if case .unsupportedFormat(let msg) = container.animePlayerController.phase {
                    return msg.contains("切换")
                }
                return false
            }
            XCTAssertTrue(hitUnsupported, "Expected unsupportedFormat hint for .\(ext)")
        }
        container.animePlayerController.dismissFullScreenView()
    }

    // MARK: - V-5.b & V-5.c: Foreground proxy rebind + Kotlin ClearCacheResult.PartialFailure

    func testV5b_ForegroundProxyRebind_And_V5c_KotlinPartialFailure() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { _ in
            .init(status: 200, headers: ["Content-Type": "video/mp4", "Accept-Ranges": "bytes"], body: mp4Bytes)
        }
        defer { server.stop() }

        // V-5.b: Launch video, simulate OS reclaiming listening socket, call handleAppDidBecomeActive()
        let p = AnimePlaybackLaunchPayload(
            bgmId: 5001,
            animeTitle: "RebindAnime",
            episodeId: "ep1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            directStreamUrl: "http://127.0.0.1:\(server.port)/rebind.mp4"
        )
        container.presentAnimePlayer(p)
        _ = await waitUntil(timeout: 4.0) { container.animePlayerController.currentProxyMediaId != nil }

        let oldPort = container.proxyServer.port
        let tokenBefore = container.proxyServer.sessionToken
        container.proxyServer.simulateInvalidateListeningSocketForTesting()
        container.handleAppDidBecomeActive()
        let reboundReceived = await waitUntil(timeout: 2.0) {
            container.animePlayerController.lastRebuiltProxyURL != nil
        }
        XCTAssertTrue(reboundReceived)
        XCTAssertEqual(container.proxyServer.sessionToken, tokenBefore)
        XCTAssertEqual(container.animePlayerController.lastRebuiltProxyURL?.port, Int(container.proxyServer.port))
        XCTAssertNotEqual(container.proxyServer.port, 0)
        _ = oldPort
        container.animePlayerController.dismissFullScreenView()

        // V-5.c: StreamingStreamCache pinned file A + unpinned file B -> Kotlin ClearCacheResultPartialFailure!
        let cache = container.storageLayout.streamingStreamCache(domainId: "anime")
        let writerA = try XCTUnwrap(cache.beginWrite(key: "pinned_a", contentType: "video/mp4"))
        XCTAssertTrue(writerA.append(Data(repeating: 0x11, count: 65_536)))
        XCTAssertTrue(writerA.commit())

        let writerB = try XCTUnwrap(cache.beginWrite(key: "unpinned_b", contentType: "video/mp4"))
        XCTAssertTrue(writerB.append(Data(repeating: 0x22, count: 32_768)))
        XCTAssertTrue(writerB.commit())

        let readerA = try XCTUnwrap(cache.openReader(key: "pinned_a"))
        let firstClear = try await container.facade.clearDomainTemporaryCache(domainId: "anime", tier: .streamCache)
        let partial = try XCTUnwrap(firstClear as? ClearCacheResultPartialFailure, "Expected ClearCacheResult.PartialFailure when file A is pinned")
        XCTAssertGreaterThan(partial.freedBytes, 0)
        XCTAssertGreaterThan(partial.remainingBytes, 0)
        XCTAssertFalse(partial.reason.isEmpty)
        XCTAssertNil(cache.openReader(key: "unpinned_b"))
        XCTAssertEqual(try readerA.readRange(offset: 0, length: 64).first?.count, 64)

        // Release pin -> second clear succeeds completely
        readerA.close()
        let secondClear = try await container.facade.clearDomainTemporaryCache(domainId: "anime", tier: .streamCache)
        let cleared = try XCTUnwrap(secondClear as? ClearCacheResultCleared)
        XCTAssertGreaterThan(cleared.freedBytes, 0)
        XCTAssertNil(cache.openReader(key: "pinned_a"))
    }

    // MARK: - V-7.a, V-8.a, V-8.b, V-9.a: WKWebView Sniffer, CookieMirror, VerificationSheet & Dealloc

    func testV7_V8_V9_WKWebViewSniffer_CookieMirror_VerificationSheet_AndTeardown() async throws {
        let container = makeContainer()

        // 1. V-8.b: WebKitCookieMirror hostOnly / Secure / HttpOnly round-trip + 16 concurrent background reads!
        await container.cookieMirror.clearWebKitCookies()
        container.cookieJar.clearAll()
        container.cookieJar.saveSetCookies(
            [
                "cf_host=H99; Path=/; Secure; HttpOnly",
                "shared_dom=D77; Domain=example.com; Path=/",
            ],
            for: "https://a.example.com/search"
        )
        await container.cookieMirror.syncToWebKit()
        container.cookieJar.clearAll()
        await container.cookieMirror.syncFromWebKit()

        XCTAssertTrue(container.cookieJar.loadCookieHeader(for: "https://a.example.com/q").contains("cf_host=H99"))
        XCTAssertFalse(container.cookieJar.loadCookieHeader(for: "https://sub.a.example.com/q").contains("cf_host=H99"))
        XCTAssertFalse(container.cookieJar.loadCookieHeader(for: "http://a.example.com/q").contains("cf_host=H99"))
        XCTAssertTrue(container.cookieJar.loadCookieHeader(for: "https://sub.a.example.com/q").contains("shared_dom=D77"))
        let restoredHost = try XCTUnwrap(container.cookieJar.allStructuredCookies().first { $0.name == "cf_host" })
        XCTAssertTrue(restoredHost.hostOnly && restoredHost.secure && restoredHost.httpOnly)

        // 16 concurrent background threads reading cookieStore MUST NOT deadlock main thread!
        let cookieStore = container.facade.cookieStore
        await withTaskGroup(of: Bool.self) { group in
            for _ in 0..<16 {
                group.addTask {
                    for _ in 0..<25 {
                        let hdr = cookieStore.loadCookieHeader(url: "https://a.example.com/q") ?? ""
                        if !hdr.contains("cf_host=H99") { return false }
                    }
                    return true
                }
            }
            for await ok in group {
                XCTAssertTrue(ok)
            }
        }

        // 2. V-7.a & V-8.a & V-9.a: Hidden WKWebViewStreamSniffer config, mounting, iframe/video/POST-m3u8 & nonce isolation
        let mockServer = try SimMockHttpServer { req in
            switch req.path {
            case "/watch_iframe":
                let html = """
                <html><body>
                <iframe src="https://embed.example.com/p?url=https%3A%2F%2Fcdn.example.com%2Fep1%2Findex.m3u8"></iframe>
                </body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/watch_video":
                let html = """
                <html><body><video src="https://cdn.example.com/direct_ep2.mp4"></video></body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/watch_post_m3u8":
                let html = """
                <html><body><script>
                fetch('/api/playlist', { method: 'POST' });
                </script></body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/api/playlist":
                let m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:2.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
                return .init(status: 200, headers: ["Content-Type": "application/vnd.apple.mpegurl"], body: Data(m3u8.utf8))
            case "/challenge?wd=Frieren":
                let html = "<html><head><title>Just a moment...</title></head><body><button id=\"captcha\">Verify you are human</button></body></html>"
                return .init(status: 403, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            case "/search?wd=Frieren":
                let html = """
                <html><body>
                <div class="card"><a class="title" href="/detail/frieren">葬送的芙莉莲</a></div>
                </body></html>
                """
                return .init(status: 200, headers: ["Content-Type": "text/html; charset=utf-8"], body: Data(html.utf8))
            default:
                return .init(status: 200, headers: ["Content-Type": "text/html"], body: Data("<html><body>blank</body></html>".utf8))
            }
        }
        defer { mockServer.stop() }

        // Mount hostView into active UIWindow so WebKit executes JS without detached-view throttling!
        let activeWindow = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first
        let hostView = UIView(frame: CGRect(x: 0, y: 0, width: 320, height: 480))
        activeWindow?.addSubview(hostView)
        defer { hostView.removeFromSuperview() }
        container.streamSniffer.setHostContainerView(hostView)

        let iframeStream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_iframe",
            timeoutSeconds: 15.0
        )
        XCTAssertEqual(iframeStream.streamUrl, "https://cdn.example.com/ep1/index.m3u8")
        XCTAssertTrue(iframeStream.isHls)
        let cfg = try XCTUnwrap(container.streamSniffer.lastConfigSnapshot)
        XCTAssertEqual(cfg.mediaTypesRequiringUserActionForPlayback, .all)
        XCTAssertFalse(cfg.allowsInlineMediaPlayback)
        XCTAssertTrue(cfg.hadSuperviewDuringSniff)
        XCTAssertEqual(cfg.frameDuringSniff, CGRect(x: 0, y: 0, width: 1, height: 1))
        XCTAssertFalse(cfg.userInteractionEnabledDuringSniff)
        XCTAssertTrue(hostView.subviews.isEmpty, "Sniffer WebView must be removed from superview after hit")

        let videoStream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_video",
            timeoutSeconds: 10.0
        )
        XCTAssertEqual(videoStream.streamUrl, "https://cdn.example.com/direct_ep2.mp4")

        let postM3u8Stream = try await container.streamSniffer.sniff(
            episodePageUrl: "http://127.0.0.1:\(mockServer.port)/watch_post_m3u8",
            timeoutSeconds: 10.0
        )
        XCTAssertTrue(postM3u8Stream.isHls)
        XCTAssertTrue(postM3u8Stream.isLocalManifestFile)

        // Stale-nonce callback dropped cleanly (`V-8.a`)
        container.streamSniffer.handleScriptMessageBody([
            "nonce": "stale_old_session_nonce",
            "kind": "url",
            "url": "https://stale.example.com/old.m3u8",
        ])

        // Hidden sniffer short timeout -> StreamSniffError.timeout + zero WebView leak (`V-9.a`)
        do {
            _ = try await container.streamSniffer.sniff(
                episodePageUrl: "http://127.0.0.1:\(mockServer.port)/blank_no_video",
                timeoutSeconds: 0.4
            )
            XCTFail("Expected StreamSniffError.timeout on blank page")
        } catch let err as StreamSniffError {
            XCTAssertEqual(err, .timeout)
        }

        // Verify strict OS TLS validation: sniffer navigationDelegate MUST return .performDefaultHandling, NEVER .useCredential (`V-9.a`)
        let fakeChallenge = URLAuthenticationChallenge()
        var snifferDisposition: URLSession.AuthChallengeDisposition?
        var snifferCred: URLCredential?
        let dummyWV = WKWebView(frame: .zero)
        container.streamSniffer.webView(dummyWV, didReceive: fakeChallenge) { disp, cred in
            snifferDisposition = disp
            snifferCred = cred
        }
        XCTAssertEqual(snifferDisposition, .performDefaultHandling)
        XCTAssertNil(snifferCred)

        // Drain RunLoop & verify hidden sniffer WKWebView deallocated (`V-9.a`)
        for _ in 0..<5 {
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        }
        XCTAssertNil(container.streamSniffer.lastCreatedWebView, "Hidden sniffer WKWebView must deallocate cleanly")

        // 3. V-7.a: Typed VerificationRequired detection via IosAppFacade.searchRuleCandidatesResult
        let challengeRuleJson = """
        {
          "name": "ChallengeSite",
          "version": "1.0",
          "useWebview": true,
          "usePost": false,
          "userAgent": "KiraTestUA/1.0",
          "baseURL": "http://127.0.0.1:\(mockServer.port)",
          "searchURL": "http://127.0.0.1:\(mockServer.port)/challenge?wd=@keyword",
          "searchList": "//div[@class='card']",
          "searchName": ".//a[@class='title']",
          "searchResult": ".//a[@class='title']/@href",
          "chapterResult": "//a",
          "antiCrawlerConfig": {
            "enabled": true,
            "captchaDetectType": "2",
            "captchaDetectValue": "Verify you are human"
          }
        }
        """
        let challengeRule = try XCTUnwrap(KazumiRuleParser.shared.parseMany(rawInput: challengeRuleJson).first)
        let challengeOutcome = try await container.facade.searchRuleCandidatesResult(rule: challengeRule, keyword: "Frieren")
        XCTAssertEqual(challengeOutcome.status, .verificationRequired)

        // 3b. Challenge page MUST produce 0 auto-harvest commits (`V-7.a`)
        var challengeOutcomeCount = 0
        let challengeSession = SiteVerificationSessionController(
            facade: container.facade,
            cookieMirror: container.cookieMirror,
            rule: challengeRule,
            keyword: "Frieren",
            loadTimeoutSeconds: 3.0
        ) { _ in challengeOutcomeCount += 1 }
        challengeSession.start()
        try await Task.sleep(for: .milliseconds(350))
        await challengeSession.attemptHarvestOnce()
        XCTAssertEqual(challengeSession.harvestCommitCount, 0, "Challenge page must produce 0 auto-harvest commits")
        XCTAssertEqual(challengeOutcomeCount, 0)
        // Strict OS TLS validation on SiteVerificationSheet navigationDelegate (`V-9.a`)
        var verifyDisposition: URLSession.AuthChallengeDisposition?
        var verifyCred: URLCredential?
        if let navDel = challengeSession.webView?.navigationDelegate, let wv = challengeSession.webView {
            navDel.webView?(wv, didReceive: fakeChallenge) { disp, cred in
                verifyDisposition = disp
                verifyCred = cred
            }
        }
        XCTAssertEqual(verifyDisposition, .performDefaultHandling)
        XCTAssertNil(verifyCred)
        challengeSession.cancelAndTeardown()

        // 4. V-7.a & V-9.a: SiteVerificationSessionController ZERO injected scripts, single-commit GET harvest, dual UA write & teardown!
        let verifyRule = KazumiRule(
            api: "1",
            type: "anime",
            name: "VerifySite",
            version: "1.0",
            useWebview: true,
            usePost: false,
            useLegacyParser: false,
            userAgent: "KiraVerifyUA/2.0",
            referer: "",
            baseURL: "http://127.0.0.1:\(mockServer.port)",
            searchURL: "http://127.0.0.1:\(mockServer.port)/search?wd=@keyword",
            searchList: "//div[@class='card']",
            searchName: ".//a[@class='title']",
            searchResult: ".//a[@class='title']/@href",
            chapterRoads: "",
            chapterResult: "//a",
            searchMode: "xpath",
            chapterMode: "xpath",
            searchApiConfig: nil,
            chapterApiConfig: nil,
            antiCrawlerConfig: nil
        )
        var harvestedHits: [RuleSearchHit] = []
        var outcomeCallbacks = 0
        var sessionController: SiteVerificationSessionController? = SiteVerificationSessionController(
            facade: container.facade,
            cookieMirror: container.cookieMirror,
            rule: verifyRule,
            keyword: "Frieren",
            loadTimeoutSeconds: 5.0
        ) { outcome in
            outcomeCallbacks += 1
            if case .harvested(let hits) = outcome {
                harvestedHits = hits
            }
        }
        sessionController?.start()
        if let wv = sessionController?.webView {
            wv.frame = hostView.bounds
            hostView.addSubview(wv)
        }
        XCTAssertEqual(
            sessionController?.webView?.configuration.userContentController.userScripts.count,
            0,
            "Visible SiteVerificationSheet MUST inject ZERO WKUserScripts"
        )
        let gotHarvest = await waitUntil(timeout: 6.0) { outcomeCallbacks > 0 }
        XCTAssertTrue(gotHarvest)
        XCTAssertEqual(outcomeCallbacks, 1, "Auto-harvest must commit strictly ONCE")
        XCTAssertEqual(sessionController?.harvestCommitCount, 1)
        XCTAssertEqual(harvestedHits.count, 1)
        XCTAssertEqual(harvestedHits.first?.title, "葬送的芙莉莲")
        // Verify dual recordVerifiedUserAgent on BOTH targetUrl and rule.baseURL
        let targetUrl = container.facade.buildVerificationTargetUrl(rule: verifyRule, keyword: "Frieren")
        XCTAssertNotNil(container.cookieJar.getVerifiedUserAgent(for: targetUrl))
        XCTAssertNotNil(container.cookieJar.getVerifiedUserAgent(for: verifyRule.baseURL))

        // 4b. POST rule manual completion triggers strict Cookie + dual UA barrier (`V-7.a`)
        let postRule = KazumiRule(
            api: "1",
            type: "anime",
            name: "PostVerifySite",
            version: "1.0",
            useWebview: true,
            usePost: true,
            useLegacyParser: false,
            userAgent: "KiraPostUA/3.0",
            referer: "",
            baseURL: "http://127.0.0.1:\(mockServer.port)",
            searchURL: "http://127.0.0.1:\(mockServer.port)/search?wd=@keyword",
            searchList: "//div[@class='card']",
            searchName: ".//a[@class='title']",
            searchResult: ".//a[@class='title']/@href",
            chapterRoads: "",
            chapterResult: "//a",
            searchMode: "xpath",
            chapterMode: "xpath",
            searchApiConfig: nil,
            chapterApiConfig: nil,
            antiCrawlerConfig: nil
        )
        var manualCompleted = false
        let postSession = SiteVerificationSessionController(
            facade: container.facade,
            cookieMirror: container.cookieMirror,
            rule: postRule,
            keyword: "Frieren",
            loadTimeoutSeconds: 3.0
        ) { outcome in
            if case .manualReSearch = outcome { manualCompleted = true }
        }
        XCTAssertFalse(postSession.canAutoHarvest, "POST rule must disable GET auto-harvest")
        postSession.start()
        postSession.submitManualCompletion()
        let manualDone = await waitUntil(timeout: 3.0) { manualCompleted }
        XCTAssertTrue(manualDone)
        XCTAssertNotNil(container.cookieJar.getVerifiedUserAgent(for: postRule.baseURL))

        weak var weakVerifyWV = sessionController?.lastCreatedWebView
        sessionController?.cancelAndTeardown()
        sessionController = nil
        for _ in 0..<5 {
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        }
        XCTAssertNil(weakVerifyWV, "SiteVerificationSheet WKWebView must deallocate after teardown")
    }

    // MARK: - V-10.a & V-12.a: watchAnimeOfflineDownloads isolation, rules=[] merge, pure offline play & corruption dialog

    func testV10_V12_AnimeOfflineFlow_ZeroRuleMerge_PureOfflinePlay_AndCorruption() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { _ in
            .init(status: 200, headers: ["Content-Type": "video/mp4", "Accept-Ranges": "bytes"], body: mp4Bytes)
        }
        defer { server.stop() }

        var animeStates: [String] = []
        var musicEmissionCount = 0
        var allOnMain = true
        let animeHandle = container.facade.watchAnimeOfflineDownloads { items in
            if !Thread.isMainThread { allOnMain = false }
            if let s = items.first?.state.name { animeStates.append(s) }
        }
        let musicHandle = container.facade.watchMusicOfflineDownloads { items in
            if !items.isEmpty { musicEmissionCount += 1 }
        }
        defer {
            animeHandle.cancel()
            musicHandle.cancel()
        }

        // Enqueue an episode whose episodePageUrl is direct MP4 (zero WebView needed, downloads cleanly!)
        let req = AnimeOfflineEnqueueRequest(
            bgmId: 10010,
            animeTitle: "OfflineAnime",
            coverUrl: "",
            episodeId: "ep_1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            ruleName: "",
            detailUrl: "",
            episodePageUrl: "http://127.0.0.1:\(server.port)/off_ep1.mp4"
        )
        XCTAssertTrue(container.animeOfflineManager.enqueue(req))
        await container.animeOfflineManager.waitUntilIdle()

        let completedVisible = await waitUntil(timeout: 4.0) {
            container.animeOfflineDownloads.first?.state == .completed
        }
        XCTAssertTrue(completedVisible)
        XCTAssertTrue(allOnMain)
        XCTAssertTrue(animeStates.contains("COMPLETED"))
        XCTAssertEqual(musicEmissionCount, 0, "Anime offline mutations MUST NOT leak into watchMusicOfflineDownloads")

        // Even with rules = [], MergedOfflineAnimeEpisode merges completed offline episode!
        XCTAssertTrue(container.rules.isEmpty)
        let merged = MergedOfflineAnimeEpisode.mergeCompleted(bgmId: 10010, downloads: container.animeOfflineDownloads)
        XCTAssertEqual(merged.count, 1)
        XCTAssertEqual(merged.first?.episodeIndex, 1)

        // Stop mock server to prove hard offline playback with ZERO internet!
        server.stop()
        let item = try XCTUnwrap(container.animeOfflineDownloads.first)
        let sniffBefore = container.animePlayerController.sniffCallCount
        let onlineBefore = container.animePlayerController.onlineStreamRequestCount

        container.presentAnimePlayer(AnimePlaybackLaunchPayload(
            bgmId: 10010,
            animeTitle: "OfflineAnime",
            episodeId: "ep_1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            offlineItemId: item.id
        ))
        let offlineReady = await waitUntil(timeout: 4.0) {
            container.animePlayerController.player.currentItem?.status == .readyToPlay &&
                container.animePlayerController.isPlayingOffline
        }
        XCTAssertTrue(offlineReady)
        XCTAssertEqual(container.animePlayerController.sniffCallCount, sniffBefore)
        XCTAssertEqual(container.animePlayerController.onlineStreamRequestCount, onlineBefore)
        XCTAssertEqual(container.storageLayout.streamingStreamCache(domainId: "anime").totalSizeBytes(), 0)
        container.animePlayerController.dismissFullScreenView()

        // Corrupt offline file -> triggers .offlineCorrupted with ZERO sniffing / ZERO online fallback!
        let payload = try XCTUnwrap(AnimeOfflinePayloadModel.fromJsonString(item.localRef))
        let fileURL = container.storageLayout.offlineDir(domainId: "anime").appendingPathComponent(payload.manifestPath)
        try FileManager.default.removeItem(at: fileURL)

        container.presentAnimePlayer(AnimePlaybackLaunchPayload(
            bgmId: 10010,
            animeTitle: "OfflineAnime",
            episodeId: "ep_1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            offlineItemId: item.id
        ))
        let corruptedReached = await waitUntil(timeout: 3.0) {
            if case .offlineCorrupted = container.animePlayerController.phase { return true }
            return false
        }
        XCTAssertTrue(corruptedReached)
        XCTAssertEqual(container.animePlayerController.sniffCallCount, sniffBefore)
        XCTAssertEqual(container.animePlayerController.onlineStreamRequestCount, onlineBefore)
        container.animePlayerController.dismissFullScreenView()
    }

    // MARK: - V-13.a, V-14.a, V-15.a: Music Remote Command Router, Async Artwork Guard, Interruption Matrix & Loader 403/Cancel

    func testV13_V14_V15_RemoteRouter_NowPlayingGuards_InterruptionMatrix_AndResourceLoader() async throws {
        let container = makeContainer()

        // 1. V-14.a: Exclusive foreground active -> all 6 remote commands + async artwork + delayed pause MUST NOT touch music or anime lock screen!
        container.facade.requestExclusiveForeground(ownerId: "video_lock_test")
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [MPMediaItemPropertyTitle: "Anime Episode 1"]

        let countBefore = container.audioBackend.remoteCommandInvocationCount
        _ = container.remoteCommandRouter.dispatchPlay()
        _ = container.remoteCommandRouter.dispatchPause()
        _ = container.remoteCommandRouter.dispatchTogglePlayPause()
        _ = container.remoteCommandRouter.dispatchNextTrack()
        _ = container.remoteCommandRouter.dispatchPreviousTrack()
        _ = container.remoteCommandRouter.dispatchChangePlaybackPosition(positionSeconds: 30.0)
        XCTAssertEqual(container.audioBackend.remoteCommandInvocationCount, countBefore, "All 6 remote commands must NOT invoke music during exclusive focus")

        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 8))
        let dummyImg = renderer.image { ctx in
            UIColor.red.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 8, height: 8))
        }
        container.audioBackend.applyFetchedArtworkToNowPlaying(dummyImg, expectedCoverUrl: "https://music.example/c.png")
        container.audioBackend.setPlayWhenReady(play: false)
        try await Task.sleep(for: .milliseconds(80))
        XCTAssertEqual(
            MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyTitle] as? String,
            "Anime Episode 1",
            "Music artworkTask / delayed pause must NEVER overwrite anime NowPlayingInfo"
        )
        _ = container.facade.releaseExclusiveForeground(ownerId: "video_lock_test")

        // 2. V-14.a: Non-exclusive 3-state interruption matrix + headphone disconnect
        container.audioBackend.setPlayWhenReady(play: true)
        try await Task.sleep(for: .milliseconds(80))
        XCTAssertTrue(container.audioBackend.isBackendPlaying)
        // State 1: Playing + .shouldResume -> resumes
        container.audioBackend.handleAudioInterruption(type: .began, options: [])
        XCTAssertFalse(container.audioBackend.isBackendPlaying)
        container.audioBackend.handleAudioInterruption(type: .ended, options: [.shouldResume])
        XCTAssertTrue(container.audioBackend.isBackendPlaying)
        // State 2: Playing + !shouldResume -> stays paused
        container.audioBackend.handleAudioInterruption(type: .began, options: [])
        container.audioBackend.handleAudioInterruption(type: .ended, options: [])
        XCTAssertFalse(container.audioBackend.isBackendPlaying)
        // State 3: Paused before interruption + .shouldResume -> stays paused
        container.audioBackend.handleAudioInterruption(type: .began, options: [])
        container.audioBackend.handleAudioInterruption(type: .ended, options: [.shouldResume])
        XCTAssertFalse(container.audioBackend.isBackendPlaying)
        // Headphone unplugged pauses cleanly
        container.audioBackend.setPlayWhenReady(play: true)
        try await Task.sleep(for: .milliseconds(60))
        container.audioBackend.handleRouteChange(reason: .oldDeviceUnavailable)
        XCTAssertFalse(container.audioBackend.isBackendPlaying)

        // 3. V-13.a / V-14.a / V-15.a: ProgressiveAssetResourceLoader custom header, cache write, 403 sanitized error & <=500ms cancel
        let audioFixture = try await makeDecodableMp4Fixture(in: tempRoot, filename: "audio_5s.m4a")
        let mp3Fixture = makeSilentMp3Fixture()
        let slowMp3Head = makeSilentMp3Fixture(frames: 200)
        let slowMp3TotalSize = 10_000_000
        let audioServer = try SimMockHttpServer { req in
            switch req.path {
            case "/track_ok.m4a":
                if let rng = req.headers["range"],
                   let parsed = LocalMediaProxyServer.parseByteRange(rng, totalLength: Int64(audioFixture.count)) {
                    let slice = audioFixture.subdata(in: Int(parsed.start)..<Int(parsed.end + 1))
                    return .init(
                        status: 206,
                        reason: "Partial Content",
                        headers: [
                            "Content-Type": "audio/mp4",
                            "Accept-Ranges": "bytes",
                            "Content-Range": "bytes \(parsed.start)-\(parsed.end)/\(audioFixture.count)",
                        ],
                        body: slice
                    )
                }
                return .init(status: 200, headers: ["Content-Type": "audio/mp4", "Accept-Ranges": "bytes"], body: audioFixture)
            case "/track_200.mp3":
                return .init(status: 200, headers: ["Content-Type": "audio/mpeg"], body: mp3Fixture)
            case "/track_403.m4a":
                return .init(status: 403, reason: "Forbidden")
            case "/track_slow.mp3":
                let range = req.headers["range"]?.lowercased() ?? ""
                if range == "bytes=0-1" {
                    return .init(
                        status: 206,
                        reason: "Partial Content",
                        headers: [
                            "Content-Type": "audio/mpeg",
                            "Accept-Ranges": "bytes",
                            "Content-Range": "bytes 0-1/\(slowMp3TotalSize)",
                            "Content-Length": "2",
                        ],
                        body: slowMp3Head.prefix(2)
                    )
                }
                if range.isEmpty || range == "bytes=0-" || range.hasPrefix("bytes=0-") {
                    return .init(
                        status: 206,
                        reason: "Partial Content",
                        headers: [
                            "Content-Type": "audio/mpeg",
                            "Accept-Ranges": "bytes",
                            "Content-Range": "bytes 0-\(slowMp3TotalSize - 1)/\(slowMp3TotalSize)",
                            "Content-Length": "\(slowMp3TotalSize)",
                        ],
                        body: slowMp3Head,
                        slowStream: true
                    )
                }
                return .init(
                    status: 206,
                    reason: "Partial Content",
                    headers: [
                        "Content-Type": "audio/mpeg",
                        "Accept-Ranges": "bytes",
                        "Content-Range": "bytes 0-\(slowMp3Head.count - 1)/\(slowMp3TotalSize)",
                        "Content-Length": "\(slowMp3Head.count)",
                    ],
                    body: slowMp3Head
                )
            default:
                return .init(status: 404)
            }
        }
        defer { audioServer.stop() }

        // Custom header passthrough + cache write-through
        let musicCache = container.storageLayout.streamCache(domainId: "music")
        let okUrl = try XCTUnwrap(ProgressiveAudioPolicy.rewriteToCustomScheme("http://127.0.0.1:\(audioServer.port)/track_ok.m4a"))
        let okLoader = ProgressiveAssetResourceLoader(
            headers: ["Referer": "https://music.origin.example/"],
            cacheKey: "music_test_key_1",
            streamCache: musicCache,
            uti: "public.mpeg-4-audio"
        )
        let okAsset = AVURLAsset(url: okUrl)
        okAsset.resourceLoader.setDelegate(okLoader, queue: okLoader.loaderQueue)
        let playable = try await okAsset.load(.isPlayable)
        XCTAssertTrue(playable)
        XCTAssertEqual(
            audioServer.requests.first { $0.path == "/track_ok.m4a" }?.headers["referer"],
            "https://music.origin.example/"
        )
        okLoader.invalidateAndCancelAll()

        // 200 OK sequential fallback (streamable MP3 without Accept-Ranges)
        let seqUrl = try XCTUnwrap(ProgressiveAudioPolicy.rewriteToCustomScheme("http://127.0.0.1:\(audioServer.port)/track_200.mp3"))
        let seqLoader = ProgressiveAssetResourceLoader(headers: [:], cacheKey: nil, streamCache: nil, uti: "public.mp3")
        let seqAsset = AVURLAsset(url: seqUrl)
        seqAsset.resourceLoader.setDelegate(seqLoader, queue: seqLoader.loaderQueue)
        let seqPlayable = try await seqAsset.load(.isPlayable)
        XCTAssertTrue(seqPlayable)
        seqLoader.invalidateAndCancelAll()

        // HTTP 403 sanitized error (`V-15.a`)
        let errUrl = try XCTUnwrap(ProgressiveAudioPolicy.rewriteToCustomScheme("http://127.0.0.1:\(audioServer.port)/track_403.m4a"))
        let errLoader = ProgressiveAssetResourceLoader(headers: [:], cacheKey: nil, streamCache: nil, uti: "public.mpeg-4-audio")
        let errAsset = AVURLAsset(url: errUrl)
        errAsset.resourceLoader.setDelegate(errLoader, queue: errLoader.loaderQueue)
        do {
            _ = try await errAsset.load(.isPlayable)
            XCTFail("Expected HTTP 403 error from ProgressiveAssetResourceLoader")
        } catch {
            let desc = "\(error) \(error.localizedDescription)"
            XCTAssertTrue(desc.contains("403"), "Expected sanitized HTTP 403 error detail, got: \(desc)")
        }
        errLoader.invalidateAndCancelAll()

        // Slow stream cancel -> seeking away on an active progressive MP3 triggers real AVAssetResourceLoader didCancel <= 500ms (`V-14.a`)
        let slowUrl = try XCTUnwrap(ProgressiveAudioPolicy.rewriteToCustomScheme("http://127.0.0.1:\(audioServer.port)/track_slow.mp3"))
        let slowLoader = ProgressiveAssetResourceLoader(headers: [:], cacheKey: nil, streamCache: nil, uti: "public.mp3")
        let cancelExp = expectation(description: "didCancel triggers onUpstreamTaskCancelled <= 500ms")
        var fulfilledCancel = false
        slowLoader.onUpstreamTaskCancelled = {
            if !fulfilledCancel {
                fulfilledCancel = true
                cancelExp.fulfill()
            }
        }
        let slowAsset = AVURLAsset(url: slowUrl)
        slowAsset.resourceLoader.setDelegate(slowLoader, queue: slowLoader.loaderQueue)
        let slowItem = AVPlayerItem(asset: slowAsset)
        let slowPlayer = AVPlayer(playerItem: slowItem)
        slowPlayer.play()
        let itemReady = await waitUntil(timeout: 3.0) {
            slowItem.status == .readyToPlay
        }
        XCTAssertTrue(itemReady, "Expected slow progressive MP3 item to reach .readyToPlay before seek cancel")
        slowPlayer.seek(to: CMTime(seconds: 300, preferredTimescale: 1000)) { _ in }
        await fulfillment(of: [cancelExp], timeout: 0.5)
        slowPlayer.replaceCurrentItem(with: nil)
        slowLoader.invalidateAndCancelAll()
    }

    // MARK: - V-16.a, V-17.a, V-18.a: 3-Tier Playlists, Dual-Domain Storage Jump, Empty Favorites + Offline, Zero Auto-Network

    func testV16_V17_V18_Playlists_StorageOfflineJump_AndZeroAutoNetworkSources() async throws {
        let container = makeContainer()

        // 1. V-16.a: 3-tier playlists idempotent import, refresh, fork as custom, unauthorized mutations blocked
        let track1 = AudioTrack(
            key: AudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "p1"),
            title: "Track 1",
            artist: "A",
            album: "B",
            coverUrl: "",
            durationMs: 120_000,
            extra: [:]
        )
        let imported1 = try await container.facade.musicPlaylistStore.importOrRefreshReadOnly(
            sourceCode: "wy",
            externalPlaylistId: "ext_100",
            externalUrl: "https://music.163.com/playlist?id=ext_100",
            name: "OST List",
            coverUrl: "",
            tracks: [track1],
            syncedAtEpochMs: 1_000
        )
        let imported2 = try await container.facade.musicPlaylistStore.importOrRefreshReadOnly(
            sourceCode: "wy",
            externalPlaylistId: "ext_100",
            externalUrl: "https://music.163.com/playlist?id=ext_100",
            name: "OST List v2",
            coverUrl: "",
            tracks: [track1],
            syncedAtEpochMs: 2_000
        )
        XCTAssertEqual(imported1.id, imported2.id, "Re-importing same external playlist must be idempotent")

        // Read-only imported playlist rejects direct addTrack (`V-17.a`, verified via PlaylistPolicy & SQLiteLocalStore without non-@Throws SIGABRT)
        XCTAssertTrue(PlaylistPolicy.shared.canAddTrack(playlist: imported1) is PlaylistMutationResultReadOnlyDenied)
        XCTAssertThrowsError(try container.sqliteStore.addTrack(
            playlistId: imported1.id,
            track: StoredAudioTrack(
                key: StoredAudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "p2"),
                title: "Illegal",
                artist: "A",
                album: "B",
                coverUrl: "",
                durationMs: 1000
            )
        ))

        // System favorites rejects deletion (`V-17.a`)
        XCTAssertThrowsError(try container.sqliteStore.deletePlaylist(id: "system:favorites"))

        // Fork read-only as custom succeeds (`V-16.a`)
        let forked = try await container.facade.musicPlaylistStore.forkImportedAsCustom(playlistId: imported1.id, customName: "My Fork")
        XCTAssertEqual(forked.kind, .custom)
        XCTAssertEqual(forked.tracks.count, 1)

        // 2. V-17.a: Storage settings unified dual-domain openOfflineDownloads(domain:) jump
        container.selectTab(.profile)
        container.openOfflineDownloads(domain: .anime)
        XCTAssertEqual(container.activeTab, .library)
        XCTAssertEqual(container.lastMediaDomain, .anime)
        XCTAssertEqual(container.pendingOfflineScrollDomain, .anime)

        container.openOfflineDownloads(domain: .music)
        XCTAssertEqual(container.activeTab, .library)
        XCTAssertEqual(container.lastMediaDomain, .music)
        XCTAssertEqual(container.pendingOfflineScrollDomain, .music)

        // 3. V-18.a: Source preferences read zero network & defaults populated locally
        let savedUrl = container.facade.musicPreferences.getSourceRepoUrl()
        XCTAssertTrue(savedUrl.isEmpty || savedUrl.hasPrefix("https://"))
        XCTAssertFalse(container.facade.musicPreferences.isSourceRepoMirrorEnabled())
    }
}
