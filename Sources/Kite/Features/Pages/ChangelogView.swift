import SwiftUI

/// 更新日志 — 只显示 GitHub 正式版 iOS 的中文更新日志，最新在上、旧的在下。
/// 标题格式「v旧版 → v新版」，**新增 / 修复 / 改进** 加粗。
/// 数据来自 CHANGELOG.md 内嵌快照；联网拉到的副本含正式版段落时才替换。
/// Entry point is iOS-only (Settings → 关于， between 运行日志 and 检查更新）.
struct ChangelogView: View {
    @State private var markdown = ChangelogData.embeddedMarkdown
    /// Parsed once per markdown change, not on every body pass.
    @State private var releases: [Release] =
        ChangelogView.parse(ChangelogData.embeddedMarkdown)

    private struct Release: Identifiable {
        let id: String
        let version: String
        let title: String
        let sections: [(heading: String, items: [String])]
    }

    /// 正式版段落判定：联网拉到新版（如 iOS 0.1.9）不用改代码就能显示。
    /// 「## iOS 0.1.9 - 日期」这类纯数字版本号算正式版，Beta 段落不算；
    /// 旧正式版 0.1.61 / 0.1.6 没带 iOS 前缀，单独认这两个，再往下是上游旧段落不显示。
    private static func formalVersion(fromHeading version: String) -> String? {
        if version.hasPrefix("iOS ") {
            let number = String(version.dropFirst(4))
            let isPlainVersion = !number.isEmpty && number.allSatisfy { $0.isNumber || $0 == "." }
            return isPlainVersion ? number : nil
        }
        return ["0.1.61", "0.1.6"].contains(version) ? version : nil
    }

    /// 第一个正式版段落的版本号（CHANGELOG 新到旧排列，即最新版）。
    private static func firstFormalVersion(in markdown: String) -> String? {
        for rawLine in markdown.components(separatedBy: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            guard line.hasPrefix("## ") else { continue }
            let headingVersion = String(line.dropFirst(3))
                .components(separatedBy: " - ").first ?? ""
            if let version = formalVersion(fromHeading: headingVersion) {
                return version
            }
        }
        return nil
    }

    var body: some View {
        ScrollView {
            // 每次更新一张独立卡片，卡片之间留大间隔，
            // 两次更新的条目不会连成一片看混。
            LazyVStack(alignment: .leading, spacing: 28) {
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
        .onChange(of: markdown) { text in
            releases = Self.mergedReleases(remote: text)
        }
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
        .snowLandingSurface()
    }

    private func refresh() async {
        // 拉 main 分支：正式版发新版时 CHANGELOG 在 main 更新，
        // 旧版点「查看更新日志」就能看到新版那段（如 v0.1.8 → v0.1.9）。
        let url = URL(string: "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/CHANGELOG.md")!
        guard let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200,
              data.count <= 2 * 1024 * 1024,
              let text = String(data: data, encoding: .utf8),
              text.contains("## iOS ") else { return }
        // 远程副本比内嵌快照旧（main 还没推新版日志等）时不覆盖，
        // 免得新版日志在软件里消失。
        if let remoteTop = Self.firstFormalVersion(in: text),
           let embeddedTop = Self.firstFormalVersion(in: ChangelogData.embeddedMarkdown),
           ReleaseChecker.isNewer(embeddedTop, than: remoteTop) {
            return
        }
        // Remote copy must actually parse; a truncated/garbled
        // file must not replace the embedded snapshot. Older
        // segments missing remotely are merged back from the
        // embedded copy in mergedReleases, so a remote file that
        // only carries the newest segment cannot erase history.
        guard !Self.parse(text).isEmpty else { return }
        markdown = text
    }

    /// Remote segments first (newest), then any embedded segment
    /// the remote copy lacks, de-duplicated by version. Titles
    /// are rebuilt after merging so v旧版 → v新版 stays correct.
    private static func mergedReleases(remote: String) -> [Release] {
        var seen = Set<String>()
        var merged: [Release] = []
        for release in parse(remote) + parse(ChangelogData.embeddedMarkdown)
        where seen.insert(release.version).inserted {
            merged.append(release)
        }
        return retitled(merged)
    }

    private static func retitled(_ releases: [Release]) -> [Release] {
        releases.enumerated().map { index, entry in
            let title = index + 1 < releases.count
                ? "v\(releases[index + 1].version) → v\(entry.version)"
                : "v\(entry.version)"
            // Index in the id keeps duplicate-version segments
            // from colliding in ForEach even before de-dup.
            return Release(id: "\(index)-\(entry.version)",
                           version: entry.version, title: title,
                           sections: entry.sections)
        }
    }

    private static func parse(_ markdown: String) -> [Release] {
        var parsed: [(version: String, sections: [(String, [String])])] = []
        var version: String?
        var sections: [(String, [String])] = []
        var heading = ""
        var items: [String] = []
        var keepSection = false
        var reachedAndroid = false

        func flushSection() {
            if !items.isEmpty { sections.append((heading, items)) }
            items = []
        }
        func flushRelease() {
            flushSection()
            if let version, !sections.isEmpty {
                parsed.append((version, sections))
            }
            version = nil
            sections = []
        }

        for rawLine in markdown.components(separatedBy: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("## ") {
                flushRelease()
                // 「## iOS 0.1.7 - 日期」/「## 0.1.61 - 日期」→ 版本号
                let headingVersion = String(line.dropFirst(3))
                    .components(separatedBy: " - ").first ?? ""
                version = Self.formalVersion(fromHeading: headingVersion)
                heading = ""
                keepSection = false
                reachedAndroid = false
            } else if version != nil, line == "---" {
                // 分隔线只分中英文，不切换平台段（平台由 iOS/Android 标题决定）
                flushSection(); keepSection = false
            } else if version != nil, line.hasPrefix("### ") {
                // GitHub 日志同页含安卓段，iOS 应用内只显示 iOS 段：
                // 「### iOS / iOS版」切回 iOS 段，「### Android / 安卓版」切到安卓段，
                // 安卓段内的新增/修复/改进一律不收。
                if line.contains("Android") || line.contains("安卓") {
                    flushSection(); reachedAndroid = true; keepSection = false
                } else if line.contains("iOS") {
                    flushSection(); reachedAndroid = false; keepSection = false
                } else if !reachedAndroid {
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
                }
            } else if version != nil, keepSection {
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
        // Duplicate version segments keep only the first (newest
        // copy); retitled() also makes ids unique by index.
        var seen = Set<String>()
        let unique = parsed.filter { seen.insert($0.version).inserted }
        return retitled(unique.map {
            Release(id: $0.version, version: $0.version, title: "",
                    sections: $0.sections)
        })
    }
}
