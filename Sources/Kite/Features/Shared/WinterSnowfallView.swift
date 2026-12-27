import SwiftUI

/// 冬季特别版：持续满屏下雪。纯展示层，不拦截触摸；
/// 雪花大小/速度/摆动/透明度各不相同，边缘带一层淡淡的
/// 冬日冷光晕，营造冬季氛围。减少动态效果时静止。
struct WinterSnowfallView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Flake {
        let x: Double        // 0...1 横向位置
        let phase: Double    // 0...1 起始纵向相位
        let radius: Double
        let speed: Double    // 每秒下落的屏高比例
        let sway: Double     // 横向摆动幅度（pt）
        let swaySpeed: Double
        let opacity: Double
    }

    private static let flakes: [Flake] = {
        // 固定种子，保证每次启动雪花分布一致、不闪跳。
        var seed: UInt64 = 0x50494E454C59
        func next() -> Double {
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            return Double(seed >> 33) / Double(1 << 31)
        }
        return (0..<150).map { _ in
            let depth = next()
            return Flake(
                x: next(),
                phase: next(),
                radius: 1.2 + depth * 3.4,
                speed: 0.035 + depth * 0.075,
                sway: 6 + next() * 22,
                swaySpeed: 0.4 + next() * 0.9,
                opacity: 0.35 + depth * 0.6
            )
        }
    }()

    var body: some View {
        GeometryReader { geo in
            ZStack {
                // 冬日冷光晕：上下边缘淡淡的冰蓝，中间透明。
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
                if reduceMotion {
                    snowCanvas(size: geo.size, time: 0)
                } else {
                    TimelineView(.animation) { timeline in
                        snowCanvas(
                            size: geo.size,
                            time: timeline.date.timeIntervalSinceReferenceDate
                        )
                    }
                }
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func snowCanvas(size: CGSize, time: TimeInterval) -> some View {
        Canvas { context, canvasSize in
            for flake in Self.flakes {
                let fall = (flake.phase + time * flake.speed)
                    .truncatingRemainder(dividingBy: 1)
                let y = fall * (canvasSize.height + 24) - 12
                let x = flake.x * canvasSize.width
                    + sin(time * flake.swaySpeed + flake.phase * 6.283) * flake.sway
                let rect = CGRect(
                    x: x - flake.radius,
                    y: y - flake.radius,
                    width: flake.radius * 2,
                    height: flake.radius * 2
                )
                context.fill(
                    Path(ellipseIn: rect),
                    with: .color(.white.opacity(flake.opacity))
                )
            }
        }
        .frame(width: size.width, height: size.height)
    }
}
