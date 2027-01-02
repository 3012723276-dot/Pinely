import SwiftUI

struct AlbumDetailView: View {
    @EnvironmentObject private var settings: SettingsManager
    let albumID: Int

    @State private var album: AlbumDetail?
    @State private var tracks: [Track] = []
    @State private var otherAlbums: [AlbumSummary] = []
    @State private var isSubscribed = false
    @State private var isLoading = true
    @State private var errorMessage: String?
    @State private var showFullDescription = false
    @State private var loadGeneration = 0
    /// 专辑内搜索（2026-12-27）：拼音首字母也能搜。
    @State private var filter = ""
    @State private var showSearch = false
    @State private var searchFocused = false
    #if os(iOS)
    /// 批量添加到歌单多选：目标只能是本地歌单。
    @State private var batchSelecting = false
    @State private var batchSelectedKeys: Set<String> = []
    @State private var showBatchPicker = false
    #endif

    private var isFiltering: Bool {
        showSearch
            && !filter.trimmingCharacters(
                in: .whitespacesAndNewlines).isEmpty
    }

    private var filteredTracks: [Track] {
        guard isFiltering else { return tracks }
        return tracks.filter {
            TrackSearchMatcher.matches(
                query: filter,
                fields: [$0.name, $0.artistNames, $0.album.name])
        }
    }
    @ObservedObject private var downloads = DownloadManager.shared

    private let player = PlayerService.shared
    @EnvironmentObject private var account: AccountStore
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    private var isCompact: Bool {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .phone || horizontalSizeClass == .compact
        #else
        return false
        #endif
    }

    /// Only a collection with songs to show may replace the online page,
    /// otherwise an empty list would hide the error and its retry button.
    private var savedCollectionID: String? {
        let id = "album:\(albumID)"
        return downloads.downloadedSongs(in: id).isEmpty ? nil : id
    }

    var body: some View {
        Group {
            if let savedCollectionID, !downloads.network.connected || errorMessage != nil {
                DownloadedMusicView(collectionID: savedCollectionID)
            } else { onlineContent }
        }
        .task(id: "\(albumID):\(account.authenticatedAccountID ?? 0):\(downloads.network.connected)") {
            if downloads.network.connected || savedCollectionID == nil { await load() }
        }
        .toolbar {
            #if os(iOS)
            if album != nil, !tracks.isEmpty, !showSearch {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Menu {
                        Button {
                            withAnimation(AppAnimation.standard) {
                                showSearch = true
                            }
                            searchFocused = true
                        } label: {
                            Label("在专辑内查找",
                                  systemImage: "magnifyingglass")
                                .foregroundStyle(.primary)
                        }
                        Button {
                            batchSelectedKeys = []
                            batchSelecting = true
                        } label: {
                            Label("批量添加", systemImage: "checklist")
                                .foregroundStyle(.primary)
                        }
                    } label: {
                        Label("更多", systemImage: "ellipsis")
                            .foregroundStyle(.primary)
                    }
                    .tint(.primary)
                }
            }
            #endif
            if errorMessage != nil, downloads.network.connected, album != nil || savedCollectionID != nil {
                ToolbarItem(placement: .primaryAction) {
                    Button { Task { await load() } } label: { Image(systemName: "arrow.clockwise").foregroundStyle(Theme.specifiedBlue) }
                        .accessibilityLabel("重试")
                        .help("重试")
                }
            }
        }
    }

    /// 专辑里横屏封面流（2026-12-27）：横屏+开关开+专辑已
    /// 加载有曲目整页封面墙，底栏+播放条整排删；离线收藏
    /// 走 DownloadedMusicView 同样封面流。
    private var showsCoverFlow: Bool {
        #if os(iOS)
        settings.coverFlowEnabled && verticalSizeClass == .compact
            && album != nil && !tracks.isEmpty && !showSearch
            && !batchSelecting
        #else
        false
        #endif
    }

    @ViewBuilder
    private var onlineContent: some View {
        if showsCoverFlow {
            #if os(iOS)
            TrackCoverFlowView(tracks: tracks) { index in
                player.play(tracks: tracks, source: .album(albumID),
                            startAt: tracks[index],
                            context: album.map {
                                .album(id: albumID, name: $0.name)
                            })
            }
            .detailArtworkBackground(coverURLString: album?.picUrl)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        } else {
            listContent
        }
    }

    #if os(iOS)
    private var batchSelectedTracks: [Track] {
        tracks.filter {
            batchSelectedKeys.contains(
                LocalPlaylistEntry.identityKey(for: $0))
        }
    }

    private var batchAllShownSelected: Bool {
        !filteredTracks.isEmpty && filteredTracks.allSatisfy {
            batchSelectedKeys.contains(
                LocalPlaylistEntry.identityKey(for: $0))
        }
    }

    private func toggleBatchSelectAll() {
        let shownKeys = filteredTracks.map {
            LocalPlaylistEntry.identityKey(for: $0)
        }
        if batchAllShownSelected {
            batchSelectedKeys.subtract(shownKeys)
        } else {
            batchSelectedKeys.formUnion(shownKeys)
        }
    }

    private func endBatchSelecting() {
        batchSelecting = false
        batchSelectedKeys = []
    }
    #endif

    private var listContent: some View {
        TrackListScrollView(trackIDs: filteredTracks.map(\.id), spacing: isCompact ? 16 : 20) {
            #if os(iOS)
            if showSearch {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 4) {
                        PlaylistSearchField(
                            text: $filter, isFocused: $searchFocused,
                            placeholder: "搜索专辑内歌曲")
                        Button("取消") {
                            filter = ""
                            searchFocused = false
                            withAnimation(AppAnimation.standard) {
                                showSearch = false
                            }
                        }
                        .buttonStyle(.plain)
                        .padding(.trailing, 8)
                    }
                    .frame(height: 52)
                    if isFiltering {
                        Text("找到 \(filteredTracks.count) 首匹配歌曲")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 16)
                        if filteredTracks.isEmpty {
                            EmptyStateView(
                                icon: "magnifyingglass",
                                title: "没有匹配的歌曲",
                                subtitle: "试试其他歌名、歌手或专辑")
                                .frame(minHeight: 180)
                        }
                    }
                }
                .padding(.horizontal, isCompact ? 8 : Theme.Layout.contentInset - 8)
                .padding(.top, 8)
                .transition(.opacity)
            }
            #endif
            if let album, !showSearch {
                if isCompact {
                    compactHeader(album).padding(.horizontal, 16).padding(.top, 12)
                } else {
                    regularHeader(album).padding(.horizontal, Theme.Layout.contentInset).padding(.top, 16)
                }
            } else if isLoading {
                loadingHeader
            } else if let errorMessage {
                ErrorStateView(message: errorMessage) { Task { await load() } }
                    .frame(minHeight: 400)
            }
        } rows: { layout in
            TrackListView(tracks: filteredTracks, source: .album(albumID),
                          context: album.map { .album(id: albumID, name: $0.name) }, layout: layout)
            #if os(iOS)
            .batchSelectionKeys(batchSelecting ? $batchSelectedKeys : nil)
            #endif
                .padding(.horizontal, isCompact ? 6 : Theme.Layout.contentInset - 10)
        } footer: {
            VStack(alignment: .leading, spacing: isCompact ? 16 : 20) {
                if !otherAlbums.isEmpty, !showSearch {
                    SectionHeader(title: "该歌手的其他专辑")
                        .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)
                        .padding(.top, 12)

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 16) {
                            Spacer().frame(width: (isCompact ? 16 : Theme.Layout.contentInset) - 16)
                            ForEach(otherAlbums) { item in
                                NavigationLink(value: Destination.album(item.id)) {
                                    CoverCardBody(
                                        coverURL: item.picUrl?.resizedImageURL(384),
                                        title: item.name,
                                        subtitle: Formatters.date(fromMS: item.publishTime)
                                    )
                                }
                                .buttonStyle(.interactiveCard)
                            }
                            Spacer().frame(width: (isCompact ? 16 : Theme.Layout.contentInset) - 16)
                        }
                    }
                }
                PlayerClearanceSpacer()
            }
        }
        .detailArtworkBackground(coverURLString: album?.picUrl)
        #if os(macOS)
        .navigationTitle(album?.name ?? AppLanguageBundle.localizedString("专辑"))
        #else
        .navigationTitle(showSearch
            ? AppLanguageBundle.localizedString("搜索专辑内歌曲") : "")
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .bottom) {
            if batchSelecting {
                BatchAddSelectionBar(
                    selectedCount: batchSelectedKeys.count,
                    allSelected: batchAllShownSelected,
                    onToggleSelectAll: toggleBatchSelectAll,
                    onAdd: { showBatchPicker = true },
                    onDone: endBatchSelecting)
            }
        }
        .sheet(isPresented: $showBatchPicker) {
            BatchAddLocalPlaylistPickerSheet(
                tracks: batchSelectedTracks,
                onFinished: endBatchSelecting)
        }
        #endif
    }

    private func load() async {
        loadGeneration += 1
        let generation = loadGeneration
        isLoading = true
        errorMessage = nil
        defer { if generation == loadGeneration { isLoading = false } }
        do {
            let response = try await NeteaseAPI.album(id: albumID)
            guard generation == loadGeneration, !Task.isCancelled else { return }
            album = response.album
            tracks = response.songs
            isLoading = false
            if let dynamic = try? await NeteaseAPI.albumDynamic(id: albumID) {
                guard generation == loadGeneration, !Task.isCancelled else { return }
                isSubscribed = dynamic.isSub ?? false
            }
            if let artistID = response.album.artist?.id,
               let albums = try? await NeteaseAPI.artistAlbums(id: artistID, limit: 12) {
                guard generation == loadGeneration, !Task.isCancelled else { return }
                otherAlbums = albums.hotAlbums.filter { $0.id != albumID }
            }
        } catch {
            guard generation == loadGeneration, !Task.isCancelled else { return }
            errorMessage = error.localizedDescription
        }
    }

    // MARK: - Compact Header

    private func compactHeader(_ album: AlbumDetail) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 14) {
                CachedAsyncImage(url: album.picUrl?.resizedImageURL(384))
                    .frame(width: 120, height: 120)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.standard, style: .continuous))
                    .shadow(color: .black.opacity(0.2), radius: 10, y: 4)

                VStack(alignment: .leading, spacing: 6) {
                    Text(album.name)
                        .font(.system(size: 16, weight: .bold))
                        .lineLimit(3)

                    if let artist = album.artist {
                        NavigationLink(value: Destination.artist(artist.id)) {
                            Text(artist.name)
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(Theme.accent)
                                .lineLimit(1)
                        }
                        .buttonStyle(.plain)
                    }

                    Text("\(tracks.count) 首 · \(Formatters.date(fromMS: album.publishTime))")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }

            if let description = album.description, !description.isEmpty {
                Button {
                    showFullDescription = true
                } label: {
                    HStack(spacing: 4) {
                        Text(description.replacingOccurrences(of: "\n", with: " "))
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                        Image(systemName: "chevron.right")
                            .font(.system(size: 9))
                            .foregroundStyle(.tertiary)
                    }
                }
                .buttonStyle(.plain)
                .sheet(isPresented: $showFullDescription) {
                    NavigationStack {
                        ScrollView {
                            Text(description)
                                .font(.system(size: 14))
                                .padding(20)
                        }
                        .navigationTitle(AppLanguageBundle.localizedString("专辑简介"))
                        #if os(iOS)
                        .navigationBarTitleDisplayMode(.inline)
                        #endif
                        .toolbar {
                            ToolbarItem(placement: .primaryAction) {
                                Button("完成") { showFullDescription = false }
                            }
                        }
                    }
                }
            }

            // Compact Action Bar
            HStack(spacing: 10) {
                Button {
                    player.play(tracks: tracks, source: .album(albumID),
                                context: .album(id: albumID, name: album.name))
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "play.fill")
                        Text("播放全部 (\(tracks.count))")
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Theme.onAccent)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 9)
                    .background(Theme.accentGradient, in: Capsule())
                    .shadow(color: Theme.accent.opacity(0.3), radius: 6, y: 2)
                }
                .buttonStyle(.pressable)

                DownloadCollectionButton(tracks: tracks, owner: "album:\(albumID)", name: album.name, compact: true)

                if account.isLoggedIn {
                    Button {
                        toggleSubscribe()
                    } label: {
                        Image(systemName: isSubscribed ? "checkmark" : "plus")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(isSubscribed ? Theme.accent : .primary)
                            .frame(width: 38, height: 38)
                            .background(.primary.opacity(0.06), in: Circle())
                    }
                    .buttonStyle(.pressable)
                }
            }
        }
    }

    // MARK: - Regular Header

    private func regularHeader(_ album: AlbumDetail) -> some View {
        HStack(alignment: .bottom, spacing: 24) {
            CachedAsyncImage(url: album.picUrl?.resizedImageURL(512))
                .frame(width: 200, height: 200)
                .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.large, style: .continuous))
                .shadow(color: .black.opacity(0.25), radius: 16, y: 8)

            VStack(alignment: .leading, spacing: 8) {
                Text(album.subType?.isEmpty == false ? album.subType! : AppLanguageBundle.localizedString("专辑"))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                Text(album.name)
                    .font(.title.weight(.bold))
                    .lineLimit(2)

                if let artist = album.artist {
                    NavigationLink(value: Destination.artist(artist.id)) {
                        Text(artist.name)
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(Theme.accent)
                    }
                    .buttonStyle(.plain)
                }

                Text("\(tracks.count) 首 · \(totalDuration) · \(Formatters.date(fromMS: album.publishTime))")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.tertiary)

                if let description = album.description, !description.isEmpty {
                    Button {
                        showFullDescription = true
                    } label: {
                        Text(description.replacingOccurrences(of: "\n", with: " "))
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                    }
                    .buttonStyle(.plain)
                    .popover(isPresented: $showFullDescription, arrowEdge: .bottom) {
                        ScrollView {
                            Text(description)
                                .font(.system(size: 13))
                                .padding(16)
                                .frame(width: 380, alignment: .leading)
                        }
                        .frame(maxHeight: 400)
                    }
                }

                Spacer(minLength: 4)

                HStack(spacing: 10) {
                    Button {
                        player.play(tracks: tracks, source: .album(albumID),
                                context: .album(id: albumID, name: album.name))
                    } label: {
                        Label("播放", systemImage: "play.fill")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(Theme.onAccent)
                            .padding(.horizontal, 18)
                            .padding(.vertical, 8)
                            .background(Theme.accentGradient, in: Capsule())
                            .shadow(color: Theme.accent.opacity(0.3), radius: 6, y: 2)
                    }
                    .buttonStyle(.pressable)

                    DownloadCollectionButton(tracks: tracks, owner: "album:\(albumID)", name: album.name)

                    if account.isLoggedIn {
                        Button {
                            toggleSubscribe()
                        } label: {
                            Label(isSubscribed ? AppLanguageBundle.localizedString("已收藏") : AppLanguageBundle.localizedString("收藏"),
                                  systemImage: isSubscribed ? "checkmark" : "plus")
                                .font(.system(size: 13, weight: .medium))
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(.primary.opacity(0.06), in: Capsule())
                        }
                        .buttonStyle(.pressable)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(height: 210)
    }

    private var totalDuration: String {
        let totalMS = tracks.reduce(into: 0) { $0 += $1.durationMS }
        return Formatters.longDuration(TimeInterval(totalMS) / 1000)
    }

    @State private var subscribeBusy = false

    private func toggleSubscribe() {
        guard !subscribeBusy else { return }
        subscribeBusy = true
        let target = !isSubscribed
        let accountID = account.authenticatedAccountID
        Task {
            defer { subscribeBusy = false }
            do {
                try await NeteaseAPI.subscribeAlbum(
                    id: albumID, subscribe: target)
                let dynamic = try await NeteaseAPI
                    .albumDynamic(id: albumID)
                guard account.authenticatedAccountID
                        == accountID else { return }
                isSubscribed = dynamic.isSub ?? isSubscribed
                ToastCenter.shared.show(
                    isSubscribed == target
                        ? (target
                            ? AppLanguageBundle.localizedString("已收藏专辑")
                            : AppLanguageBundle.localizedString("已取消收藏"))
                        : AppLanguageBundle.localizedString(
                            "收藏状态未生效，请重试"))
            } catch {
                ToastCenter.shared.show(error.localizedDescription)
            }
        }
    }

    private var loadingHeader: some View {
        HStack(alignment: .top, spacing: isCompact ? 14 : 24) {
            SkeletonView(cornerRadius: isCompact ? Theme.Radius.standard : Theme.Radius.large)
                .frame(width: isCompact ? 120 : 200, height: isCompact ? 120 : 200)

            VStack(alignment: .leading, spacing: 10) {
                SkeletonView(cornerRadius: 4).frame(width: 80, height: 14)
                SkeletonView(cornerRadius: 4).frame(maxWidth: isCompact ? 160 : 200, minHeight: 14, maxHeight: 14)
                SkeletonView(cornerRadius: 4).frame(width: 120, height: 14)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)
        .padding(.top, isCompact ? 12 : 16)
    }
}
