import SwiftUI

@MainActor
final class SearchViewModel: ObservableObject {
    enum Tab: String, CaseIterable, Identifiable {
        case all = "综合"
        case songs = "单曲"
        case artists = "歌手"
        case albums = "专辑"
        case playlists = "歌单"

        var id: String { rawValue }
    }

    var query: String
    @Published var tab: Tab = .all
    @Published var songs: [Track] = []
    @Published var artists: [ArtistSummary] = []
    @Published var albums: [AlbumSummary] = []
    @Published var playlists: [PlaylistSummary] = []
    @Published var isLoading = false
    @Published var loadedTabs: Set<Tab> = []
    private var generation = 0

    init(query: String) {
        self.query = query
    }

    func setQuery(_ newQuery: String) {
        guard newQuery != query else { return }
        generation += 1
        query = newQuery
        loadedTabs.removeAll()
        songs = []
        artists = []
        albums = []
        playlists = []
    }

    func load(tab: Tab) async {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard !loadedTabs.contains(tab) else { return }
        generation += 1
        let ticket = generation
        let requestedQuery = trimmed
        isLoading = true
        defer { if ticket == generation { isLoading = false } }
        // Failure must not mark loaded: only insert on
        // a successful response for this generation.

        func current() -> Bool {
            ticket == generation
                && query.trimmingCharacters(
                    in: .whitespacesAndNewlines) == requestedQuery
                && !Task.isCancelled
        }
        switch tab {
        case .all:
            async let songsTask = try? NeteaseAPI.search(trimmed, type: .songs, limit: 12)
            async let artistsTask = try? NeteaseAPI.search(trimmed, type: .artists, limit: 10)
            async let albumsTask = try? NeteaseAPI.search(trimmed, type: .albums, limit: 10)
            async let playlistsTask = try? NeteaseAPI.search(trimmed, type: .playlists, limit: 10)
            let (s, a, al, p) = await (songsTask, artistsTask,
                                       albumsTask, playlistsTask)
            guard current() else { return }
            if s == nil, a == nil, al == nil, p == nil { return }
            songs = s?.songs ?? []
            artists = a?.artists ?? []
            albums = al?.albums ?? []
            playlists = p?.playlists ?? []
            loadedTabs.insert(tab)
        case .songs:
            guard let result = try? await NeteaseAPI.search(
                trimmed, type: .songs, limit: 100),
                  current() else { return }
            songs = result.songs ?? []
            loadedTabs.insert(tab)
        case .artists:
            guard let result = try? await NeteaseAPI.search(
                trimmed, type: .artists, limit: 50),
                  current() else { return }
            artists = result.artists ?? []
            loadedTabs.insert(tab)
        case .albums:
            guard let result = try? await NeteaseAPI.search(
                trimmed, type: .albums, limit: 50),
                  current() else { return }
            albums = result.albums ?? []
            loadedTabs.insert(tab)
        case .playlists:
            guard let result = try? await NeteaseAPI.search(
                trimmed, type: .playlists, limit: 50),
                  current() else { return }
            playlists = result.playlists ?? []
            loadedTabs.insert(tab)
        }
    }
}

/// Stage 5 aggregate search sources (iOS). NetEase keeps the native
/// tabbed results; the others render grouped platform results.
enum AggregateSearchSource: String, CaseIterable, Identifiable {
    case netease = "网易云"
    case qq = "QQ音乐"
    case soda = "汽水音乐"
    case plugins = "插件平台"
    case all = "聚合"

    var id: String { rawValue }
    var includeQQ: Bool { self == .qq || self == .all }
    var includeSoda: Bool { self == .soda || self == .all }
    var includePlugins: Bool { self == .plugins || self == .all }
    var includeNetease: Bool { self == .all }
}

struct SearchView: View {
    @EnvironmentObject private var settings: SettingsManager
    @StateObject private var model: SearchViewModel
    @State private var searchText: String = ""
    @State private var source: AggregateSearchSource = .netease

    init(query: String) {
        _model = StateObject(wrappedValue: SearchViewModel(query: query))
        _searchText = State(initialValue: query)
    }

    var body: some View {
        searchContent
        #if os(iOS)
        // iPad enters SearchView from the sidebar, where the desktop window
        // toolbar search field is unavailable. On macOS, MainWindow owns the
        // only search field and navigates here with its submitted query.
        .searchable(
            text: $searchText,
            prompt: "搜索歌曲、歌手、专辑、歌单"
        )
        // beta4: the blinking input caret follows tint; it was red (the app
        // accent) — make it blue like the other beta4 accents.
        .tint(Theme.accent)
        .onSubmit(of: .search) {
            model.setQuery(searchText)
            Task { await model.load(tab: model.tab) }
        }
        .onChange(of: searchText) { newValue in
            model.setQuery(newValue)
            Task {
                try? await Task.sleep(nanoseconds: 400_000_000)
                if searchText == newValue {
                    await model.load(tab: model.tab)
                }
            }
        }
        #endif
        .navigationTitle(searchText.isEmpty ? AppLanguageBundle.localizedString("搜索") : String(format: AppLanguageBundle.localizedString("搜索：%@"), searchText))
        .task(id: model.tab) {
            await model.load(tab: model.tab)
        }
    }

    @ViewBuilder
    private var searchContent: some View {
        #if os(macOS)
        if model.tab == .songs, !searchText.trimmingCharacters(in: .whitespaces).isEmpty {
            TrackListScrollView(trackIDs: model.songs.map(\.id)) {
                VStack(spacing: 20) {
                    tabPicker
                    if model.isLoading && currentEmpty {
                        ProgressView().frame(maxWidth: .infinity, minHeight: 300)
                    }
                }
            } rows: { layout in
                TrackListView(tracks: model.songs, layout: layout, insertIntoCurrentQueueOnPlay: true)
                    .padding(.horizontal, Theme.Layout.contentInset - 10)
            } footer: {
                PlayerClearanceSpacer()
            }
        } else {
            mixedResults.clipped()
        }
        #else
        if source == .netease {
            mixedResults
        } else if searchText.trimmingCharacters(in: .whitespaces).isEmpty {
            // 未输入搜索词时不显示平台选择（2026-12-28 反馈）：
            // 网易云/QQ/汽水/插件平台/聚合那条 segmented 只在
            // 有搜索词时出现，空搜索页只留提示。已选的平台
            // 保留，输入后选择条带着原选择重新出现。
            ScrollView {
                VStack(spacing: 20) {
                    emptySearchPrompt
                    PlayerClearanceSpacer()
                }
            }
        } else {
            VStack(spacing: 0) {
                sourcePicker
                    .padding(.bottom, 4)
                AggregateSearchView(
                    query: searchText,
                    categorizedPlatformID: source == .qq
                        ? QQMusicClient.platformID
                        : source == .soda
                            ? SodaMusicClient.platformID : nil,
                    includeQQ: source.includeQQ,
                    includeSoda: source.includeSoda,
                    includePlugins: source.includePlugins,
                    includeNetease: source.includeNetease)
            }
        }
        #endif
    }

    #if os(iOS)
    private var sourcePicker: some View {
        Picker("", selection: $source) {
            ForEach(AggregateSearchSource.allCases) { source in
                Text(LocalizedStringKey(source.rawValue)).tag(source)
            }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .padding(.horizontal, Theme.Layout.contentInset)
        .padding(.top, 12)
    }
    #endif

    private var mixedResults: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                if !searchText.trimmingCharacters(in: .whitespaces).isEmpty {
                    #if os(iOS)
                    sourcePicker
                    #endif
                    tabPicker

                    if model.isLoading && currentEmpty {
                        ProgressView()
                            .frame(maxWidth: .infinity, minHeight: 300)
                    } else {
                        tabContent
                    }
                } else {
                    emptySearchPrompt
                }
                PlayerClearanceSpacer()
            }
        }
    }

    private var tabPicker: some View {
        Picker("", selection: $model.tab) {
            ForEach(SearchViewModel.Tab.allCases) { tab in
                Text(LocalizedStringKey(tab.rawValue)).tag(tab)
            }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .padding(.horizontal, Theme.Layout.contentInset)
        .padding(.top, 12)
    }

    private var emptySearchPrompt: some View {
        VStack(spacing: 16) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 48, weight: .light))
                .foregroundStyle(.tertiary)
                .padding(.top, 60)
            Text("探索海量华语流行与经典音乐")
                .font(.headline)
                .foregroundStyle(.secondary)
            Text("输入歌曲名称、歌手名或歌单关键字开始搜索")
                .font(.subheadline)
                .foregroundStyle(.tertiary)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 32)
    }

    private var currentEmpty: Bool {
        switch model.tab {
        case .all: return model.songs.isEmpty && model.artists.isEmpty
        case .songs: return model.songs.isEmpty
        case .artists: return model.artists.isEmpty
        case .albums: return model.albums.isEmpty
        case .playlists: return model.playlists.isEmpty
        }
    }

    @ViewBuilder
    private var tabContent: some View {
        switch model.tab {
        case .all:
            if !model.songs.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    SectionHeader(title: "单曲") {
                        model.tab = .songs
                    }
                    .padding(.horizontal, Theme.Layout.contentInset)
                    TrackListView(tracks: Array(model.songs.prefix(6)), insertIntoCurrentQueueOnPlay: true)
                        .padding(.horizontal, Theme.Layout.contentInset - 10)
                }
            }
            if !model.artists.isEmpty {
                Shelf(title: "歌手", seeAll: { model.tab = .artists }) {
                    artistCards(model.artists.prefix(8))
                }
            }
            if !model.albums.isEmpty {
                Shelf(title: "专辑", seeAll: { model.tab = .albums }) {
                    albumCards(model.albums.prefix(8))
                }
            }
            if !model.playlists.isEmpty {
                Shelf(title: "歌单", seeAll: { model.tab = .playlists }) {
                    playlistCards(model.playlists.prefix(8))
                }
            }
            if currentEmpty, !model.isLoading {
                EmptyStateView(icon: "magnifyingglass", title: "没有找到相关结果")
                    .frame(minHeight: 300)
            }
        case .songs:
            TrackListView(tracks: model.songs, insertIntoCurrentQueueOnPlay: true)
                .padding(.horizontal, Theme.Layout.contentInset - 10)
        case .artists:
            CardGrid(minWidth: 140) {
                artistCards(model.artists)
            }
            .padding(.horizontal, Theme.Layout.contentInset)
        case .albums:
            CardGrid {
                albumCards(model.albums)
            }
            .padding(.horizontal, Theme.Layout.contentInset)
        case .playlists:
            CardGrid {
                playlistCards(model.playlists)
            }
            .padding(.horizontal, Theme.Layout.contentInset)
        }
    }

    private func artistCards(_ items: some Collection<ArtistSummary>) -> some View {
        ForEach(Array(items)) { artist in
            NavigationLink {
                ArtistDetailView(artistID: artist.id)
            } label: {
                VStack(spacing: 10) {
                    CachedAsyncImage(url: artist.picUrl?.resizedImageURL(256))
                        .frame(width: 128, height: 128)
                        .clipShape(Circle())
                    Text(artist.name)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                }
                .frame(width: 140)
            }
            .buttonStyle(.plain)
        }
    }

    private func albumCards(_ items: some Collection<AlbumSummary>) -> some View {
        ForEach(Array(items)) { album in
            NavigationLink {
                AlbumDetailView(albumID: album.id)
            } label: {
                CoverCardBody(
                    coverURL: album.picUrl?.resizedImageURL(384),
                    title: album.name,
                    subtitle: album.artistName
                )
            }
            .buttonStyle(.plain)
        }
    }

    private func playlistCards(_ items: some Collection<PlaylistSummary>) -> some View {
        ForEach(Array(items)) { playlist in
            NavigationLink {
                PlaylistDetailView(playlistID: playlist.id)
            } label: {
                CoverCardBody(
                    coverURL: playlist.coverURL?.resizedImageURL(384),
                    title: playlist.name,
                    playCount: playlist.playCount
                )
            }
            .buttonStyle(.plain)
        }
    }
}
