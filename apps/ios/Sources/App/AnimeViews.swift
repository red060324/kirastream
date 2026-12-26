import KiraIOSCore
import KiraStreamKit
import SwiftUI

/// Offline episode entry merged for an anime (`bgmId`) independent of rules or network connectivity (`V-10.a` / `V-17.a`).
public struct MergedOfflineAnimeEpisode: Equatable, Identifiable {
    public let id: String
    public let episodeId: String
    public let episodeIndex: Int
    public let episodeTitle: String
    public let ruleName: String
    public let detailUrl: String
    public let episodePageUrl: String
    public let downloadedBytes: Int64

    public static func mergeCompleted(
        bgmId: Int64,
        downloads: [OfflineDownloadItem]
    ) -> [MergedOfflineAnimeEpisode] {
        let groupKey = String(bgmId)
        return downloads
            .filter { $0.groupId == groupKey && $0.state == .completed }
            .map { item -> MergedOfflineAnimeEpisode in
                let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef)
                return MergedOfflineAnimeEpisode(
                    id: item.id,
                    episodeId: payload?.episodeId ?? item.itemKey,
                    episodeIndex: payload?.episodeIndex ?? 0,
                    episodeTitle: payload?.episodeTitle ?? item.title,
                    ruleName: payload?.ruleName ?? "",
                    detailUrl: payload?.detailUrl ?? "",
                    episodePageUrl: payload?.episodePageUrl ?? "",
                    downloadedBytes: item.downloadedBytes
                )
            }
            .sorted { lhs, rhs in
                if lhs.episodeIndex != rhs.episodeIndex {
                    return lhs.episodeIndex < rhs.episodeIndex
                }
                return lhs.episodeTitle < rhs.episodeTitle
            }
    }
    func launchFromDetail(bgmId: Int64, title: String, coverUrl: String,
                          episodes: [MergedOfflineAnimeEpisode]) -> AnimePlaybackLaunchPayload {
        let road = AnimeRoadOption(id: 0, name: "本地离线", episodes: episodes.map {
            AnimeEpisodeOption(id: $0.episodeId, episodeIndex: $0.episodeIndex, title: $0.episodeTitle,
                               pageUrl: $0.episodePageUrl, offlineItemId: $0.id)
        })
        return AnimePlaybackLaunchPayload(
            bgmId: bgmId, animeTitle: title, coverUrl: coverUrl, episodeId: episodeId,
            episodeIndex: episodeIndex, episodeTitle: episodeTitle, ruleName: ruleName,
            detailUrl: detailUrl, roadIndex: 0, episodePageUrl: episodePageUrl,
            offlineItemId: id, roads: [road]
        )
    }

    static func launchFromLibrary(_ item: OfflineDownloadItem) -> AnimePlaybackLaunchPayload {
        let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef)
        return AnimePlaybackLaunchPayload(
            bgmId: payload?.bgmId ?? Int64(item.groupId) ?? 0,
            animeTitle: item.groupTitle.isEmpty ? item.title : item.groupTitle,
            coverUrl: item.coverUrl, episodeId: payload?.episodeId ?? item.itemKey,
            episodeIndex: payload?.episodeIndex ?? 0, episodeTitle: payload?.episodeTitle ?? item.title,
            ruleName: payload?.ruleName ?? "", detailUrl: payload?.detailUrl ?? "", roadIndex: 0,
            episodePageUrl: payload?.episodePageUrl ?? "", offlineItemId: item.id, roads: []
        )
    }
}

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

    @State private var selectedRuleName: String = ""
    @State private var ruleHits: [RuleSearchHit] = []
    @State private var selectedHit: RuleSearchHit?
    @State private var roads: [RuleChapterRoad] = []
    @State private var selectedRoadIndex: Int = 0
    @State private var isSearchingRules: Bool = false
    @State private var isLoadingRoads: Bool = false
    @State private var ruleStatusNotice: String?
    @State private var verificationRule: KazumiRule?
    @State private var searchGeneration: UInt64 = 0
    @State private var selectedOstSubject: RelatedSubject?

    private var completedOfflineEpisodes: [MergedOfflineAnimeEpisode] {
        MergedOfflineAnimeEpisode.mergeCompleted(bgmId: bgmId, downloads: container.animeOfflineDownloads)
    }

    private var selectedRule: KazumiRule? {
        if let found = container.rules.first(where: { $0.name == selectedRuleName }) {
            return found
        }
        return container.rules.first
    }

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
                if !completedOfflineEpisodes.isEmpty {
                    offlineOnlyFallbackContent
                } else {
                    ContentUnavailableView {
                        Label("加载失败", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(detailError)
                    } actions: {
                        Button("重试") { Task { await loadDetailAndRelations() } }
                    }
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
            if selectedRuleName.isEmpty, let first = container.rules.first {
                selectedRuleName = first.name
            }
        }
        .task(id: bgmId) {
            // Reset per-anime state when switching between related anime
            searchGeneration &+= 1
            isSearchingRules = false
            isLoadingRoads = false
            selectedTab = .overview
            characters = []
            hasLoadedCharacters = false
            charactersError = nil
            ruleHits = []
            selectedHit = nil
            roads = []
            selectedRoadIndex = 0
            ruleStatusNotice = nil
            verificationRule = nil
            if let saved = container.facade.libraryStore.getRecordForAnime(bgmId: bgmId), !saved.ruleName.isEmpty {
                selectedRuleName = saved.ruleName
            }
            await loadDetailAndRelations()
        }
        .task(id: "\(bgmId)::\(selectedTab.rawValue)") {
            // Strictly lazy-load Characters ONLY when user opens the Characters tab; auto-cancels on anime switch
            if selectedTab == .characters, !hasLoadedCharacters {
                await loadCharacters()
            } else if selectedTab == .episodes, ruleHits.isEmpty, !isSearchingRules, let detail, selectedRule != nil {
                await searchActiveRule(keyword: detail.anime.displayTitle)
            }
        }
        .sheet(item: $verificationRule) { rule in
            let generation = searchGeneration
            SiteVerificationSheet(
                container: container,
                rule: rule,
                keyword: detail?.anime.displayTitle ?? initialTitle
            ) { outcome in
                guard generation == searchGeneration, verificationRule?.name == rule.name else { return }
                verificationRule = nil
                Task {
                    guard generation == searchGeneration, selectedRule?.name == rule.name else { return }
                    switch outcome {
                    case .harvested(let hits):
                        await applyRuleHits(hits, rule: rule)
                    case .manualReSearch:
                        await searchActiveRule(keyword: detail?.anime.displayTitle ?? initialTitle)
                    case .cancelled:
                        break
                    }
                }
            }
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
    private var offlineOnlyFallbackContent: some View {
        List {
            Section("当前处于离线状态 · 已缓存剧集可直接播放") {
                ForEach(completedOfflineEpisodes) { ep in
                    offlineEpisodeRow(ep, coverUrl: "")
                }
            }
            Section {
                Button("重新加载在线详情") {
                    Task { await loadDetailAndRelations() }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder
    private func offlineEpisodeRow(_ ep: MergedOfflineAnimeEpisode, coverUrl: String) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(ep.episodeTitle)
                    .font(.subheadline.weight(.medium))
                Text("已离线 · \(KiraFormatters.byteCount(ep.downloadedBytes))")
                    .font(.caption2)
                    .foregroundStyle(.green)
            }
            Spacer()
            Button("离线播放") {
                let payload = ep.launchFromDetail(bgmId: bgmId, title: detail?.anime.displayTitle ?? initialTitle,
                                                  coverUrl: coverUrl, episodes: completedOfflineEpisodes)
                container.presentAnimePlayer(payload)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.small)
        }
        .swipeActions {
            Button("删除", role: .destructive) {
                Task { await container.animeOfflineManager.remove(id: ep.id) }
            }
        }
    }

    @ViewBuilder
    private func episodesContent(_ detail: AnimeDetail) -> some View {
        List {
            // Always surface completed offline episodes even when offline or container.rules.isEmpty (`V-10.a` / `V-17.a`)
            if !completedOfflineEpisodes.isEmpty {
                Section("已离线剧集 (\(completedOfflineEpisodes.count)) · 断网可直播") {
                    ForEach(completedOfflineEpisodes) { ep in
                        offlineEpisodeRow(ep, coverUrl: detail.anime.coverUrl)
                    }
                }
            }

            Section("片源规则与线路") {
                if container.rules.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("尚未导入番剧解析规则，导入用户自选 Kazumi JSON 规则后即可在线嗅探与离线缓存。")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                        NavigationLink("前往导入解析规则") {
                            RuleManagerView(container: container)
                        }
                        .font(.footnote.weight(.semibold))
                    }
                } else {
                    HStack {
                        Picker("解析规则", selection: Binding(
                            get: { selectedRule?.name ?? "" },
                            set: { newName in
                                searchGeneration &+= 1
                                selectedRuleName = newName
                                ruleHits = []
                                selectedHit = nil
                                roads = []
                                selectedRoadIndex = 0
                                Task { await searchActiveRule(keyword: detail.anime.displayTitle) }
                            }
                        )) {
                            ForEach(container.rules, id: \.name) { rule in
                                Text(rule.name).tag(rule.name)
                            }
                        }

                        Button(isSearchingRules ? "检索中…" : "重新检索") {
                            Task { await searchActiveRule(keyword: detail.anime.displayTitle) }
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                        .disabled(isSearchingRules)
                    }

                    if let notice = ruleStatusNotice {
                        Text(notice)
                            .font(.caption)
                            .foregroundStyle(.orange)
                    }

                    if let pendingRule = verificationRule {
                        Button("前往完成「\(pendingRule.name)」网站验证") {
                            verificationRule = pendingRule
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                    } else if ruleStatusNotice?.contains("验证") == true, let activeRule = selectedRule {
                        Button("去完成网站验证") {
                            verificationRule = activeRule
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                    }

                    if !ruleHits.isEmpty {
                        Picker("片源候选", selection: Binding(
                            get: { selectedHit?.detailUrl ?? "" },
                            set: { newUrl in
                                if let hit = ruleHits.first(where: { $0.detailUrl == newUrl }),
                                   let activeRule = selectedRule {
                                    selectedHit = hit
                                    Task { await loadRoads(rule: activeRule, hit: hit) }
                                }
                            }
                        )) {
                            ForEach(ruleHits, id: \.detailUrl) { hit in
                                Text(hit.title).tag(hit.detailUrl)
                            }
                        }
                    }

                    if isLoadingRoads {
                        HStack(spacing: 8) {
                            ProgressView()
                            Text("加载播放线路…").font(.caption).foregroundStyle(.secondary)
                        }
                    } else if !roads.isEmpty {
                        Picker("播放线路", selection: $selectedRoadIndex) {
                            ForEach(Array(roads.enumerated()), id: \.offset) { idx, road in
                                Text("\(road.name) (\(road.episodes.count)集)").tag(idx)
                            }
                        }

                        Button {
                            enqueueCurrentRoadBatch(detail: detail)
                        } label: {
                            Label("批量离线当前线路全部剧集", systemImage: "arrow.down.to.line.circle")
                                .font(.footnote.weight(.medium))
                        }
                    }
                }
            }

            if roads.indices.contains(selectedRoadIndex) {
                let road = roads[selectedRoadIndex]
                Section("剧集列表 · \(road.name) (\(road.episodes.count))") {
                    ForEach(Array(road.episodes.enumerated()), id: \.offset) { idx, ep in
                        let epIndex = idx + 1
                        let epId = "r\(selectedRoadIndex)_e\(epIndex)"
                        let offlineMatch = findOfflineDownload(episodeId: epId, episodeIndex: epIndex)
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(ep.title.isEmpty ? "第 \(epIndex) 话" : ep.title)
                                    .font(.subheadline)
                                if let offlineMatch {
                                    Text(offlineStatusLabel(for: offlineMatch))
                                        .font(.caption2)
                                        .foregroundStyle(offlineMatch.state == .completed ? .green : (offlineMatch.state == .failed ? .red : .secondary))
                                }
                            }
                            Spacer()
                            Button(offlineMatch?.state == .completed ? "离线播放" : "播放") {
                                launchOnlineOrOfflineEpisode(
                                    detail: detail,
                                    roadIndex: selectedRoadIndex,
                                    episodeId: epId,
                                    episodeIndex: epIndex,
                                    episodeTitle: ep.title.isEmpty ? "第 \(epIndex) 话" : ep.title,
                                    episodePageUrl: ep.url,
                                    offlineItemId: offlineMatch?.state == .completed ? offlineMatch?.id : nil
                                )
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)

                            offlineActionButton(
                                detail: detail,
                                episodeId: epId,
                                episodeIndex: epIndex,
                                episodeTitle: ep.title.isEmpty ? "第 \(epIndex) 话" : ep.title,
                                episodePageUrl: ep.url,
                                existing: offlineMatch
                            )
                        }
                    }
                }
            } else if !detail.episodes.isEmpty {
                Section("正片目录 (\(detail.episodes.count))") {
                    ForEach(detail.episodes, id: \.bgmEpId) { ep in
                        let epIdx = max(Int(ep.epNumber), 1)
                        let offlineMatch = findOfflineDownload(episodeId: String(ep.bgmEpId), episodeIndex: epIdx)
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
                            if let offlineMatch, offlineMatch.state == .completed {
                                Button("离线播放") {
                                    launchOnlineOrOfflineEpisode(
                                        detail: detail,
                                        roadIndex: 0,
                                        episodeId: offlineMatch.itemKey,
                                        episodeIndex: epIdx,
                                        episodeTitle: ep.titleCn.isEmpty ? ep.title : ep.titleCn,
                                        episodePageUrl: "",
                                        offlineItemId: offlineMatch.id
                                    )
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                            } else {
                                Text(container.rules.isEmpty ? "需先导规则" : "请先选片源")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    private func findOfflineDownload(episodeId: String, episodeIndex: Int) -> OfflineDownloadItem? {
        let groupKey = String(bgmId)
        let byKey = container.animeOfflineDownloads.first {
            $0.groupId == groupKey && $0.itemKey == episodeId
        }
        if let byKey { return byKey }
        return container.animeOfflineDownloads.first { item in
            guard item.groupId == groupKey,
                  let payload = AnimeOfflinePayloadModel.fromJsonString(item.localRef) else { return false }
            return payload.episodeIndex == episodeIndex
        }
    }

    private func offlineStatusLabel(for item: OfflineDownloadItem) -> String {
        switch item.state {
        case .completed:
            return "已离线 · \(KiraFormatters.byteCount(item.downloadedBytes))"
        case .downloading, .resolving:
            let pct = Int(item.progressFraction * 100)
            return "下载中 \(pct)% · \(KiraFormatters.byteCount(item.downloadedBytes))"
        case .queued:
            return "排队中"
        case .paused:
            return "已暂停"
        case .failed:
            return "失败：\(item.errorReason ?? "请重试")"
        default:
            return item.state.name
        }
    }

    @ViewBuilder
    private func offlineActionButton(
        detail: AnimeDetail,
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        episodePageUrl: String,
        existing: OfflineDownloadItem?
    ) -> some View {
        if let existing {
            switch existing.state {
            case .completed:
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(.green)
            case .downloading, .resolving, .queued:
                Button {
                    container.animeOfflineManager.pause(id: existing.id)
                } label: {
                    Image(systemName: "pause.circle")
                }
                .buttonStyle(.borderless)
            case .paused, .failed:
                Button {
                    container.animeOfflineManager.resume(id: existing.id)
                } label: {
                    Image(systemName: "arrow.clockwise.circle")
                }
                .buttonStyle(.borderless)
            default:
                EmptyView()
            }
        } else {
            Button {
                guard let rule = selectedRule else { return }
                let req = AnimeOfflineEnqueueRequest(
                    bgmId: bgmId,
                    animeTitle: detail.anime.displayTitle,
                    coverUrl: detail.anime.coverUrl,
                    episodeId: episodeId,
                    episodeIndex: episodeIndex,
                    episodeTitle: episodeTitle,
                    ruleName: rule.name,
                    detailUrl: selectedHit?.detailUrl ?? "",
                    episodePageUrl: episodePageUrl
                )
                let added = container.animeOfflineManager.enqueue(req)
                container.showToast(added ? "已加入离线下载队列" : "该剧集已在离线队列或已完成")
            } label: {
                Image(systemName: "arrow.down.circle")
            }
            .buttonStyle(.borderless)
        }
    }

    private func enqueueCurrentRoadBatch(detail: AnimeDetail) {
        guard roads.indices.contains(selectedRoadIndex), let rule = selectedRule else { return }
        let road = roads[selectedRoadIndex]
        let requests = road.episodes.enumerated().map { idx, ep in
            let epIndex = idx + 1
            return AnimeOfflineEnqueueRequest(
                bgmId: bgmId,
                animeTitle: detail.anime.displayTitle,
                coverUrl: detail.anime.coverUrl,
                episodeId: "r\(selectedRoadIndex)_e\(epIndex)",
                episodeIndex: epIndex,
                episodeTitle: ep.title.isEmpty ? "第 \(epIndex) 话" : ep.title,
                ruleName: rule.name,
                detailUrl: selectedHit?.detailUrl ?? "",
                episodePageUrl: ep.url
            )
        }
        let count = container.animeOfflineManager.enqueueBatch(requests)
        container.showToast(count > 0 ? "已批量加入 \(count) 集到离线队列" : "当前线路全部剧集已在队列或已离线")
    }

    private func launchOnlineOrOfflineEpisode(
        detail: AnimeDetail,
        roadIndex: Int,
        episodeId: String,
        episodeIndex: Int,
        episodeTitle: String,
        episodePageUrl: String,
        offlineItemId: String?
    ) {
        let roadOptions: [AnimeRoadOption] = roads.enumerated().map { rIdx, road in
            AnimeRoadOption(
                id: rIdx,
                name: road.name,
                episodes: road.episodes.enumerated().map { eIdx, ep in
                    let idx = eIdx + 1
                    let id = "r\(rIdx)_e\(idx)"
                    let match = findOfflineDownload(episodeId: id, episodeIndex: idx)
                    return AnimeEpisodeOption(
                        id: id,
                        episodeIndex: idx,
                        title: ep.title.isEmpty ? "第 \(idx) 话" : ep.title,
                        pageUrl: ep.url,
                        offlineItemId: match?.state == .completed ? match?.id : nil
                    )
                }
            )
        }
        let payload = AnimePlaybackLaunchPayload(
            bgmId: bgmId,
            animeTitle: detail.anime.displayTitle,
            coverUrl: detail.anime.coverUrl,
            episodeId: episodeId,
            episodeIndex: episodeIndex,
            episodeTitle: episodeTitle,
            ruleName: selectedRule?.name ?? "",
            detailUrl: selectedHit?.detailUrl ?? "",
            roadIndex: roadIndex,
            episodePageUrl: episodePageUrl,
            offlineItemId: offlineItemId,
            roads: roadOptions
        )
        container.presentAnimePlayer(payload)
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

    private func searchActiveRule(keyword: String) async {
        guard let rule = selectedRule else { return }
        searchGeneration &+= 1
        let generation = searchGeneration
        isSearchingRules = true
        isLoadingRoads = false
        ruleStatusNotice = nil
        defer { if generation == searchGeneration { isSearchingRules = false } }
        do {
            let outcome = try await container.facade.searchRuleCandidatesResult(rule: rule, keyword: keyword)
            guard !Task.isCancelled, generation == searchGeneration else { return }
            switch outcome.status {
            case .success:
                await applyRuleHits(outcome.hits, rule: rule)
            case .verificationRequired:
                ruleHits = []
                selectedHit = nil
                roads = []
                ruleStatusNotice = outcome.errorMessage ?? "该站点需要手动完成网站验证"
                verificationRule = rule
            case .error:
                ruleHits = []
                selectedHit = nil
                roads = []
                ruleStatusNotice = "检索失败：\(outcome.errorMessage ?? "请切换规则或重试")"
            default:
                break
            }
        } catch {
            if !Task.isCancelled, generation == searchGeneration {
                ruleStatusNotice = "检索失败：\(error.localizedDescription)"
            }
        }
    }

    private func applyRuleHits(_ hits: [RuleSearchHit], rule: KazumiRule) async {
        ruleHits = hits
        guard !hits.isEmpty else {
            selectedHit = nil
            roads = []
            ruleStatusNotice = "未在该规则命中公开候选，请尝试切换其他规则。"
            return
        }
        ruleStatusNotice = nil
        let savedUrl = container.facade.libraryStore.getRecordForAnime(bgmId: bgmId)?.detailUrl
        let chosen = hits.first { $0.detailUrl == savedUrl } ?? hits[0]
        selectedHit = chosen
        await loadRoads(rule: rule, hit: chosen)
    }

    private func loadRoads(rule: KazumiRule, hit: RuleSearchHit) async {
        let generation = searchGeneration
        func isCurrent() -> Bool {
            generation == searchGeneration && selectedRule?.name == rule.name && selectedHit?.detailUrl == hit.detailUrl
        }
        guard isCurrent() else { return }
        isLoadingRoads = true
        defer { if isCurrent() { isLoadingRoads = false } }
        do {
            let loadedRoads = try await container.facade.loadRuleChapters(rule: rule, detailUrl: hit.detailUrl)
            guard !Task.isCancelled, isCurrent() else { return }
            roads = loadedRoads
            if let savedRoad = container.facade.libraryStore.getRecordForAnime(bgmId: bgmId)?.roadIndex,
               loadedRoads.indices.contains(Int(savedRoad)) {
                selectedRoadIndex = Int(savedRoad)
            } else {
                selectedRoadIndex = 0
            }
            if loadedRoads.isEmpty {
                ruleStatusNotice = "该候选页未解析到可用播放线路，请切换候选或规则。"
            }
        } catch {
            if !Task.isCancelled, isCurrent() {
                roads = []
                ruleStatusNotice = "加载线路失败：\(error.localizedDescription)"
            }
        }
    }
}

extension KazumiRule: @retroactive Identifiable {
    public var id: String { name }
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
                            container.requestMusicPlayback(track: track, queue: candidates)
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
