import SwiftUI
#if os(iOS)
import PhotosUI
#endif

/// 「我喜欢的音乐」自定义封面（网易云/QQ/汽水各一份）：
/// 长按封面编辑，只存本机 Application Support/LikedCovers，
/// 不上传任何平台；删掉文件即恢复平台默认封面。
@MainActor
final class LikedCoverStore: ObservableObject {
    static let shared = LikedCoverStore()
    @Published private(set) var covers: [String: Data] = [:]

    private static let platformIDs = ["netease", "qqmusic", "qishui", "douyin"]
    private static var directory: URL {
        KitePaths.applicationSupport
            .appendingPathComponent("LikedCovers", isDirectory: true)
    }

    /// Per-account key: platform + active account id.
    /// Legacy platform-only cover applies only while the
    /// platform has a single account.
    static func resolvedKey(for platformID: String) -> String {
        let accountID: String?
        switch platformID {
        case "qqmusic":
            accountID = PlatformAccountStore.activeQQAccountID
        case "qishui", "douyin":
            accountID = PlatformAccountStore
                .activeQishuiAccountID
        case "netease":
            accountID = AccountStore.shared.profile
                .map { String($0.userId) }
        default:
            accountID = nil
        }
        guard let accountID, !accountID.isEmpty else {
            return platformID
        }
        return "\(platformID)-\(accountID)"
    }

    private static func singleAccount(_ platformID: String)
        -> Bool {
        switch platformID {
        case "qqmusic":
            return PlatformAccountStore.shared
                .qqAccountIDs.count <= 1
        case "qishui", "douyin":
            return PlatformAccountStore.shared
                .qishuiAccountIDs.count <= 1
        case "netease":
            return PlatformAccountStore.shared
                .neteaseAccountIDs.count <= 1
        default:
            return true
        }
    }

    func cover(for platformID: String) -> Data? {
        if let data = covers[Self.resolvedKey(for: platformID)] {
            return data
        }
        return Self.singleAccount(platformID)
            ? covers[platformID] : nil
    }

    private static func fileURL(forKey key: String) -> URL {
        directory.appendingPathComponent("\(key)-liked.jpg")
    }

    private init() {
        let files = (try? FileManager.default.contentsOfDirectory(
            at: Self.directory,
            includingPropertiesForKeys: nil)) ?? []
        for url in files where url.lastPathComponent
            .hasSuffix("-liked.jpg") {
            let key = String(url.lastPathComponent
                .dropLast("-liked.jpg".count))
            if let data = try? Data(contentsOf: url) {
                covers[key] = data
            }
        }
    }

    static func coverPlatformID(for ref: PlatformPlaylistRef,
                                title: String? = nil) -> String? {
        let name = title ?? ref.title
        if ref.platformID == "qishui", name.contains("抖音收藏") {
            return "douyin"
        }
        guard ref.platformID == "qqmusic"
                || ref.platformID == "qishui" else { return nil }
        // System markers win; title only for legacy refs
        // carrying no extra at all.
        if let extra = ref.extra, !extra.isEmpty {
            if extra["dirId"] == "201"
                || extra["isLiked"] == "true"
                || extra["isSystem"] == "true" {
                return ref.platformID
            }
            return nil
        }
        return name.contains("我喜欢") || name.contains("喜欢的音乐")
            ? ref.platformID : nil
    }

    static func isLikedPlaylist(_ ref: PlatformPlaylistRef,
                                title: String? = nil) -> Bool {
        guard let id = coverPlatformID(for: ref, title: title)
        else { return false }
        return id != "douyin"
    }

    func setCover(_ data: Data?, for platformID: String) {
        let key = Self.resolvedKey(for: platformID)
        let url = Self.fileURL(forKey: key)
        if let data {
            try? FileManager.default.createDirectory(
                at: Self.directory, withIntermediateDirectories: true)
            try? data.write(to: url, options: .atomic)
            covers[key] = data
        } else {
            try? FileManager.default.removeItem(at: url)
            covers[key] = nil
            if Self.singleAccount(platformID) {
                try? FileManager.default.removeItem(
                    at: Self.fileURL(forKey: platformID))
                covers[platformID] = nil
            }
        }
    }
}

/// 长按封面 → 编辑封面 / 恢复默认封面（仅「我喜欢的音乐」）。
private struct LikedCoverEditorModifier: ViewModifier {
    let platformID: String
    let enabled: Bool
    @ObservedObject private var store = LikedCoverStore.shared
    #if os(iOS)
    @State private var showPicker = false
    @State private var photoItem: PhotosPickerItem?
    #endif

    func body(content: Content) -> some View {
        #if os(iOS)
        if enabled {
            content
                .contextMenu {
                    Button {
                        showPicker = true
                    } label: {
                        Label("编辑封面", systemImage: "photo")
                    }
                    if store.cover(for: platformID) != nil {
                        Button(role: .destructive) {
                            store.setCover(nil, for: platformID)
                        } label: {
                            Label("恢复默认封面",
                                  systemImage: "arrow.uturn.backward")
                        }
                    }
                }
                .photosPicker(isPresented: $showPicker,
                              selection: $photoItem, matching: .images)
                .onChange(of: photoItem) { item in
                    guard let item else { return }
                    Task {
                        if let data = try? await item.loadTransferable(
                            type: Data.self) {
                            store.setCover(
                                LocalPlaylistEditorSheet.downscaledJPEG(data)
                                    ?? data,
                                for: platformID)
                        }
                        photoItem = nil
                    }
                }
        } else {
            content
        }
        #else
        content
        #endif
    }
}

extension View {
    func likedCoverEditor(platformID: String,
                          enabled: Bool) -> some View {
        modifier(LikedCoverEditorModifier(platformID: platformID,
                                         enabled: enabled))
    }
}

/// 歌单头封面：「我喜欢的音乐」优先显示本机自定义封面，
/// 没有才用平台封面；长按可编辑（只存本机）。
struct LikedCoverArtwork: View {
    let platformID: String
    let enabled: Bool
    let fallbackURL: URL?
    var likedPlaceholder = false
    /// 列表行只同步显示、不挂长按编辑（避免和行本身的
    /// 导航/长按菜单打架）；歌单头才可长按换封面。
    var editable = true
    @ObservedObject private var store = LikedCoverStore.shared

    var body: some View {
        Group {
            #if os(iOS)
            if enabled, let data = store.cover(for: platformID),
               let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill()
            } else if fallbackURL == nil && likedPlaceholder {
                ZStack {
                    Rectangle().fill(Theme.favoriteRed.opacity(0.15))
                    Image(systemName: "heart.fill")
                        .font(.system(size: 44))
                        .foregroundStyle(Theme.favoriteRed)
                }
            } else {
                CachedAsyncImage(url: fallbackURL)
            }
            #else
            CachedAsyncImage(url: fallbackURL)
            #endif
        }
        .likedCoverEditor(platformID: platformID,
                          enabled: enabled && editable)
    }
}


struct PlaylistDetailView: View {
    @EnvironmentObject private var settings: SettingsManager
    let playlistID: Int
    var isLikedList = false
    var recommendationContext: RecommendationContext?

    @StateObject private var model: PlaylistContent
    @ObservedObject private var downloads = DownloadManager.shared
    // This page only sends playback commands; individual rows observe playback.
    private let player = PlayerService.shared
    @EnvironmentObject private var account: AccountStore
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var showFullDescription = false
    #if os(iOS)
    @State private var showSearch = false
    @State private var searchFocused = false
    /// 批量添加到歌单多选：目标只能是本地歌单。
    @State private var batchSelecting = false
    @State private var batchSelectedKeys: Set<String> = []
    @State private var showBatchPicker = false
    #endif

    /// 从任何入口进来都认：入口没传 isLikedList 时，靠歌单
    /// 本身的 specialType==5 / 账号的喜欢歌单 id 识别，
    /// 本机封面全软件同步显示。
    private var isLiked: Bool {
        isLikedList || model.detail?.specialType == 5
            || account.likedSongsPlaylist?.id == playlistID
    }

    init(playlistID: Int, isLikedList: Bool = false, recommendationContext: RecommendationContext? = nil) {
        self.playlistID = playlistID
        self.isLikedList = isLikedList
        self.recommendationContext = recommendationContext
        _model = StateObject(wrappedValue: PlaylistContent(playlistID: playlistID))
    }

    private var isOwnPlaylist: Bool {
        guard let creatorID = model.detail?.creator?.userId,
              let myID = account.profile?.userId else {
            return false
        }
        return creatorID == myID
    }

    private var isCompact: Bool {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .phone || horizontalSizeClass == .compact
        #else
        return false
        #endif
    }

    /// Beta17: iPhone landscape shows playlist tracks as a
    /// Cover Flow, same wall as the playlist flow.
    private var showsTrackCoverFlow: Bool {
        #if os(iOS)
        settings.coverFlowEnabled && verticalSizeClass == .compact
            && !isSearchActive && !batchSelecting
        #else
        false
        #endif
    }

    /// 歌单内搜索（2026-12-27）：所有歌单都行，不再只限
    /// 自己「我喜欢的音乐」；拼音首字母也能搜。
    private var supportsPlaylistSearch: Bool {
        #if os(iOS)
        return model.detail != nil
        #else
        return false
        #endif
    }

    private var isSearchActive: Bool {
        #if os(iOS)
        return supportsPlaylistSearch && showSearch
        #else
        return false
        #endif
    }

    var body: some View {
        ScrollViewReader { proxy in
            onlineContent
                .task(id: "\(playlistID):\(account.offlineScope ?? ""):\(downloads.network.isKnown):\(downloads.network.connected)") {
                    await loadPlaylist()
                }
                .toolbar {
                    if model.errorMessage != nil, downloads.network.connected, model.detail != nil {
                        ToolbarItem(placement: .primaryAction) {
                            Button { Task { await loadPlaylist() } } label: { Image(systemName: "arrow.clockwise").foregroundStyle(Theme.specifiedBlue) }
                                .accessibilityLabel("重试")
                                .help("重试")
                        }
                    }
                    #if os(iOS)
                    if supportsPlaylistSearch && !isSearchActive {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            Menu {
                                Button {
                                    withAnimation(AppAnimation.standard) {
                                        showSearch = true
                                        proxy.scrollTo("playlistTop", anchor: .top)
                                    }
                                    searchFocused = true
                                } label: {
                                    Label("在歌单内查找", systemImage: "magnifyingglass")
                                        .foregroundStyle(.primary)
                                }
                                Button {
                                    batchSelectedKeys = []
                                    batchSelecting = true
                                } label: {
                                    Label("批量添加", systemImage: "checklist")
                                        .foregroundStyle(.primary)
                                }
                                Menu {
                                    Picker("排序方式", selection: $model.sortOrder) {
                                        ForEach(PlaylistTrackSort.allCases, id: \.self) { order in
                                            Text(LocalizedStringKey(order.rawValue)).tag(order)
                                        }
                                    }
                                } label: {
                                    Label("排序方式", systemImage: "arrow.up.arrow.down")
                                .foregroundStyle(.primary)
                                }
                            } label: {
                                Label("更多", systemImage: "ellipsis")
                                .foregroundStyle(.primary)
                            }
                            .tint(.primary)
                            .accessibilityIdentifier("likedSongsMenu")
                        }
                    }
                    #endif
                }
        }
    }

    #if os(iOS)
    private var batchSelectedTracks: [Track] {
        model.tracks.filter {
            batchSelectedKeys.contains(
                LocalPlaylistEntry.identityKey(for: $0))
        }
    }

    private var batchAllShownSelected: Bool {
        let shown = model.filteredTracks
        return !shown.isEmpty && shown.allSatisfy {
            batchSelectedKeys.contains(
                LocalPlaylistEntry.identityKey(for: $0))
        }
    }

    private func toggleBatchSelectAll() {
        let shownKeys = model.filteredTracks.map {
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

    private func loadPlaylist() async {
        await model.load(allowNetwork: !downloads.network.isKnown || downloads.network.connected,
                         summary: account.userPlaylists.first { $0.id == playlistID })
    }

    @ViewBuilder
    private var onlineContent: some View {
        #if os(macOS)
        Group {
            if model.loadedScope == account.offlineScope, let detail = model.detail {
                let tracks = model.filteredTracks
                TrackTable(
                    trackIDs: tracks.map(\.id),
                    header: AnyView(regularHeader(detail)
                        .padding(.horizontal, Theme.Layout.contentInset)
                        .padding(.top, 16)
                        .padding(.bottom, 20)),
                    footer: AnyView(VStack(spacing: 20) {
                        playlistStatus(detail)
                        PlayerClearanceSpacer()
                    }.padding(.top, 20)),
                    headerHeight: 246,
                    footerHeight: desktopFooterHeight(detail)
                ) { index in
                    AnyView(trackList(tracks, layout: .singleRow(index))
                        .padding(.horizontal, Theme.Layout.contentInset - 10))
                }
            } else {
                ScrollView { playlistContents }
            }
        }
        .clipped()
        .navigationTitle(model.detail?.name ?? AppLanguageBundle.localizedString("歌单"))
        #else
        Group {
            if showsTrackCoverFlow,
               model.loadedScope == account.offlineScope,
               model.detail != nil, !model.filteredTracks.isEmpty {
                TrackCoverFlowView(tracks: model.filteredTracks) { index in
                    let tracks = model.filteredTracks
                    player.play(tracks: tracks, source: .playlist(playlistID),
                                startAt: tracks[index],
                                context: model.detail.map {
                                    .playlist(id: playlistID, name: $0.name)
                                })
                }
            } else {
                playlistScrollView
            }
        }
        .detailArtworkBackground(coverURLString: model.detail?.coverImgUrl,
                                  likedCoverPlatformID: isLiked ? "netease" : nil)
        .navigationTitle(isSearchActive ? AppLanguageBundle.localizedString("搜索歌单内歌曲") : (showsTrackCoverFlow ? (model.detail?.name ?? "") : ""))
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

    #if os(iOS)
    private var playlistScrollView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: isCompact ? 16 : 20) {
                playlistContents
            }
            .id("playlistTop")
            #if os(iOS)
            .background {
                if supportsPlaylistSearch {
                    PlaylistSearchScrollGesture(isSearchActive: showSearch, onPullDown: {
                        withAnimation(AppAnimation.standard) { showSearch = true }
                        searchFocused = true
                    }, onScrollUp: {
                        searchFocused = false
                        withAnimation(AppAnimation.standard) { showSearch = false }
                    })
                }
            }
            #endif
        }
    }
    #endif

    #if os(macOS)
    private func desktopFooterHeight(_ detail: PlaylistDetail) -> CGFloat {
        let clearance = Theme.Layout.playerChromeClearance + Theme.Layout.scrollBreathingMargin + 20
        if model.isLoading || model.isLoadingMore { return clearance + 60 }
        if model.tracks.isEmpty { return clearance + 100 }
        if model.tracks.count < detail.trackCount { return clearance + 40 }
        return clearance
    }
    #endif

    private func trackList(_ tracks: [Track], layout: TrackListView.Layout = .stack) -> some View {
        #if os(iOS)
        // Stage 3: iPad (regular width) shows playlist tracks in two
        // columns; iPhone and search results keep the single column.
        let resolvedLayout: TrackListView.Layout =
            (!isCompact && !isSearchActive) ? .twoColumns : layout
        #else
        let resolvedLayout = layout
        #endif
        return TrackListView(
            tracks: tracks,
            privileges: model.privileges,
            source: .playlist(playlistID),
            context: model.detail.map { .playlist(id: playlistID, name: $0.name) },
            removableFromPlaylistID: isOwnPlaylist ? playlistID : nil,
            onRemoved: { track in Task { await model.remove(track) } },
            recommendationContext: recommendationContext,
            onRecommendationReduced: { model.replaceRecommendation($0, with: $1) },
            layout: resolvedLayout
        )
        #if os(iOS)
        .batchSelectionKeys(batchSelecting ? $batchSelectedKeys : nil)
        #endif
    }

    @ViewBuilder
    private var playlistContents: some View {
        if model.loadedScope == account.offlineScope, let detail = model.detail {
            let filteredTracks = model.filteredTracks
            if !isSearchActive {
                if isCompact {
                    compactHeader(detail)
                        .padding(.horizontal, 16)
                        .padding(.top, 12)
                } else {
                    regularHeader(detail)
                        .padding(.horizontal, Theme.Layout.contentInset)
                        .padding(.top, 16)
                }
            }

            #if os(iOS)
            if isSearchActive {
                HStack(spacing: 4) {
                    PlaylistSearchField(text: $model.filter, isFocused: $searchFocused)
                    Button("取消") {
                        model.filter = ""
                        searchFocused = false
                        withAnimation(AppAnimation.standard) { showSearch = false }
                    }
                    .buttonStyle(.plain)
                    .padding(.trailing, 8)
                }
                .frame(height: 52)
                .padding(.horizontal, isCompact ? 8 : Theme.Layout.contentInset - 8)
                .padding(.top, 8)
                .transition(.opacity)
            }

            if supportsPlaylistSearch && !model.filter.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                HStack {
                    Text("找到 \(filteredTracks.count) 首匹配歌曲")
                    if !isSearchActive {
                        Spacer()
                        Button("清空搜索") { model.filter = "" }
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)

                if filteredTracks.isEmpty && !model.isLoadingMore && model.errorMessage == nil {
                    EmptyStateView(icon: "magnifyingglass", title: "没有匹配的歌曲",
                                   subtitle: "试试其他歌名、歌手或专辑")
                        .frame(minHeight: 180)
                }
            }
            #endif

            trackList(filteredTracks)
                .padding(.horizontal, isCompact ? 6 : Theme.Layout.contentInset - 10)

            playlistStatus(detail)
        } else if model.isLoading {
            loadingHeader
        } else if let message = model.errorMessage {
            ErrorStateView(message: message) {
                Task { await loadPlaylist() }
            }
            .frame(minHeight: 400)
        } else {
            EmptyStateView(icon: "music.note.list", title: "联网后载入歌曲")
                .frame(minHeight: 400)
        }
        PlayerClearanceSpacer()
    }

    @ViewBuilder
    private func playlistStatus(_ detail: PlaylistDetail) -> some View {
        if model.isLoading || model.isLoadingMore {
            HStack {
                Spacer()
                ProgressView().controlSize(.small)
                #if os(iOS)
                if supportsPlaylistSearch {
                    Text("正在加载歌单，搜索结果会继续更新…")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                #endif
                Spacer()
            }
            .padding(.vertical, 12)
        } else if model.tracks.isEmpty {
            Text(detail.trackCount == 0 ? AppLanguageBundle.localizedString("歌单暂无歌曲") : AppLanguageBundle.localizedString("联网后载入歌曲"))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 32)
        } else if model.tracks.count < detail.trackCount {
            Text("已载入 \(model.tracks.count)/\(detail.trackCount) 首")
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)
        }

        #if os(iOS)
        if supportsPlaylistSearch, model.tracks.count < detail.trackCount, let message = model.errorMessage {
            VStack(spacing: 8) {
                Text("歌单未完整加载，搜索结果可能不完整")
                    .font(.subheadline)
                Text(message)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Button("重试") { Task { await loadPlaylist() } }
                    .buttonStyle(.bordered)
                    .tint(Theme.specifiedBlue)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)
        }
        #endif
    }

    // MARK: - Compact (Mobile) Header

    private func compactHeader(_ detail: PlaylistDetail) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 14) {
                LikedCoverArtwork(platformID: "netease",
                                  enabled: isLiked,
                                  fallbackURL: detail.coverImgUrl?
                                      .resizedImageURL(384))
                    .frame(width: 120, height: 120)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.standard, style: .continuous))
                    .shadow(color: .black.opacity(0.2), radius: 10, y: 4)

                VStack(alignment: .leading, spacing: 6) {
                    Text(isLiked ? AppLanguageBundle.localizedString("我喜欢的音乐") : detail.name)
                        .font(.system(size: 16, weight: .bold))
                        .lineLimit(3)

                    if let creator = detail.creator, !isLiked {
                        HStack(spacing: 6) {
                            CachedAsyncImage(url: creator.avatarUrl?.resizedImageURL(48), animated: false)
                                .frame(width: 18, height: 18)
                                .clipShape(Circle())
                            Text(creator.nickname)
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }

                    Text("\(detail.trackCount) 首 · \(Formatters.playCount(detail.playCount)) 次播放")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }

            if let description = detail.description, !description.isEmpty {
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
                        .navigationTitle(AppLanguageBundle.localizedString("歌单简介"))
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
                    player.play(tracks: playable, source: .playlist(playlistID),
                                context: model.detail.map { .playlist(id: playlistID, name: $0.name) })
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "play.fill")
                        Text("播放全部 (\(playable.count))")
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Theme.onAccent)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 9)
                    .background(Theme.accentGradient, in: Capsule())
                    .shadow(color: Theme.accent.opacity(0.3), radius: 6, y: 2)
                }
                .buttonStyle(.pressable)
                .disabled(playable.isEmpty)

                downloadButton(detail, compact: true)

                if isLiked {
                    Button {
                        startHeartbeat()
                    } label: {
                        Image(systemName: "heart.circle.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(Theme.accent)
                            .frame(width: 38, height: 38)
                            .background(.primary.opacity(0.06), in: Circle())
                    }
                    .buttonStyle(.pressable)
                } else if !isOwnPlaylist, account.isLoggedIn {
                    Button {
                        toggleSubscribe(detail)
                    } label: {
                        Image(systemName: detail.subscribed ? "checkmark" : "plus")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(detail.subscribed ? Theme.accent : .primary)
                            .frame(width: 38, height: 38)
                            .background(.primary.opacity(0.06), in: Circle())
                    }
                    .buttonStyle(.pressable)
                }
            }
        }
    }

    // MARK: - Regular (Desktop / iPad) Header

    private func regularHeader(_ detail: PlaylistDetail) -> some View {
        HStack(alignment: .bottom, spacing: 24) {
            LikedCoverArtwork(platformID: "netease",
                              enabled: isLiked,
                              fallbackURL: detail.coverImgUrl?
                                  .resizedImageURL(512))
                .frame(width: 200, height: 200)
                .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.large, style: .continuous))
                .shadow(color: .black.opacity(0.25), radius: 16, y: 8)

            VStack(alignment: .leading, spacing: 8) {
                Text(isLiked ? AppLanguageBundle.localizedString("我喜欢的音乐") : AppLanguageBundle.localizedString("歌单"))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                Text(detail.name)
                    .font(.title.weight(.bold))
                    .lineLimit(2)

                if let creator = detail.creator {
                    HStack(spacing: 6) {
                        CachedAsyncImage(url: creator.avatarUrl?.resizedImageURL(48), animated: false)
                            .frame(width: 18, height: 18)
                            .clipShape(Circle())
                        Text(creator.nickname)
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }

                Text("\(detail.trackCount) 首 · \(Formatters.playCount(detail.playCount)) 次播放 · 更新于 \(Formatters.date(fromMS: detail.updateTime))")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.tertiary)

                if let description = detail.description, !description.isEmpty {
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

                actionRow(detail)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(height: 210)
    }

    private func actionRow(_ detail: PlaylistDetail) -> some View {
        HStack(spacing: 10) {
            Button {
                player.play(tracks: playable, source: .playlist(playlistID),
                            context: .playlist(id: playlistID, name: detail.name))
            } label: {
                Label("播放全部", systemImage: "play.fill")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Theme.onAccent)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 8)
                    .background(Theme.accentGradient, in: Capsule())
                    .shadow(color: Theme.accent.opacity(0.3), radius: 6, y: 2)
            }
            .buttonStyle(.pressable)
            .disabled(playable.isEmpty)

            if isLiked {
                Button {
                    startHeartbeat()
                } label: {
                    Label("心动模式", systemImage: "heart.circle")
                        .font(.system(size: 13, weight: .medium))
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.primary.opacity(0.06), in: Capsule())
                }
                .buttonStyle(.pressable)
            } else if !isOwnPlaylist, account.isLoggedIn {
                Button {
                    toggleSubscribe(detail)
                } label: {
                    Label(detail.subscribed ? AppLanguageBundle.localizedString("已收藏") : AppLanguageBundle.localizedString("收藏"),
                          systemImage: detail.subscribed ? "checkmark" : "plus")
                        .font(.system(size: 13, weight: .medium))
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(.primary.opacity(0.06), in: Capsule())
                }
                .buttonStyle(.pressable)
            }

            downloadButton(detail)

            #if os(macOS)
            Spacer()

            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                TextField("搜索歌单内歌曲", text: $model.filter)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12))
                    .frame(width: 130)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(.primary.opacity(0.05), in: Capsule())
            #endif
        }
    }

    private var playable: [Track] {
        let tracks = model.orderedTracks
        if SettingsManager.shared.canResolveUnblockedTracks { return tracks }
        return tracks.filter { track in
            downloads.offlineTracksByID[track.id] != nil || track.playability(privilege: model.privileges[track.id],
                           isLoggedIn: account.isLoggedIn,
                           vipType: account.vipType) == .playable
        }
    }

    private func startHeartbeat() {
        Task {
            guard let seed = playable.randomElement() else { return }
            do {
                let tracks = try await NeteaseAPI.intelligenceList(songID: seed.id, playlistID: playlistID)
                guard !tracks.isEmpty else {
                    ToastCenter.shared.show(AppLanguageBundle.localizedString("心动模式暂时不可用"))
                    return
                }
                player.play(tracks: tracks, source: .playlist(playlistID), context: .heartbeat)
                ToastCenter.shared.show(AppLanguageBundle.localizedString("已开启心动模式"))
            } catch {
                ToastCenter.shared.show(error.localizedDescription)
            }
        }
    }

    @State private var subscribeBusy = false

    private func toggleSubscribe(_ detail: PlaylistDetail) {
        guard !subscribeBusy else { return }
        subscribeBusy = true
        let target = !detail.subscribed
        let accountID = account.authenticatedAccountID
        Task {
            defer { subscribeBusy = false }
            do {
                try await NeteaseAPI.subscribePlaylist(
                    id: detail.id, subscribe: target)
                let readback = try await NeteaseAPI
                    .playlistDetail(id: detail.id)
                guard account.authenticatedAccountID
                        == accountID else { return }
                model.detail?.subscribed =
                    readback.playlist.subscribed
                if readback.playlist.subscribed != target {
                    ToastCenter.shared.show(
                        AppLanguageBundle.localizedString(
                            "收藏状态未生效，请重试"))
                }
                await account.refreshLibrary()
            } catch {
                ToastCenter.shared.show(error.localizedDescription)
            }
        }
    }

    private func downloadButton(_ detail: PlaylistDetail, compact: Bool = false) -> some View {
        DownloadCollectionButton(tracks: model.tracks, owner: "playlist:\(playlistID)", name: detail.name,
                                 enabled: model.canDownloadAll, compact: compact)
            .accessibilityHint("等待歌单完整加载后下载全部歌曲")
    }

    private var loadingHeader: some View {
        HStack(alignment: .top, spacing: isCompact ? 14 : 24) {
            SkeletonView(cornerRadius: isCompact ? Theme.Radius.standard : Theme.Radius.large)
                .frame(width: isCompact ? 120 : 200, height: isCompact ? 120 : 200)

            VStack(alignment: .leading, spacing: 10) {
                SkeletonView(cornerRadius: 4).frame(width: 80, height: 14)
                SkeletonView(cornerRadius: 4).frame(maxWidth: isCompact ? 160 : 220, minHeight: 14, maxHeight: 14)
                SkeletonView(cornerRadius: 4).frame(width: 120, height: 14)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, isCompact ? 16 : Theme.Layout.contentInset)
        .padding(.top, isCompact ? 12 : 16)
    }
}
