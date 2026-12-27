import SwiftUI
#if os(iOS)
import UIKit
#endif

/// 冬季特别版：持续下雪。纯展示层，不拦截触摸。
/// iOS 走 CAEmitterLayer GPU 粒子：小细雪（小圆点、下得密一点，从顶落到底满屏），
/// 不占主线程逐帧绘制，滑动/播放时不卡。减少动态效果时静止。
struct WinterSnowfallView: View {
    /// 雪花大小/数量/速度倍率（设置里调，1.0 默认）。
    var size: Double = 1.0
    var count: Double = 1.0
    var speed: Double = 1.0

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            #if os(iOS)
            if !reduceMotion {
                SnowEmitterView(size: size, count: count, speed: speed)
            }
            #endif
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

#if os(iOS)
private struct SnowEmitterView: UIViewRepresentable {
    var size: Double
    var count: Double
    var speed: Double

    func makeUIView(context: Context) -> SnowEmitterUIView {
        let view = SnowEmitterUIView()
        view.apply(size: size, count: count, speed: speed)
        return view
    }

    func updateUIView(_ uiView: SnowEmitterUIView, context: Context) {
        uiView.apply(size: size, count: count, speed: speed)
    }
}

private final class SnowEmitterUIView: UIView {
    private let farLayer = CAEmitterLayer()
    private let nearLayer = CAEmitterLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        layer.addSublayer(farLayer)
        layer.addSublayer(nearLayer)
        apply(size: 1.0, count: 1.0, speed: 1.0)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    private var applied: (size: Double, count: Double, speed: Double)?

    /// 大小缩放雪花、数量缩放出生率、速度缩放下落速度；
    /// 速度变快时寿命缩短、出生率同步补上，同屏数量只由数量档决定。
    func apply(size: Double, count: Double, speed: Double) {
        if let applied, applied == (size, count, speed) { return }
        let first = applied == nil
        applied = (size, count, speed)
        // 小细雪：远层约 1.3–2.6pt、近层约 2.3–4.9pt 小圆点，
        // 默认大小和积雪粒差不多；下密一点（同屏约 280 粒），
        // 满屏从上往下落，不糊屏。
        // 寿命按速度给够：远层 30pt/s × 34s、近层 48pt/s × 22s，
        // 都能从屏幕顶落到底。
        configure(farLayer, birthRate: 5.5, velocity: 30, lifetime: 34,
                  scale: 0.32, alpha: 0.5,
                  size: size, count: count, speed: speed, prewarm: first)
        configure(nearLayer, birthRate: 4.5, velocity: 48, lifetime: 22,
                  scale: 0.6, alpha: 0.85,
                  size: size, count: count, speed: speed, prewarm: first)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        for emitter in [farLayer, nearLayer] {
            emitter.frame = bounds
            emitter.emitterPosition = CGPoint(x: bounds.midX, y: -30)
            emitter.emitterSize = CGSize(width: bounds.width * 1.3, height: 1)
        }
    }

    private func configure(
        _ emitter: CAEmitterLayer,
        birthRate: Float,
        velocity: CGFloat,
        lifetime: Double,
        scale: CGFloat,
        alpha: Float,
        size: Double,
        count: Double,
        speed: Double,
        prewarm: Bool
    ) {
        emitter.emitterShape = .line
        emitter.emitterMode = .surface
        emitter.renderMode = .unordered
        if prewarm {
            // 预热：进页面即满屏有雪。偏移取一个完整寿命，
            // 粒子年龄均匀分布在 0–寿命、从顶到底整屏都有；
            // 偏移不能超过寿命+范围，否则预热粒子全死了，
            // 刚进页面几乎看不见雪、要等十几秒才慢慢铺满。
            emitter.beginTime = CACurrentMediaTime() - lifetime / speed
        }

        let cell = CAEmitterCell()
        cell.contents = Self.flakeImage.cgImage
        cell.birthRate = birthRate * Float(count * speed)
        cell.lifetime = Float(lifetime / speed)
        cell.lifetimeRange = Float(lifetime * 0.25 / speed)
        cell.velocity = velocity * CGFloat(speed)
        cell.velocityRange = velocity * CGFloat(speed) * 0.35
        // 线形发射器的自然方向是朝上（0），朝下是 .pi；
        // 写 .pi/2 是朝右，雪全在顶部往右飘（真机已踩）。
        cell.emissionLongitude = .pi // 向下
        cell.emissionRange = 0.18
        cell.yAcceleration = 0
        cell.xAcceleration = 0
        cell.scale = scale * CGFloat(size)
        cell.scaleRange = scale * CGFloat(size) * 0.35
        cell.alphaRange = 0.25
        cell.color = UIColor.white.withAlphaComponent(CGFloat(alpha)).cgColor
        cell.spinRange = 1.2
        emitter.emitterCells = [cell]
    }

    private static let flakeImage: UIImage = {
        let size = CGSize(width: 6, height: 6)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            UIColor.white.setFill()
            ctx.cgContext.fillEllipse(in: CGRect(origin: .zero, size: size))
        }
    }()
}
#endif

/// 卡片顶边积雪（冬季特别版）：竖屏分栏大卡片（账号/资料库/
/// 我喜欢的音乐等）和播放条顶边，飘雪里只有一部分落在上面
/// 停留，不是全落。积雪不预积：卡片刚出现时顶边是干净的，
/// 每粒雪等飘雪落到（各自错开的落地延迟）才慢慢显出来，
/// 之后走「停留 → 慢慢化掉 → 空一会儿 → 新雪落下」周期，
/// 任一时刻只有一部分在化，不会整排一起消失、也不会越积
/// 越多卡死。纯展示不拦触摸；冬季总开关关着就不积。
struct SettledSnowView: View {
    let seed: String
    var baseCount: Int = 18
    /// ForEach 首行专用：只有第一行积雪，其余行不积。
    var enabled: Bool = true
    /// false = static snow, no 1-second TimelineView.
    /// For movable List rows （查看音源）: the periodic
    /// re-render interrupted drag reorder and the row
    /// rebounded to its old place.
    var animated: Bool = true

    @ObservedObject private var settings = SettingsManager.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// 卡片出现时刻：积雪从这一刻起算落地，不预积。
    @State private var appearedAt: Date?
    /// 静态模式（不走 TimelineView）落地显现开关。
    @State private var landed = false

    private struct Flake {
        let xFraction: Double
        let yJitter: Double
        let diameter: Double
        let baseAlpha: Double
        let period: Double
        let phase: Double
        /// 飘雪落到这粒积雪位置要等几秒（错开，不一起出现）。
        let landingDelay: Double
    }

    private var flakes: [Flake] {
        var state: UInt64 = 1469598103934665603
        for byte in seed.utf8 {
            state = (state ^ UInt64(byte)) &* 1099511628211
        }
        func next() -> Double {
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return Double(state >> 33) / Double(1 << 31)
        }
        let count = min(40, max(6, Int((Double(baseCount)
            * settings.winterSnowfallCount).rounded())))
        return (0..<count).map { _ in
            let period = 18 + next() * 14
            return Flake(
                xFraction: 0.03 + next() * 0.94,
                yJitter: -1.5 + next() * 3,
                diameter: 2 + next() * 2.6,
                baseAlpha: 0.45 + next() * 0.5,
                period: period,
                phase: next() * period,
                landingDelay: 0.5 + next() * 8.5
            )
        }
    }

    /// elapsed = 卡片出现后过了几秒。落地延迟没到之前是 0
    /// （雪还没落上去，顶边干净）；到了才慢慢显出来停留，
    /// 再慢慢化掉、空一会儿、下一轮新雪落下。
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

    @ViewBuilder
    private func flakesView(width: CGFloat, elapsed: Double) -> some View {
        ZStack {
            ForEach(Array(flakes.enumerated()), id: \.offset) { _, flake in
                let alpha = flake.baseAlpha *
                    meltFactor(flake, elapsed: elapsed)
                if alpha > 0.01 {
                    Circle()
                        .fill(Color.white.opacity(alpha))
                        .frame(
                            width: flake.diameter
                                * settings.winterSnowfallSize,
                            height: flake.diameter
                                * settings.winterSnowfallSize
                        )
                        .position(
                            x: flake.xFraction * width,
                            y: 2 + flake.yJitter
                        )
                }
            }
        }
    }

    /// 静态模式：不用 TimelineView 逐秒刷（会打断拖动排序），
    /// 每粒雪按自己的落地延迟用系统动画慢慢显出来，之后停留。
    @ViewBuilder
    private func staticFlakesView(width: CGFloat) -> some View {
        ZStack {
            ForEach(Array(flakes.enumerated()), id: \.offset) { _, flake in
                Circle()
                    .fill(Color.white.opacity(
                        landed ? flake.baseAlpha : 0))
                    .frame(
                        width: flake.diameter
                            * settings.winterSnowfallSize,
                        height: flake.diameter
                            * settings.winterSnowfallSize
                    )
                    .position(
                        x: flake.xFraction * width,
                        y: 2 + flake.yJitter
                    )
                    .animation(
                        .easeIn(duration: 1.5)
                            .delay(flake.landingDelay),
                        value: landed)
            }
        }
    }

    var body: some View {
        // 减少动态效果时没有飘雪落下，也就不积雪。
        if enabled && settings.winterSnowfall && !reduceMotion {
            GeometryReader { geo in
                if animated {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        flakesView(
                            width: geo.size.width,
                            elapsed: appearedAt.map {
                                context.date.timeIntervalSince($0)
                            } ?? 0)
                    }
                } else {
                    staticFlakesView(width: geo.size.width)
                }
            }
            .frame(height: 8)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .onAppear {
                if appearedAt == nil { appearedAt = Date() }
                landed = true
            }
            .onDisappear {
                // 离开再回来重新等雪落，不预积。
                appearedAt = nil
                landed = false
            }
        }
    }
}

extension View {
    /// 在视图顶边叠一层积雪（冬季特别版）。
    func settledSnow(seed: String, baseCount: Int = 18,
                     enabled: Bool = true,
                     animated: Bool = true) -> some View {
        overlay(alignment: .top) {
            SettledSnowView(seed: seed, baseCount: baseCount,
                            enabled: enabled, animated: animated)
                .offset(y: -3)
        }
    }
}
