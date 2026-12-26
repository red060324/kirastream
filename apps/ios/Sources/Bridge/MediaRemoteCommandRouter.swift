import Foundation
import MediaPlayer

/// Remote command handler closures registered by a media owner (music or exclusive foreground video).
public struct MediaRemoteCommandHandlers {
    public let play: () -> MPRemoteCommandHandlerStatus
    public let pause: () -> MPRemoteCommandHandlerStatus
    public let togglePlayPause: () -> MPRemoteCommandHandlerStatus
    public let nextTrack: () -> MPRemoteCommandHandlerStatus
    public let previousTrack: () -> MPRemoteCommandHandlerStatus
    public let changePlaybackPosition: (_ positionSeconds: Double) -> MPRemoteCommandHandlerStatus

    public init(
        play: @escaping () -> MPRemoteCommandHandlerStatus,
        pause: @escaping () -> MPRemoteCommandHandlerStatus,
        togglePlayPause: @escaping () -> MPRemoteCommandHandlerStatus,
        nextTrack: @escaping () -> MPRemoteCommandHandlerStatus,
        previousTrack: @escaping () -> MPRemoteCommandHandlerStatus,
        changePlaybackPosition: @escaping (_ positionSeconds: Double) -> MPRemoteCommandHandlerStatus
    ) {
        self.play = play
        self.pause = pause
        self.togglePlayPause = togglePlayPause
        self.nextTrack = nextTrack
        self.previousTrack = previousTrack
        self.changePlaybackPosition = changePlaybackPosition
    }
}

/// Process-level single `MPRemoteCommandCenter.shared()` router.
///
/// Guarantees:
/// - Registers all 6 lock-screen / control-center commands once and stores every opaque target token.
/// - Explicitly calls `removeTarget(_:)` on all 6 commands in `teardown()` and `deinit` so
///   multiple containers or test cases never accumulate leaked global command targets.
/// - Dispatches strictly by `isExclusiveForegroundActive()`:
///   - When exclusive foreground (anime video / PiP) is active, routes ONLY to `exclusiveHandler`
///     (never invokes `musicHandler`).
///   - Otherwise routes to `musicHandler`.
public final class MediaRemoteCommandRouter {
    private let commandCenter: MPRemoteCommandCenter
    private let isExclusiveForegroundActive: () -> Bool
    private let lock = NSLock()

    private var musicHandlers: MediaRemoteCommandHandlers?
    private var exclusiveHandlers: MediaRemoteCommandHandlers?

    private var playTarget: Any?
    private var pauseTarget: Any?
    private var toggleTarget: Any?
    private var nextTarget: Any?
    private var previousTarget: Any?
    private var positionTarget: Any?
    private var isInstalled: Bool = false

    public init(
        commandCenter: MPRemoteCommandCenter = .shared(),
        isExclusiveForegroundActive: @escaping () -> Bool
    ) {
        self.commandCenter = commandCenter
        self.isExclusiveForegroundActive = isExclusiveForegroundActive
        installTargets()
    }

    deinit {
        teardown()
    }

    public func setMusicHandlers(_ handlers: MediaRemoteCommandHandlers?) {
        lock.lock()
        musicHandlers = handlers
        lock.unlock()
    }

    public func setExclusiveHandlers(_ handlers: MediaRemoteCommandHandlers?) {
        lock.lock()
        exclusiveHandlers = handlers
        lock.unlock()
    }

    /// Removes all registered `MPRemoteCommandCenter` targets cleanly. Safe to call multiple times.
    public func teardown() {
        lock.lock()
        let wasInstalled = isInstalled
        let tPlay = playTarget
        let tPause = pauseTarget
        let tToggle = toggleTarget
        let tNext = nextTarget
        let tPrev = previousTarget
        let tPos = positionTarget
        isInstalled = false
        playTarget = nil
        pauseTarget = nil
        toggleTarget = nil
        nextTarget = nil
        previousTarget = nil
        positionTarget = nil
        musicHandlers = nil
        exclusiveHandlers = nil
        lock.unlock()

        guard wasInstalled else { return }
        if let tPlay { commandCenter.playCommand.removeTarget(tPlay) }
        if let tPause { commandCenter.pauseCommand.removeTarget(tPause) }
        if let tToggle { commandCenter.togglePlayPauseCommand.removeTarget(tToggle) }
        if let tNext { commandCenter.nextTrackCommand.removeTarget(tNext) }
        if let tPrev { commandCenter.previousTrackCommand.removeTarget(tPrev) }
        if let tPos { commandCenter.changePlaybackPositionCommand.removeTarget(tPos) }
    }

    // MARK: - Deterministic Command Dispatch (invoked by MPRemoteCommandCenter & unit tests)

    @discardableResult
    public func dispatchPlay() -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.play()
    }

    @discardableResult
    public func dispatchPause() -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.pause()
    }

    @discardableResult
    public func dispatchTogglePlayPause() -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.togglePlayPause()
    }

    @discardableResult
    public func dispatchNextTrack() -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.nextTrack()
    }

    @discardableResult
    public func dispatchPreviousTrack() -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.previousTrack()
    }

    @discardableResult
    public func dispatchChangePlaybackPosition(positionSeconds: Double) -> MPRemoteCommandHandlerStatus {
        guard let target = activeHandlers() else { return .commandFailed }
        return target.changePlaybackPosition(positionSeconds)
    }

    // MARK: - Private

    private func activeHandlers() -> MediaRemoteCommandHandlers? {
        let exclusive = isExclusiveForegroundActive()
        lock.lock()
        defer { lock.unlock() }
        return exclusive ? exclusiveHandlers : musicHandlers
    }

    private func installTargets() {
        lock.lock()
        if isInstalled {
            lock.unlock()
            return
        }
        isInstalled = true

        commandCenter.playCommand.isEnabled = true
        playTarget = commandCenter.playCommand.addTarget { [weak self] _ in
            self?.dispatchPlay() ?? .commandFailed
        }

        commandCenter.pauseCommand.isEnabled = true
        pauseTarget = commandCenter.pauseCommand.addTarget { [weak self] _ in
            self?.dispatchPause() ?? .commandFailed
        }

        commandCenter.togglePlayPauseCommand.isEnabled = true
        toggleTarget = commandCenter.togglePlayPauseCommand.addTarget { [weak self] _ in
            self?.dispatchTogglePlayPause() ?? .commandFailed
        }

        commandCenter.nextTrackCommand.isEnabled = true
        nextTarget = commandCenter.nextTrackCommand.addTarget { [weak self] _ in
            self?.dispatchNextTrack() ?? .commandFailed
        }

        commandCenter.previousTrackCommand.isEnabled = true
        previousTarget = commandCenter.previousTrackCommand.addTarget { [weak self] _ in
            self?.dispatchPreviousTrack() ?? .commandFailed
        }

        commandCenter.changePlaybackPositionCommand.isEnabled = true
        positionTarget = commandCenter.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else {
                return .commandFailed
            }
            return self?.dispatchChangePlaybackPosition(positionSeconds: posEvent.positionTime) ?? .commandFailed
        }
        lock.unlock()
    }
}
