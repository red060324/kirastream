import KiraStreamKit
import SwiftUI

// MARK: - Anime Hub

struct AnimeHubView: View {
    @Bindable var container: KiraIOSContainer
    @State private var popular: [AnimeSummary] = []
    @State private var calendarDays: [CalendarDay] = []
    @State private var selectedSection: Int = 0
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?
    @State private var showSearch: Bool = false

    var body: some View {
        VStack(spacing: 0) {
            Picker("分区", selection: $selectedSection) {
                Text("热门番剧").tag(0)
                Text("每日放送").tag(1)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 8)

            if isLoading && popular.isEmpty && calendarDays.isEmpty {
                Spacer()
                ProgressView("正在加载番剧目录…")
                Spacer()
            } else if let errorMessage, popular.isEmpty && calendarDays.isEmpty {
                ContentUnavailableView {
                    Label("目录暂不可用", systemImage: "wifi.exclamationmark")
                } description: {
                    Text(errorMessage)
                } actions: {
                    Button("重试") {
                        Task { await loadData(forceRefresh: true) }
                    }
                }
            } else if selectedSection == 0 {
                List(popular, id: \.bgmId) { anime in
                    NavigationLink {
                        AnimeDetailView(container: container, bgmId: anime.bgmId, initialTitle: anime.displayTitle)
                    } label: {
                        AnimeRowView(anime: anime, cache: container.imageCache)
                    }
                }
                .listStyle(.plain)
                .refreshable { await loadData(forceRefresh: true) }
            } else {
                List {
                    ForEach(calendarDays, id: \.weekday) { day in
                        Section(day.weekdayCn) {
                            ForEach(day.items, id: \.bgmId) { anime in
                                NavigationLink {
                                    AnimeDetailView(container: container, bgmId: anime.bgmId, initialTitle: anime.displayTitle)
                                } label: {
                                    AnimeRowView(anime: anime, cache: container.imageCache)
                                }
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .refreshable { await loadData(forceRefresh: true) }
            }
        }
        .navigationTitle("番剧")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showSearch = true
                } label: {
                    Image(systemName: "magnifyingglass")
                }
                .accessibilityLabel("搜索番剧")
            }
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink {
                    RuleManagerView(container: container)
                } label: {
                    Image(systemName: "slider.horizontal.3")
                }
                .accessibilityLabel("规则源管理")
            }
        }
        .navigationDestination(isPresented: $showSearch) {
            AnimeSearchView(container: container, initialQuery: container.pendingAnimeSearchQuery ?? "")
        }
        .onAppear {
            container.currentRoute = .animeHub
            if container.pendingAnimeSearchQuery != nil {
                showSearch = true
            }
        }
        .onChange(of: container.pendingAnimeSearchQuery) { _, newVal in
            if newVal != nil {
                showSearch = true
            }
        }
        .task {
            if popular.isEmpty {
                await loadData(forceRefresh: false)
            }
        }
    }

    private func loadData(forceRefresh: Bool) async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let page = try await container.facade.fetchPopular(
                sort: "heat",
                tag: "",
                limit: 24,
                offset: 0,
                forceRefresh: forceRefresh
            )
            let days = try await container.facade.fetchCalendar(forceRefresh: forceRefresh)
            if !Task.isCancelled {
                popular = page.items
                calendarDays = days
            }
        } catch {
            if !Task.isCancelled {
                errorMessage = error.localizedDescription
            }
        }
    }
}

private struct AnimeRowView: View {
    let anime: AnimeSummary
    let cache: SharedMemoryImageCache

    var body: some View {
        HStack(spacing: 12) {
            DomainCachedImage(urlString: anime.coverUrl, domainId: "anime", cache: cache, cornerRadius: 8)
                .frame(width: 60, height: 84)
            VStack(alignment: .leading, spacing: 4) {
                Text(anime.displayTitle)
                    .font(.headline)
                    .lineLimit(2)
                HStack(spacing: 8) {
                    if anime.rating > 0 {
                        Label(CatalogFormatters.shared.formatRating(score: anime.rating), systemImage: "star.fill")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.orange)
                    }
                    if anime.rank > 0 {
                        Text("Ranked #\(anime.rank)")
                            .font(.caption2.weight(.medium))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(.secondary.opacity(0.15), in: Capsule())
                    }
                }
                if !anime.airDate.isEmpty {
                    Text(anime.airDate)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Anime Search (`tag:<label>` + keyword)

struct AnimeSearchView: View {
    @Bindable var container: KiraIOSContainer
    @State var queryText: String
    @State private var results: [AnimeSummary] = []
    @State private var isSearching: Bool = false
    @State private var errorMessage: String?

    init(container: KiraIOSContainer, initialQuery: String = "") {
        self.container = container
        _queryText = State(initialValue: initialQuery)
    }

    var body: some View {
        Group {
            if isSearching {
                ProgressView("搜索中…")
            } else if let errorMessage {
                ContentUnavailableView {
                    Label("搜索失败", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(errorMessage)
                } actions: {
                    Button("重试") { Task { await executeSearch() } }
                }
            } else if results.isEmpty {
                ContentUnavailableView(
                    "输入番名或 tag:标签 搜索",
                    systemImage: "magnifyingglass",
                    description: Text("例如：tag:校园 或 番剧标题")
                )
            } else {
                List(results, id: \.bgmId) { anime in
                    NavigationLink {
                        AnimeDetailView(container: container, bgmId: anime.bgmId, initialTitle: anime.displayTitle)
                    } label: {
                        AnimeRowView(anime: anime, cache: container.imageCache)
                    }
                }
                .listStyle(.plain)
            }
        }
        .navigationTitle("搜索番剧")
        .searchable(text: $queryText, prompt: "番剧名称或 tag:标签")
        .onSubmit(of: .search) {
            Task { await executeSearch() }
        }
        .onAppear {
            container.currentRoute = .animeSearch
            if let pending = container.pendingAnimeSearchQuery {
                queryText = pending
                container.pendingAnimeSearchQuery = nil
                Task { await executeSearch() }
            } else if !queryText.isEmpty && results.isEmpty {
                Task { await executeSearch() }
            }
        }
    }

    private func executeSearch() async {
        let trimmed = queryText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        isSearching = true
        errorMessage = nil
        defer { isSearching = false }
        do {
            let list = try await container.facade.searchAnimes(rawInput: trimmed, limit: 25)
            if !Task.isCancelled {
                results = list
            }
        } catch {
            if !Task.isCancelled {
                errorMessage = error.localizedDescription
            }
        }
    }
}

// MARK: - 4-Tab Anime Detail (`I-10` / `U-5`: Overview, Episodes, Relations + OST Preview, Lazy Characters)

enum AnimeDetailTab: String, CaseIterable {
    case overview = "概览"
    case episodes = "选集"
    case relations = "关联"
    case characters = "角色"
}

struct AnimeDetailView: View {
    @Bindable var container: KiraIOSContainer
    let bgmId: Int64
    let initialTitle: String

    @State private var selectedTab: AnimeDetailTab = .overview
    @State private var detail: AnimeDetail?
    @State private var relations: [RelatedSubject] = []
    @State private var characters: [AnimeCharacter] = []
    @State private var hasLoadedCharacters: Bool = false
    @State private var isLoadingCharacters: Bool = false
    @State private var charactersError: String?
    @State private var isLoadingDetail: Bool = false
    @State private var detailError: String?

    @State private var rulePreviewHits: [RuleSearchHit] = []
    @State private var rulePreviewNotice: String?
    @State private var stage2AlertMessage: String?
    @State private var selectedOstSubject: RelatedSubject?

    var body: some View {
        VStack(spacing: 0) {
            Picker("详情页签", selection: $selectedTab) {
                ForEach(AnimeDetailTab.allCases, id: \.self) { tab in
                    Text(tab.rawValue).tag(tab)
                }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            .padding(.vertical, 8)

            if isLoadingDetail && detail == nil {
                Spacer()
                ProgressView("加载番剧详情…")
                Spacer()
            } else if let detailError, detail == nil {
                ContentUnavailableView {
                    Label("加载失败", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(detailError)
                } actions: {
                    Button("重试") { Task { await loadDetailAndRelations() } }
                }
            } else if let detail {
                switch selectedTab {
                case .overview:
                    overviewContent(detail)
                case .episodes:
                    episodesContent(detail)
                case .relations:
                    relationsContent(detail)
                case .characters:
                    charactersContent()
                }
            }
        }
        .navigationTitle(detail?.anime.displayTitle ?? initialTitle)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            container.currentRoute = .animeDetail(bgmId)
        }
        .task(id: bgmId) {
            // Reset per-anime state when switching between related anime
            selectedTab = .overview
            characters = []
            hasLoadedCharacters = false
            charactersError = nil
            rulePreviewHits = []
            rulePreviewNotice = nil
            await loadDetailAndRelations()
        }
        .task(id: "\(bgmId)::\(selectedTab.rawValue)") {
            // Strictly lazy-load Characters ONLY when user opens the Characters tab; auto-cancels on anime switch
            guard selectedTab == .characters, !hasLoadedCharacters else { return }
            await loadCharacters()
        }
        .alert("Stage 2 能力预告", isPresented: Binding(
            get: { stage2AlertMessage != nil },
            set: { if !$0 { stage2AlertMessage = nil } }
        )) {
            Button("知道了", role: .cancel) {}
        } message: {
            Text(stage2AlertMessage ?? "")
        }
        .sheet(item: $selectedOstSubject) { ost in
            RelatedOstPreviewSheet(
                container: container,
                subject: ost,
                fallbackAnimeTitle: detail?.anime.displayTitle ?? initialTitle
            )
        }
    }

    @ViewBuilder
    private func overviewContent(_ detail: AnimeDetail) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top, spacing: 14) {
                    DomainCachedImage(urlString: detail.anime.coverUrl, domainId: "anime", cache: container.imageCache, cornerRadius: 12)
                        .frame(width: 112, height: 156)

                    VStack(alignment: .leading, spacing: 8) {
                        Text(detail.anime.displayTitle)
                            .font(.title3.bold())
                        if !detail.anime.title.isEmpty && detail.anime.title != detail.anime.displayTitle {
                            Text(detail.anime.title)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        HStack(spacing: 10) {
                            if detail.anime.rating > 0 {
                                Label(CatalogFormatters.shared.formatRating(score: detail.anime.rating), systemImage: "star.fill")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(.orange)
                            }
                            if detail.anime.rank > 0 {
                                Text("Ranked #\(detail.anime.rank)")
                                    .font(.caption.weight(.medium))
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(.secondary.opacity(0.15), in: Capsule())
                            }
                        }
                        favoriteMenu(for: detail)
                    }
                }

                if !detail.tags.isEmpty {
                    Text("标签（点击按标签搜索）")
                        .font(.headline)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 8)], alignment: .leading, spacing: 8) {
                        ForEach(detail.tags, id: \.self) { tag in
                            Button {
                                container.openAnimeTagSearch(tag)
                            } label: {
                                Text("#\(tag)")
                                    .font(.caption.weight(.medium))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .frame(maxWidth: .infinity)
                                    .background(Color.accentColor.opacity(0.14), in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                if !detail.summary.isEmpty {
                    Text("简介")
                        .font(.headline)
                    Text(detail.summary)
                        .font(.body)
                        .foregroundStyle(.secondary)
                }
            }
            .padding()
        }
    }

    @ViewBuilder
    private func favoriteMenu(for detail: AnimeDetail) -> some View {
        let existing = container.animeFavorites.first { $0.bgmId == detail.anime.bgmId }
        Menu {
            ForEach([FavoriteStatus.watching, FavoriteStatus.wish, FavoriteStatus.completed], id: \.name) { status in
                Button(status.label) {
                    container.facade.libraryStore.setFavoriteStatus(
                        bgmId: detail.anime.bgmId,
                        title: detail.anime.displayTitle,
                        originalTitle: detail.anime.title,
                        coverUrl: detail.anime.coverUrl,
                        rating: detail.anime.rating,
                        status: status
                    )
                    container.showToast("已标记为「\(status.label)」")
                }
            }
            if existing != nil {
                Button("取消收藏", role: .destructive) {
                    container.facade.libraryStore.setFavoriteStatus(
                        bgmId: detail.anime.bgmId,
                        title: detail.anime.displayTitle,
                        originalTitle: detail.anime.title,
                        coverUrl: detail.anime.coverUrl,
                        rating: detail.anime.rating,
                        status: nil
                    )
                    container.showToast("已取消收藏")
                }
            }
        } label: {
            Label(existing?.status.label ?? "加入追番", systemImage: existing != nil ? "heart.fill" : "heart")
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(Color.accentColor.opacity(0.15), in: Capsule())
        }
    }

    @ViewBuilder
    private func episodesContent(_ detail: AnimeDetail) -> some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Stage 1 说明：iOS 番剧视频播控、画中画、离线缓存与网页人机验证将于 Stage 2 独立交付。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    if !container.rules.isEmpty {
                        Button("使用已安装规则预检片源") {
                            Task { await previewRules(keyword: detail.anime.displayTitle) }
                        }
                        .font(.footnote.weight(.medium))
                    } else {
                        NavigationLink("前往导入解析规则") {
                            RuleManagerView(container: container)
                        }
                        .font(.footnote.weight(.medium))
                    }
                    if let notice = rulePreviewNotice {
                        Text(notice)
                            .font(.caption)
                            .foregroundStyle(.orange)
                    }
                    ForEach(rulePreviewHits, id: \.detailUrl) { hit in
                        Text("[\(hit.ruleName)] \(hit.title)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            } header: {
                Text("片源与离线状态")
            }

            Section("正片选集 (\(detail.episodes.count))") {
                ForEach(detail.episodes, id: \.bgmEpId) { ep in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("第 \(CatalogFormatters.shared.formatEpisodeNumber(epNumber: ep.epNumber)) 话 · \(ep.titleCn.isEmpty ? ep.title : ep.titleCn)")
                                .font(.subheadline)
                            if !ep.airDate.isEmpty {
                                Text(ep.airDate)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                        Button("播放") {
                            stage2AlertMessage = "番剧视频播控与画中画（AVPlayerLayer + PiP + 番剧离线）将在 Stage 2 交付。"
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button {
                            stage2AlertMessage = "番剧离线下载将于 Stage 2 接入；当前 Stage 1 已完整开放音乐离线下载。"
                        } label: {
                            Image(systemName: "arrow.down.circle")
                        }
                        .buttonStyle(.borderless)
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder
    private func relationsContent(_ detail: AnimeDetail) -> some View {
        let relatedAnime = relations.filter { $0.kind == .anime }
        let relatedMusic = relations.filter { $0.kind == .music }
        if relations.isEmpty {
            ContentUnavailableView("暂无关联条目", systemImage: "link")
        } else {
            List {
                if !relatedAnime.isEmpty {
                    Section("关联番剧") {
                        ForEach(relatedAnime, id: \.bgmId) { item in
                            NavigationLink {
                                AnimeDetailView(container: container, bgmId: item.bgmId, initialTitle: item.displayTitle)
                            } label: {
                                HStack(spacing: 12) {
                                    DomainCachedImage(urlString: item.coverUrl, domainId: "anime", cache: container.imageCache, cornerRadius: 8)
                                        .frame(width: 48, height: 64)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(item.displayTitle).font(.subheadline.weight(.medium))
                                        Text(item.relation).font(.caption).foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
                if !relatedMusic.isEmpty {
                    Section("关联音乐（OP / ED / OST 试听）") {
                        ForEach(relatedMusic, id: \.bgmId) { item in
                            Button {
                                selectedOstSubject = item
                            } label: {
                                HStack(spacing: 12) {
                                    // Music OST rows strictly use the "music" domain cover cache!
                                    DomainCachedImage(urlString: item.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                                        .frame(width: 48, height: 48)
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(item.displayTitle)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.primary)
                                        Text(item.relation.isEmpty ? "原声音乐" : item.relation)
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Image(systemName: "play.circle.fill")
                                        .foregroundStyle(Color.accentColor)
                                }
                            }
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
        }
    }

    @ViewBuilder
    private func charactersContent() -> some View {
        if isLoadingCharacters {
            Spacer()
            ProgressView("正在加载角色列表…")
            Spacer()
        } else if let charactersError {
            ContentUnavailableView {
                Label("角色加载失败", systemImage: "person.crop.circle.badge.exclamationmark")
            } description: {
                Text(charactersError)
            } actions: {
                Button("重试") {
                    Task { await loadCharacters() }
                }
            }
        } else if characters.isEmpty {
            ContentUnavailableView("暂无角色信息", systemImage: "person.2")
        } else {
            List(characters, id: \.id) { ch in
                HStack(spacing: 12) {
                    DomainCachedImage(urlString: ch.avatarUrl, domainId: "anime", cache: container.imageCache, cornerRadius: 24)
                        .frame(width: 48, height: 48)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(ch.name).font(.subheadline.weight(.semibold))
                        HStack(spacing: 8) {
                            if !ch.relation.isEmpty {
                                Text(ch.relation).font(.caption).foregroundStyle(.secondary)
                            }
                            if !ch.cvName.isEmpty {
                                Text("CV: \(ch.cvName)").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .listStyle(.plain)
        }
    }

    private func loadDetailAndRelations() async {
        isLoadingDetail = true
        detailError = nil
        defer { isLoadingDetail = false }
        do {
            let loadedDetail = try await container.facade.fetchAnimeDetail(bgmId: bgmId, forceRefresh: false)
            let loadedRelations = (try? await container.facade.fetchAnimeRelations(bgmId: bgmId, forceRefresh: false)) ?? []
            if !Task.isCancelled {
                detail = loadedDetail
                relations = loadedRelations
            }
        } catch {
            if !Task.isCancelled {
                detailError = error.localizedDescription
            }
        }
    }

    private func loadCharacters() async {
        isLoadingCharacters = true
        charactersError = nil
        defer { isLoadingCharacters = false }
        do {
            let loaded = try await container.facade.fetchAnimeCharacters(bgmId: bgmId, forceRefresh: false)
            if !Task.isCancelled {
                characters = loaded
                hasLoadedCharacters = true
            }
        } catch {
            if !Task.isCancelled {
                charactersError = error.localizedDescription
            }
        }
    }

    private func previewRules(keyword: String) async {
        guard let firstRule = container.rules.first else { return }
        rulePreviewNotice = nil
        do {
            let hits = try await container.facade.searchRuleCandidates(rule: firstRule, keyword: keyword)
            if !Task.isCancelled {
                rulePreviewHits = hits
                if hits.isEmpty {
                    rulePreviewNotice = "未命中公开候选，请尝试其他规则。"
                }
            }
        } catch {
            if !Task.isCancelled {
                let msg = error.localizedDescription
                if msg.localizedCaseInsensitiveContains("verification") || msg.contains("人机验证") {
                    rulePreviewNotice = "该站点触发人机验证：Stage 1 暂不支持网页验证页，请更换规则或等待 Stage 2。"
                } else {
                    rulePreviewNotice = "预检提示：\(msg)"
                }
            }
        }
    }
}

extension RelatedSubject: @retroactive Identifiable {
    public var id: Int64 { bgmId }
}

// MARK: - Shell-Bridged Related OST Preview Sheet (`I-10` / `U-5` + `REV-21`)

struct RelatedOstPreviewSheet: View {
    @Bindable var container: KiraIOSContainer
    let subject: RelatedSubject
    let fallbackAnimeTitle: String

    @Environment(\.dismiss) private var dismiss
    @State private var candidates: [AudioTrack] = []
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?

    private var hasActiveMusicSource: Bool {
        container.lxScripts.contains { $0.isActive }
    }

    var body: some View {
        NavigationStack {
            Group {
                if !hasActiveMusicSource {
                    ContentUnavailableView {
                        Label("尚未配置音乐音源", systemImage: "music.quarternote.3")
                    } description: {
                        Text("安装并启用洛雪音乐音源后即可直连试听《\(subject.displayTitle)》。")
                    } actions: {
                        Button("前往配置音源") {
                            dismiss()
                            container.selectTab(.music)
                        }
                        .buttonStyle(.borderedProminent)
                    }
                } else if isLoading {
                    ProgressView("正在清洗曲名并检索五平台候选…")
                } else if let errorMessage {
                    ContentUnavailableView {
                        Label("检索失败", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(errorMessage)
                    } actions: {
                        Button("重试") { Task { await loadCandidates() } }
                        Button("前往音乐搜索") {
                            dismiss()
                            container.selectTab(.music)
                        }
                    }
                } else if candidates.isEmpty {
                    ContentUnavailableView {
                        Label("未找到匹配曲目", systemImage: "music.note")
                    } description: {
                        Text("可前往音乐搜索手动输入关键字检索。")
                    } actions: {
                        Button("重试") { Task { await loadCandidates() } }
                        Button("前往音乐搜索") {
                            dismiss()
                            container.selectTab(.music)
                        }
                    }
                } else {
                    List(candidates, id: \.key.serialized) { track in
                        Button {
                            container.facade.musicPlaybackController.playTrack(track: track, queue: candidates)
                            dismiss()
                        } label: {
                            HStack(spacing: 12) {
                                // Strictly writes to "music" domain cover cache, zero anime disk pollution!
                                DomainCachedImage(urlString: track.coverUrl, domainId: "music", cache: container.imageCache, cornerRadius: 8)
                                    .frame(width: 46, height: 46)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(track.title)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                    Text(track.displaySubtitle)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                                Spacer()
                                Text(track.key.sourceCode.uppercased())
                                    .font(.caption2.weight(.semibold))
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(.secondary.opacity(0.15), in: Capsule())
                            }
                        }
                    }
                    .listStyle(.plain)
                }
            }
            .navigationTitle("试听 · \(subject.displayTitle)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .task(id: subject.bgmId) {
                guard hasActiveMusicSource else { return }
                await loadCandidates()
            }
        }
    }

    private func loadCandidates() async {
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let tracks = try await container.facade.searchOstCandidates(
                rawTitle: subject.displayTitle,
                fallbackAnimeTitle: fallbackAnimeTitle
            )
            if !Task.isCancelled {
                candidates = tracks
            }
        } catch {
            if !Task.isCancelled {
                errorMessage = error.localizedDescription
            }
        }
    }
}

// MARK: - Kazumi Rule Manager

struct RuleManagerView: View {
    @Bindable var container: KiraIOSContainer
    @State private var rawJsonInput: String = ""
    @State private var showImportSheet: Bool = false

    var body: some View {
        Group {
            if container.rules.isEmpty {
                ContentUnavailableView {
                    Label("尚未导入解析规则", systemImage: "doc.text.magnifyingglass")
                } description: {
                    Text("导入用户自选 Kazumi JSON 规则后可在番剧选集页预检片源。")
                } actions: {
                    Button("粘贴导入规则") { showImportSheet = true }
                        .buttonStyle(.borderedProminent)
                }
            } else {
                List {
                    ForEach(container.rules, id: \.name) { rule in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(rule.name).font(.headline)
                            Text("版本 \(rule.version) · \(rule.baseURL)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    .onDelete { offsets in
                        for idx in offsets {
                            let name = container.rules[idx].name
                            container.facade.ruleStore.removeRule(name: name)
                        }
                    }
                }
            }
        }
        .navigationTitle("番剧规则源")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("导入") { showImportSheet = true }
            }
        }
        .onAppear { container.currentRoute = .ruleManager }
        .sheet(isPresented: $showImportSheet) {
            NavigationStack {
                VStack(spacing: 12) {
                    TextEditor(text: $rawJsonInput)
                        .font(.footnote.monospaced())
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(.secondary.opacity(0.3)))
                        .padding()
                }
                .navigationTitle("粘贴 Kazumi 规则 JSON")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("取消") { showImportSheet = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("导入") {
                            let count = container.facade.ruleStore.importFromRaw(rawInput: rawJsonInput)
                            container.showToast(count > 0 ? "已导入 \(count) 条规则" : "规则 JSON 解析失败")
                            if count > 0 {
                                rawJsonInput = ""
                                showImportSheet = false
                            }
                        }
                    }
                }
            }
        }
    }
}
