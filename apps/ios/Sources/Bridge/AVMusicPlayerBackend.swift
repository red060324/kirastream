import AVFoundation
import Foundation
import KiraIOSCore
import KiraStreamKit
import MediaPlayer
import UIKit

/// Native iOS `AVPlayer` backend implementing `:core-music` `MusicPlayerBackend`:
/// - `AVAudioSession(.playback)` background playback + 3-state interruption recovery matrix + headphone disconnect pause
/// - `MPNowPlayingInfoCenter` (cleared to `nil` on `stopAndClear`) & `MPRemoteCommandCenter` (blocked during exclusive focus)
/// - `isOfflineLocalFile == true` uses `URL(fileURLWithPath:)` directly, completely bypassing `ProgressiveAssetResourceLoader` & online cache
/// - `currentPositionMs()` / `currentDurationMs()` return lock-protected cached values from periodic observer (zero main-queue sync blocking)
/// - `REPEAT_ONE` chains `seek(to: .zero)` with `play()` inside `completionHandler`
public final class AVMusicPlayerBackend: NSObject, MusicPlayerBackend {
    private let player: AVPlayer
    private let streamCache: LruDiskCache?
    private let imageCache: SharedMemoryImageCache?
    private let isExclusiveForegroundActive: () -> Bool
    private let remoteCommandRouter: MediaRemoteCommandRouter
    private let ownsRemoteCommandRouter: Bool

    private weak var controller: MusicPlaybackController?
    private var activeLoader: ProgressiveAssetResourceLoader?
    private var timeObserverToken: Any?
    private var itemStatusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    private var routeChangeObserver: NSObjectProtocol?

    private let stateLock = NSLock()
    private var cachedPositionMs: Int64 = 0
    private var cachedDurationMs: Int64 = 0
    private var currentTrack: AudioTrack?
    private var isSeekInFlight: Bool = false
    private var pendingPlayAfterSeek: Bool = false
    private var wasPlayingBeforeInterruption: Bool = false
    private var currentIsPlaying: Bool = false
    private var artworkTask: Task<Void, Never>?

    private var _remoteCommandInvocationCount: Int = 0
    /// Exposed for unit-test verification (`V-13.a` / `V-14.a`).
    public private(set) var lastPlayedURL: URL?
    public private(set) var lastUsedResourceLoader: Bool = false
    public var remoteCommandInvocationCount: Int { withStateLock { _remoteCommandInvocationCount } }
    public var isBackendPlaying: Bool { withStateLock { currentIsPlaying } }

    public init(
        streamCache: LruDiskCache?,
        imageCache: SharedMemoryImageCache?,
        remoteCommandRouter: MediaRemoteCommandRouter? = nil,
        isExclusiveForegroundActive: @escaping () -> Bool
    ) {
        self.player = AVPlayer()
        self.streamCache = streamCache
        self.imageCache = imageCache
        self.isExclusiveForegroundActive = isExclusiveForegroundActive
        if let sharedRouter = remoteCommandRouter {
            self.remoteCommandRouter = sharedRouter
            self.ownsRemoteCommandRouter = false
        } else {
            self.remoteCommandRouter = MediaRemoteCommandRouter(isExclusiveForegroundActive: isExclusiveForegroundActive)
            self.ownsRemoteCommandRouter = true
        }
        super.init()
        configureAudioSession()
        installObservers()
        installRemoteCommands()
    }

    deinit {
        artworkTask?.cancel()
        if ownsRemoteCommandRouter {
            remoteCommandRouter.teardown()
        } else {
            remoteCommandRouter.setMusicHandlers(nil)
        }
        if let token = timeObserverToken {
            player.removeTimeObserver(token)
        }
        if let obs = endObserver { NotificationCenter.default.removeObserver(obs) }
        if let obs = interruptionObserver { NotificationCenter.default.removeObserver(obs) }
        if let obs = routeChangeObserver { NotificationCenter.default.removeObserver(obs) }
        activeLoader?.invalidateAndCancelAll()
    }

    public func attach(controller: MusicPlaybackController) {
        self.controller = controller
    }

    // MARK: - MusicPlayerBackend

    public func playMedia(
        track: AudioTrack,
        uri: String,
        headers: [String: String],
        customCacheKey: String?,
        isOfflineLocalFile: Bool,
        startPositionMs: Int64
    ) {
        DispatchQueue.main.async { [weak self] in
            self?.playMediaOnMain(
                track: track,
                uri: uri,
                headers: headers,
                customCacheKey: customCacheKey,
                isOfflineLocalFile: isOfflineLocalFile,
                startPositionMs: startPositionMs
            )
        }
    }

    public func setPlayWhenReady(play: Bool) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            if play && self.isExclusiveForegroundActive() {
                self.player.pause()
                self.updateIsPlayingFlag(false)
                self.updateNowPlayingPlaybackRate(0.0)
                return
            }
            if play {
                self.activateAudioSession()
                let seeking = self.withStateLock { () -> Bool in
                    if self.isSeekInFlight {
                        self.pendingPlayAfterSeek = true
                        return true
                    }
                    return false
                }
                if !seeking {
                    self.player.play()
                    self.updateIsPlayingFlag(true)
                    self.updateNowPlayingPlaybackRate(1.0)
                }
            } else {
                self.withStateLock { self.pendingPlayAfterSeek = false }
                self.player.pause()
                self.updateIsPlayingFlag(false)
                self.updateNowPlayingPlaybackRate(0.0)
            }
        }
    }

    public func seekTo(positionMs: Int64) {
        let clamped = max(positionMs, 0)
        withStateLock {
            cachedPositionMs = clamped
            isSeekInFlight = true
        }
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            let target = CMTime(value: clamped, timescale: 1000)
            self.player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
                guard let self else { return }
                let shouldResume = self.withStateLock { () -> Bool in
                    self.isSeekInFlight = false
                    let p = self.pendingPlayAfterSeek
                    self.pendingPlayAfterSeek = false
                    return p
                }
                if finished && shouldResume && !self.isExclusiveForegroundActive() {
                    self.player.play()
                    self.updateIsPlayingFlag(true)
                    self.updateNowPlayingPlaybackRate(1.0)
                }
                self.updateNowPlayingElapsed(clamped)
            }
        }
    }

    public func stopAndClear() {
        artworkTask?.cancel()
        artworkTask = nil
        withStateLock {
            cachedPositionMs = 0
            cachedDurationMs = 0
            currentTrack = nil
            isSeekInFlight = false
            pendingPlayAfterSeek = false
            wasPlayingBeforeInterruption = false
            currentIsPlaying = false
        }
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.player.pause()
            self.player.replaceCurrentItem(with: nil)
            self.activeLoader?.invalidateAndCancelAll()
            self.activeLoader = nil
            self.itemStatusObservation = nil
            if !self.isExclusiveForegroundActive() {
                MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            }
        }
    }

    /// Lock-protected non-blocking read of periodic-observer cached playback position.
    public func currentPositionMs() -> Int64 {
        withStateLock { cachedPositionMs }
    }

    /// Lock-protected non-blocking read of periodic-observer cached track duration.
    public func currentDurationMs() -> Int64 {
        withStateLock { cachedDurationMs }
    }

    // MARK: - Interruption & Route Change Handling (also unit-testable directly)

    public func handleAudioInterruption(type: AVAudioSession.InterruptionType, options: AVAudioSession.InterruptionOptions) {
        switch type {
        case .began:
            let wasPlaying = withStateLock { () -> Bool in
                let prev = currentIsPlaying || player.rate > 0
                wasPlayingBeforeInterruption = prev
                currentIsPlaying = false
                return prev
            }
            if wasPlaying {
                player.pause()
                controller?.onBackendIsPlayingChanged(isPlaying: false)
                updateNowPlayingPlaybackRate(0.0)
            }
        case .ended:
            let shouldAutoResume = withStateLock { () -> Bool in
                let prev = wasPlayingBeforeInterruption
                wasPlayingBeforeInterruption = false
                return prev
            }
            if shouldAutoResume && options.contains(.shouldResume) && !isExclusiveForegroundActive() {
                activateAudioSession()
                player.play()
                updateIsPlayingFlag(true)
                controller?.onBackendIsPlayingChanged(isPlaying: true)
                updateNowPlayingPlaybackRate(1.0)
            }
        @unknown default:
            break
        }
    }

    public func handleRouteChange(reason: AVAudioSession.RouteChangeReason) {
        if reason == .oldDeviceUnavailable {
            player.pause()
            updateIsPlayingFlag(false)
            controller?.onBackendIsPlayingChanged(isPlaying: false)
            updateNowPlayingPlaybackRate(0.0)
        }
    }

    public func handleRemotePlayCommand() -> MPRemoteCommandHandlerStatus {
        guard !isExclusiveForegroundActive() else {
            return .commandFailed
        }
        guard let controller else { return .noActionableNowPlayingItem }
        recordRemoteInvocation()
        return controller.resume() ? .success : .commandFailed
    }

    private func recordRemoteInvocation() {
        withStateLock { _remoteCommandInvocationCount += 1 }
    }

    // MARK: - Internal Implementation

    private func playMediaOnMain(
        track: AudioTrack,
        uri: String,
        headers: [String: String],
        customCacheKey: String?,
        isOfflineLocalFile: Bool,
        startPositionMs: Int64
    ) {
        activeLoader?.invalidateAndCancelAll()
        activeLoader = nil
        itemStatusObservation = nil

        let asset: AVURLAsset
        if isOfflineLocalFile {
            // Strictly construct local file URL via URL(fileURLWithPath:), bypassing online cache & resource loader!
            let localUrl: URL
            if uri.hasPrefix("file://"), let parsed = URL(string: uri) {
                localUrl = parsed
            } else {
                localUrl = URL(fileURLWithPath: uri)
            }
            lastPlayedURL = localUrl
            lastUsedResourceLoader = false
            asset = AVURLAsset(url: localUrl)
        } else {
            let format = ProgressiveAudioPolicy.inspectFormat(urlString: uri)
            switch format {
            case .unsupported(_, let userMessage):
                controller?.onBackendError(message: userMessage)
                return
            case .supported(let uti, _):
                guard let customUrl = ProgressiveAudioPolicy.rewriteToCustomScheme(uri) else {
                    controller?.onBackendError(message: "无效的音频流地址")
                    return
                }
                let loader = ProgressiveAssetResourceLoader(
                    headers: headers,
                    cacheKey: customCacheKey,
                    streamCache: streamCache,
                    uti: uti
                )
                asset = AVURLAsset(url: customUrl)
                asset.resourceLoader.setDelegate(loader, queue: loader.loaderQueue)
                activeLoader = loader
                lastPlayedURL = customUrl
                lastUsedResourceLoader = true
            }
        }

        let item = AVPlayerItem(asset: asset)
        withStateLock {
            currentTrack = track
            cachedPositionMs = max(startPositionMs, 0)
            cachedDurationMs = max(track.durationMs, 0)
            isSeekInFlight = false
            pendingPlayAfterSeek = false
        }

        itemStatusObservation = item.observe(\.status, options: [.new]) { [weak self] observed, _ in
            guard let self else { return }
            switch observed.status {
            case .failed:
                let msg = observed.error?.localizedDescription ?? "音频播放失败"
                self.updateIsPlayingFlag(false)
                self.controller?.onBackendError(message: msg)
            case .readyToPlay:
                let durSec = CMTimeGetSeconds(observed.duration)
                let durMs: Int64 = (durSec.isFinite && durSec > 0) ? Int64(durSec * 1000) : self.withStateLock { self.cachedDurationMs }
                self.withStateLock { self.cachedDurationMs = durMs }
                self.controller?.onBackendPlaybackStateChanged(isBuffering: false, ended: false, durationMs: durMs)
                self.updateNowPlayingMetadata(track: track, durationMs: durMs, elapsedMs: self.currentPositionMs(), isPlaying: !self.isExclusiveForegroundActive())
            default:
                break
            }
        }

        if let prevEnd = endObserver {
            NotificationCenter.default.removeObserver(prevEnd)
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            let dur = self.currentDurationMs()
            self.updateIsPlayingFlag(false)
            self.controller?.onBackendPlaybackStateChanged(isBuffering: false, ended: true, durationMs: dur)
        }

        activateAudioSession()
        player.replaceCurrentItem(with: item)
        if startPositionMs > 0 {
            let target = CMTime(value: startPositionMs, timescale: 1000)
            withStateLock {
                isSeekInFlight = true
                pendingPlayAfterSeek = !isExclusiveForegroundActive()
            }
            player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
                guard let self else { return }
                let playNow = self.withStateLock { () -> Bool in
                    self.isSeekInFlight = false
                    let p = self.pendingPlayAfterSeek
                    self.pendingPlayAfterSeek = false
                    return p
                }
                if playNow && !self.isExclusiveForegroundActive() {
                    self.player.play()
                    self.updateIsPlayingFlag(true)
                    self.updateNowPlayingPlaybackRate(1.0)
                }
            }
        } else if !isExclusiveForegroundActive() {
            player.play()
            updateIsPlayingFlag(true)
        }

        updateNowPlayingMetadata(
            track: track,
            durationMs: max(track.durationMs, 0),
            elapsedMs: max(startPositionMs, 0),
            isPlaying: !isExclusiveForegroundActive()
        )
    }

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, options: [])
    }

    private func activateAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, options: [])
        try? session.setActive(true)
    }

    private func installObservers() {
        let interval = CMTime(value: 500, timescale: 1000)
        timeObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            guard let self else { return }
            let sec = CMTimeGetSeconds(time)
            if sec.isFinite && sec >= 0 {
                let posMs = Int64(sec * 1000)
                self.withStateLock { self.cachedPositionMs = posMs }
            }
            if let dur = self.player.currentItem?.duration {
                let durSec = CMTimeGetSeconds(dur)
                if durSec.isFinite && durSec > 0 {
                    self.withStateLock { self.cachedDurationMs = Int64(durSec * 1000) }
                }
            }
        }

        timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] p, _ in
            guard let self else { return }
            switch p.timeControlStatus {
            case .waitingToPlayAtSpecifiedRate:
                self.controller?.onBackendPlaybackStateChanged(
                    isBuffering: true,
                    ended: false,
                    durationMs: self.currentDurationMs()
                )
            case .playing:
                self.updateIsPlayingFlag(true)
                self.controller?.onBackendPlaybackStateChanged(
                    isBuffering: false,
                    ended: false,
                    durationMs: self.currentDurationMs()
                )
                self.controller?.onBackendIsPlayingChanged(isPlaying: true)
            case .paused:
                self.updateIsPlayingFlag(false)
                self.controller?.onBackendPlaybackStateChanged(
                    isBuffering: false,
                    ended: false,
                    durationMs: self.currentDurationMs()
                )
            @unknown default:
                break
            }
        }

        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: .main
        ) { [weak self] note in
            guard let self,
                  let info = note.userInfo,
                  let rawType = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType) else { return }
            let rawOpts = info[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            self.handleAudioInterruption(type: type, options: AVAudioSession.InterruptionOptions(rawValue: rawOpts))
        }

        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            queue: .main
        ) { [weak self] note in
            guard let self,
                  let info = note.userInfo,
                  let rawReason = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: rawReason) else { return }
            self.handleRouteChange(reason: reason)
        }
    }

    private func installRemoteCommands() {
        let handlers = MediaRemoteCommandHandlers(
            play: { [weak self] in
                self?.handleRemotePlayCommand() ?? .commandFailed
            },
            pause: { [weak self] in
                guard let self, !self.isExclusiveForegroundActive() else { return .commandFailed }
                guard let controller = self.controller else { return .noActionableNowPlayingItem }
                self.recordRemoteInvocation()
                controller.pause()
                return .success
            },
            togglePlayPause: { [weak self] in
                guard let self, !self.isExclusiveForegroundActive() else { return .commandFailed }
                guard let controller = self.controller else { return .noActionableNowPlayingItem }
                self.recordRemoteInvocation()
                controller.togglePlayPause()
                return .success
            },
            nextTrack: { [weak self] in
                guard let self, !self.isExclusiveForegroundActive() else { return .commandFailed }
                guard let controller = self.controller else { return .noActionableNowPlayingItem }
                self.recordRemoteInvocation()
                controller.skipNext(manual: true)
                return .success
            },
            previousTrack: { [weak self] in
                guard let self, !self.isExclusiveForegroundActive() else { return .commandFailed }
                guard let controller = self.controller else { return .noActionableNowPlayingItem }
                self.recordRemoteInvocation()
                controller.skipPrevious()
                return .success
            },
            changePlaybackPosition: { [weak self] positionSeconds in
                guard let self, !self.isExclusiveForegroundActive() else { return .commandFailed }
                guard let controller = self.controller else { return .noActionableNowPlayingItem }
                self.recordRemoteInvocation()
                controller.seekTo(positionMs: Int64(positionSeconds * 1000))
                return .success
            }
        )
        remoteCommandRouter.setMusicHandlers(handlers)
    }

    private func updateNowPlayingMetadata(track: AudioTrack, durationMs: Int64, elapsedMs: Int64, isPlaying: Bool) {
        guard !isExclusiveForegroundActive() else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyAlbumTitle: track.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(elapsedMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if durationMs > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = Double(durationMs) / 1000.0
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info

        artworkTask?.cancel()
        guard !track.coverUrl.isEmpty, let imageCache else { return }
        let coverUrl = track.coverUrl
        artworkTask = Task { [weak self] in
            guard let img = await imageCache.loadImage(urlString: coverUrl, domainId: "music"),
                  !Task.isCancelled else { return }
            await MainActor.run {
                self?.applyFetchedArtworkToNowPlaying(img, expectedCoverUrl: coverUrl, fallbackInfo: info)
            }
        }
    }

    /// Applies an asynchronously loaded album artwork to `MPNowPlayingInfoCenter` ONLY if
    /// exclusive foreground focus is inactive and the same track is still current.
    @MainActor
    public func applyFetchedArtworkToNowPlaying(
        _ image: UIImage,
        expectedCoverUrl: String,
        fallbackInfo: [String: Any]? = nil
    ) {
        guard !isExclusiveForegroundActive() else { return }
        guard withStateLock({ currentTrack?.coverUrl }) == expectedCoverUrl else { return }
        var updated = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? fallbackInfo ?? [:]
        updated[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = updated
    }

    private func updateNowPlayingPlaybackRate(_ rate: Double) {
        guard !isExclusiveForegroundActive() else { return }
        guard var info = MPNowPlayingInfoCenter.default().nowPlayingInfo else { return }
        info[MPNowPlayingInfoPropertyPlaybackRate] = rate
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = Double(currentPositionMs()) / 1000.0
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func updateNowPlayingElapsed(_ elapsedMs: Int64) {
        guard !isExclusiveForegroundActive() else { return }
        guard var info = MPNowPlayingInfoCenter.default().nowPlayingInfo else { return }
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = Double(elapsedMs) / 1000.0
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func updateIsPlayingFlag(_ value: Bool) {
        withStateLock { currentIsPlaying = value }
    }

    private func withStateLock<T>(_ body: () -> T) -> T {
        stateLock.lock()
        defer { stateLock.unlock() }
        return body()
    }
}
