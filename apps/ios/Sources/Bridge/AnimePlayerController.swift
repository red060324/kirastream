import AVFoundation
import AVKit
import Foundation
import KiraIOSCore
import KiraStreamKit
import MediaPlayer
import Observation
import UIKit

public struct AnimeEpisodeOption: Equatable, Hashable, Sendable, Identifiable {
    public let id: String
    public let episodeIndex: Int
    public let title: String
    public let pageUrl: String
    public let offlineItemId: String?

    public init(
        id: String,
        episodeIndex: Int,
        title: String,
        pageUrl: String,
        offlineItemId: String? = nil
    ) {
        self.id = id
        self.episodeIndex = episodeIndex
        self.title = title
        self.pageUrl = pageUrl
        self.offlineItemId = offlineItemId
    }
}

public struct AnimeRoadOption: Equatable, Hashable, Sendable, Identifiable {
    public let id: Int
    public let name: String
    public let episodes: [AnimeEpisodeOption]

    public init(id: Int, name: String, episodes: [AnimeEpisodeOption]) {
        self.id = id
        self.name = name
        self.episodes = episodes
    }
}

public struct AnimePlaybackLaunchPayload: Equatable, Hashable, Sendable {
    public let bgmId: Int64
    public let animeTitle: String
    public let coverUrl: String
    public let episodeId: String
    public let episodeIndex: Int
    public let episodeTitle: String
    public let ruleName: String
    public let detailUrl: String
    public let roadIndex: Int
    public let episodePageUrl: String
    public let directStreamUrl: String?
    public let headers: [String: String]
    public let offlineItemId: String?
    public let roads: [AnimeRoadOption]

    public init(
        bgmId: Int64,
        animeTitle: String,
        coverUrl: String = "",
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        ruleName: String = "",
        detailUrl: String = "",
        roadIndex: Int = 0,
        episodePageUrl: String = "",
        directStreamUrl: String? = nil,
        headers: [String: String] = [:],
        offlineItemId: String? = nil,
        roads: [AnimeRoadOption] = []
    ) {
        self.bgmId = bgmId
        self.animeTitle = animeTitle
        self.coverUrl = coverUrl
        self.episodeId = episodeId
        self.episodeIndex = episodeIndex
        self.episodeTitle = episodeTitle
        self.ruleName = ruleName
        self.detailUrl = detailUrl
        self.roadIndex = roadIndex
        self.episodePageUrl = episodePageUrl
        self.directStreamUrl = directStreamUrl
        self.headers = headers
        self.offlineItemId = offlineItemId
        self.roads = roads
    }
}

public enum AnimePlaybackPhase: Equatable, Sendable {
    case idle
    case sniffing
    case loading
    case playing
    case paused
    case failed(String)
    case unsupportedFormat(String)
    case offlineCorrupted(itemId: String, reason: String)
}

/// Process-level single native iOS 17.0+ Anime Video Controller.
///
/// Ownership & Lifecycle:
/// - Strongly retains ONE `AVPlayer`, ONE `AVPlayerLayer`, and ONE `AVPictureInPictureController`
///   so SwiftUI `AnimePlayerView` can unmount during Picture-in-Picture across tabs without
///   destroying the active video layer or tearing down PiP.
/// - Single-controller session generation & owner-ID sequencing: launching Anime B while Anime A
///   (even in PiP) is active acquires B's exclusive foreground focus BEFORE releasing A's owner ID,
///   preventing stale teardown from dropping B's exclusive focus.
/// - Offline-first playback: verifies local file / HLS segment integrity and binds `LocalMediaProxyServer`
///   with `allowRemoteChildUris = false` (hard zero network, zero stream cache write).
/// - Paused speed change writes `player.defaultRate` without setting `player.rate` so paused playback
///   never auto-resumes.
/// - Ready-only watch progress persistence: refuses to overwrite saved history on load failure or
///   before a pending same-episode resume seek finishes.
@Observable
@MainActor
public final class AnimePlayerController {
    public let player: AVPlayer
    public let playerLayer: AVPlayerLayer
    public private(set) var pipController: AVPictureInPictureController?

    private let facade: IosAppFacade
    private let proxyServer: LocalMediaProxyServer
    private let streamSniffer: WKWebViewStreamSniffer
    private let sniffCoordinator: SniffPriorityCoordinator
    private let animeOfflineManager: AnimeOfflineManager
    private let remoteCommandRouter: MediaRemoteCommandRouter

    public private(set) var currentPayload: AnimePlaybackLaunchPayload?
    public private(set) var phase: AnimePlaybackPhase = .idle
    public private(set) var isPlaying: Bool = false
    public private(set) var isPiPActive: Bool = false
    public private(set) var selectedSpeed: Float = 1.0
    public private(set) var positionMs: Int64 = 0
    public private(set) var durationMs: Int64 = 0
    public private(set) var isPlayingOffline: Bool = false
    public private(set) var activeFocusOwnerId: String?
    public private(set) var currentProxyMediaId: String?
    public private(set) var currentProxyFileExtension: String?
    public private(set) var lastRebuiltProxyURL: URL?

    /// Diagnostic counters exposed for deterministic verification (`V-1.a`, `V-10.a`, `V-12.a`).
    public private(set) var sniffCallCount: Int = 0
    public private(set) var onlineStreamRequestCount: Int = 0

    /// Callbacks wired by `KiraIOSContainer` for root-level mutually-exclusive `.fullScreenCover`.
    public var onDismissFullScreenUI: (() -> Void)?
    public var onRestoreFullScreenUI: ((AnimePlaybackLaunchPayload) -> Void)?
    public var isFullScreenUIPresented: () -> Bool = { false }

    private var activeSessionId: UInt64 = 0
    private var launchTask: Task<Void, Never>?
    private var timeObserverToken: Any?
    private var itemStatusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var isPlayerReady: Bool = false
    private var hasPendingResumeSeek: Bool = false
    private var seekGeneration: UInt64 = 0
    private var lastPersistedProgressEpochMs: Int64 = 0

    private let pipDelegateProxy = PiPDelegateProxy()

    /// Exposes the `AVPictureInPictureControllerDelegate` proxy for Simulator PiP lifecycle tests (`V-2.a`).
    public var pipDelegate: AVPictureInPictureControllerDelegate { pipDelegateProxy }

    public var isPictureInPictureSupported: Bool {
        AVPictureInPictureController.isPictureInPictureSupported() && pipController != nil
    }

    public init(
        facade: IosAppFacade,
        proxyServer: LocalMediaProxyServer,
        streamSniffer: WKWebViewStreamSniffer,
        sniffCoordinator: SniffPriorityCoordinator,
        animeOfflineManager: AnimeOfflineManager,
        remoteCommandRouter: MediaRemoteCommandRouter
    ) {
        self.facade = facade
        self.proxyServer = proxyServer
        self.streamSniffer = streamSniffer
        self.sniffCoordinator = sniffCoordinator
        self.animeOfflineManager = animeOfflineManager
        self.remoteCommandRouter = remoteCommandRouter

        let avPlayer = AVPlayer()
        avPlayer.automaticallyWaitsToMinimizeStalling = true
        self.player = avPlayer
        let layer = AVPlayerLayer(player: avPlayer)
        layer.videoGravity = .resizeAspect
        self.playerLayer = layer

        pipDelegateProxy.owner = self
        if AVPictureInPictureController.isPictureInPictureSupported(),
           let pip = AVPictureInPictureController(playerLayer: layer) {
            pip.canStartPictureInPictureAutomaticallyFromInline = true
            pip.delegate = pipDelegateProxy
            self.pipController = pip
        }

        installPeriodicTimeObserver()
        proxyServer.onPortRebound = { [weak self] newPort in
            Task { @MainActor [weak self] in
                self?.handleProxyPortRebound(newPort: newPort)
            }
        }
    }

    public func teardown() {
        launchTask?.cancel()
        launchTask = nil
        if let token = timeObserverToken {
            player.removeTimeObserver(token)
            timeObserverToken = nil
        }
        clearItemObservers()
        player.pause()
        player.replaceCurrentItem(with: nil)
        remoteCommandRouter.setExclusiveHandlers(nil)
        if let ownerId = activeFocusOwnerId {
            _ = facade.releaseExclusiveForeground(ownerId: ownerId)
            activeFocusOwnerId = nil
        }
    }

    // MARK: - Launch & Episode / Road Switching

    public func launch(payload: AnimePlaybackLaunchPayload) {
        // Persist valid progress of outgoing episode before switching.
        persistProgressIfEligible(force: true)

        launchTask?.cancel()
        launchTask = nil
        clearItemObservers()

        activeSessionId &+= 1
        let sessionId = activeSessionId
        let newOwnerId = "anime_video_\(sessionId)"
        let previousOwnerId = activeFocusOwnerId

        // Acquire new exclusive foreground owner BEFORE releasing previous owner so switching
        // directly from Anime A (including PiP) to Anime B never creates a focus drop gap!
        facade.requestExclusiveForeground(ownerId: newOwnerId)
        activeFocusOwnerId = newOwnerId
        if let previousOwnerId, previousOwnerId != newOwnerId {
            _ = facade.releaseExclusiveForeground(ownerId: previousOwnerId)
        }

        // Immediately pause and detach outgoing item so episode switches never leak stale .readyToPlay state or audio.
        player.pause()
        player.replaceCurrentItem(with: nil)

        currentPayload = payload
        isPlayerReady = false
        hasPendingResumeSeek = false
        isPlaying = false
        isPlayingOffline = false
        positionMs = 0
        durationMs = 0
        currentProxyMediaId = nil
        currentProxyFileExtension = nil

        configureVideoAudioSession()
        installExclusiveRemoteCommands()
        updateAnimeNowPlayingInfo(isPlaying: false)

        launchTask = Task { @MainActor [weak self] in
            await self?.resolveAndLoad(payload: payload, sessionId: sessionId)
        }
    }

    public func retryCurrent() {
        guard let payload = currentPayload else { return }
        launch(payload: payload)
    }

    public func switchEpisode(_ episode: AnimeEpisodeOption, roadIndex: Int) {
        guard let current = currentPayload else { return }
        let next = AnimePlaybackLaunchPayload(
            bgmId: current.bgmId,
            animeTitle: current.animeTitle,
            coverUrl: current.coverUrl,
            episodeId: episode.id,
            episodeIndex: episode.episodeIndex,
            episodeTitle: episode.title,
            ruleName: current.ruleName,
            detailUrl: current.detailUrl,
            roadIndex: roadIndex,
            episodePageUrl: episode.pageUrl,
            directStreamUrl: nil,
            headers: current.headers,
            offlineItemId: episode.offlineItemId,
            roads: current.roads
        )
        launch(payload: next)
    }

    public func switchRoad(to roadIndex: Int) {
        guard let current = currentPayload,
              current.roads.indices.contains(roadIndex) else { return }
        let road = current.roads[roadIndex]
        guard !road.episodes.isEmpty else { return }
        let targetEp = road.episodes.first { $0.episodeIndex == current.episodeIndex }
            ?? road.episodes[min(max(current.episodeIndex - 1, 0), road.episodes.count - 1)]
        switchEpisode(targetEp, roadIndex: roadIndex)
    }

    // MARK: - Playback Controls

    public func play() {
        guard currentPayload != nil else { return }
        configureVideoAudioSession()
        player.defaultRate = selectedSpeed
        player.playImmediately(atRate: selectedSpeed)
        isPlaying = true
        phase = .playing
        updateAnimeNowPlayingInfo(isPlaying: true)
    }

    public func pause() {
        player.pause()
        isPlaying = false
        if isPlayerReady || phase == .playing {
            phase = .paused
        }
        persistProgressIfEligible(force: true)
        updateAnimeNowPlayingInfo(isPlaying: false)
    }

    public func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            play()
        }
    }

    /// Updates playback speed across 5 presets (`0.75x`–`2.0x`).
    /// Strictly writes `player.defaultRate` and NEVER auto-resumes when currently paused (`V-1.a`).
    public func setPlaybackSpeed(_ speed: Float) {
        let update = AnimePlaybackPolicy.computeSpeedUpdate(
            selectedSpeed: speed,
            isCurrentlyPlaying: isPlaying
        )
        selectedSpeed = update.defaultRate
        player.defaultRate = update.defaultRate
        if let immediate = update.immediateRate {
            player.rate = immediate
        }
        updateAnimeNowPlayingInfo(isPlaying: isPlaying)
    }

    public func seek(toMs targetMs: Int64) {
        guard let item = player.currentItem, item.status == .readyToPlay else { return }
        seekGeneration &+= 1
        let generation = seekGeneration
        let clamped = max(targetMs, 0)
        positionMs = clamped
        let cmTime = CMTime(value: clamped, timescale: 1000)
        player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] finished in
            Task { @MainActor [weak self, weak item] in
                guard finished, let self, let item, self.player.currentItem === item,
                      self.seekGeneration == generation else { return }
                self.hasPendingResumeSeek = false
                self.persistProgressIfEligible(force: true)
                self.updateAnimeNowPlayingInfo(isPlaying: self.isPlaying)
            }
        }
    }

    public func startPictureInPicture() {
        guard let pipController, pipController.isPictureInPicturePossible else { return }
        pipController.startPictureInPicture()
    }

    public func stopPictureInPicture() {
        pipController?.stopPictureInPicture()
    }

    /// Called when the user closes `AnimePlayerView`.
    /// If PiP is currently active, keeps `AVPlayer` + `AVPlayerLayer` + exclusive focus alive;
    /// otherwise stops playback, clears `currentItem` & anime lock-screen info, and releases focus.
    public func dismissFullScreenView() {
        if isPiPActive {
            onDismissFullScreenUI?()
            return
        }
        stopAndReleaseSession(expectedSessionId: activeSessionId)
        onDismissFullScreenUI?()
    }

    /// Fully stops playback and releases exclusive focus ONLY if `expectedSessionId` is still active.
    public func stopAndReleaseSession(expectedSessionId: UInt64) {
        guard expectedSessionId == activeSessionId else { return }

        persistProgressIfEligible(force: true)
        launchTask?.cancel()
        launchTask = nil
        streamSniffer.cancelCurrentSession()
        clearItemObservers()

        player.pause()
        player.replaceCurrentItem(with: nil)

        isPlaying = false
        isPiPActive = false
        isPlayerReady = false
        hasPendingResumeSeek = false
        currentProxyMediaId = nil
        currentProxyFileExtension = nil
        currentPayload = nil
        phase = .idle

        remoteCommandRouter.setExclusiveHandlers(nil)
        if activeFocusOwnerId != nil {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            if let ownerId = activeFocusOwnerId {
                _ = facade.releaseExclusiveForeground(ownerId: ownerId)
                activeFocusOwnerId = nil
            }
        }
    }

    // MARK: - Foreground Proxy Rebind Recovery (`V-5.b`)

    public func handleProxyPortRebound(newPort: UInt16) {
        guard currentPayload != nil,
              let mediaId = currentProxyMediaId,
              let ext = currentProxyFileExtension else {
            return
        }
        let rebuiltURL = proxyServer.url(forMediaId: mediaId, fileExtension: ext)
        lastRebuiltProxyURL = rebuiltURL
        let resumeAt = currentPositionMs() ?? positionMs
        let shouldContinue = isPlaying
        attachPlayerItem(
            url: rebuiltURL,
            sessionId: activeSessionId,
            overrideResumeMs: resumeAt > 0 ? resumeAt : nil,
            autoPlay: shouldContinue
        )
    }

    // MARK: - PiP Delegate Handlers (`V-2.a`)

    internal func handlePiPWillStart() {
        isPiPActive = true
    }

    internal func handlePiPDidStart() {
        isPiPActive = true
        onDismissFullScreenUI?()
    }

    internal func handlePiPRestoreUI(completionHandler: @escaping (Bool) -> Void) {
        if let payload = currentPayload {
            onRestoreFullScreenUI?(payload)
            completionHandler(true)
        } else {
            completionHandler(false)
        }
    }

    internal func handlePiPDidStop() {
        isPiPActive = false
        // If user closed PiP directly while on another tab (full-screen UI is not presented),
        // tear down session & release exclusive focus without forcing a tab jump.
        if !isFullScreenUIPresented() {
            stopAndReleaseSession(expectedSessionId: activeSessionId)
        }
    }

    internal func handlePiPFailedToStart(error: Error) {
        isPiPActive = false
    }

    // MARK: - Resolution & Loading Pipeline

    private func resolveAndLoad(payload: AnimePlaybackLaunchPayload, sessionId: UInt64) async {
        // 1. Offline-first check: explicit offlineItemId OR matching COMPLETED item in local store.
        let offlineItem = lookupCompletedOfflineItem(for: payload)
        if let offlineItem {
            isPlayingOffline = true
            switch animeOfflineManager.resolvePlayableOfflineFile(item: offlineItem) {
            case .corrupted(let reason, _):
                guard sessionId == activeSessionId else { return }
                phase = .offlineCorrupted(itemId: offlineItem.id, reason: reason)
                return
            case .ready(let fileURL, let isHls, _):
                do {
                    let registered = try proxyServer.registerLocalFile(
                        domainId: "anime",
                        fileURL: fileURL,
                        headers: [:],
                        allowRemoteChildUris: false,
                        preferredExtension: isHls ? "m3u8" : fileURL.pathExtension
                    )
                    guard sessionId == activeSessionId else { return }
                    currentProxyMediaId = registered.mediaId
                    currentProxyFileExtension = registered.fileExtension
                    phase = .loading
                    attachPlayerItem(url: registered.url, sessionId: sessionId)
                    return
                } catch {
                    guard sessionId == activeSessionId else { return }
                    phase = .offlineCorrupted(itemId: offlineItem.id, reason: error.localizedDescription)
                    return
                }
            }
        }

        // 2. Online path: direct stream OR foreground-priority WKWebView stream sniffing.
        var streamUrl = (payload.directStreamUrl ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        var headers = payload.headers
        var mimeType = ""
        var isLocalManifest = false

        if streamUrl.isEmpty {
            guard !payload.episodePageUrl.isEmpty else {
                phase = .failed("缺少剧集播放页地址，请切换其他片源或线路")
                return
            }
            phase = .sniffing
            sniffCallCount += 1
            let resolvedUA: String = {
                if !payload.ruleName.isEmpty, let rule = facade.findRuleByName(ruleName: payload.ruleName) {
                    return facade.resolveUserAgentFor(rule: rule, url: payload.episodePageUrl)
                }
                return ""
            }()
            do {
                let sniffed = try await sniffCoordinator.withForegroundPriority { [streamSniffer] in
                    try await streamSniffer.sniff(
                        episodePageUrl: payload.episodePageUrl,
                        referer: payload.detailUrl.isEmpty ? payload.episodePageUrl : payload.detailUrl,
                        userAgent: resolvedUA
                    )
                }
                guard sessionId == activeSessionId, !Task.isCancelled else { return }
                streamUrl = sniffed.streamUrl
                headers = headers.merging(sniffed.headers) { _, new in new }
                mimeType = sniffed.mimeType
                isLocalManifest = sniffed.isLocalManifestFile
            } catch {
                guard sessionId == activeSessionId, !Task.isCancelled else { return }
                phase = .failed(error.localizedDescription)
                return
            }
        }

        // 3. Container & MIME support check (.flv / .mkv / .webm -> switch-source hint).
        switch AnimePlaybackPolicy.inspectContainer(urlString: streamUrl, mimeType: mimeType) {
        case .unsupported(_, let userMessage):
            guard sessionId == activeSessionId else { return }
            phase = .unsupportedFormat(userMessage)
            return
        case .supported(let ext, let contentType):
            do {
                onlineStreamRequestCount += 1
                let registered: RegisteredProxyMedia
                if isLocalManifest || streamUrl.hasPrefix("file://"), let fileURL = URL(string: streamUrl), fileURL.isFileURL {
                    registered = try proxyServer.registerLocalFile(
                        domainId: "anime",
                        fileURL: fileURL,
                        headers: headers,
                        allowRemoteChildUris: true,
                        preferredExtension: "m3u8",
                        contentType: "application/vnd.apple.mpegurl"
                    )
                } else {
                    guard let remoteURL = URL(string: streamUrl) else {
                        phase = .failed("无效的视频流地址")
                        return
                    }
                    let cacheKey = (ext == "m3u8") ? nil : "anime:\(payload.bgmId):\(payload.episodeId):\(StreamingStreamCache.hashKey(streamUrl))"
                    registered = try proxyServer.registerRemote(
                        domainId: "anime",
                        url: remoteURL,
                        headers: headers,
                        cacheKey: cacheKey,
                        preferredExtension: ext,
                        contentType: contentType
                    )
                }
                guard sessionId == activeSessionId else { return }
                currentProxyMediaId = registered.mediaId
                currentProxyFileExtension = registered.fileExtension
                phase = .loading
                attachPlayerItem(url: registered.url, sessionId: sessionId)
            } catch {
                guard sessionId == activeSessionId else { return }
                phase = .failed(error.localizedDescription)
            }
        }
    }

    private func lookupCompletedOfflineItem(for payload: AnimePlaybackLaunchPayload) -> StoredOfflineItem? {
        if let explicitId = payload.offlineItemId, !explicitId.isEmpty,
           let raw = facade.findOfflineItemJson(id: explicitId),
           let data = raw.data(using: .utf8),
           let item = try? JSONDecoder().decode(StoredOfflineItem.self, from: data),
           item.state == "COMPLETED" {
            return item
        }
        let derivedId = AnimeOfflineManager.itemId(bgmId: payload.bgmId, episodeId: payload.episodeId)
        if let raw = facade.findOfflineItemJson(id: derivedId),
           let data = raw.data(using: .utf8),
           let item = try? JSONDecoder().decode(StoredOfflineItem.self, from: data),
           item.state == "COMPLETED" {
            return item
        }
        return nil
    }

    private func attachPlayerItem(
        url: URL,
        sessionId: UInt64,
        overrideResumeMs: Int64? = nil,
        autoPlay: Bool = true
    ) {
        clearItemObservers()
        let item = AVPlayerItem(url: url)

        let savedRecord = currentPayload.flatMap { facade.libraryStore.getRecordForAnime(bgmId: $0.bgmId) }
        let targetResumeMs: Int64?
        if let overrideResumeMs {
            targetResumeMs = overrideResumeMs
        } else if let payload = currentPayload, let saved = savedRecord {
            targetResumeMs = AnimePlaybackPolicy.resolveResumePositionMs(
                savedEpisodeIndex: Int(saved.episodeIndex),
                targetEpisodeIndex: payload.episodeIndex,
                savedPositionMs: saved.positionMs,
                savedDurationMs: saved.durationMs
            )
        } else {
            targetResumeMs = nil
        }

        isPlayerReady = false
        hasPendingResumeSeek = (targetResumeMs != nil)

        itemStatusObservation = item.observe(\.status, options: [.new]) { [weak self] observed, _ in
            let status = observed.status
            let duration = observed.duration
            let error = observed.error
            Task { @MainActor [weak self, weak observed] in
                guard let self, let observed, self.player.currentItem === observed else { return }
                self.handleItemStatusChanged(
                    status: status,
                    duration: duration,
                    error: error,
                    sessionId: sessionId,
                    resumeTargetMs: targetResumeMs,
                    autoPlay: autoPlay
                )
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self, weak item] _ in
            Task { @MainActor [weak self, weak item] in
                guard let self, let item, self.player.currentItem === item,
                      self.activeSessionId == sessionId else { return }
                self.isPlaying = false
                self.phase = .paused
                self.persistProgressIfEligible(force: true)
                self.updateAnimeNowPlayingInfo(isPlaying: false)
            }
        }

        player.defaultRate = selectedSpeed
        player.replaceCurrentItem(with: item)
    }

    private func handleItemStatusChanged(
        status: AVPlayerItem.Status,
        duration: CMTime,
        error: Error?,
        sessionId: UInt64,
        resumeTargetMs: Int64?,
        autoPlay: Bool
    ) {
        guard sessionId == activeSessionId else { return }
        switch status {
        case .readyToPlay:
            isPlayerReady = true
            let durSec = CMTimeGetSeconds(duration)
            if durSec.isFinite && durSec > 0 {
                durationMs = Int64(durSec * 1000)
            }
            let boundedResumeMs: Int64? = {
                guard let resumeMs = resumeTargetMs, hasPendingResumeSeek else { return nil }
                if durationMs > 0 && resumeMs >= max(durationMs - 1_000, 0) {
                    return nil
                }
                return resumeMs
            }()
            if let resumeMs = boundedResumeMs, let item = player.currentItem {
                seekGeneration &+= 1
                let generation = seekGeneration
                let target = CMTime(value: resumeMs, timescale: 1000)
                player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] finished in
                    Task { @MainActor [weak self, weak item] in
                        guard let self, let item, self.player.currentItem === item,
                              self.activeSessionId == sessionId, self.seekGeneration == generation else { return }
                        guard finished else {
                            self.phase = .failed("无法恢复播放进度，请重试或切换线路")
                            return
                        }
                        self.positionMs = self.currentPositionMs() ?? resumeMs
                        self.hasPendingResumeSeek = false
                        if autoPlay {
                            self.play()
                        } else {
                            self.phase = .paused
                            self.updateAnimeNowPlayingInfo(isPlaying: false)
                        }
                    }
                }
            } else {
                hasPendingResumeSeek = false
                if autoPlay {
                    play()
                } else {
                    phase = .paused
                    updateAnimeNowPlayingInfo(isPlaying: false)
                }
            }

        case .failed:
            isPlayerReady = false
            isPlaying = false
            let nsErr = (error as NSError?)
            let underlying = (nsErr?.userInfo[NSUnderlyingErrorKey] as? NSError)?.code
            let message = AnimePlaybackPolicy.classifyPlaybackError(
                domain: nsErr?.domain ?? "",
                code: nsErr?.code ?? -1,
                underlyingCode: underlying
            )
            if nsErr?.domain == "AVFoundationErrorDomain" && (nsErr?.code == -11828 || underlying == -12847) {
                phase = .unsupportedFormat(message)
            } else {
                phase = .failed(message)
            }
            updateAnimeNowPlayingInfo(isPlaying: false)

        default:
            break
        }
    }

    private func installPeriodicTimeObserver() {
        let interval = CMTime(value: 500, timescale: 1000)
        timeObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.currentPayload != nil, let position = self.currentPositionMs() else { return }
                self.positionMs = position
                if let dur = self.player.currentItem?.duration {
                    let durSec = CMTimeGetSeconds(dur)
                    if durSec.isFinite && durSec > 0 {
                        self.durationMs = Int64(durSec * 1000)
                    }
                }
                self.persistProgressIfEligible(force: false)
            }
        }
    }

    private func clearItemObservers() {
        seekGeneration &+= 1
        itemStatusObservation = nil
        timeControlObservation = nil
        if let obs = endObserver {
            NotificationCenter.default.removeObserver(obs)
            endObserver = nil
        }
    }

    // Scheduled time callbacks can describe the previous item or the moment before a seek.
    // Sample the current item again when saving, including an immediate dismissal while paused.
    private func currentPositionMs() -> Int64? {
        guard let item = player.currentItem, item.status == .readyToPlay else { return nil }
        let time = CMTimeConvertScale(player.currentTime(), timescale: 1000, method: .default)
        guard time.isNumeric, time.value >= 0 else { return nil }
        return time.value
    }

    private func persistProgressIfEligible(force: Bool) {
        guard let payload = currentPayload, let position = currentPositionMs() else { return }
        guard AnimePlaybackPolicy.shouldPersistWatchProgress(
            isPlayerReady: isPlayerReady,
            hasPendingResumeSeek: hasPendingResumeSeek,
            positionMs: position
        ) else {
            return
        }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        if !force && (nowMs - lastPersistedProgressEpochMs < 10_000) {
            return
        }
        lastPersistedProgressEpochMs = nowMs
        positionMs = position
        facade.libraryStore.recordWatchProgress(
            bgmId: payload.bgmId,
            title: payload.animeTitle,
            coverUrl: payload.coverUrl,
            episodeIndex: Int32(payload.episodeIndex),
            episodeTitle: payload.episodeTitle,
            positionMs: position,
            durationMs: durationMs,
            ruleName: payload.ruleName,
            detailUrl: payload.detailUrl,
            roadIndex: Int32(payload.roadIndex)
        )
    }

    private func configureVideoAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback, options: [])
        try? session.setActive(true)
    }

    private func installExclusiveRemoteCommands() {
        let handlers = MediaRemoteCommandHandlers(
            play: { [weak self] in
                Task { @MainActor [weak self] in self?.play() }
                return .success
            },
            pause: { [weak self] in
                Task { @MainActor [weak self] in self?.pause() }
                return .success
            },
            togglePlayPause: { [weak self] in
                Task { @MainActor [weak self] in self?.togglePlayPause() }
                return .success
            },
            nextTrack: { [weak self] in
                Task { @MainActor [weak self] in self?.advanceEpisode(delta: 1) }
                return .success
            },
            previousTrack: { [weak self] in
                Task { @MainActor [weak self] in self?.advanceEpisode(delta: -1) }
                return .success
            },
            changePlaybackPosition: { [weak self] posSeconds in
                Task { @MainActor [weak self] in self?.seek(toMs: Int64(posSeconds * 1000)) }
                return .success
            }
        )
        remoteCommandRouter.setExclusiveHandlers(handlers)
    }

    private func advanceEpisode(delta: Int) {
        guard let current = currentPayload,
              current.roads.indices.contains(current.roadIndex) else { return }
        let episodes = current.roads[current.roadIndex].episodes
        guard let idx = episodes.firstIndex(where: { $0.id == current.episodeId || $0.episodeIndex == current.episodeIndex }) else {
            return
        }
        let target = idx + delta
        guard episodes.indices.contains(target) else { return }
        switchEpisode(episodes[target], roadIndex: current.roadIndex)
    }

    private func updateAnimeNowPlayingInfo(isPlaying: Bool) {
        guard let payload = currentPayload, activeFocusOwnerId != nil else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: "\(payload.animeTitle) · \(payload.episodeTitle)",
            MPMediaItemPropertyArtist: payload.animeTitle,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(positionMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? Double(selectedSpeed) : 0.0,
        ]
        if durationMs > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = Double(durationMs) / 1000.0
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}

/// Breaks any retain cycle between `AVPictureInPictureController.delegate` and `AnimePlayerController`.
private final class PiPDelegateProxy: NSObject, AVPictureInPictureControllerDelegate {
    weak var owner: AnimePlayerController?

    func pictureInPictureControllerWillStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor [weak self] in self?.owner?.handlePiPWillStart() }
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor [weak self] in self?.owner?.handlePiPDidStart() }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        Task { @MainActor [weak self] in
            if let owner = self?.owner {
                owner.handlePiPRestoreUI(completionHandler: completionHandler)
            } else {
                completionHandler(false)
            }
        }
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor [weak self] in self?.owner?.handlePiPDidStop() }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        Task { @MainActor [weak self] in self?.owner?.handlePiPFailedToStart(error: error) }
    }
}
