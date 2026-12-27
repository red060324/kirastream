import AVFoundation
import AVKit
import CoreMedia
import Darwin
import Foundation
@testable import KiraIOSCore
import KiraStreamKit
import MediaPlayer
import Network
import SwiftUI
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
final class SimMockHttpServer: @unchecked Sendable {
    struct Request {
        let method: String
        let path: String
        let headers: [String: String]
        let body: Data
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

        static func mp4(_ mp4Bytes: Data, for req: Request) -> Response {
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
        }
    }

    private let handler: @Sendable (Request) -> Response
    private let lock = NSLock()
    private var listenFD: Int32 = -1
    private var stopped = false
    private var _requests: [Request] = []
    private var offline = false

    func setOffline(_ value: Bool) {
        lock.withLock { offline = value }
    }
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
                // A form body can arrive separately from its headers. Read it before
                // replying so closing the fixture socket does not reset a POST.
                guard let length = Int(hdrs["content-length"] ?? "0"), (0...16_384).contains(length) else { return }
                let end = r.upperBound + length
                while acc.count < end {
                    let n = Darwin.recv(cfd, &buf, min(buf.count, end - acc.count), 0)
                    guard n > 0 else { return }
                    acc.append(buf, count: n)
                }
                let req = Request(method: String(parts[0]), path: String(parts[1]), headers: hdrs,
                                  body: acc.subdata(in: r.upperBound..<end))
                lock.withLock { _requests.append(req) }
                let resp = lock.withLock({ offline }) ? Response(status: 503, reason: "Offline") : handler(req)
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

/// Generates a real Apple-decodable fast-start AAC MP4 fixture via `AVAssetWriter` for Simulator `AVPlayer` tests.
private func makeDecodableMp4Fixture(in dir: URL, filename: String = "fixture.mp4", seconds: Int = 5) async throws -> Data {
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

    let totalFrames = Int64(44_100 * seconds)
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
class Stage2TestCase: XCTestCase {
    var tempRoot: URL!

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

    func makeContainer() -> KiraIOSContainer {
        let container = KiraIOSContainer(
            appSupportRoot: tempRoot.appendingPathComponent("Support", isDirectory: true),
            cachesRoot: tempRoot.appendingPathComponent("Caches", isDirectory: true),
            userDefaultsSuiteName: "kira.stage2.test.\(UUID().uuidString)",
            defaultApiBaseUrl: "https://api.example.com/",
            proxyAddressValidator: SimLoopbackValidator()
        )
        let store = container.sqliteStore
        addTeardownBlock { store.close() }
        return container
    }

    func waitUntil(timeout: TimeInterval = 5.0, _ predicate: @escaping @MainActor () -> Bool) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if predicate() { return true }
            try? await Task.sleep(for: .milliseconds(30))
        }
        return predicate()
    }

}

@MainActor
final class Stage2BridgeAndPlayerTests: Stage2TestCase {
    private func coverImageData() -> Data {
        let size = CGSize(width: 16, height: 16)
        return UIGraphicsImageRenderer(size: size).pngData { context in
            UIColor.systemBlue.setFill()
            context.fill(CGRect(origin: .zero, size: size))
        }
    }

    private func startLocalMusic(_ container: KiraIOSContainer, bytes: Data, cover: String = "") async throws {
        let media = tempRoot.appendingPathComponent("background.m4a")
        try bytes.write(to: media)
        let track = AudioTrack(
            key: AudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "background"),
            title: "Background", artist: "Artist", album: "Album", coverUrl: cover, durationMs: 30_000, extra: [:]
        )
        container.audioBackend.playMedia(track: track, uri: media.path, headers: [:], customCacheKey: nil,
                                         isOfflineLocalFile: true, startPositionMs: 0)
        let started = await waitUntil(timeout: 10) {
            container.audioBackend.isBackendPlaying && container.playbackState.isPlaying
        }
        XCTAssertTrue(started, "The focus test requires playing music before the handoff")
    }

    // MARK: - V-1.a: Anime playback, player/ route hidden MiniPlayer, 5 speeds while paused, 420s history guard & switch road/ep

    func testV1_AnimePlayback_MiniPlayerRoute_PausedSpeeds_HistoryGuard_AndRoadSwitch() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot, seconds: 30)
        let server = try SimMockHttpServer { req in
            switch req.path {
            case "/ep3_road1.mp4", "/ep4_road2.mp4":
                return .mp4(mp4Bytes, for: req)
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
        container.animePlayerController.dismissFullScreenView()
        XCTAssertEqual(container.facade.libraryStore.getRecordForAnime(bgmId: 1001)?.positionMs, 420_000)
        container.presentAnimePlayer(failPayload)
        let failedReached = await waitUntil(timeout: 4.0) {
            if case .failed = container.animePlayerController.phase { return true }
            return false
        }
        XCTAssertTrue(failedReached, "Expected HTTP 500 stream to reach .failed")
        let attempts = server.requestCount(pathPrefix: "/broken500.mp4")
        container.animePlayerController.retryCurrent()
        let retried = await waitUntil(timeout: 8) {
            guard case .failed(let message) = container.animePlayerController.phase else { return false }
            return !message.isEmpty && server.requestCount(pathPrefix: "/broken500.mp4") > attempts
        }
        XCTAssertTrue(retried, "Retry must make a fresh request and preserve the error when the origin still fails")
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
        try await startLocalMusic(container, bytes: mp4Bytes)
        container.presentAnimePlayer(ep3Payload)
        let pausedMusic = await waitUntil {
            !container.audioBackend.isBackendPlaying && !container.playbackState.isPlaying
        }
        XCTAssertTrue(pausedMusic)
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

        // A 20s seek in a 30s file is outside the completion tail. Starting from zero
        // cannot reach 20s within the 7s assertion window, even at the maximum 2x rate.
        let controller = container.animePlayerController
        controller.pause()
        controller.seek(toMs: 4_000)
        controller.seek(toMs: 20_000)
        let positioned = await waitUntil { abs(CMTimeGetSeconds(controller.player.currentTime()) - 20) < 0.5 }
        XCTAssertTrue(positioned)
        XCTAssertFalse(controller.isPlaying)
        controller.dismissFullScreenView()
        let ep3Saved = try XCTUnwrap(container.facade.libraryStore.getRecordForAnime(bgmId: 1001))
        XCTAssertEqual(ep3Saved.episodeIndex, 3)
        XCTAssertEqual(ep3Saved.episodeTitle, "第 3 话")
        XCTAssertEqual(Double(ep3Saved.positionMs), 20_000, accuracy: 500)

        container.presentAnimePlayer(ep3Payload)
        let ep3Resumed = await waitUntil(timeout: 7) {
            controller.player.currentItem?.status == .readyToPlay &&
                controller.phase == .playing && CMTimeGetSeconds(controller.player.currentTime()) >= 19.5
        }
        XCTAssertTrue(ep3Resumed, "Re-entering Episode 3 must seek to saved progress before playback")
        XCTAssertFalse(container.audioBackend.isBackendPlaying)

        // 5. Switch to Episode 4 on Road 2 -> fetches /ep4_road2.mp4 & updates single-anime latest record to Ep 4!
        container.animePlayerController.switchEpisode(road2.episodes[1], roadIndex: 1)
        let ep4Ready = await waitUntil(timeout: 5.0) {
            container.animePlayerController.currentPayload?.episodeIndex == 4 &&
                container.animePlayerController.player.currentItem?.status == .readyToPlay &&
                container.animePlayerController.phase == .playing
        }
        XCTAssertTrue(ep4Ready)
        XCTAssertGreaterThan(server.requestCount(pathPrefix: "/ep4_road2.mp4"), 0)
        controller.pause()
        controller.seek(toMs: 1_100)
        let positionedOnRoad2 = await waitUntil { abs(CMTimeGetSeconds(controller.player.currentTime()) - 1.1) < 0.25 }
        XCTAssertTrue(positionedOnRoad2)
        container.animePlayerController.dismissFullScreenView()
        let latestRecord = container.facade.libraryStore.getRecordForAnime(bgmId: 1001)
        XCTAssertEqual(latestRecord?.episodeIndex, 4)
        XCTAssertEqual(latestRecord?.roadIndex, 1)
    }

    // MARK: - V-2.a: PiP delegate lifecycle, cross-tab root restore, direct PiP close & cross-anime switch

    func testV2_PiPLifecycle_RootRestore_DirectClose_AndCrossAnimeFocusSafety() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot, seconds: 30)
        let server = try SimMockHttpServer { request in
            .mp4(mp4Bytes, for: request)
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
        let pipReady = await waitUntil(timeout: 8) {
            container.animePlayerController.player.currentItem?.status == .readyToPlay
        }
        XCTAssertTrue(pipReady)
        let playingItem = try XCTUnwrap(container.animePlayerController.player.currentItem)

        // 1. Start PiP -> dismisses full-screen UI, strongly retains AVPlayerLayer & exclusive focus!
        if let pip = container.animePlayerController.pipController {
            print("V-2.a exercising AVPictureInPictureController delegate callbacks")
            container.animePlayerController.pipDelegate.pictureInPictureControllerWillStartPictureInPicture?(pip)
            container.animePlayerController.pipDelegate.pictureInPictureControllerDidStartPictureInPicture?(pip)
            let dismissed = await waitUntil {
                container.animePlayerController.isPiPActive && container.presentedFullScreenMedia == nil
            }
            XCTAssertTrue(dismissed)
        } else {
            XCTAssertFalse(AVPictureInPictureController.isPictureInPictureSupported())
            print("V-2.a simulator lacks PiP support, exercising lifecycle handlers")
            container.animePlayerController.handlePiPWillStart()
            container.animePlayerController.handlePiPDidStart()
        }
        XCTAssertTrue(container.animePlayerController.isPiPActive)
        XCTAssertNil(container.presentedFullScreenMedia)
        XCTAssertTrue(container.animePlayerController.playerLayer.player === container.animePlayerController.player)
        XCTAssertTrue(container.facade.isExclusiveForegroundActiveNow())

        // Switch to Music tab and tap a song -> shows PiP toast & keeps music paused
        container.selectTab(.music)
        let player = container.animePlayerController.player
        let beforeTabPlayback = CMTimeGetSeconds(player.currentTime())
        let stillPlaying = await waitUntil(timeout: 5) {
            player.currentItem === playingItem && CMTimeGetSeconds(player.currentTime()) > beforeTabPlayback + 0.25
        }
        XCTAssertTrue(stillPlaying, "The same player item must advance after the tab change")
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
        let mp4 = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { .mp4(mp4, for: $0) }
        defer { server.stop() }
        let fallback = AnimeEpisodeOption(id: "playable", episodeIndex: 1, title: "EP1",
                                          pageUrl: "http://127.0.0.1:\(server.port)/fallback.mp4")
        for ext in ["flv", "mkv", "webm"] {
            let unavailable = AnimeEpisodeOption(id: ext, episodeIndex: 1, title: "EP1",
                                                 pageUrl: "https://cdn.example.com/video.\(ext)")
            let p = AnimePlaybackLaunchPayload(
                bgmId: 3001,
                animeTitle: "FmtTest",
                episodeId: ext,
                episodeIndex: 1,
                episodeTitle: "EP1",
                directStreamUrl: unavailable.pageUrl,
                roads: [AnimeRoadOption(id: 0, name: "First", episodes: [unavailable]),
                        AnimeRoadOption(id: 1, name: "Second", episodes: [fallback])]
            )
            container.presentAnimePlayer(p)
            let hitUnsupported = await waitUntil(timeout: 2.0) {
                if case .unsupportedFormat(let msg) = container.animePlayerController.phase {
                    return msg.contains("切换") && msg.lowercased().contains(ext)
                }
                return false
            }
            XCTAssertTrue(hitUnsupported, "Expected unsupportedFormat hint for .\(ext)")
        }
        container.animePlayerController.switchRoad(to: 1)
        let recovered = await waitUntil(timeout: 8) {
            container.animePlayerController.currentPayload?.roadIndex == 1 &&
                container.animePlayerController.phase == .playing &&
                container.animePlayerController.player.currentItem?.status == .readyToPlay
        }
        XCTAssertTrue(recovered)
        XCTAssertGreaterThan(server.requestCount(pathPrefix: "/fallback.mp4"), 0)
        container.animePlayerController.dismissFullScreenView()
    }

    // MARK: - V-5.b & V-5.c: Foreground proxy rebind + Kotlin ClearCacheResult.PartialFailure

    func testV5b_ForegroundProxyRebind_And_V5c_KotlinPartialFailure() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let server = try SimMockHttpServer { request in
            .mp4(mp4Bytes, for: request)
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
        let controller = container.animePlayerController
        let registered = await waitUntil(timeout: 8) {
            controller.currentProxyMediaId != nil && controller.phase == .playing
        }
        XCTAssertTrue(registered)
        let originalItem = try XCTUnwrap(controller.player.currentItem)
        controller.pause()
        controller.seek(toMs: 1_500)
        let pausedAtTarget = await waitUntil { abs(CMTimeGetSeconds(controller.player.currentTime()) - 1.5) < 0.25 }
        XCTAssertTrue(pausedAtTarget)

        let tokenBefore = container.proxyServer.sessionToken
        container.proxyServer.listener.close()
        container.handleAppDidBecomeActive()
        let reboundReceived = await waitUntil(timeout: 2.0) {
            container.animePlayerController.lastRebuiltProxyURL != nil
        }
        XCTAssertTrue(reboundReceived)
        XCTAssertEqual(container.proxyServer.sessionToken, tokenBefore)
        XCTAssertEqual(container.animePlayerController.lastRebuiltProxyURL?.port, Int(container.proxyServer.port))
        XCTAssertNotEqual(container.proxyServer.port, 0)
        let resumedPaused = await waitUntil(timeout: 8) {
            controller.player.currentItem !== originalItem && controller.player.currentItem?.status == .readyToPlay &&
                controller.phase == .paused && abs(CMTimeGetSeconds(controller.player.currentTime()) - 1.5) < 0.25
        }
        XCTAssertTrue(resumedPaused, "Rebinding must preserve the paused position on a new item in the same session")
        XCTAssertFalse(controller.isPlaying)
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

    // MARK: - V-10.a & V-12.a: watchAnimeOfflineDownloads isolation, rules=[] merge, pure offline play & corruption dialog

    func testV10_V12_AnimeOfflineFlow_ZeroRuleMerge_PureOfflinePlay_AndCorruption() async throws {
        let container = makeContainer()
        let mp4Bytes = try await makeDecodableMp4Fixture(in: tempRoot)
        let cover = coverImageData()
        let started = ContinuousClock.now
        let serveDownload = DispatchGroup()
        serveDownload.enter()
        let server = try SimMockHttpServer { request in
            if request.path == "/episode-cover.png" {
                return .init(headers: ["Content-Type": "image/png"], body: cover)
            }
            guard request.method == "GET", request.path == "/off_ep1.mp4" else {
                return .init(status: 404, reason: "Unexpected request")
            }
            print("V-10.a MP4 GET at \(started.duration(to: .now))")
            guard serveDownload.wait(timeout: .now() + 8) == .success else {
                return .init(status: 504, reason: "Download gate timed out")
            }
            return .mp4(mp4Bytes, for: request)
        }
        defer { server.stop() }

        let coverURL = "http://127.0.0.1:\(server.port)/episode-cover.png"
        let req = AnimeOfflineEnqueueRequest(
            bgmId: 10010,
            animeTitle: "OfflineAnime",
            coverUrl: coverURL,
            episodeId: "ep_1",
            episodeIndex: 1,
            episodeTitle: "第 1 话",
            ruleName: "",
            detailUrl: "",
            episodePageUrl: "http://127.0.0.1:\(server.port)/off_ep1.mp4"
        )
        let expectedId = AnimeOfflineManager.itemId(bgmId: req.bgmId, episodeId: req.episodeId)
        let queued = expectation(description: "The KMP collector sees the queued episode before resolving")
        var animeStates: [String] = []
        var musicEmissionCount = 0
        var allOnMain = true
        let animeHandle = container.facade.watchAnimeOfflineDownloads { items in
            if !Thread.isMainThread { allOnMain = false }
            guard let entry = items.first(where: { $0.id == expectedId }) else { return }
            let state = entry.state.name
            if !animeStates.contains(state) {
                print("V-10.a \(state) at \(started.duration(to: .now))")
                if state == "QUEUED" { queued.fulfill() }
                // Acknowledge the state immediately, even if the HTTP request arrives later.
                if state == "DOWNLOADING" { serveDownload.leave() }
            }
            animeStates.append(state)
        }
        let musicHandle = container.facade.watchMusicOfflineDownloads { items in
            if !items.isEmpty { musicEmissionCount += 1 }
        }
        defer {
            animeHandle.cancel()
            musicHandle.cancel()
            if !animeStates.contains("DOWNLOADING") { serveDownload.leave() }
        }

        // Hold the foreground slot only until QUEUED reaches the actual Swift observer.
        let manager = container.animeOfflineManager
        let accepted = try await container.sniffCoordinator.withForegroundPriority {
            let accepted = await MainActor.run { manager.enqueue(req) }
            if accepted { await self.fulfillment(of: [queued], timeout: 5) }
            return accepted
        }
        guard accepted else { return XCTFail("Failed to enqueue the episode") }
        await manager.waitUntilIdle()
        let downloads = server.requests.filter { $0.method == "GET" && $0.path == "/off_ep1.mp4" }
        XCTAssertFalse(downloads.isEmpty, "Expected a real MP4 request. States: \(animeStates)")
        let completedVisible = await waitUntil(timeout: 5) {
            container.animeOfflineDownloads.contains { $0.id == expectedId && $0.state == .completed } &&
                animeStates.contains("COMPLETED")
        }
        let reason = container.animeOfflineDownloads.first?.errorReason ?? "none"
        XCTAssertTrue(completedVisible, "Observed \(animeStates), MP4 GETs: \(downloads.count), failure: \(reason)")
        XCTAssertTrue(allOnMain)
        let indices = try ["QUEUED", "DOWNLOADING", "COMPLETED"].map { state in
            try XCTUnwrap(animeStates.firstIndex(of: state))
        }
        XCTAssertEqual(indices, indices.sorted(), "Unexpected transition order: \(animeStates)")
        XCTAssertEqual(musicEmissionCount, 0, "Anime offline mutations MUST NOT leak into watchMusicOfflineDownloads")

        // Even with rules = [], MergedOfflineAnimeEpisode merges completed offline episode!
        XCTAssertTrue(container.rules.isEmpty)
        let merged = MergedOfflineAnimeEpisode.mergeCompleted(bgmId: 10010, downloads: container.animeOfflineDownloads)
        XCTAssertEqual(merged.count, 1)
        XCTAssertEqual(merged.first?.episodeIndex, 1)

        // An empty favorites section must leave the completed download visible on the same page.
        XCTAssertTrue(container.animeFavorites.isEmpty)
        XCTAssertEqual(server.requestCount(pathPrefix: "/episode-cover.png"), 0)
        container.openOfflineDownloads(domain: .anime)
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let libraryPage = try attach(AnyView(NavigationStack { LibraryHubView(container: container) }), in: host)
        // Only the actual episode row requests this cover. A placeholder is also a list row.
        let episodeVisible = await waitUntil(timeout: 8) {
            container.pendingOfflineScrollDomain == nil &&
                server.requestCount(pathPrefix: "/episode-cover.png") > 0 &&
                container.imageCache.cachedImage(urlString: coverURL, domainId: "anime") != nil
        }
        XCTAssertTrue(episodeVisible, "Empty favorites must not hide the completed episode")
        detach(libraryPage)

        // The origin rejects requests while offline and records any accidental fallback.
        server.setOffline(true)
        let downloadRequests = server.requests.count
        let item = try XCTUnwrap(container.animeOfflineDownloads.first)
        let sniffBefore = container.animePlayerController.sniffCallCount
        let onlineBefore = container.animePlayerController.onlineStreamRequestCount

        let selected = try XCTUnwrap(merged.first)
        let detail = selected.launchFromDetail(bgmId: 10010, title: "OfflineAnime", coverUrl: "", episodes: merged)
        let library = MergedOfflineAnimeEpisode.launchFromLibrary(item)
        XCTAssertEqual(detail.roads.first?.episodes.first?.offlineItemId, item.id)
        for launch in [detail, library] {
            XCTAssertEqual(launch.offlineItemId, item.id)
            container.presentAnimePlayer(launch)
            let controller = container.animePlayerController
            let offlineReady = await waitUntil(timeout: 8) {
                controller.player.currentItem?.status == .readyToPlay && controller.isPlayingOffline && controller.phase == .playing
            }
            XCTAssertTrue(offlineReady)
            controller.pause()
            controller.seek(toMs: 1_500)
            let positioned = await waitUntil { abs(CMTimeGetSeconds(controller.player.currentTime()) - 1.5) < 0.4 }
            XCTAssertTrue(positioned)
            controller.dismissFullScreenView()
            let saved = try XCTUnwrap(container.facade.libraryStore.getRecordForAnime(bgmId: 10010))
            XCTAssertEqual(saved.episodeIndex, 1)
            XCTAssertEqual(Double(saved.positionMs), 1_500, accuracy: 400)
            XCTAssertEqual(controller.sniffCallCount, sniffBefore)
            XCTAssertEqual(controller.onlineStreamRequestCount, onlineBefore)
            XCTAssertEqual(container.storageLayout.streamingStreamCache(domainId: "anime").totalSizeBytes(), 0)
        }

        // Corrupt offline file -> triggers .offlineCorrupted with ZERO sniffing / ZERO online fallback!
        let payload = try XCTUnwrap(AnimeOfflinePayloadModel.fromJsonString(item.localRef))
        let fileURL = container.storageLayout.offlineDir(domainId: "anime").appendingPathComponent(payload.manifestPath)
        try FileManager.default.removeItem(at: fileURL)

        container.presentAnimePlayer(library)
        let corruptedReached = await waitUntil(timeout: 3.0) {
            if case .offlineCorrupted = container.animePlayerController.phase { return true }
            return false
        }
        XCTAssertTrue(corruptedReached)
        XCTAssertEqual(container.animePlayerController.sniffCallCount, sniffBefore)
        XCTAssertEqual(container.animePlayerController.onlineStreamRequestCount, onlineBefore)
        container.animePlayerController.dismissFullScreenView()
        XCTAssertEqual(server.requests.count, downloadRequests)
        server.setOffline(false)
        let retried = await container.animeOfflineManager.redownload(id: item.id)
        XCTAssertTrue(retried)
        await container.animeOfflineManager.waitUntilIdle()
        XCTAssertGreaterThan(server.requests.count, downloadRequests)
        XCTAssertEqual(try Data(contentsOf: fileURL), mp4Bytes)
        await container.animeOfflineManager.remove(id: item.id)
        XCTAssertFalse(FileManager.default.fileExists(atPath: fileURL.path))
    }

    // MARK: - V-13.a, V-14.a, V-15.a: Music Remote Command Router, Async Artwork Guard, Interruption Matrix & Loader 403/Cancel

    func testV13_V14_V15_RemoteRouter_NowPlayingGuards_InterruptionMatrix_AndResourceLoader() async throws {
        let container = makeContainer()

        // 1. V-14.a: Exclusive foreground active -> all 6 remote commands + async artwork + delayed pause MUST NOT touch music or anime lock screen!
        let cover = tempRoot.appendingPathComponent("album-cover.png").absoluteString
        let audio = try await makeDecodableMp4Fixture(in: tempRoot, seconds: 30)
        try await startLocalMusic(container, bytes: audio, cover: cover)
        container.facade.requestExclusiveForeground(ownerId: "video_lock_test")
        let paused = await waitUntil { !container.audioBackend.isBackendPlaying && !container.playbackState.isPlaying }
        XCTAssertTrue(paused)
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [
            MPMediaItemPropertyTitle: "Anime Episode 1",
            MPNowPlayingInfoPropertyPlaybackRate: 1.25,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: 37.5,
        ]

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
        container.audioBackend.applyFetchedArtworkToNowPlaying(dummyImg, expectedCoverUrl: cover)
        container.audioBackend.setPlayWhenReady(play: false)
        try await Task.sleep(for: .milliseconds(80))
        XCTAssertEqual(
            MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyTitle] as? String,
            "Anime Episode 1",
            "Music artworkTask / delayed pause must NEVER overwrite anime NowPlayingInfo"
        )
        let animeInfo = try XCTUnwrap(MPNowPlayingInfoCenter.default().nowPlayingInfo)
        XCTAssertNil(animeInfo[MPMediaItemPropertyArtwork])
        XCTAssertEqual(animeInfo[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 1.25)
        XCTAssertEqual(animeInfo[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Double, 37.5)
        _ = container.facade.releaseExclusiveForeground(ownerId: "video_lock_test")
        XCTAssertFalse(container.audioBackend.isBackendPlaying)
        container.audioBackend.applyFetchedArtworkToNowPlaying(dummyImg, expectedCoverUrl: cover)
        XCTAssertNotNil(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork])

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

    // MARK: - V-16.a, V-17.a, V-18.a: navigation, playlists, network reload and source management

    func testV16OstCandidateUsesOnlyTheMusicDiskCache() async throws {
        let container = makeContainer()
        let cover = coverImageData()
        let server = try SimMockHttpServer { _ in
            .init(headers: ["Content-Type": "image/png"], body: cover)
        }
        defer { server.stop() }
        let track = AudioTrack(
            key: AudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "ost"),
            title: "Opening", artist: "Local", album: "OST", coverUrl: "http://127.0.0.1:\(server.port)/ost.png",
            durationMs: 120_000, extra: [:]
        )
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let page = try attach(AnyView(RelatedOstCandidateLabel(track: track, cache: container.imageCache)), in: host)
        defer { detach(page) }
        let shown = await waitUntil(timeout: 8) {
            server.requestCount(pathPrefix: "/ost.png") > 0 &&
                container.storageLayout.inspectUsage(domainId: "music").metaCoverBytes > 0
        }
        XCTAssertTrue(shown)
        XCTAssertEqual(container.storageLayout.inspectUsage(domainId: "anime").metaCoverBytes, 0)
        container.imageCache.clearMemory()
        XCTAssertNotNil(container.imageCache.cachedImage(urlString: track.coverUrl, domainId: "music"))
        XCTAssertNil(container.imageCache.cachedImage(urlString: track.coverUrl, domainId: "anime"))
    }

    func testV16ReloadKeepsMusicPlayingAndEmptyOstSearchIsLocal() async throws {
        let container = makeContainer()
        let empty = try await container.facade.searchOstCandidates(rawTitle: " ", fallbackAnimeTitle: "")
        XCTAssertTrue(empty.isEmpty)
        let audio = try await makeDecodableMp4Fixture(in: tempRoot, seconds: 30)
        try await startLocalMusic(container, bytes: audio)
        let backend = container.audioBackend
        let previousNetwork = container.facade.networkContainer
        let before = backend.currentPositionMs()
        container.reloadNetworkContainer(apiBaseUrl: "https://reloaded.example.com/")
        XCTAssertFalse(previousNetwork === container.facade.networkContainer)
        XCTAssertTrue(backend === container.audioBackend)
        let resumed = await waitUntil {
            backend.isBackendPlaying && container.playbackState.isPlaying && backend.currentPositionMs() > before + 250
        }
        XCTAssertTrue(resumed, "Playback must advance across a network container reload")
        backend.setPlayWhenReady(play: false)
    }

    func testV16V17PlaylistsAndStorageOfflineJump() async throws {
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
        XCTAssertEqual(imported2.name, "OST List v2")
        let refreshed = try await container.facade.musicPlaylistStore.refreshImportedPlaylist(
            playlistId: imported1.id, name: "OST List v3", coverUrl: "", tracks: [track1], syncedAtEpochMs: 3_000
        )
        XCTAssertEqual(refreshed.id, imported1.id)
        XCTAssertEqual(refreshed.name, "OST List v3")

        // Read-only imported playlist rejects direct addTrack (`V-17.a`, verified via PlaylistPolicy & SQLiteLocalStore without non-@Throws SIGABRT)
        XCTAssertTrue(PlaylistPolicy.shared.canAddTrack(playlist: imported1) is PlaylistMutationResultReadOnlyDenied)
        XCTAssertTrue(PlaylistPolicy.shared.canRemoveTrack(playlist: imported1) is PlaylistMutationResultReadOnlyDenied)
        XCTAssertTrue(PlaylistPolicy.shared.canRename(playlist: imported1, newName: "New") is PlaylistMutationResultReadOnlyDenied)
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
    }

    func testV18ShowingSourceSettingsMakesNoRepositoryRequest() async throws {
        let container = makeContainer()
        XCTAssertFalse(container.facade.musicPreferences.isSourceRepoMirrorEnabled())
        let identity = try XCTUnwrap(Bundle(for: Stage2BridgeAndPlayerTests.self).url(forResource: "localhost", withExtension: "p12"))
        let connections = LoopbackTLS.ConnectionCount()
        let server = try await LoopbackTLS.start(identityURL: identity, connections: connections)
        defer { server.cancel() }
        let started = await waitUntil { LoopbackTLS.readyPort(server) != nil }
        XCTAssertTrue(started)
        let port = try XCTUnwrap(LoopbackTLS.readyPort(server))
        let repo = "https://127.0.0.1:\(port.rawValue)/index.json"
        container.facade.musicPreferences.setSourceRepoUrl(url: repo)
        let host = try activeHost()
        defer { host.removeFromSuperview() }
        let page = try attach(AnyView(NavigationStack { MusicSourceConfigView(container: container) }), in: host)
        defer { detach(page) }
        let appeared = await waitUntil { container.currentRoute == .musicSources }
        XCTAssertTrue(appeared)
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(connections.value, 0)
        // Positive control. The same client must reach our listener on an explicit check.
        do {
            _ = try await container.facade.fetchRecommendedMusicCatalog(repoUrl: repo, useMirror: false)
            XCTFail("A self-signed repository must not be trusted")
        } catch {
            XCTAssertGreaterThan(connections.value, 0)
            XCTAssertEqual(connections.requestCount, 0)
        }
    }

    func testV18ScriptReplacementRejectsLateProbeResults() {
        let sample = LxPlatformProbeResult(sourceCode: "wy", reachable: true, latencyMs: 12, errorSummary: "")
        var probes = MusicSourceProbeState()
        XCTAssertTrue(probes.begin("first"))
        probes.finish([sample])
        XCTAssertEqual(probes.results["first"]?.count, 1)
        XCTAssertTrue(probes.begin("first"))
        probes.invalidate("first")
        XCTAssertNil(probes.results["first"])
        probes.finish([sample])
        XCTAssertNil(probes.results["first"], "A stale probe must not overwrite the new script's state")
        XCTAssertTrue(probes.begin("second"))
        probes.invalidate("first")
        probes.finish([sample])
        XCTAssertEqual(probes.results["second"]?.count, 1)
    }
}
