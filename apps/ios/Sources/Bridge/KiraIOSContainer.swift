import Foundation
import KiraIOSCore
import KiraStreamKit
import Observation
import UIKit

/// Root mutually-exclusive full-screen media presentation hosted by `KiraRootTabView`.
/// Prevents double-`.fullScreenCover` SwiftUI conflicts and allows PiP restore from any tab.
public enum PresentedFullScreenMedia: Identifiable, Equatable {
    case music
    case anime(AnimePlaybackLaunchPayload)

    public var id: String {
        switch self {
        case .music:
            return "music_player"
        case .anime(let payload):
            return "anime_player_\(payload.bgmId)_\(payload.episodeId)"
        }
    }
}

/// Root `@Observable` process-level application container for KiraStream iOS 17.0+.
/// Wires `KiraIOSCore` + `KiraIOSBridge` to `:shared-ios` `IosAppFacade` and maintains
/// live reactive snapshots observed on the iOS main queue.
@Observable
@MainActor
public final class KiraIOSContainer {
    public let storageLayout: DomainStorageLayout
    public let sqliteStore: SQLiteLocalStore
    public let imageCache: SharedMemoryImageCache
    public let cookieJar: ThreadSafeCookieJar
    public let cookieMirror: WebKitCookieMirror
    public let remoteCommandRouter: MediaRemoteCommandRouter
    public let audioBackend: AVMusicPlayerBackend
    public let proxyServer: LocalMediaProxyServer
    public let sniffCoordinator: SniffPriorityCoordinator
    public let streamSniffer: WKWebViewStreamSniffer
    public let animeOfflineManager: AnimeOfflineManager
    public let animePlayerController: AnimePlayerController
    public let facade: IosAppFacade

    // Live reactive state synced from KMP StateFlows on the main queue
    public var playbackState: MusicPlaybackUiState
    public var settings: DeviceSettings
    public var rules: [KazumiRule]
    public var watchHistory: [LocalWatchRecord]
    public var animeFavorites: [LocalFavoriteItem]
    public var playlists: [Playlist]
    public var favoriteTrackKeys: Set<String>
    public var lxScripts: [LxScriptRecord]
    public var musicOfflineDownloads: [OfflineDownloadItem]
    public var animeOfflineDownloads: [OfflineDownloadItem]
    public var isExclusiveForegroundActive: Bool = false

    // Shared UI navigation, mutually-exclusive full-screen media & toast feedback
    public var activeTab: KiraRootTab = .anime
    public var lastMediaDomain: KiraMediaDomain = .anime
    public var currentRoute: KiraRoute = .animeHub
    public var pendingAnimeSearchQuery: String?
    public var pendingOfflineScrollDomain: KiraMediaDomain?
    public var presentedFullScreenMedia: PresentedFullScreenMedia?
    public var toastMessage: String?

    /// Backwards-compatible accessor mapped onto `presentedFullScreenMedia`.
    public var isFullMusicPlayerPresented: Bool {
        get { presentedFullScreenMedia == .music }
        set {
            if newValue {
                presentedFullScreenMedia = .music
            } else if presentedFullScreenMedia == .music {
                presentedFullScreenMedia = nil
            }
        }
    }

    private final class HandleBag {
        var handles: [CancellableHandle] = []
        var onDeinit: (() -> Void)?
        deinit {
            for handle in handles {
                handle.cancel()
            }
            onDeinit?()
        }
    }

    private let handleBag = HandleBag()

    public init(
        appSupportRoot: URL? = nil,
        cachesRoot: URL? = nil,
        userDefaultsSuiteName: String? = nil,
        defaultApiBaseUrl: String = "https://api.kirastream.example/",
        proxyAddressValidator: UpstreamAddressValidating? = nil
    ) {
        let fm = FileManager.default
        let supportDir = appSupportRoot ?? fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("KiraStream", isDirectory: true)
        let cacheDir = cachesRoot ?? fm.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("KiraStream", isDirectory: true)

        let kvStore = IosUserDefaultsKeyValueStore(suiteName: userDefaultsSuiteName)
        let swiftDefaults = userDefaultsSuiteName.flatMap { UserDefaults(suiteName: $0) } ?? UserDefaults.standard
        let layout = DomainStorageLayout(
            appSupportRoot: supportDir,
            cachesRoot: cacheDir,
            quotaStoreRead: { domainId in
                let key = "stream_cache_quota_\(domainId)"
                guard swiftDefaults.object(forKey: key) != nil else { return nil }
                let savedMb = swiftDefaults.integer(forKey: key)
                return savedMb > 0 ? Int64(savedMb) * 1024 * 1024 : nil
            },
            quotaStoreWrite: { domainId, bytes in
                let mb = Int(max(bytes / (1024 * 1024), 128))
                swiftDefaults.set(mb, forKey: "stream_cache_quota_\(domainId)")
            }
        )
        self.storageLayout = layout

        let store: SQLiteLocalStore
        do {
            store = try SQLiteLocalStore(path: layout.sqliteDatabasePath)
        } catch {
            store = try! SQLiteLocalStore(path: ":memory:")
        }
        self.sqliteStore = store

        let imgCache = SharedMemoryImageCache(layout: layout)
        self.imageCache = imgCache

        // Shared single process-level CookieJar across Ktor, WebKit mirror, and WKWebView sniffer.
        let sharedJar = ThreadSafeCookieJar(userAgentDefaults: swiftDefaults)
        self.cookieJar = sharedJar
        let mirror = WebKitCookieMirror(cookieJar: sharedJar)
        self.cookieMirror = mirror

        var focusLookup: () -> Bool = { false }
        let router = MediaRemoteCommandRouter(isExclusiveForegroundActive: { focusLookup() })
        self.remoteCommandRouter = router

        let backend = AVMusicPlayerBackend(
            streamCache: layout.streamCache(domainId: "music"),
            imageCache: imgCache,
            remoteCommandRouter: router,
            isExclusiveForegroundActive: { focusLookup() }
        )
        self.audioBackend = backend

        let offlineBridge = SQLiteOfflineDownloadBridge(store: store)
        let playlistBridge = SQLiteMusicPlaylistBridge(store: store)
        let lxScriptBridge = SQLiteLxScriptBridge(store: store)
        let storageBridge = DomainStorageLayoutBridge(layout: layout) { domainId in
            let items = (try? store.loadAllOfflineItems()) ?? []
            return items.filter { $0.domainId == domainId && $0.state == "COMPLETED" }.count
        }
        let ruleStorage = IosAtomicRuleSnapshotStorage(filePath: layout.ruleSnapshotJsonPath)
        let lyricsCache = IosLyricsDiskCache(cacheDirPath: layout.lyricsCacheDir().path)
        let htmlBackend = Libxml2HtmlBackendBridge()
        let cookieStore = ThreadSafeCookieStoreBridge(jar: sharedJar)

        let facade = IosAppFacade(
            keyValueStore: kvStore,
            ruleSnapshotStorage: ruleStorage,
            htmlParserBackend: htmlBackend,
            cookieStore: cookieStore,
            offlineDelegate: offlineBridge,
            playlistDelegate: playlistBridge,
            lxScriptDelegate: lxScriptBridge,
            storageDelegate: storageBridge,
            lyricsDiskCache: lyricsCache,
            musicPlayerBackend: backend,
            libraryJsonPath: layout.libraryJsonPath,
            catalogCacheDirPath: layout.catalogTtlCacheDir().path,
            musicOfflineRootDirPath: layout.offlineDir(domainId: "music").path,
            defaultApiBaseUrl: defaultApiBaseUrl,
            deviceName: UIDevice.current.name,
            appVersion: "1.7.0"
        )
        self.facade = facade

        focusLookup = { [weak facade] in
            facade?.isExclusiveForegroundActiveNow() ?? false
        }
        backend.attach(controller: facade.musicPlaybackController)

        // Ensure allowed local roots exist BEFORE LocalMediaProxyServer canonicalizes them via realpath.
        let animeOfflineDir = layout.offlineDir(domainId: "anime")
        let sniffManifestDir = cacheDir.appendingPathComponent("sniff_manifests", isDirectory: true)
        try? fm.createDirectory(at: animeOfflineDir, withIntermediateDirectories: true)
        try? fm.createDirectory(at: sniffManifestDir, withIntermediateDirectories: true)

        let proxy = try! LocalMediaProxyServer(
            streamCacheProvider: { layout.streamingStreamCache(domainId: $0) },
            allowedLocalRoots: [animeOfflineDir, sniffManifestDir],
            addressValidator: proxyAddressValidator
        )
        self.proxyServer = proxy

        let coordinator = SniffPriorityCoordinator()
        self.sniffCoordinator = coordinator

        let sniffer = WKWebViewStreamSniffer(
            cookieMirror: mirror,
            tempManifestDirectory: sniffManifestDir
        )
        self.streamSniffer = sniffer

        let animeStoreBridge = AnimeOfflineStoreBridge(facade: facade)
        let offlineManager = AnimeOfflineManager(
            store: animeStoreBridge,
            layout: layout,
            httpClient: proxy.httpClient,
            sniffCoordinator: coordinator,
            ruleExists: { ruleName in
                ruleName.isEmpty || facade.findRuleByName(ruleName: ruleName) != nil
            },
            sniffResolver: { ruleName, episodePageUrl in
                let resolvedUA: String = {
                    if !ruleName.isEmpty, let rule = facade.findRuleByName(ruleName: ruleName) {
                        return facade.resolveUserAgentFor(rule: rule, url: episodePageUrl)
                    }
                    return ""
                }()
                let sniffed = try await sniffer.sniff(
                    episodePageUrl: episodePageUrl,
                    referer: episodePageUrl,
                    userAgent: resolvedUA
                )
                return AnimeOfflineSniffedSource(
                    streamUrl: sniffed.streamUrl,
                    isHls: sniffed.isHls,
                    headers: sniffed.headers,
                    mimeType: sniffed.mimeType
                )
            }
        )
        self.animeOfflineManager = offlineManager

        let animePlayer = AnimePlayerController(
            facade: facade,
            proxyServer: proxy,
            streamSniffer: sniffer,
            sniffCoordinator: coordinator,
            animeOfflineManager: offlineManager,
            remoteCommandRouter: router
        )
        self.animePlayerController = animePlayer

        // Initial snapshots
        self.playbackState = facade.musicPlaybackController.state.value as! MusicPlaybackUiState
        self.settings = facade.settingsStore.settingsFlow.value as! DeviceSettings
        self.rules = facade.ruleStore.getRules()
        self.watchHistory = facade.libraryStore.historyFlow.value as? [LocalWatchRecord] ?? []
        self.animeFavorites = facade.libraryStore.favoritesFlow.value as? [LocalFavoriteItem] ?? []
        self.playlists = []
        self.favoriteTrackKeys = []
        self.lxScripts = []
        self.musicOfflineDownloads = []
        self.animeOfflineDownloads = []

        animePlayer.isFullScreenUIPresented = { [weak self] in
            guard let self else { return false }
            if case .anime = self.presentedFullScreenMedia { return true }
            return false
        }
        animePlayer.onDismissFullScreenUI = { [weak self] in
            guard let self else { return }
            if case .anime = self.presentedFullScreenMedia {
                self.presentedFullScreenMedia = nil
            }
        }
        animePlayer.onRestoreFullScreenUI = { [weak self] payload in
            self?.presentedFullScreenMedia = .anime(payload)
        }

        handleBag.onDeinit = {
            proxy.stop()
            router.teardown()
            facade.close()
            store.close()
        }

        subscribeWatchers()
        facade.bootstrapAsync()
        Task.detached(priority: .utility) {
            offlineManager.ensureReconciled()
        }
    }

    public func reloadNetworkContainer(apiBaseUrl: String) {
        _ = facade.settingsStore.setApiBaseUrl(raw: apiBaseUrl)
        _ = facade.reloadNetworkContainer(apiBaseUrl: apiBaseUrl)
    }

    public func selectTab(_ tab: KiraRootTab) {
        activeTab = tab
        switch tab {
        case .anime:
            lastMediaDomain = .anime
            currentRoute = .animeHub
        case .music:
            lastMediaDomain = .music
            currentRoute = .musicHub
        case .library:
            currentRoute = .library
        case .profile:
            // Preserves lastMediaDomain untouched across Profile!
            currentRoute = .profile
        }
    }

    /// Unified dual-domain navigation entry from Storage Settings ("管理离线") to Library Hub.
    public func openOfflineDownloads(domain: KiraMediaDomain) {
        lastMediaDomain = domain
        pendingOfflineScrollDomain = domain
        activeTab = .library
        currentRoute = .library
    }

    public func openAnimeTagSearch(_ tag: String) {
        pendingAnimeSearchQuery = facade.formatTagQuery(tag: tag)
        selectTab(.anime)
    }

    /// Launches native full-screen anime video playback via root mutually-exclusive `.fullScreenCover`.
    public func presentAnimePlayer(_ payload: AnimePlaybackLaunchPayload) {
        presentedFullScreenMedia = .anime(payload)
        animePlayerController.launch(payload: payload)
    }

    /// Requests music playback from UI; shows lightweight guidance toast during active video PiP
    /// without altering `MusicPlaybackController`'s exclusive-focus rejection contract.
    public func requestMusicPlayback(track: AudioTrack, queue: [AudioTrack]) {
        if isExclusiveForegroundActive && animePlayerController.isPiPActive {
            showToast("画中画播放中，请先关闭画中画")
            return
        }
        facade.musicPlaybackController.playTrack(track: track, queue: queue)
    }

    /// Foreground recovery: verifies local media proxy loopback socket liveness & rebinds if OS reclaimed it.
    public func handleAppDidBecomeActive() {
        _ = try? proxyServer.ensureAliveOrRebind()
    }

    /// Background suspension: pauses in-flight anime offline downloads cleanly preserving checkpoints.
    public func handleAppDidEnterBackground() {
        animeOfflineManager.pauseActiveDownloadsForBackgroundSuspension()
    }

    public var miniPlayerMode: IosMiniPlayerMode {
        let routeKey: String
        switch presentedFullScreenMedia {
        case .music:
            routeKey = KiraRoute.musicPlayer.policyRouteKey
        case .anime(let payload):
            routeKey = KiraRoute.animePlayer(payload.bgmId).policyRouteKey
        case nil:
            routeKey = currentRoute.policyRouteKey
        }
        return facade.evaluateMiniPlayerMode(
            route: routeKey,
            hasActiveTrack: playbackState.hasActiveTrack,
            isPlaying: playbackState.isPlaying,
            dismissedWhilePlaying: playbackState.dismissedWhilePlaying,
            isExclusiveForegroundActive: isExclusiveForegroundActive
        )
    }

    public func showToast(_ message: String) {
        toastMessage = message
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.5))
            if self?.toastMessage == message {
                self?.toastMessage = nil
            }
        }
    }

    private func subscribeWatchers() {
        handleBag.handles.append(facade.watchPlaybackState { [weak self] state in
            self?.playbackState = state
        })
        handleBag.handles.append(facade.watchSettings { [weak self] s in
            self?.settings = s
        })
        handleBag.handles.append(facade.watchRules { [weak self] r in
            self?.rules = r
        })
        handleBag.handles.append(facade.watchWatchHistory { [weak self] h in
            self?.watchHistory = h
        })
        handleBag.handles.append(facade.watchAnimeFavorites { [weak self] f in
            self?.animeFavorites = f
        })
        handleBag.handles.append(facade.watchPlaylists { [weak self] p in
            self?.playlists = p
        })
        handleBag.handles.append(facade.watchFavoriteTrackKeys { [weak self] keys in
            self?.favoriteTrackKeys = keys
        })
        handleBag.handles.append(facade.watchLxScripts { [weak self] scripts in
            self?.lxScripts = scripts
        })
        handleBag.handles.append(facade.watchMusicOfflineDownloads { [weak self] downloads in
            self?.musicOfflineDownloads = downloads
        })
        handleBag.handles.append(facade.watchAnimeOfflineDownloads { [weak self] downloads in
            self?.animeOfflineDownloads = downloads
        })
        handleBag.handles.append(facade.watchExclusiveForeground { [weak self] exclusive in
            self?.isExclusiveForegroundActive = exclusive.boolValue
        })
    }
}

public enum KiraRootTab: String, CaseIterable, Hashable {
    case anime
    case music
    case library
    case profile
}

public enum KiraMediaDomain: String, CaseIterable, Hashable {
    case anime
    case music
}

/// 1:1 SwiftUI route mapping to `:core-music` `MiniPlayerVisibilityPolicy` route strings.
public enum KiraRoute: Equatable, Hashable {
    case animeHub
    case animeSearch
    case animeDetail(Int64)
    case animePlayer(Int64)
    case musicHub
    case musicSearch
    case musicSources
    case musicPlaylist(String)
    case musicDiscoverList(String)
    case musicChart(String)
    case musicPlayer
    case library
    case profile
    case storageSettings
    case ruleManager

    public var policyRouteKey: String {
        switch self {
        case .animeHub: return "anime"
        case .animeSearch: return "anime_search"
        case .animeDetail(let id): return "anime_detail/\(id)"
        case .animePlayer(let id): return "player/\(id)"
        case .musicHub: return "music"
        case .musicSearch: return "music_search"
        case .musicSources: return "music_sources"
        case .musicPlaylist(let id): return "music_playlist/\(id)"
        case .musicDiscoverList(let id): return "music_discover_list/\(id)"
        case .musicChart(let id): return "music_chart/\(id)"
        case .musicPlayer: return "music_player"
        case .library: return "library"
        case .profile: return "profile"
        case .storageSettings: return "storage_settings"
        case .ruleManager: return "rule_manager"
        }
    }
}
