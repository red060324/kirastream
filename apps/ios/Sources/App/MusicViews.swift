import KiraIOSCore
import KiraStreamKit
import SwiftUI

// MARK: - Music Hub (Minimalist Top Bar, Discover Playlists & Charts)

struct MusicHubView: View {
    @Bindable var container: KiraIOSContainer
    @State private var selectedPlatform: MusicPlatform = .wy
    @State private var discoverLists: [MusicDiscoverPlaylist] = []
    @State private var charts: [MusicChartSummary] = []
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?

    private let allPlatforms: [MusicPlatform] = [.wy, .tx, .kw, .kg, .mg]

    var body: some View {
        VStack(spacing: 0) {
            Picker("音乐平台", selection: $selectedPlatform) {
                ForEach(allPlatforms, id: \.code) { p in
                    Text(p.displayName).tag(p)
                }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 8)

            if isLoading && discoverLists.isEmpty && charts.isEmpty {
                Spacer()
                ProgressView("加载 \(selectedPlatform.displayName) 推荐与榜单…")
                Spacer()
            } else if let errorMessage, discoverLists.isEmpty && charts.isEmpty {
                ContentUnavailableView {
                    Label("加载失败", systemImage: "music.note.list")
                } description: {
                    Text(errorMessage)
                } actions: {
                    Button("重试") { Task { await loadPlatformCatalog() } }
                }
            } else {
                List {
                    if !container.lxScripts.contains(where: { $0.isActive }) {
                        Section {
                            NavigationLink {
                                MusicSourceConfigView(container: container)
                            } label: {
                                Label("尚未启用洛雪音源，点击前往配置以播放完整音频", systemImage: "waveform.badge.exclamationmark")
                                    .font(.footnote.weight(.medium))
                                    .foregroundStyle(.orange)
                            }
                        }
                    }

                    if !charts.isEmpty {
                        Section("热门榜单") {
                            ForEach(charts, id: \.id) { chart in
                                NavigationLink {
                                    MusicChartDetailView(container: container, platform: selectedPlatform, chart: chart)
                                } label: {
                                    HStack(spacing: 12) {
                                        DomainCachedImage(urlString: chart.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                                            .frame(width: 48, height: 48)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(chart.name).font(.subheadline.weight(.semibold))
                                            if !chart.updateFrequency.isEmpty {
                                                Text(chart.updateFrequency).font(.caption).foregroundStyle(.secondary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if !discoverLists.isEmpty {
                        Section("精选推荐歌单") {
                            ForEach(discoverLists, id: \.id) { pl in
                                NavigationLink {
                                    MusicDiscoverListDetailView(container: container, platform: selectedPlatform, playlist: pl)
                                } label: {
                                    HStack(spacing: 12) {
                                        DomainCachedImage(urlString: pl.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                                            .frame(width: 52, height: 52)
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text(pl.name).font(.subheadline.weight(.medium)).lineLimit(2)
                                            HStack(spacing: 8) {
                                                if !pl.author.isEmpty {
                                                    Text(pl.author).font(.caption).foregroundStyle(.secondary)
                                                }
                                                if !pl.playCountLabel.isEmpty {
                                                    Text(pl.playCountLabel).font(.caption2).foregroundStyle(.secondary)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .refreshable { await loadPlatformCatalog() }
            }
        }
        .navigationTitle("音乐")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink {
                    MusicSearchView(container: container)
                } label: {
                    Image(systemName: "magnifyingglass")
                }
                .accessibilityLabel("搜索音乐")
            }
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink {
                    MusicSourceConfigView(container: container)
                } label: {
                    Image(systemName: "slider.horizontal.3")
                }
                .accessibilityLabel("音源配置")
            }
        }
        .onAppear { container.currentRoute = .musicHub }
        .task(id: selectedPlatform.code) {
            await loadPlatformCatalog()
        }
    }

    private func loadPlatformCatalog() async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            async let listsReq = container.facade.fetchMusicDiscoverPlaylists(platform: selectedPlatform, limit: 18)
            async let chartsReq = container.facade.fetchMusicCharts(platform: selectedPlatform)
            let (lists, ch) = try await (listsReq, chartsReq)
            if !Task.isCancelled {
                discoverLists = lists
                charts = ch
            }
        } catch {
            if !Task.isCancelled {
                errorMessage = error.localizedDescription
            }
        }
    }
}

struct MusicChartDetailView: View {
    @Bindable var container: KiraIOSContainer
    let platform: MusicPlatform
    let chart: MusicChartSummary

    @State private var tracks: [AudioTrack] = []
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?

    var body: some View {
        Group {
            if isLoading {
                ProgressView("加载榜单曲目…")
            } else if let errorMessage {
                ContentUnavailableView {
                    Label("加载失败", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(errorMessage)
                } actions: {
                    Button("重试") { Task { await load() } }
                }
            } else {
                List(tracks, id: \.key.serialized) { track in
                    AudioTrackRowView(container: container, track: track, queue: tracks)
                }
                .listStyle(.plain)
            }
        }
        .navigationTitle(chart.name)
        .onAppear { container.currentRoute = .musicChart(chart.id) }
        .task { await load() }
    }

    private func load() async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let loaded = try await container.facade.fetchMusicChartTracks(platform: platform, chartId: chart.id, limit: 50)
            if !Task.isCancelled { tracks = loaded }
        } catch {
            if !Task.isCancelled { errorMessage = error.localizedDescription }
        }
    }
}

struct MusicDiscoverListDetailView: View {
    @Bindable var container: KiraIOSContainer
    let platform: MusicPlatform
    let playlist: MusicDiscoverPlaylist

    @State private var detail: ExternalPlaylistDetail?
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?

    var body: some View {
        Group {
            if isLoading {
                ProgressView("加载歌单曲目…")
            } else if let errorMessage {
                ContentUnavailableView {
                    Label("加载失败", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(errorMessage)
                } actions: {
                    Button("重试") { Task { await load() } }
                }
            } else if let detail {
                List {
                    Section {
                        Button {
                            Task {
                                do {
                                    _ = try await container.facade.importExternalPlaylist(
                                        rawInput: "\(platform.code):\(playlist.id)",
                                        fallbackPlatform: platform
                                    )
                                    container.showToast("已收藏为只读同步歌单")
                                } catch {
                                    container.showToast(error.localizedDescription)
                                }
                            }
                        } label: {
                            Label("收藏此外部歌单（只读同步）", systemImage: "square.and.arrow.down")
                        }
                    }
                    Section("曲目 (\(detail.tracks.count))") {
                        ForEach(detail.tracks, id: \.key.serialized) { track in
                            AudioTrackRowView(container: container, track: track, queue: detail.tracks)
                        }
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
        .navigationTitle(playlist.name)
        .onAppear { container.currentRoute = .musicDiscoverList(playlist.id) }
        .task { await load() }
    }

    private func load() async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let loaded = try await container.facade.fetchExternalPlaylistDetail(platform: platform, playlistId: playlist.id)
            if !Task.isCancelled { detail = loaded }
        } catch {
            if !Task.isCancelled { errorMessage = error.localizedDescription }
        }
    }
}

// MARK: - 5-Platform Music Search

struct MusicSearchView: View {
    @Bindable var container: KiraIOSContainer
    @State private var query: String = ""
    @State private var results: [MusicSearchResult] = []
    @State private var isSearching: Bool = false

    var body: some View {
        Group {
            if isSearching {
                ProgressView("五平台并行检索中…")
            } else if results.isEmpty {
                ContentUnavailableView(
                    "五平台全网搜歌",
                    systemImage: "magnifyingglass",
                    description: Text("支持网易云 / QQ / 酷我 / 酷狗 / 咪咕")
                )
            } else {
                List {
                    ForEach(results, id: \.platform.code) { group in
                        Section(group.platform.displayName) {
                            if let err = group.error {
                                Text(err.userMessage).font(.caption).foregroundStyle(.secondary)
                            } else if group.tracks.isEmpty {
                                Text("无匹配结果").font(.caption).foregroundStyle(.secondary)
                            } else {
                                ForEach(group.tracks, id: \.key.serialized) { track in
                                    AudioTrackRowView(container: container, track: track, queue: group.tracks)
                                }
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
            }
        }
        .navigationTitle("搜索音乐")
        .searchable(text: $query, prompt: "歌曲、歌手或专辑")
        .onSubmit(of: .search) {
            Task { await performSearch() }
        }
        .onAppear { container.currentRoute = .musicSearch }
    }

    private func performSearch() async {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        isSearching = true
        defer { isSearching = false }
        if let res = try? await container.facade.searchMusicAcrossPlatforms(query: trimmed, limitPerPlatform: 15),
           !Task.isCancelled {
            results = res
        }
    }
}

// MARK: - Shared AudioTrack Row

struct AudioTrackRowView: View {
    @Bindable var container: KiraIOSContainer
    let track: AudioTrack
    let queue: [AudioTrack]

    private var isFav: Bool {
        container.favoriteTrackKeys.contains(track.key.serialized)
    }

    private var offlineItem: OfflineDownloadItem? {
        container.musicOfflineDownloads.first { $0.itemKey == track.key.serialized }
    }

    var body: some View {
        HStack(spacing: 12) {
            Button {
                container.requestMusicPlayback(track: track, queue: queue)
            } label: {
                HStack(spacing: 12) {
                    DomainCachedImage(urlString: track.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                        .frame(width: 46, height: 46)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title)
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                        HStack(spacing: 6) {
                            Text(track.key.sourceCode.uppercased())
                                .font(.caption2.weight(.semibold))
                                .padding(.horizontal, 5)
                                .padding(.vertical, 1)
                                .background(.secondary.opacity(0.15), in: Capsule())
                            if offlineItem?.state == .completed {
                                Image(systemName: "arrow.down.circle.fill")
                                    .font(.caption2)
                                    .foregroundStyle(.green)
                            }
                            Text(track.displaySubtitle)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
            }
            .buttonStyle(.plain)

            Spacer()

            Button {
                Task {
                    _ = try? await container.facade.musicPlaylistStore.toggleFavorite(track: track)
                }
            } label: {
                Image(systemName: isFav ? "heart.fill" : "heart")
                    .foregroundStyle(isFav ? .red : .secondary)
            }
            .buttonStyle(.borderless)
        }
    }
}

// MARK: - LX Music Source Config (Self-Hosted Repo + Isolated Probe + Manual Import)

/// An in-place script update can finish while a probe of the previous version is running.
/// Keep that probe serialized, but discard its result when it returns.
struct MusicSourceProbeState {
    private(set) var results: [String: [LxPlatformProbeResult]] = [:]
    private(set) var activeID: String?
    private var invalidated = false

    mutating func begin(_ id: String) -> Bool {
        guard activeID == nil else { return false }
        activeID = id
        invalidated = false
        return true
    }

    mutating func invalidate(_ id: String) {
        results.removeValue(forKey: id)
        if activeID == id { invalidated = true }
    }

    mutating func finish(_ response: [LxPlatformProbeResult]?) {
        if let activeID, !invalidated, let response { results[activeID] = response }
        activeID = nil
    }
}

struct MusicSourceConfigView: View {
    @Bindable var container: KiraIOSContainer
    @State private var repoUrl: String = ""
    @State private var useMirror: Bool = false
    @State private var catalogItems: [MusicSourceCatalogItem] = []
    @State private var isCheckingRepo: Bool = false
    @State private var probes = MusicSourceProbeState()
    @State private var showImportSheet: Bool = false
    @State private var importMode: Int = 0
    @State private var importText: String = ""

    var body: some View {
        List {
            Section("已安装音源 (\(container.lxScripts.count))") {
                if container.lxScripts.isEmpty {
                    Text("尚未安装洛雪 .js 音源脚本，可点击右上角导入或从下方自托管推荐仓库获取。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(container.lxScripts, id: \.id) { script in
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 6) {
                                        Text(script.metadata.name).font(.headline)
                                        if script.isActive {
                                            Text("使用中")
                                                .font(.caption2.bold())
                                                .padding(.horizontal, 6)
                                                .padding(.vertical, 2)
                                                .background(.green.opacity(0.2), in: Capsule())
                                                .foregroundStyle(.green)
                                        }
                                    }
                                    Text("v\(script.metadata.version) · 支持 \(script.supportedSources.map { $0.sourceCode.uppercased() }.joined(separator: "/"))")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                if !script.isActive {
                                    Button("启用") {
                                        Task {
                                            try? await container.facade.lxScriptProvider.activateScript(scriptId: script.id)
                                        }
                                    }
                                    .buttonStyle(.bordered)
                                    .controlSize(.small)
                                }
                            }

                            HStack(spacing: 10) {
                                Button(probes.activeID == script.id ? "测活中…" : "一键测活") {
                                    Task { await runProbe(scriptId: script.id) }
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                                .disabled(probes.activeID != nil)

                                Button("删除", role: .destructive) {
                                    Task {
                                        try? await container.facade.lxScriptProvider.deleteScript(scriptId: script.id)
                                        probes.invalidate(script.id)
                                    }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }

                            if let results = probes.results[script.id], !results.isEmpty {
                                HStack(spacing: 6) {
                                    ForEach(results, id: \.sourceCode) { r in
                                        Text("\(r.sourceCode.uppercased()) \(r.reachable ? "✓ \(r.latencyMs)ms" : "✗")")
                                            .font(.caption2)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background((r.reachable ? Color.green : Color.red).opacity(0.16), in: Capsule())
                                    }
                                }
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }
            }

            Section("推荐音源仓库（显式点击检查，进页零网络）") {
                TextField("自托管 index.json HTTPS 地址", text: $repoUrl)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.footnote)
                Toggle("启用 GitHub 加速镜像（强制校验 sha256）", isOn: $useMirror)
                Button(isCheckingRepo ? "检查仓库中…" : "检查推荐仓库") {
                    Task { await checkRepository() }
                }
                .disabled(isCheckingRepo)

                ForEach(catalogItems, id: \.id) { item in
                    let status = MusicSourceCatalogParser.shared.computeStatus(
                        item: item,
                        installedScripts: container.lxScripts,
                        scriptMetaMap: container.facade.musicPreferences.getAllScriptMeta()
                    )
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(item.name) v\(item.version)").font(.subheadline.weight(.medium))
                            if !item.description_.isEmpty {
                                Text(item.description_).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }
                        Spacer()
                        Button(status == .add ? "安装" : (status == .update ? "更新" : "已安装")) {
                            Task { await installCatalogItem(item) }
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .disabled(status == .installed)
                    }
                }
            }
        }
        .navigationTitle("洛雪音源配置")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("导入") { showImportSheet = true }
            }
        }
        .onAppear {
            container.currentRoute = .musicSources
            // Zero network requests on appear; only restore persisted URL & mirror toggle
            let saved = container.facade.musicPreferences.getSourceRepoUrl()
            repoUrl = saved.isEmpty ? RecommendedMusicSources.shared.DEFAULT_REPO_URL : saved
            useMirror = container.facade.musicPreferences.isSourceRepoMirrorEnabled()
        }
        .sheet(isPresented: $showImportSheet) {
            NavigationStack {
                Form {
                    Picker("导入方式", selection: $importMode) {
                        Text("HTTPS URL").tag(0)
                        Text("粘贴脚本").tag(1)
                    }
                    .pickerStyle(.segmented)
                    if importMode == 0 {
                        TextField("https://.../source.js", text: $importText)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                    } else {
                        TextEditor(text: $importText)
                            .font(.caption.monospaced())
                            .frame(minHeight: 220)
                    }
                }
                .navigationTitle("导入洛雪 .js 音源")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showImportSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("导入并启用") {
                            Task { await importManualScript() }
                        }
                    }
                }
            }
        }
    }

    private func checkRepository() async {
        isCheckingRepo = true
        defer { isCheckingRepo = false }
        container.facade.musicPreferences.setSourceRepoUrl(url: repoUrl)
        container.facade.musicPreferences.setSourceRepoMirrorEnabled(enabled: useMirror)
        do {
            let items = try await container.facade.fetchRecommendedMusicCatalog(repoUrl: repoUrl, useMirror: useMirror)
            if !Task.isCancelled {
                catalogItems = items
                container.showToast("发现 \(items.count) 个仓库音源")
            }
        } catch {
            container.showToast(error.localizedDescription)
        }
    }

    private func installCatalogItem(_ item: MusicSourceCatalogItem) async {
        do {
            let rec = try await container.facade.installCatalogMusicSource(
                item: item,
                repoUrl: repoUrl,
                useMirror: useMirror,
                activateForNew: !container.lxScripts.contains(where: { $0.isActive })
            )
            probes.invalidate(rec.id)
            container.showToast("已安装/更新：\(rec.metadata.name)")
        } catch {
            container.showToast(error.localizedDescription)
        }
    }

    private func runProbe(scriptId: String) async {
        guard probes.begin(scriptId) else { return }
        var results: [LxPlatformProbeResult]?
        defer { probes.finish(Task.isCancelled ? nil : results) }
        do {
            results = try await container.facade.probeMusicScript(scriptId: scriptId)
        } catch {
            container.showToast(error.localizedDescription)
        }
    }

    private func importManualScript() async {
        do {
            let rec: LxScriptRecord
            if importMode == 0 {
                rec = try await container.facade.importLxScriptUrl(url: importText, activate: true)
            } else {
                rec = try await container.facade.importLxScriptText(rawScript: importText, activate: true)
            }
            probes.invalidate(rec.id)
            container.showToast("已导入音源：\(rec.metadata.name)")
            importText = ""
            showImportSheet = false
        } catch {
            container.showToast(error.localizedDescription)
        }
    }
}

// MARK: - Global Floating MiniPlayer Overlay (1:1 MiniPlayerVisibilityPolicy)

struct MiniPlayerOverlayView: View {
    @Bindable var container: KiraIOSContainer

    var body: some View {
        let mode = container.miniPlayerMode
        let state = container.playbackState

        Group {
            switch mode {
            case .hidden:
                EmptyView()

            case .collapsedHandle:
                // Minimal text-free pull-up indicator handle
                Capsule()
                    .fill(.secondary.opacity(0.65))
                    .frame(width: 44, height: 6)
                    .padding(.vertical, 8)
                    .padding(.horizontal, 24)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        container.facade.musicPlaybackController.restoreFromDismissed()
                    }
                    .gesture(
                        DragGesture(minimumDistance: 12)
                            .onEnded { value in
                                if value.translation.height < -10 {
                                    container.facade.musicPlaybackController.restoreFromDismissed()
                                }
                            }
                    )

            case .playingPause, .pausedPlayAndCloseX:
                if let track = state.currentTrack {
                    HStack(spacing: 12) {
                        DomainCachedImage(urlString: track.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                            .frame(width: 42, height: 42)

                        VStack(alignment: .leading, spacing: 2) {
                            Text(track.title)
                                .font(.subheadline.weight(.semibold))
                                .lineLimit(1)
                            Text(track.displaySubtitle)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }

                        Spacer()

                        if mode == .playingPause {
                            Button {
                                container.facade.musicPlaybackController.pause()
                            } label: {
                                Image(systemName: "pause.fill")
                                    .font(.title3)
                            }
                            .accessibilityLabel("暂停")
                        } else {
                            Button {
                                container.facade.musicPlaybackController.togglePlayPause()
                            } label: {
                                Image(systemName: "play.fill")
                                    .font(.title3)
                            }
                            .accessibilityLabel("播放")

                            Button {
                                // Clears session & lock-screen MPNowPlayingInfoCenter
                                container.facade.musicPlaybackController.clearSession()
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.callout.weight(.semibold))
                                    .foregroundStyle(.secondary)
                            }
                            .accessibilityLabel("关闭音乐会话")
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .shadow(radius: 6, y: 2)
                    .padding(.horizontal, 12)
                    .onTapGesture {
                        container.isFullMusicPlayerPresented = true
                    }
                    .gesture(
                        DragGesture(minimumDistance: 16)
                            .onEnded { value in
                                if mode == .playingPause && value.translation.height > 20 {
                                    container.facade.musicPlaybackController.dismissMiniPlayer()
                                }
                            }
                    )
                }

            default:
                EmptyView()
            }
        }
    }
}

// MARK: - Full-Screen Music Player (`I-11` / `U-6`: Dynamic Cover Color Theme + Lyrics + Quality + Sleep Timer + Queue)

struct MusicPlayerFullView: View {
    @Bindable var container: KiraIOSContainer
    @Environment(\.dismiss) private var dismiss

    @State private var palette: CoverThemePalette = .defaultFallback
    @State private var showLyrics: Bool = false
    @State private var showQueueSheet: Bool = false
    @State private var showQualitySheet: Bool = false
    @State private var showSleepTimerSheet: Bool = false
    @State private var showAddToPlaylistSheet: Bool = false
    @State private var showSourceSwitchSheet: Bool = false

    private var state: MusicPlaybackUiState { container.playbackState }
    private var track: AudioTrack? { state.currentTrack }

    var body: some View {
        ZStack {
            LinearGradient(
                colors: [
                    KiraFormatters.color(from: palette.backgroundTop),
                    KiraFormatters.color(from: palette.backgroundBottom),
                ],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            .ignoresSafeArea()

            Color.black
                .opacity(palette.darkScrimOpacity)
                .ignoresSafeArea()

            VStack(spacing: 18) {
                topBar

                if let track {
                    if showLyrics {
                        lyricsPanel(track: track)
                    } else {
                        coverPanel(track: track)
                    }

                    trackMetadataRow(track: track)
                    progressBar
                    transportControls
                    bottomActionBar(track: track)
                } else {
                    Spacer()
                    Text("当前无正在播放曲目")
                        .foregroundStyle(.white.opacity(0.75))
                    Spacer()
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
        }
        .foregroundStyle(.white)
        .animation(.easeInOut(duration: 0.45), value: palette)
        .task(id: track?.coverUrl) {
            // Dynamically extract downsampled (<=128x128) dominant cover color off main thread via music cover cache
            guard let url = track?.coverUrl, !url.isEmpty else {
                palette = .defaultFallback
                return
            }
            let data = await container.imageCache.loadImageData(urlString: url, domainId: "music")
            guard !Task.isCancelled else { return }
            let computed = await Task.detached(priority: .utility) {
                CoverColorExtractor.extract(from: data)
            }.value
            if !Task.isCancelled {
                palette = computed
            }
        }
        .sheet(isPresented: $showQueueSheet) { queueSheet }
        .sheet(isPresented: $showQualitySheet) { qualitySheet }
        .sheet(isPresented: $showSleepTimerSheet) { sleepTimerSheet }
        .sheet(isPresented: $showAddToPlaylistSheet) { addToPlaylistSheet }
        .sheet(isPresented: $showSourceSwitchSheet) { sourceSwitchSheet }
    }

    private var topBar: some View {
        HStack {
            Button { dismiss() } label: {
                Image(systemName: "chevron.down")
                    .font(.title3.weight(.semibold))
                    .padding(8)
            }
            Spacer()
            VStack(spacing: 2) {
                Text(state.isOfflinePlayback ? "离线播放" : "正在播放")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.white.opacity(0.8))
                if let notice = state.statusNotice, !notice.isEmpty {
                    Text(notice)
                        .font(.caption2)
                        .foregroundStyle(KiraFormatters.color(from: palette.accent))
                        .lineLimit(1)
                }
            }
            Spacer()
            Button { showSourceSwitchSheet = true } label: {
                Image(systemName: "arrow.triangle.2.circlepath")
                    .font(.callout.weight(.semibold))
                    .padding(8)
            }
            .accessibilityLabel("手动换源")
        }
    }

    @ViewBuilder
    private func coverPanel(track: AudioTrack) -> some View {
        Spacer(minLength: 4)
        DomainCachedImage(urlString: track.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 20)
            .aspectRatio(1, contentMode: .fit)
            .frame(maxWidth: 310, maxHeight: 310)
            .shadow(color: .black.opacity(0.4), radius: 18, y: 10)
            .onTapGesture { withAnimation { showLyrics = true } }
        Spacer(minLength: 4)
    }

    @ViewBuilder
    private func lyricsPanel(track: AudioTrack) -> some View {
        VStack(spacing: 8) {
            if state.isLyricsLoading {
                Spacer()
                ProgressView("加载双语歌词…").tint(.white)
                Spacer()
            } else if let doc = state.lyrics, doc.hasSyncedLines {
                let activeIdx = Int(doc.activeLineIndexAt(positionMs: state.positionMs))
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 14) {
                            ForEach(Array(doc.lines.enumerated()), id: \.offset) { idx, line in
                                VStack(spacing: 4) {
                                    Text(line.text)
                                        .font(idx == activeIdx ? .title3.bold() : .body)
                                        .foregroundStyle(idx == activeIdx ? .white : .white.opacity(0.55))
                                    if let trans = line.translation, !trans.isEmpty {
                                        Text(trans)
                                            .font(.caption)
                                            .foregroundStyle(idx == activeIdx ? .white.opacity(0.85) : .white.opacity(0.4))
                                    }
                                }
                                .multilineTextAlignment(.center)
                                .id(idx)
                                .onTapGesture {
                                    container.facade.musicPlaybackController.seekTo(positionMs: line.timeMs)
                                }
                            }
                        }
                        .padding(.vertical, 24)
                    }
                    .onChange(of: activeIdx) { _, newIdx in
                        if newIdx >= 0 {
                            withAnimation(.easeInOut(duration: 0.25)) {
                                proxy.scrollTo(newIdx, anchor: .center)
                            }
                        }
                    }
                }
            } else if let plain = state.lyrics?.plainText, !plain.isEmpty {
                ScrollView {
                    Text(plain)
                        .font(.body)
                        .foregroundStyle(.white.opacity(0.85))
                        .multilineTextAlignment(.center)
                        .padding()
                }
            } else {
                Spacer()
                Text(state.lyrics?.isInstrumental == true ? "纯音乐，请欣赏" : "暂无歌词")
                    .foregroundStyle(.white.opacity(0.7))
                Spacer()
            }
        }
        .frame(maxHeight: 330)
        .onTapGesture { withAnimation { showLyrics = false } }
    }

    @ViewBuilder
    private func trackMetadataRow(track: AudioTrack) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(track.title)
                    .font(.title3.bold())
                    .lineLimit(1)
                Text(track.displaySubtitle)
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.75))
                    .lineLimit(1)
            }
            Spacer()
            Button {
                showQualitySheet = true
            } label: {
                Text(state.isOfflinePlayback ? "离线 \(state.activeQuality.shortBadge)" : state.activeQuality.shortBadge)
                    .font(.caption.bold())
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(KiraFormatters.color(from: palette.accent).opacity(0.28), in: Capsule())
            }
        }
        if let err = state.error {
            HStack(spacing: 8) {
                Text(err.userMessage)
                    .font(.caption)
                    .foregroundStyle(.yellow)
                Spacer()
                if state.offlineMissingTrack != nil {
                    Button("重新下载") {
                        let itemId = MusicOfflineManager.companion.itemIdFor(trackKey: track.key)
                        Task { _ = try? await container.facade.redownloadMusicOffline(itemId: itemId) }
                    }
                    .font(.caption.bold())
                } else {
                    Button("重试") {
                        container.facade.musicPlaybackController.retryCurrentTrack()
                    }
                    .font(.caption.bold())
                }
            }
        }
    }

    private var progressBar: some View {
        VStack(spacing: 4) {
            let maxDur = max(Double(state.durationMs), 1.0)
            Slider(
                value: Binding(
                    get: { min(Double(state.positionMs), maxDur) },
                    set: { container.facade.musicPlaybackController.seekTo(positionMs: Int64($0)) }
                ),
                in: 0...maxDur
            )
            .tint(KiraFormatters.color(from: palette.accent))

            HStack {
                Text(KiraFormatters.duration(state.positionMs))
                Spacer()
                Text(KiraFormatters.duration(state.durationMs))
            }
            .font(.caption2.monospacedDigit())
            .foregroundStyle(.white.opacity(0.7))
        }
    }

    private var transportControls: some View {
        HStack(spacing: 28) {
            Button {
                _ = container.facade.musicPlaybackController.cyclePlayMode()
            } label: {
                Image(systemName: playModeIcon(state.playMode))
                    .font(.title3)
            }

            Button {
                container.facade.musicPlaybackController.skipPrevious()
            } label: {
                Image(systemName: "backward.fill")
                    .font(.title2)
            }

            Button {
                container.facade.musicPlaybackController.togglePlayPause()
            } label: {
                ZStack {
                    Circle()
                        .fill(.white)
                        .frame(width: 64, height: 64)
                    if state.isResolving || state.isBuffering {
                        ProgressView().tint(.black)
                    } else {
                        Image(systemName: state.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title)
                            .foregroundStyle(.black)
                    }
                }
            }

            Button {
                container.facade.musicPlaybackController.skipNext(manual: true)
            } label: {
                Image(systemName: "forward.fill")
                    .font(.title2)
            }

            Button { showQueueSheet = true } label: {
                Image(systemName: "list.bullet")
                    .font(.title3)
            }
        }
    }

    @ViewBuilder
    private func bottomActionBar(track: AudioTrack) -> some View {
        let isFav = container.favoriteTrackKeys.contains(track.key.serialized)
        let existingOffline = container.musicOfflineDownloads.first { $0.itemKey == track.key.serialized }

        HStack {
            Button {
                Task { _ = try? await container.facade.musicPlaylistStore.toggleFavorite(track: track) }
            } label: {
                Image(systemName: isFav ? "heart.fill" : "heart")
                    .foregroundStyle(isFav ? .red : .white)
            }
            Spacer()
            Button { showAddToPlaylistSheet = true } label: {
                Image(systemName: "text.badge.plus")
            }
            Spacer()
            Button {
                if existingOffline?.state == .completed {
                    container.showToast("已离线下载（本地文件已保护，不误删）")
                } else {
                    Task {
                        let ok = (try? await container.facade.enqueueMusicOfflineDownload(track: track, quality: state.activeQuality))?.boolValue ?? false
                        container.showToast(ok ? "已加入离线下载队列" : "已在下载队列中")
                    }
                }
            } label: {
                Image(systemName: existingOffline?.state == .completed ? "checkmark.circle.fill" : "arrow.down.circle")
                    .foregroundStyle(existingOffline?.state == .completed ? .green : .white)
            }
            Spacer()
            Button { showSleepTimerSheet = true } label: {
                Image(systemName: state.sleepTimer.isActive ? "moon.zzz.fill" : "moon.zzz")
                    .foregroundStyle(state.sleepTimer.isActive ? KiraFormatters.color(from: palette.accent) : .white)
            }
            Spacer()
            Button { withAnimation { showLyrics.toggle() } } label: {
                Image(systemName: showLyrics ? "photo" : "quote.bubble")
            }
        }
        .font(.title3)
        .padding(.horizontal, 12)
        .padding(.top, 4)
    }

    private func playModeIcon(_ mode: PlayMode) -> String {
        switch mode {
        case .sequential: return "repeat"
        case .shuffle: return "shuffle"
        case .repeatOne: return "repeat.1"
        default: return "repeat"
        }
    }

    // MARK: - Sub-sheets

    private var qualitySheet: some View {
        NavigationStack {
            List([AudioQuality.q128k, .q320k, .flac, .flac24bit], id: \.code) { q in
                Button {
                    container.facade.musicPlaybackController.switchQuality(targetQuality: q)
                    showQualitySheet = false
                } label: {
                    HStack {
                        Text(q.label)
                        Spacer()
                        if state.activeQuality == q {
                            Image(systemName: "checkmark").foregroundStyle(Color.accentColor)
                        }
                    }
                }
            }
            .navigationTitle("选择音质")
        }
        .presentationDetents([.medium])
    }

    private var sleepTimerSheet: some View {
        NavigationStack {
            List([SleepTimerPreset.off, .min15, .min30, .min60, .endOfTrack], id: \.name) { preset in
                Button {
                    container.facade.musicPlaybackController.setSleepTimer(preset: preset)
                    showSleepTimerSheet = false
                } label: {
                    HStack {
                        Text(preset.label)
                        Spacer()
                        if state.sleepTimer.preset == preset {
                            Image(systemName: "checkmark").foregroundStyle(Color.accentColor)
                        }
                    }
                }
            }
            .navigationTitle("定时关闭")
        }
        .presentationDetents([.medium])
    }

    private var queueSheet: some View {
        NavigationStack {
            List {
                ForEach(Array(state.queue.enumerated()), id: \.offset) { idx, item in
                    Button {
                        container.facade.musicPlaybackController.playQueue(queue: state.queue, startIndex: Int32(idx))
                    } label: {
                        HStack {
                            Text(item.title)
                                .fontWeight(idx == Int(state.currentIndex) ? .bold : .regular)
                                .foregroundStyle(idx == Int(state.currentIndex) ? Color.accentColor : .primary)
                            Spacer()
                            Text(item.artist).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                .onDelete { offsets in
                    for idx in offsets {
                        container.facade.musicPlaybackController.removeFromQueue(index: Int32(idx))
                    }
                }
            }
            .navigationTitle("待播队列 (\(state.queue.count))")
        }
        .presentationDetents([.medium, .large])
    }

    @State private var newPlaylistName: String = ""

    private var addToPlaylistSheet: some View {
        NavigationStack {
            let writable = PlaylistPolicy.shared.filterWritableForAddDialog(playlists: container.playlists)
            List {
                Section("新建自建歌单") {
                    HStack {
                        TextField("输入新歌单名称", text: $newPlaylistName)
                        Button("创建并加入") {
                            guard let t = track else { return }
                            let name = newPlaylistName.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !name.isEmpty else { return }
                            Task {
                                if let created = try? await container.facade.musicPlaylistStore.createCustomPlaylist(name: name, coverUrl: t.coverUrl) {
                                    try? await container.facade.musicPlaylistStore.addTrack(playlistId: created.id, track: t)
                                    newPlaylistName = ""
                                    showAddToPlaylistSheet = false
                                    container.showToast("已加入歌单「\(created.name)」")
                                }
                            }
                        }
                    }
                }
                Section("自建歌单（已过滤只读导入歌单）") {
                    if writable.isEmpty {
                        Text("暂无自建歌单，请在上方新建").font(.footnote).foregroundStyle(.secondary)
                    } else {
                        ForEach(writable, id: \.id) { pl in
                            Button(pl.name) {
                                guard let t = track else { return }
                                Task {
                                    try? await container.facade.musicPlaylistStore.addTrack(playlistId: pl.id, track: t)
                                    showAddToPlaylistSheet = false
                                    container.showToast("已加入「\(pl.name)」")
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("加入歌单")
        }
        .presentationDetents([.medium])
    }

    private var sourceSwitchSheet: some View {
        NavigationStack {
            List {
                Section("使用其他已安装音源播放本曲（不影响全局默认）") {
                    ForEach(container.lxScripts, id: \.id) { script in
                        Button {
                            container.facade.musicPlaybackController.switchCurrentTrackScript(scriptId: script.id)
                            showSourceSwitchSheet = false
                        } label: {
                            HStack {
                                Text(script.metadata.name)
                                Spacer()
                                if state.activeOverrideScriptId == script.id || (state.activeOverrideScriptId == nil && script.isActive) {
                                    Image(systemName: "checkmark").foregroundStyle(Color.accentColor)
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("手动换源")
        }
        .presentationDetents([.medium])
    }
}
