import AppKit
import Foundation
import MediaPlayer

public typealias KiraRemoteCommandCallback = @convention(c) (Int64, Int32, Int64) -> Void

private final class HandleEntry {
    let id: Int64
    let condition = NSCondition()
    var alive: Bool = true
    var inFlight: Int = 0
    var callback: KiraRemoteCommandCallback?
    var registeredTokens: [(MPRemoteCommand, Any)] = []

    init(id: Int64, callback: KiraRemoteCommandCallback?) {
        self.id = id
        self.callback = callback
    }
}

private final class BridgeRegistry {
    static let shared = BridgeRegistry()

    private let lock = NSLock()
    private var nextId: Int64 = 1
    private var handles: [Int64: HandleEntry] = [:]
    private var activeCount: Int32 = 0
    private var mainThreadDispatchCount: Int64 = 0

    func pingMainThreadAsync() -> Int64 {
        let block = {
            if Thread.isMainThread {
                self.lock.lock()
                self.mainThreadDispatchCount += 1
                self.lock.unlock()
            }
        }
        if Thread.isMainThread {
            block()
        } else {
            DispatchQueue.main.async(execute: block)
        }
        lock.lock()
        let snapshot = mainThreadDispatchCount
        lock.unlock()
        return snapshot
    }

    func activeHandleCount() -> Int32 {
        lock.lock()
        let count = activeCount
        lock.unlock()
        return count
    }

    func create(callback: KiraRemoteCommandCallback?) -> Int64 {
        lock.lock()
        let id = nextId
        nextId += 1
        let entry = HandleEntry(id: id, callback: callback)
        handles[id] = entry
        activeCount += 1
        lock.unlock()

        DispatchQueue.main.async {
            self.registerRemoteCommandsOnMain(entry: entry)
        }
        return id
    }

    private func registerRemoteCommandsOnMain(entry: HandleEntry) {
        entry.condition.lock()
        let stillAlive = entry.alive
        entry.condition.unlock()
        if !stillAlive { return }

        let center = MPRemoteCommandCenter.shared()
        var tokens: [(MPRemoteCommand, Any)] = []

        func bind(_ cmd: MPRemoteCommand, code: Int32) {
            cmd.isEnabled = true
            let tok = cmd.addTarget { [weak self] _ in
                self?.dispatchCallback(handleId: entry.id, commandCode: code, positionMs: 0)
                return .success
            }
            tokens.append((cmd, tok))
        }

        bind(center.playCommand, code: 1)
        bind(center.pauseCommand, code: 2)
        bind(center.togglePlayPauseCommand, code: 3)
        bind(center.nextTrackCommand, code: 4)
        bind(center.previousTrackCommand, code: 5)

        center.changePlaybackPositionCommand.isEnabled = true
        let seekTok = center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else {
                return .commandFailed
            }
            let posMs = Int64(max(0.0, posEvent.positionTime) * 1000.0)
            self?.dispatchCallback(handleId: entry.id, commandCode: 6, positionMs: posMs)
            return .success
        }
        tokens.append((center.changePlaybackPositionCommand, seekTok))

        entry.condition.lock()
        if entry.alive {
            entry.registeredTokens = tokens
            entry.condition.unlock()
        } else {
            entry.condition.unlock()
            for (cmd, tok) in tokens {
                cmd.removeTarget(tok)
            }
        }
    }

    func dispatchCallback(handleId: Int64, commandCode: Int32, positionMs: Int64) {
        lock.lock()
        guard let entry = handles[handleId] else {
            lock.unlock()
            return
        }
        lock.unlock()

        entry.condition.lock()
        guard entry.alive, let cb = entry.callback else {
            entry.condition.unlock()
            return
        }
        entry.inFlight += 1
        entry.condition.unlock()

        cb(handleId, commandCode, positionMs)

        entry.condition.lock()
        entry.inFlight -= 1
        if entry.inFlight == 0 {
            entry.condition.broadcast()
        }
        entry.condition.unlock()
    }

    func updateMetadata(handleId: Int64, title: String, subtitle: String, album: String, durationSec: Double) {
        lock.lock()
        guard let entry = handles[handleId] else {
            lock.unlock()
            return
        }
        lock.unlock()

        DispatchQueue.main.async {
            entry.condition.lock()
            let alive = entry.alive
            entry.condition.unlock()
            guard alive else { return }

            var info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
            info[MPMediaItemPropertyTitle] = title
            if !subtitle.isEmpty {
                info[MPMediaItemPropertyArtist] = subtitle
            }
            if !album.isEmpty {
                info[MPMediaItemPropertyAlbumTitle] = album
            }
            if durationSec > 0 {
                info[MPMediaItemPropertyPlaybackDuration] = durationSec
            }
            MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        }
    }

    func updatePlaybackState(handleId: Int64, stateCode: Int32, positionSec: Double, durationSec: Double, rate: Double) {
        lock.lock()
        guard let entry = handles[handleId] else {
            lock.unlock()
            return
        }
        lock.unlock()

        DispatchQueue.main.async {
            entry.condition.lock()
            let alive = entry.alive
            entry.condition.unlock()
            guard alive else { return }

            let center = MPNowPlayingInfoCenter.default()
            var info = center.nowPlayingInfo ?? [:]
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = max(0.0, positionSec)
            if durationSec > 0 {
                info[MPMediaItemPropertyPlaybackDuration] = durationSec
            }
            let effectiveRate: Double
            let mpState: MPNowPlayingPlaybackState
            switch stateCode {
            case 1:
                mpState = .playing
                effectiveRate = rate > 0 ? rate : 1.0
            case 2:
                mpState = .paused
                effectiveRate = 0.0
            default:
                mpState = .stopped
                effectiveRate = 0.0
            }
            info[MPNowPlayingInfoPropertyPlaybackRate] = effectiveRate
            center.nowPlayingInfo = info
            center.playbackState = mpState
        }
    }

    func clearNowPlaying(flushTimeoutMs: Int32) {
        let clampedMs = min(max(0, Int(flushTimeoutMs)), 100)
        if Thread.isMainThread {
            let center = MPNowPlayingInfoCenter.default()
            center.nowPlayingInfo = nil
            center.playbackState = .stopped
            return
        }
        let sem = clampedMs > 0 ? DispatchSemaphore(value: 0) : nil
        DispatchQueue.main.async {
            let center = MPNowPlayingInfoCenter.default()
            center.nowPlayingInfo = nil
            center.playbackState = .stopped
            sem?.signal()
        }
        if let sem = sem {
            _ = sem.wait(timeout: .now() + .milliseconds(clampedMs))
        }
    }

    func destroy(handleId: Int64) {
        lock.lock()
        guard let entry = handles.removeValue(forKey: handleId) else {
            lock.unlock()
            return
        }
        activeCount = max(0, activeCount - 1)
        lock.unlock()

        // Mark handle dead and drain all in-flight callbacks before returning so JNI can DeleteGlobalRef safely.
        entry.condition.lock()
        entry.alive = false
        entry.callback = nil
        let tokensToRemove = entry.registeredTokens
        entry.registeredTokens = []
        while entry.inFlight > 0 {
            entry.condition.wait()
        }
        entry.condition.unlock()

        if !tokensToRemove.isEmpty {
            DispatchQueue.main.async {
                for (cmd, tok) in tokensToRemove {
                    cmd.removeTarget(tok)
                }
            }
        }
    }
}

@_cdecl("kira_macos_bridge_version")
public func kira_macos_bridge_version() -> Int32 {
    return 1
}

@_cdecl("kira_macos_appkit_ping_async")
public func kira_macos_appkit_ping_async() -> Int64 {
    return BridgeRegistry.shared.pingMainThreadAsync()
}

@_cdecl("kira_macos_active_handle_count")
public func kira_macos_active_handle_count() -> Int32 {
    return BridgeRegistry.shared.activeHandleCount()
}

@_cdecl("kira_nowplaying_create")
public func kira_nowplaying_create(_ callback: KiraRemoteCommandCallback?) -> Int64 {
    return BridgeRegistry.shared.create(callback: callback)
}

@_cdecl("kira_nowplaying_update_metadata")
public func kira_nowplaying_update_metadata(
    _ handleId: Int64,
    _ titlePtr: UnsafePointer<CChar>?,
    _ subtitlePtr: UnsafePointer<CChar>?,
    _ albumPtr: UnsafePointer<CChar>?,
    _ durationSec: Double
) {
    let title = titlePtr.map { String(cString: $0) } ?? ""
    let subtitle = subtitlePtr.map { String(cString: $0) } ?? ""
    let album = albumPtr.map { String(cString: $0) } ?? ""
    BridgeRegistry.shared.updateMetadata(
        handleId: handleId,
        title: title,
        subtitle: subtitle,
        album: album,
        durationSec: durationSec
    )
}

@_cdecl("kira_nowplaying_update_state")
public func kira_nowplaying_update_state(
    _ handleId: Int64,
    _ stateCode: Int32,
    _ positionSec: Double,
    _ durationSec: Double,
    _ rate: Double
) {
    BridgeRegistry.shared.updatePlaybackState(
        handleId: handleId,
        stateCode: stateCode,
        positionSec: positionSec,
        durationSec: durationSec,
        rate: rate
    )
}

@_cdecl("kira_nowplaying_clear")
public func kira_nowplaying_clear(_ flushTimeoutMs: Int32) {
    BridgeRegistry.shared.clearNowPlaying(flushTimeoutMs: flushTimeoutMs)
}

@_cdecl("kira_nowplaying_dispatch_command")
public func kira_nowplaying_dispatch_command(_ handleId: Int64, _ commandCode: Int32, _ positionMs: Int64) {
    BridgeRegistry.shared.dispatchCallback(handleId: handleId, commandCode: commandCode, positionMs: positionMs)
}

@_cdecl("kira_nowplaying_destroy")
public func kira_nowplaying_destroy(_ handleId: Int64) {
    BridgeRegistry.shared.destroy(handleId: handleId)
}

// AWT's GraphicsDevice.fullScreenWindow does not track a green-button Space.
// Own observers on AppKit's main queue. The JVM only samples the last small value.
private final class WindowChromeState {
    static let shared = WindowChromeState()
    private var tokens: [NSObjectProtocol] = []
    private weak var window: NSWindow?
    private let lock = NSLock()
    private var lastValue: Int32 = 0

    func read() -> Int32 {
        lock.lock()
        defer { lock.unlock() }
        return lastValue
    }

    private func publish(_ value: Int32) {
        lock.lock()
        lastValue = value
        lock.unlock()
    }

    private func update(_ candidate: NSWindow) {
        if window == nil {
            guard candidate.title == "KiraStream", !(candidate is NSPanel) else { return }
            window = candidate
        }
        guard candidate === window else { return }
        if candidate.styleMask.contains(.fullScreen) {
            publish(2)
        } else if candidate.styleMask.contains(.fullSizeContentView) &&
                    candidate.titleVisibility == .hidden && candidate.titlebarAppearsTransparent {
            publish(1)
        } else {
            publish(0)
        }
    }

    func start() {
        stop()
        let center = NotificationCenter.default
        for name in [NSWindow.didBecomeMainNotification, NSWindow.didResizeNotification,
                     NSWindow.didEnterFullScreenNotification, NSWindow.didExitFullScreenNotification] {
            tokens.append(center.addObserver(forName: name, object: nil, queue: .main) { [weak self] note in
                if let win = note.object as? NSWindow { self?.update(win) }
            })
        }
        NSApp.windows.forEach(update)
    }

    func stop() {
        tokens.forEach { NotificationCenter.default.removeObserver($0) }
        tokens.removeAll()
        window = nil
        publish(0)
    }
}

@_cdecl("kira_chrome_start")
public func kira_chrome_start() {
    DispatchQueue.main.async { WindowChromeState.shared.start() }
}

@_cdecl("kira_chrome_state")
public func kira_chrome_state() -> Int32 {
    WindowChromeState.shared.read()
}

@_cdecl("kira_chrome_stop")
public func kira_chrome_stop() {
    DispatchQueue.main.async { WindowChromeState.shared.stop() }
}
