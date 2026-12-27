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
    // 冬季特别版封面顶积雪的开关/大小/数量（与全屏雪同一套设置）。
    @ObservedObject private var settings = SettingsManager.shared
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
            ZStack {
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    let distance = CoverFlowMath.distance(
                        index: index, centredPosition: position)
                    if abs(distance) <= 4.5 {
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
                    .overlay(alignment: .top) {
                        // 冬季特别版：飘雪里只有一部分落在封面顶
                        // 停留成积雪（不是全落），积雪还会随时间
                        // 慢慢化掉一部分、再有新的落下补上。
                        // 总开关或封面流开关关着就不积。
                        if settings.winterSnowfall
                            && settings.winterSnowfallCoverFlow {
                            SettledCoverSnowView(
                                seed: item.id,
                                width: size,
                                sizeScale: settings.winterSnowfallSize,
                                countScale: settings.winterSnowfallCount,
                                animated: !reduceMotion
                            )
                        }
                    }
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
            if let data = item.coverData, let image = UIImage(data: data) {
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

/// 封面顶积雪（冬季特别版）：稀疏小雪点停在封面顶边，不是
/// 飘的雪全落上去——只有一小部分停留。积雪不预积：封面刚
/// 出现时顶边是干净的，每粒雪等飘雪落到（各自错开的落地
/// 延迟）才慢慢显出来，之后走「停留 → 慢慢化掉 → 空一会
/// 儿 → 新雪落下」周期，任一时刻都只有一部分在化、一部分
/// 还在，不会整排一起消失。位置/大小由种子决定，拖动封面
/// 流时积雪跟着封面走、不乱跳。纯展示不拦触摸。
private struct SettledCoverSnowView: View {
    let seed: String
    let width: CGFloat
    let sizeScale: Double
    let countScale: Double
    let animated: Bool

    /// 封面出现时刻：积雪从这一刻起算落地，不预积。
    @State private var appearedAt: Date?

    private struct Flake {
        let xFraction: Double   // 0–1，沿封面顶边
        let yJitter: Double     // pt，顶边上下微错
        let diameter: Double    // pt（未乘大小倍率）
        let baseAlpha: Double
        let period: Double      // 秒，一轮停留+化掉
        let phase: Double       // 秒，相位错开
        let landingDelay: Double // 秒，飘雪落到才出现
    }

    private var flakes: [Flake] {
        // FNV-1a 种子 + LCG：同一封面每次算出来一模一样。
        var state: UInt64 = 1469598103934665603
        for byte in seed.utf8 {
            state = (state ^ UInt64(byte)) &* 1099511628211
        }
        func next() -> Double {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return Double(state >> 33) / Double(1 << 31)
        }
        // 基础约 12 粒（稀疏），数量倍率缩放，钳 4–26 粒。
        let count = min(26, max(4, Int((12 * countScale).rounded())))
        return (0..<count).map { _ in
            let period = 18 + next() * 14          // 18–32 秒一轮
            return Flake(
                xFraction: 0.04 + next() * 0.92,
                yJitter: -1.5 + next() * 3,
                diameter: 2 + next() * 2.6,
                baseAlpha: 0.45 + next() * 0.5,
                period: period,
                phase: next() * period,
                landingDelay: 0.5 + next() * 8.5
            )
        }
    }

    /// 一粒雪的透明度倍率：落地延迟没到之前是 0（雪还没落
    /// 上去，顶边干净）；到了慢慢显出来停留，中段慢慢化到
    /// 没，空一小段，再有新雪落下补回。
    private func meltFactor(_ flake: Flake, elapsed: Double) -> Double {
        let sinceLanding = elapsed - flake.landingDelay
        guard sinceLanding > 0 else { return 0 }
        let u = sinceLanding.truncatingRemainder(dividingBy: flake.period)
            / flake.period
        switch u {
        case ..<0.08: return u / 0.08                 // 落下显现
        case ..<0.55: return 1                        // 停留
        case ..<0.8: return 1 - (u - 0.55) / 0.25     // 慢慢化掉
        default: return 0                             // 化没了，空着
        }
    }

    var body: some View {
        // 减少动态效果（animated=false）时没有飘雪落下，
        // 也就不积雪，不预积一排在那。
        if animated {
        // 1 秒刷新一次足够：化雪是慢动作，不用逐帧。
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let elapsed = appearedAt.map {
                context.date.timeIntervalSince($0)
            } ?? 0
            ZStack {
                ForEach(Array(flakes.enumerated()), id: \.offset) { _, flake in
                    let alpha = flake.baseAlpha *
                        meltFactor(flake, elapsed: elapsed)
                    if alpha > 0.01 {
                        Circle()
                            .fill(Color.white.opacity(alpha))
                            .frame(
                                width: flake.diameter * sizeScale,
                                height: flake.diameter * sizeScale
                            )
                            .offset(
                                x: (flake.xFraction - 0.5) * width * 0.94,
                                // -4 把雪点中心对到封面顶边上，
                                // 半粒露在封面外、像落在顶上。
                                y: flake.yJitter - 4
                            )
                    }
                }
            }
            .frame(width: width, height: 8)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .onAppear {
            if appearedAt == nil { appearedAt = Date() }
        }
        .onDisappear {
            // 离开再回来重新等雪落，不预积。
            appearedAt = nil
        }
        }
    }
}

/// Playlist covers: 网易云 + QQ音乐 + 汽水音乐 created/subscribed
/// and liked lists. Platform rows load async; not logged in / sync
/// failure shows nothing for that platform.
struct PlaylistCoverFlowPage: View {
    @EnvironmentObject private var account: AccountStore
    @State private var platformItems: [CoverFlowItem] = []

    var items: [CoverFlowItem] {
        var seen = Set<Int>()
        var playlists: [PlaylistSummary] = []
        let ordered = [account.likedSongsPlaylist].compactMap { $0 }
            + account.createdPlaylists + account.subscribedPlaylists
        for playlist in ordered where seen.insert(playlist.id).inserted {
            playlists.append(playlist)
        }
        return playlists.map { playlist in
            CoverFlowItem(
                id: "netease:\(playlist.id)",
                platformID: "netease",
                title: playlist.isLikedSongsList
                    ? AppLanguageBundle.localizedString("我喜欢的音乐")
                    : playlist.name,
                subtitle: String(localized: "\(playlist.trackCount) 首"),
                coverURL: playlist.coverURL?.resizedImageURL(512),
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
            loaded += Self.items(qq.created + qq.subscribed)
        }
        if PlatformAccountStore.storedQishuiCookie != nil,
           let soda = try? await SodaMusicClient.userPlaylists() {
            loaded += Self.items(soda)
        }
        var seen = Set<String>()
        platformItems = loaded.filter { seen.insert($0.id).inserted }
    }

    private static func items(_ refs: [PlatformPlaylistRef]) -> [CoverFlowItem] {
        refs.map { ref in
            CoverFlowItem(
                id: ref.id,
                platformID: ref.platformID,
                title: ref.title,
                subtitle: ref.trackCount.map {
                    String(localized: "\($0) 首")
                } ?? "",
                coverURL: ref.coverURL.flatMap(URL.init(string:)),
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
