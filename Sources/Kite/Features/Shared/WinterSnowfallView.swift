import SwiftUI
#if os(iOS)
import UIKit
#endif

/// 冬季特别版：持续满屏下雪。纯展示层，不拦截触摸。
/// iOS 走 CAEmitterLayer GPU 粒子：满屏够量（约 400+ 片同屏），
/// 不占主线程逐帧绘制，滑动/播放时不卡。减少动态效果时静止。
struct WinterSnowfallView: View {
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
                SnowEmitterView()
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
    func makeUIView(context: Context) -> SnowEmitterUIView {
        SnowEmitterUIView()
    }

    func updateUIView(_ uiView: SnowEmitterUIView, context: Context) {}
}

private final class SnowEmitterUIView: UIView {
    private let farLayer = CAEmitterLayer()
    private let nearLayer = CAEmitterLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        configure(farLayer, birthRate: 55, velocity: 42, scale: 0.55, alpha: 0.55)
        configure(nearLayer, birthRate: 45, velocity: 78, scale: 1.0, alpha: 0.95)
        layer.addSublayer(farLayer)
        layer.addSublayer(nearLayer)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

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
        alpha: Float
    ) {
        emitter.emitterShape = .line
        emitter.emitterMode = .surface
        emitter.renderMode = .unordered
        emitter.beginTime = CACurrentMediaTime() - 20 // 预热：进页面即满屏，不从空开始

        let cell = CAEmitterCell()
        cell.contents = Self.flakeImage.cgImage
        cell.birthRate = birthRate
        cell.lifetime = 16
        cell.lifetimeRange = 5
        cell.velocity = velocity
        cell.velocityRange = velocity * 0.45
        cell.emissionLongitude = .pi / 2 // 向下
        cell.emissionRange = 0.35
        cell.yAcceleration = 6
        cell.xAcceleration = 4
        cell.scale = scale
        cell.scaleRange = scale * 0.55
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
