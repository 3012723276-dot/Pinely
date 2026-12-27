import SwiftUI

/// 我的收藏 — liked albums and followed artists.
struct CollectionsView: View {
    @EnvironmentObject private var settings: SettingsManager
    private enum Tab: String, CaseIterable, Identifiable {
        case albums = "专辑"
        case artists = "歌手"

        var id: String { rawValue }
    }

    @State private var tab: Tab = .albums
    @State private var isLoading = true

    @EnvironmentObject private var account: AccountStore
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    /// 我的收藏横屏封面流（2026-12-27）：专辑/歌手分段保留在
    /// 顶部，横屏+开关开+当前分段有内容时下方换封面墙，点
    /// 居中封面进专辑/歌手页；底栏+播放条整排删。
    private var showsCoverFlow: Bool {
        #if os(iOS)
        settings.coverFlowEnabled && verticalSizeClass == .compact
            && !(isLoading && account.likedAlbums.isEmpty
                 && account.likedArtists.isEmpty)
            && (tab == .albums ? !account.likedAlbums.isEmpty
                               : !account.likedArtists.isEmpty)
        #else
        false
        #endif
    }

    #if os(iOS)
    private var coverFlowItems: [CoverFlowItem] {
        switch tab {
        case .albums:
            return account.likedAlbums.map { album in
                CoverFlowItem(
                    id: "album:\(album.id)", platformID: "netease",
                    title: album.name, subtitle: album.artistName,
                    coverURL: album.picUrl?.resizedImageURL(512),
                    destination: .album(album.id))
            }
        case .artists:
            return account.likedArtists.map { artist in
                CoverFlowItem(
                    id: "artist:\(artist.id)", platformID: "netease",
                    title: artist.name, subtitle: "",
                    coverURL: artist.picUrl?.resizedImageURL(512),
                    destination: .artist(artist.id))
            }
        }
    }
    #endif

    var body: some View {
        Group {
            if showsCoverFlow {
                VStack(spacing: 0) {
                    tabPicker.padding(.top, 8)
                    #if os(iOS)
                    CoverFlowView(items: coverFlowItems)
                    #endif
                }
            } else {
                listContent
            }
        }
        .navigationTitle(AppLanguageBundle.localizedString("我的收藏"))
        .task {
            await account.refreshSublists()
            isLoading = false
        }
    }

    private var tabPicker: some View {
        Picker("", selection: $tab) {
            ForEach(Tab.allCases) { tab in
                Text(LocalizedStringKey(tab.rawValue)).tag(tab)
            }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .frame(width: 180)
    }

    private var listContent: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                tabPicker
                .padding(.horizontal, Theme.Layout.contentInset)
                .padding(.top, 12)

                if isLoading, account.likedAlbums.isEmpty, account.likedArtists.isEmpty {
                    ProgressView()
                        .frame(maxWidth: .infinity, minHeight: 300)
                } else {
                    switch tab {
                    case .albums:
                        if account.likedAlbums.isEmpty {
                            EmptyStateView(icon: "square.stack", title: "还没有收藏专辑")
                                .frame(minHeight: 300)
                        } else {
                            CardGrid {
                                ForEach(account.likedAlbums) { album in
                                    NavigationLink(value: Destination.album(album.id)) {
                                        CoverCardBody(
                                            coverURL: album.picUrl?.resizedImageURL(384),
                                            title: album.name,
                                            subtitle: album.artistName
                                        )
                                    }
                                    .buttonStyle(.interactiveCard)
                                }
                            }
                            .padding(.horizontal, Theme.Layout.contentInset)
                        }
                    case .artists:
                        if account.likedArtists.isEmpty {
                            EmptyStateView(icon: "music.microphone", title: "还没有关注歌手")
                                .frame(minHeight: 300)
                        } else {
                            CardGrid(minWidth: 140) {
                                ForEach(account.likedArtists) { artist in
                                    NavigationLink(value: Destination.artist(artist.id)) {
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
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.interactiveCard)
                                }
                            }
                            .padding(.horizontal, Theme.Layout.contentInset)
                        }
                    }
                }
                PlayerClearanceSpacer()
            }
        }
    }
}
