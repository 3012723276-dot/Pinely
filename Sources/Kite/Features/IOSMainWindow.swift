import SwiftUI

#if os(iOS)
import UIKit

/// Dynamic portrait lock for pages that must not rotate on iPhone
/// (2026-12-27): 推荐/精选/漫游/搜索 roots, 最近播放, 听歌报告,
/// 下载任务 and 设置. The app delegate reads `supportedOrientations`;
/// `IOSMainWindow` updates it as the visible page changes. Other
/// pages (我的 Cover Flow, playlists, albums, artists, player)
/// keep landscape. Android is unaffected — this is iOS-only.
public enum IOSOrientationLock {
    nonisolated(unsafe) public static private(set) var supportedOrientations: UIInterfaceOrientationMask = .portrait

    static func update(lockedToPortrait: Bool) {
        supportedOrientations = lockedToPortrait ? .portrait : .allButUpsideDown
        DispatchQueue.main.async {
            for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
                scene.windows.forEach {
                    $0.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
                }
                if lockedToPortrait {
                    // Entering a locked page from landscape (e.g. closing
                    // the player or tapping 推荐 from Cover Flow) must
                    // rotate back to portrait immediately.
                    scene.requestGeometryUpdate(.iOS(interfaceOrientations: .portrait)) { _ in }
                }
            }
        }
    }
}

public struct IOSMainWindow: View {
    @StateObject private var player = PlayerService.shared
    @StateObject private var account = AccountStore.shared
    @StateObject private var settings = SettingsManager.shared
    // Observed so hidesTabBarForLandscapeCoverFlow re-evaluates
    // when the first/last local playlist appears or goes.
    @ObservedObject private var localPlaylists =
        LocalAggregatePlaylistStore.shared
    @StateObject private var toasts = ToastCenter.shared
    @StateObject private var updater = IOSUpdater.shared
    @StateObject private var artworkStore = NowPlayingArtworkStore()
    @Namespace private var nowPlayingTransition
    @Environment(\.colorScheme) private var systemColorScheme
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    /// The app's intended scheme, read on this ancestor so the search-active
    /// tab environment can't invert it (#31).
    private var resolvedColorScheme: ColorScheme {
        settings.appearance.colorScheme ?? systemColorScheme
    }

    @State private var selectedTab: IOSTab = .home
    @State private var showSettings = false

    /// Returning from the lock screen every few minutes must not rescan

    /// every download and playlist each time.

    @State private var lastForegroundRefresh: Date?
    @State private var showLogin = false
    @State private var announcement: RemoteAnnouncement?
    @State private var showOnboarding = false
    @State private var homePath: [Destination] = []
    @State private var explorePath: [Destination] = []
    @State private var fmPath: [Destination] = []
    @State private var searchPath: [Destination] = []
    @State private var libraryPath: [Destination] = []
    @State private var iPadPath: [Destination] = []

    /// 播放页横屏点专辑跳进专辑页（横屏即封面流）后，点
    /// 上面的返回要回到播放页（2026-12-29 反馈）：跳之前
    /// 播放页已被关掉、专辑只是塞进当前 tab 栈，系统返回
    /// 只能落到栈里上一页。记下这次跳转落在哪条栈、多深，
    /// 该页被返回弹掉（栈深正好少一层）时重新打开播放页。
    /// 只记横屏时从播放页跳的专辑，竖屏跳转和普通页面
    /// 跳转行为不变；从专辑再往深处跳、再退回专辑不触发。
    @State private var playerAlbumReturn: PlayerAlbumReturn?

    private struct PlayerAlbumReturn {
        /// nil = iPad 的 iPadPath。
        let tab: IOSTab?
        let depth: Int
        /// The exact destination pushed, the track playing when
        /// the jump happened, and a session id: a stale record
        /// must never fire for a different page/track later.
        let destination: Destination
        let trackID: Int?
        let session: UUID
    }

    public init() {}

    /// Pages locked to portrait on iPhone (2026-12-27): the
    /// 推荐/精选/漫游/搜索 roots plus 最近播放/听歌报告/下载任务
    /// wherever they are pushed, and the 设置 sheet. Pushed
    /// playlist/album/artist pages and the player stay free to
    /// rotate (Cover Flow / landscape player); iPad never locks.
    private var locksPortraitForCurrentPage: Bool {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return false }
        // Player wins over the settings lock: opening the player
        // from settings must not stay portrait-locked.
        guard !player.showNowPlaying else { return false }
        if showSettings { return true }
        switch binding(for: selectedTab).wrappedValue.last {
        case .recents, .listeningReport, .downloadTasks, .search(_):
            return true
        case .some:
            return false
        case nil:
            break
        }
        switch selectedTab {
        case .home, .explore, .fm, .search:
            return true
        case .library:
            return false
        }
    }

    public var body: some View {
        presentationRoot
            .overlay {
                // 「冬季下雪」是总开关（2026-12-27 改）：关掉
                // 时连带关掉「横屏封面流下雪」，哪儿都不下雪；
                // 总开关开着时，横屏封面流再看封面流开关。
                // 判定不借 hidesTabBarForLandscapeCoverFlow——
                // 那条带登录/内容门槛，会误杀封面流的雪。
                if settings.winterSnowfall
                    && (!isLandscapeCoverFlowSnowContext
                        || settings.winterSnowfallCoverFlow) {
                    WinterSnowfallView(
                        size: settings.winterSnowfallSize,
                        count: settings.winterSnowfallCount,
                        speed: settings.winterSnowfallSpeed,
                        // 横屏封面流不管怎么晃，雪都不随重力
                        // （2026-12-27 定）：飘雪不偏、积雪不滑，
                        // 照常从上往下落。竖屏等其他页面才看
                        // 「雪花随手机倾斜」开关。
                        tiltEnabled: settings.winterSnowfallTilt
                            && !isLandscapeCoverFlowSnowContext,
                        tiltIntensity: settings.winterSnowfallTiltIntensity
                    )
                }
            }
            .onAppear {
                IOSOrientationLock.update(lockedToPortrait: locksPortraitForCurrentPage)
            }
            .onChange(of: locksPortraitForCurrentPage) { locked in
                IOSOrientationLock.update(lockedToPortrait: locked)
            }
            // 播放页横屏跳专辑后点返回回播放页：盯各条栈深。
            .onChange(of: homePath.count) { depth in
                handlePathChange(tab: .home, depth: depth)
            }
            .onChange(of: explorePath.count) { depth in
                handlePathChange(tab: .explore, depth: depth)
            }
            .onChange(of: fmPath.count) { depth in
                handlePathChange(tab: .fm, depth: depth)
            }
            .onChange(of: searchPath.count) { depth in
                handlePathChange(tab: .search, depth: depth)
            }
            .onChange(of: libraryPath.count) { depth in
                handlePathChange(tab: .library, depth: depth)
            }
            .onChange(of: iPadPath.count) { depth in
                handlePathChange(tab: nil, depth: depth)
            }
            .modifier(OfflinePlaybackAlert(player: player, onDownloads: { openDestination(.downloaded) }, enabled: !player.showNowPlaying))
            .modifier(MeteredDownloadAlert(enabled: !player.showNowPlaying))
            .environmentObject(player)
            .environmentObject(account)
            .environmentObject(settings)
            .environmentObject(toasts)
            .environmentObject(artworkStore)
            .tint(Theme.accent)
            // In-app language (beta2): drives SwiftUI localized-string
            // lookup and date/number formatting; the Bundle redirect in
            // SettingsManager covers String(localized:) code paths.
            .environment(\.locale, Locale(identifier: settings.effectiveAppLanguage.rawValue))
            .preferredColorScheme(settings.appearance.colorScheme)
            .environment(\.openLogin, { showLogin = true })
            .environment(\.openDestination, openDestination)
            .modifier(PlaybackLifecycle())
            .task {
                RunLogStore.shared.log(
                    String(localized: "应用启动（\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "dev")）"),
                    category: "app"
                )
                if !settings.hasSeenOnboarding {
                    showOnboarding = true
                }
                await DownloadManager.shared.start()
                await account.bootstrap()
                // Don't stack the update sheet over first-launch onboarding.
                if settings.autoCheckUpdates, !showOnboarding {
                    IOSUpdater.shared.check(interactive: false)
                }
                if !showOnboarding {
                    announcement = await RemoteAnnouncementFetcher.fetch()
                }
            }
            .onChange(of: scenePhase) { phase in
                guard phase == .active else { return }
                if let last = lastForegroundRefresh, Date().timeIntervalSince(last) < 300 { return }
                lastForegroundRefresh = Date()
                Task {
                    await DownloadManager.shared.refreshLibrary()
                    if DownloadManager.shared.network.connected { await account.refreshLibrary() }
                }
            }
            // 播放页/登录/引导/更新弹窗盖住主界面时，主界面
            // 那层雪暂停，看不见的地方不积雪。
            .onChange(of: player.showNowPlaying) { covered in
                SnowLandingRegistry.shared
                    .setMainLayerCovered("nowPlaying", covered)
                // Manually reopening the player ends any pending
                // album-return session (handlePathChange clears
                // the record before reopening, so it is unaffected).
                if covered { playerAlbumReturn = nil }
            }
            .onChange(of: selectedTab) { _ in
                playerAlbumReturn = nil
            }
            .onChange(of: player.currentTrack?.id) { trackID in
                if let pending = playerAlbumReturn,
                   pending.trackID != trackID {
                    playerAlbumReturn = nil
                }
            }
            .onChange(of: showLogin) { covered in
                SnowLandingRegistry.shared
                    .setMainLayerCovered("login", covered)
            }
            .onChange(of: showOnboarding) { covered in
                SnowLandingRegistry.shared
                    .setMainLayerCovered("onboarding", covered)
            }
            .onChange(of: updater.showSheet) { covered in
                SnowLandingRegistry.shared
                    .setMainLayerCovered("updater", covered)
            }
            .task(id: settings.showMainWindowAmbientBackground) {
                artworkStore.setArtworkNeeded(settings.showMainWindowAmbientBackground)
            }
            .sheet(item: Binding(
                // Announcement yields to update/login/onboarding/
                // player presentation instead of racing them; it
                // reappears afterwards and is not marked seen.
                get: {
                    (updater.showSheet || showLogin || showOnboarding
                        || player.showNowPlaying) ? nil : announcement
                },
                set: { announcement = $0 }
            )) { notice in
                AnnouncementSheet(notice: notice) {
                    announcement = nil
                }
                .onDisappear {
                    // 被更新弹窗顶掉时 announcement 还在，不标记已看；
                    // 用户主动关掉（announcement 已 nil）才算看过。
                    if announcement == nil {
                        RemoteAnnouncementFetcher.markSeen(notice.id)
                    }
                }
                .sheetSnowfall()
            }
            .sheet(isPresented: $updater.showSheet) {
                IOSUpdaterSheet()
                    .sheetSnowfall()
            }
            .sheet(isPresented: $showLogin) {
                LoginCenterView()
                    .environmentObject(account)
                    .environmentObject(toasts)
                    .sheetSnowfall()
            }
            .fullScreenCover(isPresented: $showOnboarding) {
                OnboardingView()
                    .environmentObject(settings)
                    .sheetSnowfall()
            }
            .overlay(alignment: .top) {
                VStack(spacing: 8) {
                    if let toast = toasts.current {
                        ToastView(toast: toast)
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }
                    if !player.hasCurrentTrack {
                        PlaybackHandoffBanner()
                    }
                }
                .padding(.top, 8)
            }
            .animation(.spring(duration: 0.3), value: toasts.current)
            .animation(.spring(duration: 0.35), value: player.hasCurrentTrack)
    }

    @ViewBuilder
    private var presentationRoot: some View {
        if UIDevice.current.userInterfaceIdiom == .phone {
            if #available(iOS 18.0, *) {
                zoomNowPlayingRoot
            } else {
                legacyPresentationRoot
            }
        } else {
            systemNowPlayingRoot
        }
    }

    private var systemNowPlayingRoot: some View {
        appContent
            .fullScreenCover(isPresented: $player.showNowPlaying) {
                systemNowPlayingPresentation
            }
    }

    @available(iOS 18.0, *)
    private var zoomNowPlayingRoot: some View {
        appContent
            .fullScreenCover(isPresented: $player.showNowPlaying) {
                systemNowPlayingPresentation
                    .navigationTransition(
                        .zoom(
                            sourceID: NowPlayingTransitionID.surface,
                            in: nowPlayingTransition
                        )
                    )
            }
    }

    @ViewBuilder
    private var systemNowPlayingPresentation: some View {
        if #available(iOS 16.4, *) {
            nowPlayingPresentation(
                usesSystemInteractiveDismissal: true,
                dismissAnimation: nil
            )
            .presentationBackground(.clear)
        } else {
            nowPlayingPresentation(
                usesSystemInteractiveDismissal: true,
                dismissAnimation: nil
            )
        }
    }

    private var legacyPresentationRoot: some View {
        ZStack {
            appContent

            if player.showNowPlaying {
                // Present full-screen with a bottom slide-up. A previous version
                // used `matchedGeometryEffect(.frame, isSource: false)` here to
                // zoom out of the mini player, but that copies the *source*
                // (mini-bar) frame onto this view — shrinking the whole
                // now-playing page to bar size, so on iOS 16/17 nothing
                // full-screen appeared (#28). The slide-up matches the
                // pull-down-to-dismiss gesture; iOS 18+ still gets the zoom.
                nowPlayingPresentation(
                    usesSystemInteractiveDismissal: false,
                    dismissAnimation: NowPlayingPresentationMetrics.presentationAnimation
                )
                .transition(.move(edge: .bottom))
                .zIndex(1)
            }
        }
        .animation(NowPlayingPresentationMetrics.presentationAnimation, value: player.showNowPlaying)
    }

    @ViewBuilder
    private var appContent: some View {
        if UIDevice.current.userInterfaceIdiom == .pad {
            MainWindow(path: $iPadPath)
        } else {
            tabInterface
                .overlay {
                    if settings.showMainWindowAmbientBackground {
                        MainWindowAmbientBackground(
                            colors: artworkStore.colors,
                            intensity: settings.mainWindowAmbientBackgroundIntensity
                        )
                        .ignoresSafeArea()
                    }
                }
        }
    }

    private func nowPlayingPresentation(
        usesSystemInteractiveDismissal: Bool,
        dismissAnimation: Animation?
    ) -> some View {
        IOSNowPlayingPresentation(
            isPresented: $player.showNowPlaying,
            mode: settings.nowPlayingMode,
            usesSystemInteractiveDismissal: usesSystemInteractiveDismissal,
            dismissAnimation: dismissAnimation
        ) {
            NowPlayingView(onOpenDestination: openDestinationFromPlayer)
                .environmentObject(player)
                .environmentObject(account)
                .environmentObject(settings)
        }
        // 播放页下雪：播放页是 fullScreenCover，主界面
        // 那层雪在它底下、且打开播放页时主层暂停，所以
        // 给播放页自己挂一层（同弹窗雪层）：跟冬季总开关、
        // 大小/数量/速度、倾斜开关走，不拦截触摸，
        // 下拉关闭/点封面/歌词滚动都不受影响。
        .sheetSnowfall()
        .modifier(NowPlayingLoginPresenter())
    }

    /// Standing rule (2026-12-27): in iPhone landscape Cover Flow
    /// (the「我的」playlist wall and every playlist-track flow) the
    /// bottom tab row — 推荐/精选/漫游/我的 plus search — AND the
    /// mini player (playback-status bar) are always removed, same
    /// as Android. Rotating back to portrait restores both. Other
    /// landscape pages keep them; this only applies where Cover
    /// Flow is showing.
    /// 横屏封面流下雪的判定：只看是不是横屏封面流页面，
    /// 不带登录/内容门槛；是否真下雪还要过冬季总开关。
    private var isLandscapeCoverFlowSnowContext: Bool {
        // Single source of truth with the tab-bar hiding rule:
        // when signed out (no Cover Flow wall), landscape is not
        // a Cover Flow snow context either.
        hidesTabBarForLandscapeCoverFlow
    }

    private var hidesTabBarForLandscapeCoverFlow: Bool {
        guard settings.coverFlowEnabled, verticalSizeClass == .compact else {
            return false
        }
        if selectedTab == .library, libraryPath.isEmpty {
            // Same gate as IOSLibraryView.showsCoverFlow: local
            // playlists alone (signed out everywhere) still get
            // the wall, so the tab bar must hide for them too.
            return account.hasAuthCookie
                || PlatformAccountStore.storedQQUin != nil
                || PlatformAccountStore.storedQishuiCookie != nil
                || !localPlaylists.playlists.isEmpty
        }
        switch binding(for: selectedTab).wrappedValue.last {
        case .playlist(_), .radarPlaylist(_), .platformPlaylist(_),
             .localPlaylist(_), .album(_), .artist(_),
             .platformArtist(_), .downloaded, .localMusic,
             .crossPlatformFavorites:
            // 专辑里/歌手主页/已下载/本地音乐/跨平台收藏横屏
            // 同样封面流（2026-12-27 补齐），底栏+播放条整排
            // 删；歌单三入口（网易云/平台/本地）本来就在。
            // 本地歌单详情横屏同样是曲目封面流
            // (LocalPlaylistsView.showsTrackCoverFlow)，此前漏了
            // 这个入口，底栏+播放条还在、挡封面。
            return true
        case .likedSongs, .library:
            // Beta18:「我喜欢」/资料库横屏同样是封面流，底下
            // 播放条+底栏整排删掉（此前漏了这两个入口，底栏
            // 还在、挡封面）。没登录时是列表/登录提示，保留底栏。
            return account.hasAuthCookie
                || PlatformAccountStore.storedQQUin != nil
                || PlatformAccountStore.storedQishuiCookie != nil
                || !localPlaylists.playlists.isEmpty
        case .cloud, .collections:
            // 音乐云盘/我的收藏横屏封面流：网易云登录后有内容
            // 才是封面墙；没登录是空状态列表，保留底栏。
            return account.hasAuthCookie
        case .daily:
            // 每日推荐横屏封面流（DailySongsView.showsCoverFlow）：
            // 网易云登录后有曲目才是封面墙，底栏+播放条整排
            // 删掉；没登录时是登录提示列表，保留底栏。
            return account.hasAuthCookie
        case .localPlaylists:
            // 我的歌单横屏封面流（LocalPlaylistsView.showsCoverFlow）：
            // 有本地歌单或任一平台登录时是封面墙，底栏+播放条
            // 整排删掉；全空时是列表（创建/导入/同步提示），
            // 保留底栏。
            return !localPlaylists.playlists.isEmpty
                || account.hasAuthCookie
                || PlatformAccountStore.storedQQUin != nil
                || PlatformAccountStore.storedQishuiCookie != nil
        default:
            return false
        }
    }

    /// One navigation tree for both orientations. Rotating into
    /// landscape Cover Flow used to swap the whole TabView for a
    /// bare stack, destroying every page's @State (scroll, loaded
    /// lists, search text). Now only the chrome hides: tab bar and
    /// mini player are removed in place, the stacks stay alive.
    @ViewBuilder
    private var tabInterface: some View {
        if #available(iOS 26.0, *) {
            iOS26TabInterface
        } else {
            customTabInterface
        }
    }

    /// Attach the bottom mini-player accessory only when something is playing.
    /// Leaving the modifier on with empty content still renders an empty,
    /// translucent accessory platter above the tab bar when idle (#35), so we
    /// apply it conditionally.
    @available(iOS 26.0, *)
    private var iOS26TabInterface: some View {
        iOS26TabView
            .toolbar(hidesTabBarForLandscapeCoverFlow ? .hidden : .visible,
                     for: .tabBar)
            .tabBarMinimizeBehavior(.onScrollDown)
            // Apply the accessory through a ViewModifier so the TabView keeps a
            // single identity across the hasCurrentTrack toggle. An if/else here
            // churns the TabView identity, which detaches the accessory's
            // matchedTransitionSource and makes the now-playing zoom anchor at
            // the screen centre (#57); not applying it when idle keeps the empty
            // accessory platter gone (#35).
            .modifier(MiniPlayerAccessoryModifier(
                isActive: player.hasCurrentTrack
                    && !hidesTabBarForLandscapeCoverFlow,
                transitionNamespace: nowPlayingTransition,
                colorScheme: resolvedColorScheme
            ))
            .animation(AppAnimation.standard, value: player.hasCurrentTrack)
    }

    @available(iOS 26.0, *)
    private var iOS26TabView: some View {
        TabView(selection: $selectedTab) {
            Tab("推荐", systemImage: "house", value: .home) {
                tabStack(.home) { HomeView() }
            }

            Tab("精选", systemImage: "square.grid.2x2", value: .explore) {
                tabStack(.explore) { ExploreView() }
            }

            Tab("漫游", systemImage: "wave.3.right.circle", value: .fm) {
                tabStack(.fm) { FMView() }
            }

            Tab("我的", systemImage: "person.crop.circle", value: .library) {
                tabStack(.library) { IOSLibraryView(showLogin: $showLogin, showSettings: $showSettings) }
            }

            Tab(value: .search, role: .search) {
                tabStack(.search) { SearchView(query: "") }
            } label: {
                Label("搜索", systemImage: "magnifyingglass")
            }
        }
        // Selected tab is blue (specified exception); each tab's
        // content re-applies the monochrome accent in `tabStack`
        // so controls inside pages do not turn blue with the bar.
        .tint(Theme.specifiedBlue)
    }

    private var customTabInterface: some View {
        ZStack(alignment: .bottom) {
            ZStack {
                page(.home) { tabStack(.home) { HomeView() } }
                page(.explore) { tabStack(.explore) { ExploreView() } }
                page(.fm) { tabStack(.fm) { FMView() } }
                page(.search) { tabStack(.search) { SearchView(query: "") } }
                page(.library) { tabStack(.library) { IOSLibraryView(showLogin: $showLogin, showSettings: $showSettings) } }
            }

            if !hidesTabBarForLandscapeCoverFlow {
            VStack(spacing: 8) {
                if player.hasCurrentTrack {
                    IOSMiniPlayerBar(presentation: .legacyOverlay)
                        .nowPlayingTransitionSource(in: nowPlayingTransition)
                        .padding(.horizontal, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }

                GlassTabBar(items: Self.tabItems, selection: $selectedTab) { tab in
                    popToRoot(tab)
                }
            }
            .padding(.bottom, 6)
            }
        }
        .animation(AppAnimation.standard, value: player.hasCurrentTrack)
    }

    private func popToRoot(_ tab: IOSTab) {
        switch tab {
        case .home: homePath = []
        case .explore: explorePath = []
        case .fm: fmPath = []
        case .search: searchPath = []
        case .library: libraryPath = []
        }
    }

    private func openDestination(_ destination: Destination) {
        // Any ordinary navigation invalidates a pending
        // album-return record; openDestinationFromPlayer
        // re-creates it after calling this.
        playerAlbumReturn = nil
        player.showNowPlaying = false
        if UIDevice.current.userInterfaceIdiom == .pad {
            iPadPath.appendIfNotCurrent(destination)
            return
        }

        let path = binding(for: selectedTab)
        var destinations = path.wrappedValue
        destinations.appendIfNotCurrent(destination)
        path.wrappedValue = destinations
    }

    /// 播放页里点歌手/专辑等跳转：横屏跳专辑（网易云
    /// .album、QQ/汽水 .platformPlaylist 专辑页，横屏都
    /// 是封面流）记一笔返回目标，专辑页点返回回播放页；
    /// 其他跳转清掉旧记录，免得过期记录之后误触发。
    private func openDestinationFromPlayer(_ destination: Destination) {
        let isAlbum: Bool
        switch destination {
        case .album(_), .platformPlaylist(_):
            isAlbum = true
        default:
            isAlbum = false
        }
        guard isAlbum, verticalSizeClass == .compact else {
            playerAlbumReturn = nil
            openDestination(destination)
            return
        }
        openDestination(destination)
        let session = UUID()
        if UIDevice.current.userInterfaceIdiom == .pad {
            playerAlbumReturn = PlayerAlbumReturn(
                tab: nil, depth: iPadPath.count,
                destination: destination,
                trackID: player.currentTrack?.id, session: session)
        } else {
            playerAlbumReturn = PlayerAlbumReturn(
                tab: selectedTab,
                depth: binding(for: selectedTab).wrappedValue.count,
                destination: destination,
                trackID: player.currentTrack?.id, session: session)
        }
    }

    /// 栈深变化时看是不是记下的专辑页被返回弹掉了：
    /// 正好少一层才算点返回（一次清栈回根不算），
    /// 是就清记录并重新打开播放页。
    private func handlePathChange(tab: IOSTab?, depth: Int) {
        guard let pending = playerAlbumReturn, pending.tab == tab else { return }
        let path = tab.map { binding(for: $0).wrappedValue } ?? iPadPath
        if depth == pending.depth {
            // Same depth but a different page on top: the album
            // was replaced, the record is stale.
            if path.last != pending.destination {
                playerAlbumReturn = nil
            }
            return
        }
        guard depth == pending.depth - 1,
              tab == nil || tab == selectedTab,
              pending.trackID == player.currentTrack?.id
        else {
            if depth < pending.depth - 1 { playerAlbumReturn = nil }
            return
        }
        playerAlbumReturn = nil
        player.showNowPlaying = true
    }

    @ViewBuilder
    private func tabStack<Content: View>(
        _ tab: IOSTab,
        @ViewBuilder _ content: () -> Content
    ) -> some View {
        NavigationStack(path: binding(for: tab)) {
            content().appDestinations()
                .toolbar(hidesTabBarForLandscapeCoverFlow
                         ? .hidden : .visible, for: .tabBar)
        }
        .tint(Theme.accent)
        .environment(\.snowSurfaceActive, selectedTab == tab)
    }

    @ViewBuilder
    private func page<Content: View>(
        _ tab: IOSTab,
        @ViewBuilder _ content: () -> Content
    ) -> some View {
        content()
            .opacity(selectedTab == tab ? 1 : 0)
            .allowsHitTesting(selectedTab == tab)
            .zIndex(selectedTab == tab ? 1 : 0)
            // Hidden tabs neither receive nor accumulate snow.
            .environment(\.snowSurfaceActive, selectedTab == tab)
    }

    private func binding(for tab: IOSTab) -> Binding<[Destination]> {
        switch tab {
        case .home: return $homePath
        case .explore: return $explorePath
        case .fm: return $fmPath
        case .search: return $searchPath
        case .library: return $libraryPath
        }
    }
}

enum IOSTab: Hashable {
    case home, explore, fm, search, library
}

extension IOSMainWindow {
    static let tabItems: [GlassTabBar.Item] = [
        .init(tab: .home, title: "推荐", icon: "house"),
        .init(tab: .explore, title: "精选", icon: "square.grid.2x2"),
        .init(tab: .fm, title: "漫游", icon: "dot.radiowaves.left.and.right"),
        .init(tab: .search, title: "搜索", icon: "magnifyingglass"),
        .init(tab: .library, title: "我的", icon: "person.crop.circle"),
    ]
}

private enum NowPlayingTransitionID {
    static let surface = "now-playing-surface"
}

/// Login requested from the player must be presented by the player itself:
/// the main window is already presenting its full-screen cover on iOS 18+.
/// Keeping this state here also makes cancellation return to the same player.
private struct NowPlayingLoginPresenter: ViewModifier {
    @EnvironmentObject private var account: AccountStore
    @State private var showLogin = false

    func body(content: Content) -> some View {
        content
            .environment(\.openLogin, { showLogin = true })
            .sheet(isPresented: $showLogin) {
                LoginCenterView()
                    .environmentObject(account)
                    .sheetSnowfall()
            }
    }
}

// MARK: - Mini player bar for iOS

@available(iOS 26.0, *)
private struct MiniPlayerAccessoryModifier: ViewModifier {
    let isActive: Bool
    let transitionNamespace: Namespace.ID
    let colorScheme: ColorScheme

    @ViewBuilder
    func body(content: Content) -> some View {
        if isActive {
            content.tabViewBottomAccessory {
                IOSMiniPlayerAccessory(transitionNamespace: transitionNamespace)
                    // Pin the scheme so the search-active tab environment
                    // doesn't flip the bar's text to white (#31).
                    .environment(\.colorScheme, colorScheme)
            }
        } else {
            content
        }
    }
}

@available(iOS 26.0, *)
private struct IOSMiniPlayerAccessory: View {
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement
    let transitionNamespace: Namespace.ID

    var body: some View {
        IOSMiniPlayerBar(presentation: presentation)
            // Match the complete system accessory, never only its artwork.
            .nowPlayingTransitionSource(in: transitionNamespace)
    }

    private var presentation: IOSMiniPlayerBar.Presentation {
        let placementIsInline = placement.map { $0 == .inline }
        return NowPlayingPresentationMetrics.shouldUseInlineMiniPlayerLayout(
            placementIsInline: placementIsInline
        ) ? .inlineAccessory : .bottomAccessory
    }
}

private extension View {
    @ViewBuilder
    func nowPlayingTransitionSource(in namespace: Namespace.ID) -> some View {
        if #available(iOS 18.0, *) {
            matchedTransitionSource(
                id: NowPlayingTransitionID.surface,
                in: namespace
            )
        } else {
            // Pre-18 presents full-screen with a slide transition (see
            // legacyPresentationRoot); no matched-geometry pairing needed.
            self
        }
    }
}

/// Renders mini-player content inside either a system-owned tab accessory or
/// the material-backed compatibility overlay used before iOS 26.
///
/// Do not add a background for `bottomAccessory` or `inlineAccessory`: the
/// tab view owns their Liquid Glass surface and adding another material creates
/// a visibly nested card.
struct IOSMiniPlayerBar: View {
    enum Presentation {
        case bottomAccessory
        case inlineAccessory
        case legacyOverlay

        var isInline: Bool { self == .inlineAccessory }
        var drawsBackground: Bool { self == .legacyOverlay }
    }

    @EnvironmentObject private var player: PlayerService
    let presentation: Presentation

    /// Beta18: the Beta17 idle auto-collapse is gone — the bar
    /// stays in its full form. The only small form left is the
    /// system-owned inline accessory placement (iOS 26 tab bar
    /// minimised on scroll), which the system drives itself.
    private var isInline: Bool { presentation.isInline }

    var body: some View {
        playerBarSurface
            .simultaneousGesture(expandGesture)
    }

    @ViewBuilder
    private var playerBarSurface: some View {
        // 播放条顶边接雪：雪落到播放条上部分积住、慢慢淡化。
        // 系统 accessory 形态底面归系统，顶边照样能积。
        barSurface
            .snowLandingSurface()
    }

    @ViewBuilder
    private var barSurface: some View {
        if presentation.drawsBackground {
            content
                .background(.regularMaterial, in: Capsule())
                .overlay {
                    Capsule()
                        .strokeBorder(.primary.opacity(0.08), lineWidth: 0.5)
                }
                .shadow(color: .black.opacity(0.12), radius: 10, y: 4)
        } else {
            content
        }
    }

    private var content: some View {
        HStack(spacing: 4) {
            Button(action: showNowPlaying) {
                trackSummary
            }
            .buttonStyle(.plain)
            .accessibilityLabel(nowPlayingAccessibilityLabel)
            .accessibilityHint("打开正在播放")

            if !isInline {
                Button(action: { player.previous() }) {
                    Image(systemName: "backward.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.pressable)
                .disabled(player.isFMMode)
                .opacity(player.isFMMode ? 0.35 : 1)
                .accessibilityLabel("上一首")
            }

            Button(action: { player.togglePlayPause() }) {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(.primary)
                    .frame(width: 44, height: isInline ? 36 : 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.pressable)
            .accessibilityLabel(player.isPlaying ? "暂停" : "播放")

            if !isInline {
                Button(action: { player.next() }) {
                    Image(systemName: "forward.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.pressable)
                .accessibilityLabel("下一首")
            }
        }
        .padding(.leading, 12)
        .padding(.trailing, 6)
        .padding(.vertical, 4)
    }

    private var trackSummary: some View {
        HStack(alignment: .top, spacing: 8) {
            CachedAsyncImage(url: player.currentTrack?.album.picUrl?.resizedImageURL(128))
                .frame(
                    width: artworkSize,
                    height: artworkSize
                )
                .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.small, style: .continuous))
                .shadow(color: .black.opacity(0.15), radius: 4, y: 1)

            VStack(alignment: .leading, spacing: metadataSpacing) {
                Text(player.currentTrack?.name ?? "")
                    .font(titleFont)
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                Text(player.currentTrack?.artistNames ?? "")
                    .font(artistFont)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .topLeading)
        }
        .contentShape(Rectangle())
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var artworkSize: CGFloat {
        isInline ? 28 : 32
    }

    private var titleFont: Font {
        .system(size: isInline ? 10 : 13, weight: .semibold)
    }

    private var artistFont: Font {
        .system(size: isInline ? 8 : 10)
    }

    private var metadataSpacing: CGFloat {
        isInline ? 2 : 3
    }

    private var nowPlayingAccessibilityLabel: String {
        let title = player.currentTrack?.name ?? AppLanguageBundle.localizedString("正在播放")
        guard let artist = player.currentTrack?.artistNames, !artist.isEmpty else {
            return title
        }
        return "\(title)，\(artist)"
    }

    private var expandGesture: some Gesture {
        DragGesture(minimumDistance: 8)
            .onEnded { value in
                guard NowPlayingPresentationMetrics.shouldExpandFromMiniPlayer(
                    translation: value.translation.height,
                    predictedTranslation: value.predictedEndTranslation.height
                ) else { return }
                showNowPlaying()
            }
    }

    private func showNowPlaying() {
        if #available(iOS 18.0, *) {
            player.showNowPlaying = true
        } else {
            withAnimation(NowPlayingPresentationMetrics.presentationAnimation) {
                player.showNowPlaying = true
            }
        }
    }
}

// MARK: - iOS Library View

struct IOSLibraryView: View {
    @EnvironmentObject private var settings: SettingsManager
    @Binding var showLogin: Bool
    @Binding var showSettings: Bool
    @EnvironmentObject private var account: AccountStore
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @ObservedObject private var localPlaylists =
        LocalAggregatePlaylistStore.shared

    /// Stage 3: iPhone landscape turns「我的」into a Cover Flow of the
    /// user's playlists; portrait keeps the list. Local playlists
    /// alone (signed out everywhere) still get the flow.
    private var showsCoverFlow: Bool {
        settings.coverFlowEnabled
            && verticalSizeClass == .compact
            && (account.hasAuthCookie
                || PlatformAccountStore.storedQQUin != nil
                || PlatformAccountStore.storedQishuiCookie != nil
                || !localPlaylists.playlists.isEmpty)
    }

    var body: some View {
        Group {
            if showsCoverFlow {
                PlaylistCoverFlowPage()
            } else {
                list
            }
        }
        .navigationTitle(AppLanguageBundle.localizedString("我的"))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showSettings = true
                } label: {
                    Image(systemName: "gearshape")
                }
                .tint(.primary)
                .accessibilityLabel("设置")
            }
        }
        // 设置改成单独界面（2026-12-27 定）：从「我的」推
        // 进去的整页，左上角系统返回，不再是弹窗、没有右上
        // 角「完成」。推页在主界面雪层底下，设置里照常满屏
        // 下雪、卡片顶边照常积雪，不用再单独挂一层雪。
        .navigationDestination(isPresented: $showSettings) {
            SettingsView()
                .navigationTitle(AppLanguageBundle.localizedString("设置"))
                // Settings page only (beta2): values and row
                // icons use the primary color — white in dark
                // mode — instead of the app-wide red accent.
                // Toggles keep their own green tint and the
                // slider its primary tint inside Settings.
                .tint(.primary)
        }
    }

    private var list: some View {
        List {
            // Profile / Login header — Beta8 account switcher:
            // current display account + chevron.down, expanding to
            // every signed-in platform account (see
            // AccountSwitcherView). Signed out everywhere it keeps
            // the 登录音乐账号 entry.
            Section {
                SyncedLoginButtons()
                AccountSwitcherHeader(showLogin: $showLogin)
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
            }

            Section {
                NavigationLink(value: Destination.library) {
                    Label {
                        Text("资料库")
                    } icon: {
                        Image(systemName: "square.stack.3d.up.fill")
                            .foregroundStyle(Theme.specifiedBlue)
                    }
                }
                .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                NavigationLink(value: Destination.downloaded) {
                    Label {
                        Text("已下载")
                    } icon: {
                        Image(systemName: "arrow.down.circle.fill")
                            .foregroundStyle(Theme.specifiedBlue)
                    }
                }
            }

            Section("我的音乐") {
                    NavigationLink(value: Destination.likedSongs) {
                            Label {
                                Text("我喜欢的音乐")
                                    .foregroundStyle(Theme.favoriteRed)
                            } icon: {
                                Image(systemName: "heart.fill")
                                    .foregroundStyle(Theme.favoriteRed)
                            }
                    }
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                if account.hasAuthCookie {
                    NavigationLink(value: Destination.localPlaylists) {
                        Label {
                            Text("我的歌单")
                        } icon: {
                            WovenKnotIcon(size: 20)
                                .foregroundStyle(.primary)
                        }
                    }
                    NavigationLink(value: Destination.daily) {
                        Label {
                            Text("每日推荐")
                        } icon: {
                            Image(systemName: "calendar")
                                .foregroundStyle(.primary)
                        }
                    }
                    NavigationLink(value: Destination.recents) {
                        Label {
                            Text("最近播放")
                        } icon: {
                            Image(systemName: "clock.fill")
                                .foregroundStyle(.primary)
                        }
                    }
                    NavigationLink(value: Destination.collections) {
                        Label {
                            Text("我的收藏")
                        } icon: {
                            Image(systemName: "star.fill")
                                .foregroundStyle(.primary)
                        }
                    }
                    NavigationLink(value: Destination.cloud) {
                        Label {
                            Text("音乐云盘")
                        } icon: {
                            Image(systemName: "icloud.fill")
                                .foregroundStyle(.primary)
                        }
                    }
                }
            }

            if account.hasAuthCookie {
                if !account.subscribedPlaylists.isEmpty {
                    Section("收藏的歌单") {
                        ForEach(account.subscribedPlaylists) { playlist in
                            NavigationLink(value: Destination.playlist(playlist.id)) {
                                HStack(spacing: 10) {
                                    LikedCoverArtwork(
                                        platformID: "netease",
                                        enabled: playlist.isLikedSongsList,
                                        fallbackURL: playlist.coverURL?
                                            .resizedImageURL(80),
                                        editable: false)
                                        .frame(width: 32, height: 32)
                                        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(playlist.name)
                                            .font(.system(size: 14))
                                            .lineLimit(1)
                                        Text("\(playlist.trackCount) 首")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Section {
                PlayerClearanceSpacer()
                    .listRowBackground(Color.clear)
            }
        }
    }
}
#endif
