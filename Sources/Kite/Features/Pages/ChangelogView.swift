import SwiftUI

/// 更新日志 — 只显示 GitHub 正式版 iOS 的中文更新日志，最新在上、旧的在下。
/// 标题格式「v旧版 → v新版」，**新增 / 修复 / 改进** 加粗。
/// 数据来自 CHANGELOG.md 内嵌快照；联网拉到的副本含正式版段落时才替换。
/// Entry point is iOS-only (Settings → 关于， between 运行日志 and 检查更新）.
struct ChangelogView: View {
    @State private var markdown = ChangelogData.embeddedMarkdown

    private struct Release: Identifiable {
        let id: String
        let title: String
        let sections: [(heading: String, items: [String])]
    }

    /// GitHub 正式版 iOS 版本 → 展示标题（新到旧，与 CHANGELOG 顺序一致）。
    private static let formalTitles: [String: String] = [
        // 带 iOS 前缀，和文件尾部上游旧的「## 0.1.7」段落区分
        "iOS 0.1.8": "v0.1.7 → v0.1.8",
        "iOS 0.1.7": "v0.1.61 → v0.1.7",
        "0.1.61": "v0.1.6 → v0.1.61",
        "0.1.6": "v0.1.6",
    ]

    var body: some View {
        ScrollView {
            // 每次更新一张独立卡片，卡片之间留大间隔，
            // 两次更新的条目不会连成一片看混。
            VStack(alignment: .leading, spacing: 28) {
                ForEach(releases) { release in
                    releaseCard(release)
                }
                PlayerClearanceSpacer()
            }
            .padding(.horizontal, 16)
            .padding(.top, 16)
        }
        .navigationTitle("更新日志")
        .task { await refresh() }
    }

    private func releaseCard(_ release: Release) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(release.title)
                .font(.title3.bold())
                .foregroundStyle(.primary)
            Divider()
            ForEach(Array(release.sections.enumerated()), id: \.offset) { index, section in
                VStack(alignment: .leading, spacing: 6) {
                    if !section.heading.isEmpty {
                        Text(section.heading)
                            .font(.subheadline.bold())
                            .padding(.top, index == 0 ? 0 : 8)
                    }
                    ForEach(Array(section.items.enumerated()), id: \.offset) { _, item in
                        Text(item)
                            .font(.callout)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .background(
            Color.primary.opacity(0.05),
            in: RoundedRectangle(cornerRadius: Theme.Radius.large, style: .continuous)
        )
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.large, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
        }
    }

    private func refresh() async {
        let url = URL(string: "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/test/0.1.7-beta17/CHANGELOG.md")!
        guard let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let text = String(data: data, encoding: .utf8),
              text.contains("## iOS 0.1.8 -") else { return }
        markdown = text
    }

    private var releases: [Release] {
        var result: [Release] = []
        var title: String?
        var sections: [(String, [String])] = []
        var heading = ""
        var items: [String] = []
        var keepSection = false

        func flushSection() {
            if !items.isEmpty { sections.append((heading, items)) }
            items = []
        }
        func flushRelease() {
            flushSection()
            if let title, !sections.isEmpty {
                result.append(Release(id: title, title: title, sections: sections))
            }
            title = nil
            sections = []
        }

        for rawLine in markdown.components(separatedBy: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("## ") {
                flushRelease()
                // 「## iOS 0.1.7 - 日期」/「## 0.1.61 - 日期」→ 版本号
                let version = String(line.dropFirst(3))
                    .components(separatedBy: " - ").first ?? ""
                title = Self.formalTitles[version]
                heading = ""
                keepSection = false
            } else if title != nil, line.hasPrefix("### ") {
                flushSection()
                // 「### **新增**」/「### Added / 新增」→ 新增
                let raw = String(line.dropFirst(4))
                    .replacingOccurrences(of: "*", with: "")
                    .replacingOccurrences(of: "。", with: "")
                    .trimmingCharacters(in: .whitespaces)
                if let chinese = ["新增", "修复", "改进"].first(where: { raw.contains($0) }) {
                    heading = chinese
                    keepSection = true
                } else {
                    heading = ""
                    keepSection = false
                }
            } else if title != nil, keepSection {
                var item: String?
                if line.hasPrefix("- ") {
                    item = String(line.dropFirst(2))
                } else if line.hasPrefix("·") {
                    // 条目照抄 GitHub 原文，「·」保留不剥
                    item = line
                } else if line.hasPrefix("以上") {
                    item = line
                }
                // 只摘中文：混排的旧段落把英文行滤掉
                if let item, !item.isEmpty,
                   item.unicodeScalars.contains(where: { (0x4E00...0x9FFF).contains($0.value) }) {
                    items.append(item)
                }
            }
        }
        flushRelease()
        return result
    }
}
