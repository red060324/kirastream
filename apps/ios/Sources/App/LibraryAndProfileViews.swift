import KiraIOSCore
import KiraStreamKit
import SwiftUI

// MARK: - Library Hub (Context Memory: preserves lastMediaDomain across Profile)

struct LibraryHubView: View {
    @Bindable var container: KiraIOSContainer
    @State private var showImportPlaylistSheet: Bool = false
    @State private var importLinkText: String = ""
    @State private var showCreatePlaylistSheet: Bool = false
    @State private var newPlaylistName: String = ""

    var body: some View {
        VStack(spacing: 0) {
            Picker("收藏域", selection: Binding(
                get: { container.lastMediaDomain },
                set: { container.lastMediaDomain = $0 }
            )) {
                Text("番剧收藏与离线").tag(KiraMediaDomain.anime)
                Text("音乐歌单与离线").tag(KiraMediaDomain.music)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 8)

            ScrollViewReader { proxy in
                Group {
                    if container.lastMediaDomain == .anime {
                        animeLibraryContent
                    } else {
                        musicLibraryContent
                    }
                }
                .onAppear {
                    scrollToPendingOfflineIfNeeded(proxy: proxy)
                }
                .onChange(of: container.pendingOfflineScrollDomain) { _, _ in
                    scrollToPendingOfflineIfNeeded(proxy: proxy)
                }
            }
        }
        .navigationTitle("收藏")
        .toolbar {
            if container.lastMediaDomain == .music {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button("新建自建歌单") { showCreatePlaylistSheet = true }
                        Button("导入外部歌单链接/ID") { showImportPlaylistSheet = true }
                    } label: {
                        Image(systemName: "plus")
                    }
                }
            }
        }
        .onAppear { container.currentRoute = .library }
        .sheet(isPresented: $showCreatePlaylistSheet) {
            NavigationStack {
                Form {
                    TextField("歌单名称", text: $newPlaylistName)
                }
                .navigationTitle("新建自建歌单")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showCreatePlaylistSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("创建") {
                            let name = newPlaylistName.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !name.isEmpty else { return }
                            Task {
                                _ = try? await container.facade.musicPlaylistStore.createCustomPlaylist(name: name, coverUrl: "")
                                newPlaylistName = ""
                                showCreatePlaylistSheet = false
                            }
                        }
                    }
                }
            }
            .presentationDetents([.height(220)])
        }
        .sheet(isPresented: $showImportPlaylistSheet) {
            NavigationStack {
                Form {
                    TextField("粘贴网易云/QQ/酷我/酷狗/咪咕歌单链接或 wy:12345", text: $importLinkText)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                }
                .navigationTitle("导入外部只读歌单")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showImportPlaylistSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("导入") {
                            let raw = importLinkText
                            Task {
                                do {
                                    let pl = try await container.facade.importExternalPlaylist(rawInput: raw, fallbackPlatform: .wy)
                                    importLinkText = ""
                                    showImportPlaylistSheet = false
                                    container.showToast("已导入只读歌单：\(pl.name)")
                                } catch {
                                    container.showToast(error.localizedDescription)
                                }
                            }
                        }
                    }
                }
            }
            .presentationDetents([.height(240)])
        }
    }

    private func scrollToPendingOfflineIfNeeded(proxy: ScrollViewProxy) {
        guard let target = container.pendingOfflineScrollDomain else { return }
        let anchorId = target == .anime ? "anime_offline_section" : "music_offline_section"
        container.pendingOfflineScrollDomain = nil
        DispatchQueue.main.async {
            withAnimation {
                proxy.scrollTo(anchorId, anchor: .top)
            }
        }
    }

    @ViewBuilder
    private var animeLibraryContent: some View {
        // Dual-section layout: empty favorites MUST NEVER hide offline anime items (`V-17.a`)!
        List {
            Section("追番收藏 (\(container.animeFavorites.count))") {
                if container.animeFavorites.isEmpty {
                    Text("暂无追番收藏，可在番剧详情页加入追番。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(container.animeFavorites, id: \.bgmId) { fav in
                        NavigationLink {
                            AnimeDetailView(container: container, bgmId: fav.bgmId, initialTitle: fav.title)
                        } label: {
                            HStack(spacing: 12) {
                                DomainCachedImage(urlString: fav.coverUrl, domainId: "anime", cache: container.imageCache, cornerRadius: 8)
                                    .frame(width: 48, height: 68)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(fav.title).font(.subheadline.weight(.semibold))
                                    Text(fav.status.label)
                                        .font(.caption2)
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .background(Color.accentColor.opacity(0.14), in: Capsule())
                                }
                            }
                        }
                    }
                }
            }

            Section("离线番剧 (\(container.animeOfflineDownloads.count))") {
                if container.animeOfflineDownloads.isEmpty {
                    Text("暂无离线番剧，可在番剧选集页点击下载图标离线保存。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(container.animeOfflineDownloads, id: \.id) { item in
                        let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef)
                        HStack(spacing: 12) {
                            DomainCachedImage(urlString: item.coverUrl, domainId: "anime", cache: container.imageCache, cornerRadius: 8)
                                .frame(width: 44, height: 60)

                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.groupTitle.isEmpty ? item.title : "\(item.groupTitle) · \(item.title)")
                                    .font(.subheadline.weight(.medium))
                                    .lineLimit(2)
                                Text("\(item.state.name) · \(KiraFormatters.byteCount(item.downloadedBytes)) / \(KiraFormatters.byteCount(item.totalBytes))")
                                    .font(.caption2)
                                    .foregroundStyle(item.state == .completed ? .green : .secondary)
                                if let err = item.errorReason, !err.isEmpty {
                                    Text(err).font(.caption2).foregroundStyle(.red).lineLimit(2)
                                }
                            }

                            Spacer()

                            if item.state == .completed {
                                Button("播放") {
                                    let bgmId = payload?.bgmId ?? Int64(item.groupId) ?? 0
                                    let launch = AnimePlaybackLaunchPayload(
                                        bgmId: bgmId,
                                        animeTitle: item.groupTitle.isEmpty ? item.title : item.groupTitle,
                                        coverUrl: item.coverUrl,
                                        episodeId: payload?.episodeId ?? item.itemKey,
                                        episodeIndex: payload?.episodeIndex ?? 0,
                                        episodeTitle: payload?.episodeTitle ?? item.title,
                                        ruleName: payload?.ruleName ?? "",
                                        detailUrl: payload?.detailUrl ?? "",
                                        roadIndex: 0,
                                        episodePageUrl: payload?.episodePageUrl ?? "",
                                        offlineItemId: item.id,
                                        roads: []
                                    )
                                    container.presentAnimePlayer(launch)
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                            } else if item.state == .downloading || item.state == .resolving || item.state == .queued {
                                Button("暂停") {
                                    container.animeOfflineManager.pause(id: item.id)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            } else if item.state == .paused || item.state == .failed {
                                Button(item.state == .failed ? "重试" : "继续") {
                                    container.animeOfflineManager.resume(id: item.id)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                        .swipeActions {
                            Button("删除", role: .destructive) {
                                Task { await container.animeOfflineManager.remove(id: item.id) }
                            }
                            if item.state == .completed || item.state == .failed {
                                Button("重下") {
                                    Task {
                                        let ok = await container.animeOfflineManager.redownload(id: item.id)
                                        container.showToast(ok ? "已重新加入离线队列" : "重下失败，请检查关联规则")
                                    }
                                }
                                .tint(.orange)
                            }
                        }
                    }
                }
            }
            .id("anime_offline_section")
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder
    private var musicLibraryContent: some View {
        List {
            Section("歌单（红心 / 自建 / 只读导入）") {
                ForEach(container.playlists, id: \.id) { pl in
                    NavigationLink {
                        MusicPlaylistDetailView(container: container, playlistId: pl.id)
                    } label: {
                        HStack(spacing: 12) {
                            DomainCachedImage(urlString: pl.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                                .frame(width: 48, height: 48)
                            VStack(alignment: .leading, spacing: 2) {
                                HStack(spacing: 6) {
                                    Text(pl.name).font(.subheadline.weight(.semibold))
                                    if pl.kind == .importedReadonly {
                                        Text("只读同步")
                                            .font(.caption2)
                                            .padding(.horizontal, 5)
                                            .padding(.vertical, 1)
                                            .background(.orange.opacity(0.18), in: Capsule())
                                    }
                                }
                                Text("\(pl.trackCount) 首曲目")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }

            Section("离线音乐下载 (\(container.musicOfflineDownloads.count))") {
                if container.musicOfflineDownloads.isEmpty {
                    Text("暂无音乐离线任务，可在音乐播放页点击下载图标离线保存。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(container.musicOfflineDownloads, id: \.id) { item in
                        HStack {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.title).font(.subheadline.weight(.medium))
                                Text("\(item.state.name) · \(KiraFormatters.byteCount(item.downloadedBytes)) / \(KiraFormatters.byteCount(item.totalBytes))")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                if let err = item.errorReason, !err.isEmpty {
                                    Text(err).font(.caption2).foregroundStyle(.red)
                                }
                            }
                            Spacer()
                            if item.state == .downloading || item.state == .resolving {
                                Button("暂停") {
                                    Task { try? await container.facade.musicOfflineManager.pause(id: item.id) }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            } else if item.state == .paused || item.state == .failed {
                                Button("继续") {
                                    Task { try? await container.facade.musicOfflineManager.resume(id: item.id) }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                        .swipeActions {
                            Button("删除", role: .destructive) {
                                Task { try? await container.facade.musicOfflineManager.remove(id: item.id) }
                            }
                        }
                    }
                }
            }
            .id("music_offline_section")
        }
        .listStyle(.insetGrouped)
    }
}

// MARK: - Music Playlist Detail

struct MusicPlaylistDetailView: View {
    @Bindable var container: KiraIOSContainer
    let playlistId: String
    @Environment(\.dismiss) private var dismiss
    @State private var renameText: String = ""
    @State private var showRenameAlert: Bool = false

    private var playlist: Playlist? {
        container.playlists.first { $0.id == playlistId }
    }

    var body: some View {
        Group {
            if let pl = playlist {
                List {
                    Section {
                        if pl.kind == .importedReadonly {
                            HStack(spacing: 12) {
                                Button("刷新同步") {
                                    Task {
                                        do {
                                            _ = try await container.facade.refreshImportedPlaylistById(playlistId: pl.id)
                                            container.showToast("已刷新导入歌单")
                                        } catch {
                                            container.showToast(error.localizedDescription)
                                        }
                                    }
                                }
                                .buttonStyle(.bordered)

                                Button("复制为自建歌单") {
                                    Task {
                                        if let forked = try? await container.facade.musicPlaylistStore.forkImportedAsCustom(playlistId: pl.id, customName: nil) {
                                            container.showToast("已生成自建副本：\(forked.name)")
                                        }
                                    }
                                }
                                .buttonStyle(.borderedProminent)
                            }
                        } else if !pl.tracks.isEmpty {
                            Button("播放全部 (\(pl.tracks.count))") {
                                if container.isExclusiveForegroundActive && container.animePlayerController.isPiPActive {
                                    container.showToast("画中画播放中，请先关闭画中画")
                                } else {
                                    container.facade.musicPlaybackController.playQueue(queue: pl.tracks, startIndex: 0)
                                }
                            }
                        }
                    }

                    Section("曲目") {
                        ForEach(pl.tracks, id: \.key.serialized) { track in
                            AudioTrackRowView(container: container, track: track, queue: pl.tracks)
                                .swipeActions {
                                    if !pl.isReadOnly {
                                        Button("移除", role: .destructive) {
                                            Task {
                                                try? await container.facade.musicPlaylistStore.removeTrack(playlistId: pl.id, trackKey: track.key)
                                            }
                                        }
                                    }
                                }
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .navigationTitle(pl.name)
                .toolbar {
                    if !pl.isSystemFavorites {
                        ToolbarItem(placement: .topBarTrailing) {
                            Menu {
                                if pl.kind == .custom {
                                    Button("重命名") {
                                        renameText = pl.name
                                        showRenameAlert = true
                                    }
                                }
                                Button("删除歌单", role: .destructive) {
                                    Task {
                                        try? await container.facade.musicPlaylistStore.deletePlaylist(playlistId: pl.id)
                                        dismiss()
                                    }
                                }
                            } label: {
                                Image(systemName: "ellipsis.circle")
                            }
                        }
                    }
                }
                .alert("重命名歌单", isPresented: $showRenameAlert) {
                    TextField("新名称", text: $renameText)
                    Button("保存") {
                        Task {
                            try? await container.facade.musicPlaylistStore.renameCustomPlaylist(playlistId: pl.id, newName: renameText)
                        }
                    }
                    Button("取消", role: .cancel) {}
                }
            } else {
                ContentUnavailableView("歌单不存在", systemImage: "music.note.list")
            }
        }
        .onAppear { container.currentRoute = .musicPlaylist(playlistId) }
    }
}

// MARK: - Profile & Storage Settings

struct ProfileView: View {
    @Bindable var container: KiraIOSContainer
    @State private var apiBaseUrlInput: String = ""

    var body: some View {
        List {
            Section("快捷管理") {
                NavigationLink {
                    RuleManagerView(container: container)
                } label: {
                    Label("番剧解析规则 (\(container.rules.count))", systemImage: "doc.text")
                }

                NavigationLink {
                    MusicSourceConfigView(container: container)
                } label: {
                    Label("洛雪音乐音源 (\(container.lxScripts.count))", systemImage: "waveform")
                }

                NavigationLink {
                    StorageSettingsView(container: container)
                } label: {
                    Label("分域存储与缓存管理", systemImage: "internaldrive")
                }
            }

            Section("服务地址（热切换仅重建网络容器，不中断本地播歌）") {
                TextField("https://api.example.com/", text: $apiBaseUrlInput)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.footnote)
                Button("保存并重建网络容器") {
                    container.reloadNetworkContainer(apiBaseUrl: apiBaseUrlInput)
                    container.showToast("已更新后端地址（本地数据与播歌会话保持不断）")
                }
            }

            Section("最近观看历史 (\(container.watchHistory.count))") {
                if container.watchHistory.isEmpty {
                    Text("暂无观看历史").font(.footnote).foregroundStyle(.secondary)
                } else {
                    ForEach(container.watchHistory.prefix(10), id: \.bgmId) { record in
                        NavigationLink {
                            AnimeDetailView(container: container, bgmId: record.bgmId, initialTitle: record.title)
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(record.title).font(.subheadline.weight(.medium))
                                Text(record.episodeTitle).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle("我的")
        .onAppear {
            container.currentRoute = .profile
            apiBaseUrlInput = container.settings.apiBaseUrl
        }
    }
}

struct StorageSettingsView: View {
    @Bindable var container: KiraIOSContainer
    @State private var musicUsage: DomainStorageUsage?
    @State private var animeUsage: DomainStorageUsage?
    @State private var musicQuotaBytes: Int64 = StreamCacheQuotaPolicy.defaultBytes
    @State private var animeQuotaBytes: Int64 = StreamCacheQuotaPolicy.defaultBytes

    private let quotaOptions: [(String, Int64)] = [
        ("128 MB", 128 * 1024 * 1024),
        ("256 MB", 256 * 1024 * 1024),
        ("512 MB", 512 * 1024 * 1024),
        ("1 GB", 1024 * 1024 * 1024),
    ]

    var body: some View {
        List {
            Section("音乐域存储") {
                if let u = musicUsage {
                    LabeledContent("离线音频（受保护）", value: "\(KiraFormatters.byteCount(u.offlineBytes)) (\(u.offlineItemCount) 首)")
                    LabeledContent("在线流缓存", value: KiraFormatters.byteCount(u.streamCacheBytes))
                    LabeledContent("封面与歌词缓存", value: KiraFormatters.byteCount(u.metaCoverBytes))
                }
                Picker("流缓存上限", selection: $musicQuotaBytes) {
                    ForEach(quotaOptions, id: \.1) { label, bytes in
                        Text(label).tag(bytes)
                    }
                }
                .onChange(of: musicQuotaBytes) { _, newQuota in
                    Task {
                        try? await container.facade.updateDomainStreamQuota(domainId: "music", maxBytes: newQuota)
                        await refreshUsage()
                    }
                }
                Button("管理离线音乐") {
                    container.openOfflineDownloads(domain: .music)
                }
                Button("清理音乐临时流缓存") {
                    Task {
                        let result = try? await container.facade.clearDomainTemporaryCache(domainId: "music", tier: .streamCache)
                        await refreshUsage()
                        if let partial = result as? ClearCacheResultPartialFailure {
                            container.showToast("已释放 \(KiraFormatters.byteCount(partial.freedBytes))，剩余 \(KiraFormatters.byteCount(partial.remainingBytes))（\(partial.reason)）")
                        } else {
                            container.showToast("已清理音乐流缓存（离线音频与歌单零丢失）")
                        }
                    }
                }
                Button("清理音乐封面与歌词缓存") {
                    Task {
                        _ = try? await container.facade.clearDomainTemporaryCache(domainId: "music", tier: .metaCoverCache)
                        container.imageCache.clearMemory()
                        await refreshUsage()
                        container.showToast("已清理音乐封面缓存")
                    }
                }
            }

            Section("番剧域存储") {
                if let u = animeUsage {
                    LabeledContent("离线番剧（受保护）", value: "\(KiraFormatters.byteCount(u.offlineBytes)) (\(u.offlineItemCount) 集)")
                    LabeledContent("在线视频流缓存", value: KiraFormatters.byteCount(u.streamCacheBytes))
                    LabeledContent("番剧目录与封面缓存", value: KiraFormatters.byteCount(u.metaCoverBytes))
                }
                Picker("视频流缓存上限", selection: $animeQuotaBytes) {
                    ForEach(quotaOptions, id: \.1) { label, bytes in
                        Text(label).tag(bytes)
                    }
                }
                .onChange(of: animeQuotaBytes) { _, newQuota in
                    Task {
                        try? await container.facade.updateDomainStreamQuota(domainId: "anime", maxBytes: newQuota)
                        await refreshUsage()
                    }
                }
                Button("管理离线番剧") {
                    container.openOfflineDownloads(domain: .anime)
                }
                Button("清理番剧临时流缓存") {
                    Task {
                        let result = try? await container.facade.clearDomainTemporaryCache(domainId: "anime", tier: .streamCache)
                        await refreshUsage()
                        if let partial = result as? ClearCacheResultPartialFailure {
                            container.showToast("已释放 \(KiraFormatters.byteCount(partial.freedBytes))，剩余 \(KiraFormatters.byteCount(partial.remainingBytes))（\(partial.reason)）")
                        } else {
                            container.showToast("已清理番剧视频流缓存（离线番剧与追番零丢失）")
                        }
                    }
                }
                Button("清理番剧元数据与封面缓存") {
                    Task {
                        _ = try? await container.facade.clearDomainTemporaryCache(domainId: "anime", tier: .metaCoverCache)
                        container.imageCache.clearMemory()
                        await refreshUsage()
                        container.showToast("已清理番剧封面缓存（追番与历史零丢失）")
                    }
                }
            }
        }
        .navigationTitle("存储管理")
        .onAppear { container.currentRoute = .storageSettings }
        .task { await refreshUsage() }
    }

    private func refreshUsage() async {
        musicUsage = try? await container.facade.inspectDomainStorageUsage(domainId: "music")
        animeUsage = try? await container.facade.inspectDomainStorageUsage(domainId: "anime")
        if let q = try? await container.facade.getDomainStreamQuota(domainId: "music") {
            musicQuotaBytes = q.int64Value
        }
        if let aq = try? await container.facade.getDomainStreamQuota(domainId: "anime") {
            animeQuotaBytes = aq.int64Value
        }
    }
}
