import SwiftUI
#if os(iOS)
import UIKit
#endif

/// Pure geometry for the stage-3 Cover Flow and two-column track grid.
/// Kept platform-neutral so the macOS test target can cover it even
/// though the Cover Flow surface itself is iOS-only.
enum CoverFlowMath {
    /// Horizontal distance between neighbouring cover centres.
    static func stride(coverSize: Double) -> Double {
        coverSize * 0.62
    }

    static func clampedIndex(_ index: Int, count: Int) -> Int {
        guard count > 0 else { return 0 }
        return min(max(index, 0), count - 1)
    }

    /// Index nearest to a scroll offset expressed in cover strides from
    /// the first cover (0 = first cover centred).
    static func index(forOffset offset: Double, coverSize: Double, count: Int) -> Int {
        guard count > 0, coverSize > 0 else { return 0 }
        return clampedIndex(Int((offset / stride(coverSize: coverSize)).rounded()), count: count)
    }

    /// Signed distance of `index` from the centred position, in covers.
    /// Fractional while dragging.
    static func distance(index: Int, centredPosition: Double) -> Double {
        Double(index) - centredPosition
    }

    /// Y-axis rotation in degrees: side covers turn toward the centre,
    /// saturating so far covers stay readable.
    static func rotationDegrees(forDistance distance: Double) -> Double {
        let clamped = min(max(distance, -2), 2)
        return -clamped * 32
    }

    static func scale(forDistance distance: Double) -> Double {
        1 - min(abs(distance), 3) * 0.09
    }

    static func opacity(forDistance distance: Double) -> Double {
        1 - min(abs(distance), 4) * 0.14
    }

    /// Rubber-banding past either end of the strip.
    static func rubberBanded(position: Double, count: Int) -> Double {
        guard count > 0 else { return 0 }
        let last = Double(count - 1)
        if position < 0 { return position * 0.35 }
        if position > last { return last + (position - last) * 0.35 }
        return position
    }

    /// Row/column of `index` in a row-major grid (iPad two-column list).
    static func gridPosition(index: Int, columns: Int) -> (row: Int, column: Int) {
        let columns = max(columns, 1)
        return (index / columns, index % columns)
    }

    static func gridRowCount(itemCount: Int, columns: Int) -> Int {
        guard itemCount > 0 else { return 0 }
        let columns = max(columns, 1)
        return (itemCount + columns - 1) / columns
    }
}

#if os(iOS)
/// One cover in the flow. Playlist covers navigate via `destination`;
/// track covers (Beta17 landscape playlist detail) play via
/// `onActivate` instead.
struct CoverFlowItem: Identifiable {
    let id: String
    let platformID: String
    let title: String
    let subtitle: String
    let coverURL: URL?
    /// Local playlists may carry a custom cover as raw data
    /// instead of a URL (LocalAggregatePlaylist.coverData).
    var coverData: Data? = nil
    /// 三平台「我喜欢的音乐」+ 汽水「抖音收藏」：长按换的
    /// 本机封面在 LikedCoverStore 里按平台存
    /// （netease/qqmusic/qishui/douyin），封面流优先显示它，
    /// 没有才用平台封面。
    var likedCoverPlatformID: String? = nil
    var destination: Destination? = nil
    var onActivate: (() -> Void)? = nil
}

/// 横屏封面流 — iPhone-landscape library browsing: covers with a floor
/// reflection flip past the centre, a light haptic tick per cover, tap a
/// side cover to centre it, tap the centred cover to open it. Written
/// with a manual drag + snap because the deployment target is iOS 16
/// (no `scrollTargetBehavior`).
struct CoverFlowView: View {
    let items: [CoverFlowItem]

    @Environment(\.openDestination) private var openDestination
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// 观察本机自定义封面：竖屏长按换了封面，
    /// 横屏封面流立刻跟着换，不用重启。
    @ObservedObject private var likedCovers = LikedCoverStore.shared
    @State private var position: Double = 0
    @State private var dragStartPosition: Double?
    @State private var lastHapticIndex = 0

    var body: some View {
        GeometryReader { geo in
            // Beta18: size by total column height (cover +
            // reflection + labels ≈ 1.34×cover + 56) so the
            // centred cover never overflows its frame and covers
            // the switcher above / chrome below in landscape.
            let coverSize = min(230, max(120, (geo.size.height - 56) / 1.34))
            let stride = CoverFlowMath.stride(coverSize: coverSize)
            // Items can shrink under a scrolled position (deletes,
            // platform sync): clamp for display so the wall never
            // renders blank past the new end.
            let clampedPosition = min(
                max(position, 0), Double(max(items.count - 1, 0)))
            ZStack {
                // Windowed rendering: only covers near the centre
                // are built. Enumerating the whole list every frame
                // made large playlists O(n) per drag frame.
                let centre = Int(clampedPosition.rounded())
                let lower = max(0, centre - 5)
                let upper = min(items.count - 1, centre + 5)
                if !items.isEmpty {
                    ForEach(lower...upper, id: \.self) { index in
                        let item = items[index]
                        let distance = CoverFlowMath.distance(
                            index: index, centredPosition: clampedPosition)
                        cover(item, index: index, size: coverSize, distance: distance)
                            .offset(x: CGFloat(distance * stride))
                            .zIndex(100 - abs(distance))
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
            .contentShape(Rectangle())
            .gesture(dragGesture(coverSize: coverSize))
            .accessibilityElement(children: .contain)
            .accessibilityLabel("封面流")
        }
        .onChange(of: items.first?.id) { _ in
            // A different list (not just appended items) resets
            // scroll state instead of landing mid-list.
            position = 0
            dragStartPosition = nil
            lastHapticIndex = 0
        }
        .onChange(of: items.count) { count in
            let clamped = min(max(position, 0),
                              Double(max(count - 1, 0)))
            if clamped != position {
                position = clamped
                dragStartPosition = nil
                lastHapticIndex = Int(clamped.rounded())
            }
        }
    }

    private var centredIndex: Int {
        CoverFlowMath.clampedIndex(Int(position.rounded()), count: items.count)
    }

    private func cover(
        _ item: CoverFlowItem, index: Int, size: CGFloat, distance: Double
    ) -> some View {
        VStack(spacing: 4) {
            VStack(spacing: 2) {
                artwork(item, size: size)
                    // 横屏封面流只让正中那张封面顶边接雪：
                    // 侧边封面是转过去的，顶边位置对不上，
                    // 雪积上去会悬空。滑走时积雪清掉，
                    // 新的正中封面重新等雪落下来积。阈值收紧到
                    // 0.1：登记 frame 是未变换的，scale/rotation3D
                    // 在 distance 0.5 时已把视觉顶边挪开数 pt，
                    // 积雪会对不上；0.1 内偏差 <1pt。
                    .snowLandingSurface(enabled: abs(distance) < 0.1)
                // Floor reflection: flipped copy fading out under the cover.
                artwork(item, size: size)
                    .scaleEffect(x: 1, y: -1)
                    .frame(height: size * 0.32, alignment: .top)
                    .clipped()
                    .mask(
                        LinearGradient(
                            colors: [.white.opacity(0.35), .clear],
                            startPoint: .top, endPoint: .bottom)
                    )
                    .accessibilityHidden(true)
            }
            VStack(spacing: 2) {
                Text(item.title)
                    .font(.system(size: 15, weight: .semibold))
                    .lineLimit(1)
                Text(item.subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                PlatformBadge(platformID: item.platformID)
            }
            .frame(width: size + 40)
            .opacity(abs(distance) < 0.5 ? 1 : 0)
            // Beta21: labels up a touch — the platform badge
            // capsule was getting swallowed by the bottom edge.
            .offset(y: -6)
        }
        .padding(.bottom, 10)
        .scaleEffect(CoverFlowMath.scale(forDistance: distance))
        .opacity(CoverFlowMath.opacity(forDistance: distance))
        .rotation3DEffect(
            .degrees(CoverFlowMath.rotationDegrees(forDistance: distance)),
            axis: (x: 0, y: 1, z: 0),
            perspective: 0.55
        )
        .onTapGesture {
            if index == centredIndex {
                activate(item)
            } else {
                move(to: index)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(item.title)，\(item.subtitle)")
        .accessibilityAddTraits(index == centredIndex ? [.isButton, .isSelected] : .isButton)
        .accessibilityAction { activate(item) }
    }

    private func activate(_ item: CoverFlowItem) {
        if let onActivate = item.onActivate {
            onActivate()
        } else if let destination = item.destination {
            openDestination(destination)
        }
    }

    private func artwork(_ item: CoverFlowItem, size: CGFloat) -> some View {
        Group {
            if let platformID = item.likedCoverPlatformID,
               let data = likedCovers.cover(for: platformID),
               let image = UIImage(data: data) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else if let data = item.coverData, let image = UIImage(data: data) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else {
                CachedAsyncImage(url: item.coverURL, animated: false)
            }
        }
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.large, style: .continuous))
            .shadow(color: .black.opacity(0.3), radius: 14, y: 6)
    }

    private func dragGesture(coverSize: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 6)
            .onChanged { value in
                if dragStartPosition == nil { dragStartPosition = position }
                let start = dragStartPosition ?? position
                let raw = start - Double(value.translation.width)
                    / CoverFlowMath.stride(coverSize: Double(coverSize))
                position = CoverFlowMath.rubberBanded(position: raw, count: items.count)
                tickIfNeeded()
            }
            .onEnded { value in
                dragStartPosition = nil
                // Flick velocity carries one extra cover at most; the snap
                // itself stays predictable.
                let flick = Double(value.predictedEndTranslation.width
                    - value.translation.width)
                    / CoverFlowMath.stride(coverSize: Double(coverSize))
                let target = CoverFlowMath.clampedIndex(
                    Int((position - min(max(flick, -1), 1)).rounded()),
                    count: items.count)
                move(to: target)
            }
    }

    private func move(to index: Int) {
        let target = Double(CoverFlowMath.clampedIndex(index, count: items.count))
        if reduceMotion {
            position = target
        } else {
            withAnimation(.spring(response: 0.42, dampingFraction: 0.86)) {
                position = target
            }
        }
        tickIfNeeded(force: true)
    }

    private func tickIfNeeded(force: Bool = false) {
        let index = centredIndex
        guard force || index != lastHapticIndex else { return }
        lastHapticIndex = index
        UISelectionFeedbackGenerator().selectionChanged()
    }
}

/// Playlist covers: 本地创建歌单 pinned first (mirroring the
/// portrait「创建的歌单」section and 我的歌单), then 网易云 +
/// QQ音乐 + 汽水音乐 created/subscribed and liked lists.
/// Platform rows load async; not logged in / sync failure shows
/// nothing for that platform.
struct PlaylistCoverFlowPage: View {
    @EnvironmentObject private var account: AccountStore
    @ObservedObject private var localPlaylists =
        LocalAggregatePlaylistStore.shared
    @State private var platformItems: [CoverFlowItem] = []

    var items: [CoverFlowItem] {
        let localItems = localPlaylists.playlists.map { playlist in
            CoverFlowItem(
                id: "local:\(playlist.id.uuidString)",
                platformID: String(localized: "本地歌单"),
                title: playlist.name,
                subtitle: String(localized: "\(playlist.entries.count) 首"),
                coverURL: playlist.entries.first?.track.album.picUrl?
                    .resizedImageURL(512),
                coverData: playlist.coverData,
                destination: .localPlaylist(playlist.id)
            )
        }
        var seen = Set<Int>()
        var playlists: [PlaylistSummary] = []
        let ordered = [account.likedSongsPlaylist].compactMap { $0 }
            + account.createdPlaylists + account.subscribedPlaylists
        for playlist in ordered where seen.insert(playlist.id).inserted {
            playlists.append(playlist)
        }
        return localItems + playlists.map { playlist in
            CoverFlowItem(
                id: "netease:\(playlist.id)",
                platformID: "netease",
                title: playlist.isLikedSongsList
                    ? AppLanguageBundle.localizedString("我喜欢的音乐")
                    : playlist.name,
                subtitle: String(localized: "\(playlist.trackCount) 首"),
                coverURL: playlist.coverURL?.resizedImageURL(512),
                likedCoverPlatformID: playlist.isLikedSongsList
                    ? "netease" : nil,
                destination: .playlist(playlist.id)
            )
        } + platformItems
    }

    var body: some View {
        CoverFlowView(items: items)
            .task { await loadPlatforms() }
    }

    private func loadPlatforms() async {
        var loaded: [CoverFlowItem] = []
        if PlatformAccountStore.storedQQUin != nil,
           let qq = try? await QQMusicClient.userPlaylists() {
            loaded += Self.items(
                qq.created + qq.subscribed,
                likedID: QQMusicClient.likedPlaylist(in: qq)?.id)
        }
        if PlatformAccountStore.storedQishuiCookie != nil,
           let soda = try? await SodaMusicClient.userPlaylists() {
            loaded += Self.items(
                soda,
                likedID: SodaMusicClient.likedPlaylist(in: soda)?.id)
        }
        var seen = Set<String>()
        platformItems = loaded.filter { seen.insert($0.id).inserted }
    }

    private static func items(
        _ refs: [PlatformPlaylistRef], likedID: String?
    ) -> [CoverFlowItem] {
        refs.map { ref in
            CoverFlowItem(
                id: ref.id,
                platformID: ref.platformID,
                title: ref.title,
                subtitle: ref.trackCount.map {
                    String(localized: "\($0) 首")
                } ?? "",
                coverURL: ref.coverURL.flatMap(URL.init(string:)),
                // QQ/汽水「我喜欢的音乐」+ 汽水「抖音收藏」用
                // 长按换的本机封面，与竖屏歌单头同一份
                // LikedCoverStore（抖音收藏单独一份 douyin）。
                likedCoverPlatformID: LikedCoverStore
                    .coverPlatformID(for: ref)
                    ?? (ref.id == likedID ? ref.platformID : nil),
                destination: .platformPlaylist(ref)
            )
        }
    }
}

/// 横屏歌单内歌曲封面流 (Beta17): same wall as the playlist
/// Cover Flow, one cover per track; tap a side cover to centre it,
/// tap the centred cover to play from that track.
struct TrackCoverFlowView: View {
    let tracks: [Track]
    let onPlay: (Int) -> Void

    var body: some View {
        CoverFlowView(items: tracks.enumerated().map { index, track in
            CoverFlowItem(
                id: "track:\(index):\(track.id)",
                platformID: track.platformRef?.platformID ?? "netease",
                title: track.name,
                subtitle: track.artistNames,
                coverURL: track.album.picUrl?.resizedImageURL(512),
                onActivate: { onPlay(index) }
            )
        })
    }
}
#endif
