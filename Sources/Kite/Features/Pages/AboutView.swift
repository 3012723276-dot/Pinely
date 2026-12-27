import SwiftUI

/// 关于 — version, project links and licence. Entry is
/// iOS-only (Settings); the view itself compiles on macOS so the shared
/// `Destination` registration stays platform-neutral.
struct AboutView: View {
    private var bundleVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "dev"
    }

    private var bundleBuild: String? {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String
    }

    var body: some View {
        Form {
            Section {
                VStack(spacing: 8) {
                    Image(systemName: "tree.fill")
                        .font(.system(size: 40))
                        .foregroundStyle(Theme.updateBlue)
                    Text("Pinely")
                        .font(.title2.weight(.semibold))
                    Text("松下听歌 · 网易云音乐 / QQ音乐 / 汽水音乐第三方客户端")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
                .settledSnow(seed: "aboutview-1")
            }

            Section("版本") {
                LabeledContent("版本号", value: bundleVersion)
                .settledSnow(seed: "aboutview-2")
                if let bundleBuild {
                    LabeledContent("构建号", value: bundleBuild)
                }
            }

            Section("项目") {
                if let repositoryURL = URL(string: "https://github.com/3012723276-dot/Kite") {
                    Link(destination: repositoryURL) {
                        Label("项目仓库", systemImage: "chevron.left.forwardslash.chevron.right")
                    }
                    .settledSnow(seed: "aboutview-3")
                }
                LabeledContent("开源许可证", value: "LGPL-3.0-only")
                Text("Pinely 以 LGPL-3.0-only 协议开源，随附 GPL-3.0 文本；音乐数据与版权归网易云音乐、QQ音乐、汽水音乐及各音源平台所有")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section {
                NavigationLink {
                    RunLogView()
                } label: {
                    Label("运行日志", systemImage: "list.bullet.rectangle")
                }
                .settledSnow(seed: "aboutview-4")
            }
        }
        .formStyle(.grouped)
        .navigationTitle("关于")
    }
}

