import SwiftUI
#if os(iOS)
import UIKit
import Combine
import CoreMotion
#endif

/// 冬季特别版：持续下雪 + 卡片顶边积雪。纯展示层，不拦截触摸。
///
/// 积雪重做（2026-12-27，用户原话）：「从上到下雪花落下的时候
/// 落到卡片上部分雪花就积在上面，过一段时间慢慢淡化消失，
/// 而不是凭空出现雪花」。
///
/// 所以飘雪和积雪是同一批粒子、同一个模拟：雪花从屏幕顶落下，
/// 落到某张卡片顶边时，一部分就停在那条顶边上（同一颗点、
/// 同一大小/透明度，不换一颗凭空冒出来的），停一段时间后
/// 慢慢淡化消失；没积住的继续往下落。卡片没出现之前顶边
/// 干干净净，离开页面积雪清掉，回来重新等雪落下来积。
/// 积住的雪粒画在卡片自己身上，跟着卡片滚动/移动/隐藏，
/// 不会悬在别的页面上。
/// Whether the page carrying a snow-landing surface is the
/// visible one. Hidden tabs stay in the hierarchy (opacity 0),
/// so onAppear alone cannot tell; the tab container sets this.
private struct SnowSurfaceActiveKey: EnvironmentKey {
    static let defaultValue = true
}

extension EnvironmentValues {
    var snowSurfaceActive: Bool {
        get { self[SnowSurfaceActiveKey.self] }
        set { self[SnowSurfaceActiveKey.self] = newValue }
    }
}

struct WinterSnowfallView: View {
    /// 雪花大小/数量/速度倍率（设置里调，1.0 默认）。
    var size: Double = 1.0
    var count: Double = 1.0
    var speed: Double = 1.0
    /// 雪花随手机倾斜飘（设置开关，默认开）：手机往左
    /// 偏雪往左飘、往右偏雪往右飘，积雪跟着沿顶边滑。
    var tiltEnabled: Bool = true
    /// 重力感应强度倍率（设置里调，1.0 默认）。
    var tiltIntensity: Double = 1.0
    /// 设置弹窗里那一层雪：弹窗打开时主界面那层暂停（雪在
    /// 弹窗底下看不见，别在看不见的地方偷偷积），弹窗里
    /// 这层照常下、照常积在设置卡片顶边。
    var isSheetLayer: Bool = false
    /// Identity of this sheet layer for topmost-only snow.
    var sheetLayerID: UUID? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            // Color.clear 先把雪层撑满整个界面：设置是单独
            // 界面时，UIViewRepresentable 本身没有固有尺寸，
            // 不撑满会塌成顶部一条、设置里看着就不下雪。
            Color.clear
            #if os(iOS)
            if !reduceMotion {
                SnowSimulationView(
                    size: size, count: count, speed: speed,
                    tiltEnabled: tiltEnabled,
                    tiltIntensity: tiltIntensity,
                    isSheetLayer: isSheetLayer,
                    sheetLayerID: sheetLayerID
                )
            }
            #endif
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

#if os(iOS)

// MARK: - 卡片顶边登记

/// 一颗积住的雪粒：位置是相对卡片左上角的横向偏移，
/// 纵向就压在顶边上。大小/透明度沿用它落下来时的样子。
struct SettledSnowGrain: Identifiable {
    let id = UUID()
    let dx: CGFloat
    let radius: CGFloat
    let alpha: CGFloat
    let landedAt: Date
    let holdDuration: TimeInterval
    let fadeDuration: TimeInterval

    /// 先停住不动，过一段时间再慢慢淡化到消失。
    func opacity(at date: Date) -> CGFloat {
        let age = date.timeIntervalSince(landedAt)
        if age <= holdDuration { return alpha }
        let fade = (age - holdDuration) / fadeDuration
        if fade >= 1 { return 0 }
        return alpha * CGFloat(1 - fade)
    }

    func isGone(at date: Date) -> Bool {
        date.timeIntervalSince(landedAt) >= holdDuration + fadeDuration
    }
}

/// 一张卡片的顶边登记处：卡片把自己的全局位置报进来，
/// 飘雪模拟落到这条顶边时把雪粒交到这里，卡片自己画。
final class SnowLandingSurfaceBox: ObservableObject {
    let id = UUID()
    /// 卡片全局 frame（飘雪模拟每帧读，不触发界面刷新）。
    var globalFrame: CGRect = .zero
    /// 卡片真正在屏幕上时才接雪；被推走/切走/藏起来时
    /// 不接，雪花不会在半空莫名消失，积雪也清掉。
    var isVisible = false
    var isEnabled = true
    /// 顶边相对登记 frame 顶的偏移：列表行登记的是行内容，
    /// 真正的卡片顶边在行内容上方一点。
    var topOffset: CGFloat = 0
    /// 列表分栏卡：登记的只是第一行内容（窄），但卡片
    /// 本身是整宽的，整条顶边都接雪。
    var isFullWidthCard = false

    @Published private(set) var grains: [SettledSnowGrain] = []
    /// 手机倾斜时积雪沿卡片顶边滑动的累计偏移（向左偏
    /// 为负、向右偏为正）。画的时候加到每颗雪粒的 dx
    /// 上；滑出顶边两端的雪粒就掉下去没了。手机回正
    /// 后积雪停在滑到的位置，不弹回去。
    var slideOffset: CGFloat = 0

    /// 顶边最多积多少：按卡片宽度给，部分积住、不糊满，
    /// 也不会越积越多卡死。
    var grainCapacity: Int {
        let width = isFullWidthCard
            ? max(globalFrame.width, 320)
            : globalFrame.width
        return min(16, max(3, Int(width / 22)))
    }

    func canAccept(dx: CGFloat, at date: Date) -> Bool {
        let alive = grains.filter { !$0.isGone(at: date) }
        guard alive.count < grainCapacity else { return false }
        // 别和已积住的雪粒叠在同一个点上（dx 是含倾斜
        // 滑动偏移的实际位置）。
        return alive.allSatisfy { abs($0.dx + slideOffset - dx) >= 7 }
    }

    func add(_ grain: SettledSnowGrain) {
        grains.removeAll { $0.isGone(at: grain.landedAt) }
        // grain.dx 是落点实际位置；存的时候减掉当前滑动
        // 偏移，画的时候再加回来，雪粒就停在落点上。
        grains.append(SettledSnowGrain(
            dx: grain.dx - slideOffset,
            radius: grain.radius,
            alpha: grain.alpha,
            landedAt: grain.landedAt,
            holdDuration: grain.holdDuration,
            fadeDuration: grain.fadeDuration
        ))
    }

    /// 手机倾斜时积雪沿顶边滑动：滑出顶边接雪范围的
    /// 雪粒掉下去没了。minDx/maxDx 是相对登记 frame
    /// 左边的实际位置范围。
    func applySlide(_ delta: CGFloat, minDx: CGFloat, maxDx: CGFloat) {
        guard delta != 0, !grains.isEmpty else { return }
        slideOffset += delta
        // Only publish when a grain actually falls off: assigning
        // grains every tick (30/s per surface) caused a Published
        // storm. The fade TimelineView already redraws at 20fps
        // and reads slideOffset, so sliding stays smooth.
        let kept = grains.filter {
            let x = $0.dx + slideOffset
            return x >= minDx && x <= maxDx
        }
        if kept.count != grains.count { grains = kept }
    }

    func prune(at date: Date) {
        if grains.contains(where: { $0.isGone(at: date) }) {
            grains.removeAll { $0.isGone(at: date) }
        }
    }

    func clear() {
        if !grains.isEmpty { grains = [] }
        slideOffset = 0
    }
}

/// 所有卡片顶边的登记表，飘雪模拟和卡片共用一份。
final class SnowLandingRegistry {
    static let shared = SnowLandingRegistry()
    private init() {}

    private(set) var boxes: [UUID: SnowLandingSurfaceBox] = [:]

    /// 有弹窗/播放页盖住主界面时，主界面那层雪暂停：
    /// 看不见的地方不下雪、不积雪，免得回来时顶边已经
    /// 积了一排（那就又是凭空出现的了）。
    private var coveredReasons: Set<String> = []
    var isMainLayerCovered: Bool { !coveredReasons.isEmpty }

    func setMainLayerCovered(_ reason: String, _ covered: Bool) {
        if covered {
            coveredReasons.insert(reason)
        } else {
            coveredReasons.remove(reason)
        }
    }

    /// Stack of presented sheet snow layers; only the topmost
    /// runs. Without this, stacked sheets each ran a simulation
    /// and lower layers accumulated snow under the top sheet.
    private(set) var sheetLayers: [UUID] = []

    func pushSheetLayer(_ id: UUID) {
        sheetLayers.removeAll { $0 == id }
        sheetLayers.append(id)
    }

    func popSheetLayer(_ id: UUID) {
        sheetLayers.removeAll { $0 == id }
    }

    func isTopSheetLayer(_ id: UUID?) -> Bool {
        guard let id else { return true }
        return sheetLayers.last == id
    }

    func register(_ box: SnowLandingSurfaceBox) {
        boxes[box.id] = box
    }

    func unregister(_ box: SnowLandingSurfaceBox) {
        boxes[box.id] = nil
    }
}

/// 把一张卡片的顶边登记成接雪面，并把积住的雪粒画在
/// 顶边上。挂在卡片本体（封面图/大卡/播放条）或列表
/// 分栏的第一行上即可。
private struct SnowLandingSurfaceModifier: ViewModifier {
    var enabled: Bool
    /// 雪粒相对登记 frame 顶的纵向偏移。
    var grainYOffset: CGFloat
    var topOffset: CGFloat
    var fullWidthCard: Bool

    @StateObject private var box = SnowLandingSurfaceBox()
    @Environment(\.snowSurfaceActive) private var surfaceActive

    func body(content: Content) -> some View {
        content
            .background {
                GeometryReader { geo in
                    Color.clear
                        .onAppear { report(geo.frame(in: .global)) }
                        .onChange(of: geo.frame(in: .global)) { frame in
                            report(frame)
                        }
                }
            }
            .overlay(alignment: .topLeading) {
                // Hidden pages run no TimelineView at all.
                if enabled, surfaceActive, !box.grains.isEmpty {
                    // 只在真有积雪时才起时间线，淡化走完就停；
                    // 没积雪的卡片零开销。
                    TimelineView(.animation(minimumInterval: 1.0 / 20.0)) { context in
                        GeometryReader { geo in
                            // 整宽分栏卡：登记的行内容比卡片窄，
                            // 画布向左右撑到卡片两边，积雪能
                            // 铺满整条顶边，不只积在左边一截。
                            let global = geo.frame(in: .global)
                            let expands = fullWidthCard && global.minX < 60
                            let left = expands
                                ? max(0, global.minX - 16) : 0
                            let right = expands
                                ? max(0, UIScreen.main.bounds.width - 16 - global.maxX)
                                : 0
                            Canvas { ctx, _ in
                                for grain in box.grains {
                                    let opacity = grain.opacity(at: context.date)
                                    guard opacity > 0.01 else { continue }
                                    let r = grain.radius
                                    // 积在顶边外侧：雪粒底边贴着
                                    // 卡片顶边，整颗在卡片上方，
                                    // 不压进卡片里面。
                                    let rect = CGRect(
                                        x: grain.dx + box.slideOffset + left - r,
                                        y: 16 + grainYOffset - r * 2,
                                        width: r * 2,
                                        height: r * 2
                                    )
                                    ctx.fill(
                                        Path(ellipseIn: rect),
                                        with: .color(.white.opacity(opacity))
                                    )
                                }
                            }
                            .frame(
                                width: geo.size.width + left + right,
                                height: 24
                            )
                            .offset(x: -left, y: -16)
                        }
                        .onChange(of: context.date) { date in
                            box.prune(at: date)
                        }
                    }
                    .allowsHitTesting(false)
                }
            }
            .onAppear {
                box.isEnabled = enabled
                box.topOffset = topOffset
                box.isFullWidthCard = fullWidthCard
                box.isVisible = surfaceActive
                SnowLandingRegistry.shared.register(box)
            }
            .onChange(of: surfaceActive) { active in
                box.isVisible = active
                if !active { box.clear() }
            }
            .onDisappear {
                box.isVisible = false
                box.clear()
                SnowLandingRegistry.shared.unregister(box)
            }
            .onChange(of: enabled) { newValue in
                box.isEnabled = newValue
                if !newValue { box.clear() }
            }
    }

    private func report(_ frame: CGRect) {
        box.globalFrame = frame
    }
}

/// 弹窗（sheet / fullScreenCover）自己的一层雪：
/// 主界面那层雪在弹窗底下看不见，设置里点进去的
/// 弹窗（新手引导、登录、编辑资料、更新提示等）
/// 挂这个才下雪。弹窗打开时主界面那层暂停，
/// 看不见的地方不积雪；关掉恢复。
private struct SheetSnowfallModifier: ViewModifier {
    @ObservedObject private var settings = SettingsManager.shared
    @State private var layerID = UUID()
    @State private var coverReason = "sheetSnowfall-\(UUID().uuidString)"

    func body(content: Content) -> some View {
        content
            .overlay {
                if settings.winterSnowfall {
                    WinterSnowfallView(
                        size: settings.winterSnowfallSize,
                        count: settings.winterSnowfallCount,
                        speed: settings.winterSnowfallSpeed,
                        tiltEnabled: settings.winterSnowfallTilt,
                        tiltIntensity: settings.winterSnowfallTiltIntensity,
                        isSheetLayer: true,
                        sheetLayerID: layerID
                    )
                }
            }
            .onAppear {
                SnowLandingRegistry.shared
                    .setMainLayerCovered(coverReason, true)
                SnowLandingRegistry.shared.pushSheetLayer(layerID)
            }
            .onDisappear {
                SnowLandingRegistry.shared
                    .setMainLayerCovered(coverReason, false)
                SnowLandingRegistry.shared.popSheetLayer(layerID)
            }
    }
}

extension View {
    /// 弹窗里下雪（见 SheetSnowfallModifier）。只在
    /// iOS 生效，macOS 是空操作。
    func sheetSnowfall() -> some View {
        modifier(SheetSnowfallModifier())
    }

    /// 卡片顶边接雪：雪花落到这条顶边上，部分积住，
    /// 过一段时间慢慢淡化消失。只在 iOS 生效。
    func snowLandingSurface(
        enabled: Bool = true,
        grainYOffset: CGFloat = 0,
        topOffset: CGFloat = 0,
        fullWidthCard: Bool = false
    ) -> some View {
        modifier(SnowLandingSurfaceModifier(
            enabled: enabled,
            grainYOffset: grainYOffset,
            topOffset: topOffset,
            fullWidthCard: fullWidthCard
        ))
    }
}

// MARK: - 手机倾斜（重力）

/// 读手机重力方向，给飘雪一个横向风：手机往左偏雪
/// 往左飘、往右偏雪往右飘。主界面层和设置弹窗层共用
/// 一份，谁在下雪谁登记，没人用了就停，省电。
final class SnowTiltMonitor {
    static let shared = SnowTiltMonitor()
    private init() {}

    private let manager = CMMotionManager()
    private var consumers: Set<ObjectIdentifier> = []
    /// 设备坐标系重力（平滑过），竖屏横向看 x、横屏
    /// 横向看 y，换算在模拟层按界面方向做。
    private(set) var gravityX: CGFloat = 0
    private(set) var gravityY: CGFloat = 0

    func setConsumer(_ id: ObjectIdentifier, enabled: Bool) {
        if enabled {
            consumers.insert(id)
            startIfNeeded()
        } else {
            consumers.remove(id)
            if consumers.isEmpty { stop() }
        }
    }

    private func startIfNeeded() {
        guard manager.isDeviceMotionAvailable,
              !manager.isDeviceMotionActive else { return }
        manager.deviceMotionUpdateInterval = 1.0 / 30.0
        manager.startDeviceMotionUpdates(to: .main) { [weak self] motion, _ in
            guard let self, let gravity = motion?.gravity else { return }
            // 低通平滑：手抖不让雪乱窜，倾斜跟手。
            let k: CGFloat = 0.18
            gravityX += (CGFloat(gravity.x) - gravityX) * k
            gravityY += (CGFloat(gravity.y) - gravityY) * k
        }
    }

    private func stop() {
        manager.stopDeviceMotionUpdates()
        gravityX = 0
        gravityY = 0
    }
}

// MARK: - 飘雪模拟（落到卡片顶边就停住积下）

private struct SnowSimulationView: UIViewRepresentable {
    var size: Double
    var count: Double
    var speed: Double
    var tiltEnabled: Bool
    var tiltIntensity: Double
    var isSheetLayer: Bool
    var sheetLayerID: UUID?

    func makeUIView(context: Context) -> SnowSimulationUIView {
        let view = SnowSimulationUIView()
        view.isSheetLayer = isSheetLayer
        view.sheetLayerID = sheetLayerID
        view.apply(size: size, count: count, speed: speed, tiltEnabled: tiltEnabled, tiltIntensity: tiltIntensity)
        return view
    }

    func updateUIView(_ uiView: SnowSimulationUIView, context: Context) {
        uiView.isSheetLayer = isSheetLayer
        uiView.sheetLayerID = sheetLayerID
        uiView.apply(size: size, count: count, speed: speed, tiltEnabled: tiltEnabled, tiltIntensity: tiltIntensity)
    }

    static func dismantleUIView(_ uiView: SnowSimulationUIView, coordinator: ()) {
        uiView.stop()
    }
}

private final class SnowSimulationUIView: UIView {
    var isSheetLayer = false
    var sheetLayerID: UUID?

    private struct Flake {
        var x: CGFloat
        var y: CGFloat
        var radius: CGFloat
        var alpha: CGFloat
        var fallSpeed: CGFloat
        var swayPhase: CGFloat
        var swayFrequency: CGFloat
    }

    private var flakes: [Flake] = []
    private var displayLink: CADisplayLink?
    private var lastTick: CFTimeInterval?
    private var seeded = false

    private var sizeMultiplier: Double = 1.0
    private var countMultiplier: Double = 1.0
    private var speedMultiplier: Double = 1.0
    private var tiltEnabled = true
    private var tiltIntensity: Double = 1.0

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        isOpaque = false
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    func apply(size: Double, count: Double, speed: Double, tiltEnabled: Bool, tiltIntensity: Double) {
        sizeMultiplier = size
        countMultiplier = count
        speedMultiplier = speed
        self.tiltEnabled = tiltEnabled
        self.tiltIntensity = tiltIntensity
        if window != nil {
            SnowTiltMonitor.shared.setConsumer(
                ObjectIdentifier(self), enabled: tiltEnabled)
        }
        startIfNeeded()
    }

    func stop() {
        SnowTiltMonitor.shared.setConsumer(
            ObjectIdentifier(self), enabled: false)
        displayLink?.invalidate()
        displayLink = nil
        lastTick = nil
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            stop()
        } else {
            startIfNeeded()
        }
    }

    private func startIfNeeded() {
        guard window != nil else { return }
        SnowTiltMonitor.shared.setConsumer(
            ObjectIdentifier(self), enabled: tiltEnabled)
        guard displayLink == nil else { return }
        let link = CADisplayLink(target: self, selector: #selector(tick(_:)))
        // 雪落得慢，30 帧足够顺，不抢滑动/播放的帧。
        link.preferredFrameRateRange = CAFrameRateRange(
            minimum: 24, maximum: 30, preferred: 30
        )
        link.add(to: .main, forMode: .common)
        displayLink = link
    }

    /// 默认同屏约 140 粒（基础值按原 50% 效果定，
    /// 100% = 原来 50%），数量档缩放。
    private var targetFlakeCount: Int {
        Int((140 * countMultiplier).rounded())
    }

    private func makeFlake(spawnAtTop: Bool) -> Flake {
        // 远近两层：远的更小更淡落得慢，近的稍大稍亮。
        let isNear = CGFloat.random(in: 0..<1) < 0.45
        let diameter: CGFloat = isNear
            ? .random(in: 1.2...2.5)
            : .random(in: 0.7...1.3)
        return Flake(
            x: .random(in: 0...max(bounds.width, 1)),
            y: spawnAtTop
                ? .random(in: -24 ... -4)
                : .random(in: 0...max(bounds.height, 1)),
            radius: diameter / 2,
            alpha: isNear ? .random(in: 0.6...0.9) : .random(in: 0.3...0.55),
            fallSpeed: isNear ? .random(in: 38...58) : .random(in: 22...38),
            swayPhase: .random(in: 0...(2 * .pi)),
            swayFrequency: .random(in: 0.4...0.9)
        )
    }

    @objc private func tick(_ link: CADisplayLink) {
        let now = link.timestamp
        defer { lastTick = now }
        guard bounds.width > 0, bounds.height > 0 else { return }

        // 主界面被弹窗/播放页盖住时暂停：看不见的地方
        // 不下雪、不积雪。设置弹窗里那层不受影响。
        if !isSheetLayer, SnowLandingRegistry.shared.isMainLayerCovered {
            return
        }
        // Stacked sheets: only the topmost layer simulates.
        if isSheetLayer,
           !SnowLandingRegistry.shared.isTopSheetLayer(sheetLayerID) {
            return
        }

        let dt = min(max(now - (lastTick ?? now), 0), 0.1)
        guard dt > 0 else { return }

        if !seeded {
            // 进页面时雪已经在空中了（满屏都有），但卡片
            // 顶边一颗积雪都没有，要等雪真落下来才积。
            seeded = true
            flakes = (0..<targetFlakeCount).map { _ in
                makeFlake(spawnAtTop: false)
            }
        }

        // 数量档变了就慢慢补/减，不整屏闪一下。
        if flakes.count < targetFlakeCount {
            let add = min(targetFlakeCount - flakes.count, 4)
            for _ in 0..<add { flakes.append(makeFlake(spawnAtTop: true)) }
        } else if flakes.count > targetFlakeCount {
            flakes.removeLast(min(flakes.count - targetFlakeCount, 4))
        }

        let surfaces = landingSurfaces()
        let date = Date()
        // 手机倾斜的横向风（pt/s）：往左偏为负、往右偏
        // 为正。重力是设备坐标系，必须按界面方向换算到
        // 屏幕横向——竖屏看 gravity.x，横屏屏幕横向是
        // 设备 y 轴，看 gravity.y，只看 x 的话横屏倾斜
        // 完全没反应。死区防手抖，钳制防雪横飞。
        // 横屏封面流由调用方把 tiltEnabled 关掉，这里
        // 直接 wind=0，飘雪不偏、积雪不滑。
        let wind: CGFloat = {
            guard tiltEnabled else { return 0 }
            let monitor = SnowTiltMonitor.shared
            var orientation = window?.windowScene?.interfaceOrientation
            // 横屏封面流时界面方向偶尔还没跟上实际横屏，
            // 以本层实际宽高为准兜底，不然横屏重力失效。
            if bounds.width > bounds.height,
               orientation != .landscapeLeft,
               orientation != .landscapeRight {
                orientation = UIDevice.current.orientation == .landscapeLeft
                    ? .landscapeRight : .landscapeLeft
            }
            let screenGravityX: CGFloat
            switch orientation {
            case .landscapeLeft:
                screenGravityX = monitor.gravityY
            case .landscapeRight:
                screenGravityX = -monitor.gravityY
            case .portraitUpsideDown:
                screenGravityX = -monitor.gravityX
            default:
                screenGravityX = monitor.gravityX
            }
            let deadZone: CGFloat = 0.04
            let magnitude = max(abs(screenGravityX) - deadZone, 0)
            let clamped = min(magnitude, 0.55)
            return (screenGravityX < 0 ? -clamped : clamped) * 110 * CGFloat(tiltIntensity)
        }()
        // 积雪跟着倾斜沿卡片顶边滑（比飘雪慢，有摩擦感），
        // 滑出顶边两端的掉下去。
        if wind != 0 {
            let slide = wind * CGFloat(dt) * 0.45
            for surface in surfaces {
                surface.box.applySlide(
                    slide,
                    minDx: surface.acceptMinX - surface.frame.minX,
                    maxDx: surface.acceptMaxX - surface.frame.minX
                )
            }
        }
        var landedIndices: [Int] = []

        for index in flakes.indices {
            var flake = flakes[index]
            let previousY = flake.y
            flake.y += flake.fallSpeed * CGFloat(speedMultiplier) * CGFloat(dt)
            let sway = cos(CGFloat(now) * flake.swayFrequency + flake.swayPhase)
            flake.x += (sway * 7 + wind) * CGFloat(dt)
            if flake.x < -6 { flake.x = bounds.width + 6 }
            if flake.x > bounds.width + 6 { flake.x = -6 }
            flakes[index] = flake

            // 这一步跨过的第一条卡片顶边（最高的那个）：
            // 部分雪花积住停在顶边上，其余继续往下落。
            if let surface = surfaces.first(where: { surface in
                let topY = surface.frame.minY + surface.box.topOffset
                return previousY < topY
                    && flake.y >= topY
                    && flake.x >= surface.acceptMinX
                    && flake.x <= surface.acceptMaxX
            }) {
                let dx = flake.x - surface.frame.minX
                if CGFloat.random(in: 0..<1) < 0.35,
                   surface.box.canAccept(dx: dx, at: date) {
                    surface.box.add(SettledSnowGrain(
                        dx: dx,
                        radius: flake.radius * CGFloat(sizeMultiplier),
                        alpha: flake.alpha,
                        landedAt: date,
                        holdDuration: .random(in: 6...14),
                        fadeDuration: .random(in: 4...8)
                    ))
                    landedIndices.append(index)
                    continue
                }
            }

            if flake.y > bounds.height + 8 {
                flakes[index] = makeFlake(spawnAtTop: true)
            }
        }

        // 积住的雪花从空中消失（它已经停在卡片顶边上了），
        // 补一颗新的从顶上落下来，雪一直下。
        for index in landedIndices.reversed() {
            flakes[index] = makeFlake(spawnAtTop: true)
        }

        setNeedsDisplay()
    }

    /// 当前真正在屏幕上的卡片顶边，换算到本层坐标，
    /// 按顶边高度从高到低排（先碰到的先算）。
    private func landingSurfaces()
        -> [(box: SnowLandingSurfaceBox, frame: CGRect,
             acceptMinX: CGFloat, acceptMaxX: CGFloat)]
    {
        guard window != nil else { return [] }
        let originInWindow = convert(bounds.origin, to: nil)
        return SnowLandingRegistry.shared.boxes.values
            .filter { $0.isVisible && $0.isEnabled }
            .map { box in
                let frame = box.globalFrame.offsetBy(
                    dx: -originInWindow.x,
                    dy: -originInWindow.y
                )
                // 整宽分栏卡（列表第一行登记的）整条顶边
                // 都接雪；普通卡片只接自己宽度内、避开
                // 两边圆角。
                let expands = box.isFullWidthCard && frame.minX < 60
                return (
                    box: box,
                    frame: frame,
                    acceptMinX: expands ? 26 : frame.minX + 10,
                    acceptMaxX: expands
                        ? bounds.width - 26
                        : frame.maxX - 10
                )
            }
            .filter { surface in
                // Must actually intersect this layer: surfaces from
                // hidden tabs / off-screen pages never receive snow.
                surface.frame.width >= 40
                    && surface.frame.intersects(bounds)
                    && surface.frame.minY + surface.box.topOffset > 0
                    && surface.frame.minY + surface.box.topOffset < bounds.height
                    && surface.acceptMaxX > surface.acceptMinX
            }
            .sorted {
                $0.frame.minY + $0.box.topOffset
                    < $1.frame.minY + $1.box.topOffset
            }
    }

    override func draw(_ rect: CGRect) {
        guard let ctx = UIGraphicsGetCurrentContext() else { return }
        for flake in flakes {
            let r = flake.radius * CGFloat(sizeMultiplier)
            ctx.setFillColor(
                UIColor.white.withAlphaComponent(flake.alpha).cgColor
            )
            ctx.fillEllipse(in: CGRect(
                x: flake.x - r,
                y: flake.y - r,
                width: r * 2,
                height: r * 2
            ))
        }
    }
}
#else
extension View {
    /// 非 iOS 不下雪，弹窗雪层是空操作。
    func sheetSnowfall() -> some View { self }

    /// 非 iOS 不下雪，顶边登记是空操作。
    func snowLandingSurface(
        enabled: Bool = true,
        grainYOffset: CGFloat = 0,
        topOffset: CGFloat = 0,
        fullWidthCard: Bool = false
    ) -> some View {
        self
    }
}
#endif
