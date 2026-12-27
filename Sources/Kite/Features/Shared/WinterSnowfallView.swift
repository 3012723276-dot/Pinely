import SwiftUI
#if os(iOS)
import UIKit
#endif

/// 冬季特别版：持续满屏下雪。纯展示层，不拦截触摸。
/// iOS 走 CAEmitterLayer GPU 粒子：满屏够量（约 400+ 片同屏），
/// 不占主线程逐帧绘制，滑动/播放时不卡。减少动态效果时静止。
struct WinterSnowfallView: View {
    /// 雪花大小/数量/速度倍率（设置里调，1.0 默认）。
    var size: Double = 1.0
    var count: Double = 1.0
    var speed: Double = 1.0

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            LinearGradient(
                colors: [
                    Color(red: 0.75, green: 0.86, blue: 1.0).opacity(0.14),
                    .clear,
                    .clear,
                    Color(red: 0.75, green: 0.86, blue: 1.0).opacity(0.10),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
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
        configure(farLayer, birthRate: 55, velocity: 42, scale: 0.55, alpha: 0.55,
                  size: size, count: count, speed: speed, prewarm: first)
        configure(nearLayer, birthRate: 45, velocity: 78, scale: 1.0, alpha: 0.95,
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
            emitter.beginTime = CACurrentMediaTime() - 20 // 预热：进页面即满屏，不从空开始
        }

        let cell = CAEmitterCell()
        cell.contents = Self.flakeImage.cgImage
        cell.birthRate = birthRate * Float(count * speed)
        cell.lifetime = Float(16 / speed)
        cell.lifetimeRange = Float(5 / speed)
        cell.velocity = velocity * CGFloat(speed)
        cell.velocityRange = velocity * CGFloat(speed) * 0.45
        cell.emissionLongitude = .pi / 2 // 向下
        cell.emissionRange = 0.35
        cell.yAcceleration = 6 * CGFloat(speed)
        cell.xAcceleration = 4
        cell.scale = scale * CGFloat(size)
        cell.scaleRange = scale * CGFloat(size) * 0.55
        cell.alphaRange = 0.35
        cell.color = UIColor.white.withAlphaComponent(CGFloat(alpha)).cgColor
        cell.spinRange = 1.2
        emitter.emitterCells = [cell]
    }

    private static let flakeImage: UIImage = {
        let size = CGSize(width: 10, height: 10)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            UIColor.white.setFill()
            ctx.cgContext.fillEllipse(in: CGRect(origin: .zero, size: size))
        }
    }()
}
#endif
