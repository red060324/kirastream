import AVFoundation
import Foundation
import KiraIOSCore
import KiraStreamKit
import MediaPlayer
import UIKit
import XCTest
@testable import KiraStreamIOS

/// macOS 15 Xcode Simulator XCTest suite executed by `.github/workflows/ci-ios.yml` (`ios-gate`).
/// Verifies Swift <-> KMP (`KiraStreamKit.xcframework`) runtime contracts, AVPlayer/AudioSession
/// policies, dual-domain SharedMemoryImageCache isolation, and Info.plist background audio mode.
@MainActor
final class KiraStreamIOSBridgeTests: XCTestCase {
    private var tempRoot: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("kira_ios_xctest_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        if let tempRoot {
            try? FileManager.default.removeItem(at: tempRoot)
        }
        try super.tearDownWithError()
    }

    private func makeIsolatedContainer() -> KiraIOSContainer {
        let container = KiraIOSContainer(
            appSupportRoot: tempRoot.appendingPathComponent("Support", isDirectory: true),
            cachesRoot: tempRoot.appendingPathComponent("Caches", isDirectory: true),
            userDefaultsSuiteName: "kira.test.\(UUID().uuidString)",
            defaultApiBaseUrl: "https://api.example.com/"
        )
        let store = container.sqliteStore
        addTeardownBlock { store.close() }
        return container
    }

    // MARK: - V-2.a: FlowWatcher main-thread dispatch, cancellation, & reverse store reactivity

    func testFlowWatcher_dispatchesOnMainThread_andStopsImmediatelyOnCancel() async throws {
        let container = makeIsolatedContainer()
        let exp = expectation(description: "Receive 3 settings emissions on main thread")
        exp.expectedFulfillmentCount = 3
        var count = 0
        var allOnMain = true

        let handle = container.facade.watchSettings { _ in
            if !Thread.isMainThread { allOnMain = false }
            count += 1
            if count <= 3 {
                exp.fulfill()
            }
        }

        // Initial emission = 1; trigger 2 more mutations from background queue with spacing to avoid StateFlow conflation
        let settingsStore = container.facade.settingsStore
        await Task.detached {
            try? await Task.sleep(for: .milliseconds(50))
            _ = settingsStore.setApiBaseUrl(raw: "https://one.example.com/")
            try? await Task.sleep(for: .milliseconds(80))
            _ = settingsStore.setApiBaseUrl(raw: "https://two.example.com/")
        }.value

        await fulfillment(of: [exp], timeout: 5.0)
        XCTAssertTrue(allOnMain, "Every FlowWatcher callback must arrive on the main thread")

        // Cancel handle -> 4th mutation MUST produce 0 additional callbacks
        handle.cancel()
        let countAfterCancel = count
        _ = container.facade.settingsStore.setApiBaseUrl(raw: "https://three.example.com/")
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertEqual(count, countAfterCancel, "Cancelled FlowWatcher must emit zero further callbacks")
    }

    // MARK: - V-7.a: Tab context memory & reloadNetworkContainer preserves process singletons

    func testNavigationContextMemory_andReloadNetworkContainerPreservesSingletons() {
        let container = makeIsolatedContainer()

        // Music -> Profile -> Library preserves lastMediaDomain == .music
        container.selectTab(.music)
        XCTAssertEqual(container.lastMediaDomain, .music)
        container.selectTab(.profile)
        XCTAssertEqual(container.lastMediaDomain, .music)
        container.selectTab(.library)
        XCTAssertEqual(container.lastMediaDomain, .music)

        // Reloading network container MUST NOT recreate SQLite, PlaybackController, or MediaFocusCoordinator
        let prevController = container.facade.musicPlaybackController
        let prevFocus = container.facade.mediaFocusCoordinator
        let prevSqlite = container.sqliteStore
        let prevNetwork = container.facade.networkContainer

        container.reloadNetworkContainer(apiBaseUrl: "https://reloaded.example.com/")

        XCTAssertTrue(container.facade.musicPlaybackController === prevController)
        XCTAssertTrue(container.facade.mediaFocusCoordinator === prevFocus)
        XCTAssertTrue(container.sqliteStore === prevSqlite)
        XCTAssertFalse(container.facade.networkContainer === prevNetwork)
        XCTAssertEqual(container.facade.networkContainer.apiBaseUrl, "https://reloaded.example.com/")
    }

    // MARK: - V-10.a: MiniPlayer 1:1 route mapping + paused X clears lock screen

    func testMiniPlayerRouteMapping_andClearSessionClearsLockScreen() {
        let container = makeIsolatedContainer()

        // Playing + dismissed -> CollapsedHandle on anime/music, Hidden on music_player
        XCTAssertEqual(
            container.facade.evaluateMiniPlayerMode(
                route: KiraRoute.animeHub.policyRouteKey,
                hasActiveTrack: true,
                isPlaying: true,
                dismissedWhilePlaying: true,
                isExclusiveForegroundActive: false
            ),
            .collapsedHandle
        )
        XCTAssertEqual(
            container.facade.evaluateMiniPlayerMode(
                route: KiraRoute.musicPlayer.policyRouteKey,
                hasActiveTrack: true,
                isPlaying: true,
                dismissedWhilePlaying: false,
                isExclusiveForegroundActive: false
            ),
            .hidden
        )

        // Paused -> visible ONLY on allowlisted music/library routes, hidden on anime/profile
        XCTAssertEqual(
            container.facade.evaluateMiniPlayerMode(
                route: KiraRoute.musicHub.policyRouteKey,
                hasActiveTrack: true,
                isPlaying: false,
                dismissedWhilePlaying: false,
                isExclusiveForegroundActive: false
            ),
            .pausedPlayAndCloseX
        )
        XCTAssertEqual(
            container.facade.evaluateMiniPlayerMode(
                route: KiraRoute.animeDetail(123).policyRouteKey,
                hasActiveTrack: true,
                isPlaying: false,
                dismissedWhilePlaying: false,
                isExclusiveForegroundActive: false
            ),
            .hidden
        )

        // Calling clearSession() clears MPNowPlayingInfoCenter.nowPlayingInfo to nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [MPMediaItemPropertyTitle: "Test Track"]
        container.facade.musicPlaybackController.clearSession()
        let exp = expectation(description: "Main queue stopAndClear clears nowPlayingInfo")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) {
            exp.fulfill()
        }
        wait(for: [exp], timeout: 2.0)
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo)
    }

    // MARK: - V-11.a: Info.plist UIBackgroundModes = audio, Exclusive Focus & 3-state interruption matrix

    func testInfoPlistHasAudioBackgroundMode_andInterruptionFocusMatrix() {
        let modes = Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String] ?? []
        XCTAssertTrue(modes.contains("audio"), "Info.plist must declare UIBackgroundModes = [\"audio\"]")

        let container = makeIsolatedContainer()

        // While exclusive foreground focus is active, remote play command MUST fail
        container.facade.mediaFocusCoordinator.requestExclusiveForeground(ownerId: "test_video")
        XCTAssertEqual(container.audioBackend.handleRemotePlayCommand(), .commandFailed)

        // Interruption ended with .shouldResume during exclusive focus must NOT resume
        container.audioBackend.handleAudioInterruption(type: .began, options: [])
        container.audioBackend.handleAudioInterruption(type: .ended, options: [.shouldResume])
        XCTAssertFalse(container.playbackState.isPlaying)

        // Releasing exclusive focus keeps music paused (no surprise auto-resume)
        container.facade.mediaFocusCoordinator.release(ownerId: "test_video")
        XCTAssertFalse(container.playbackState.isPlaying)

        // Route change (.oldDeviceUnavailable = headphones unplugged) pauses cleanly
        container.audioBackend.handleRouteChange(reason: .oldDeviceUnavailable)
        XCTAssertFalse(container.playbackState.isPlaying)
    }

    // MARK: - V-13.a: SharedMemoryImageCache domain disk isolation & shared RAM pool

    func testSharedMemoryImageCache_isolatesAnimeAndMusicDiskDirectories() throws {
        let container = makeIsolatedContainer()
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 16))
        let img = renderer.image { ctx in
            UIColor.systemBlue.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 16, height: 16))
        }
        let png = try XCTUnwrap(img.pngData())

        let musicCoverUrl = "https://music.example.com/ost_cover.png"
        _ = container.imageCache.storeInMemoryAndDisk(data: png, urlString: musicCoverUrl, domainId: "music")

        let musicUsage = container.storageLayout.inspectUsage(domainId: "music")
        let animeUsage = container.storageLayout.inspectUsage(domainId: "anime")
        XCTAssertGreaterThan(musicUsage.metaCoverBytes, 0, "Music cover must write to meta_cover/music/covers")
        XCTAssertEqual(animeUsage.metaCoverBytes, 0, "Music/OST cover MUST NOT pollute meta_cover/anime/covers")
    }

    // MARK: - V-13.b: Offline file playback uses URL(fileURLWithPath:) and bypasses resource loader & online cache

    func testOfflinePlayback_usesFileURLWithPath_andBypassesOnlineCache() throws {
        let container = makeIsolatedContainer()
        let localTrackPath = container.storageLayout.offlineDir(domainId: "music")
            .appendingPathComponent("local_song.mp3").path
        try Data(repeating: 0x11, count: 512).write(to: URL(fileURLWithPath: localTrackPath))

        let track = AudioTrack(
            key: AudioTrackKey(providerId: "lx_script", sourceCode: "wy", trackId: "offline_1"),
            title: "Offline Track",
            artist: "Artist",
            album: "Album",
            coverUrl: "",
            durationMs: 180_000,
            extra: [:]
        )

        container.audioBackend.playMedia(
            track: track,
            uri: localTrackPath,
            headers: [:],
            customCacheKey: nil,
            isOfflineLocalFile: true,
            startPositionMs: 0
        )

        let exp = expectation(description: "Main queue playMedia completes")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { exp.fulfill() }
        wait(for: [exp], timeout: 2.0)

        XCTAssertEqual(container.audioBackend.lastPlayedURL?.isFileURL, true)
        XCTAssertEqual(container.audioBackend.lastPlayedURL?.path, localTrackPath)
        XCTAssertFalse(container.audioBackend.lastUsedResourceLoader, "Offline playback must bypass ProgressiveAssetResourceLoader")
        XCTAssertEqual(container.storageLayout.streamCache(domainId: "music").totalSizeBytes(), 0)
    }

    // MARK: - V-14.a: Protected storage tiers throw via KMP DomainStoragePort

    func testDomainStoragePort_rejectsProtectedTiers() async {
        let container = makeIsolatedContainer()
        do {
            _ = try await container.facade.clearDomainTemporaryCache(domainId: "music", tier: .offlineMedia)
            XCTFail("Expected ProtectedStorageTierException for OFFLINE_MEDIA")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("OFFLINE_MEDIA") || error.localizedDescription.contains("protected"))
        }
        do {
            _ = try await container.facade.clearDomainTemporaryCache(domainId: "music", tier: .userLibrary)
            XCTFail("Expected ProtectedStorageTierException for USER_LIBRARY")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("USER_LIBRARY") || error.localizedDescription.contains("protected"))
        }
    }
}
