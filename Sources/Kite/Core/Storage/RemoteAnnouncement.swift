import Foundation

/// 远程公告：启动拉仓库 main 的 announcement.json，编辑那个文件推 main
/// 就能给用户弹窗。enabled=false 不弹；同一 id 只弹一次（已看 id 存
/// UserDefaults）；platforms 决定哪端弹；min/maxVersion 按本平台
/// 版本号比，留空不限。拉不到/解析失败就当没公告，绝不挡启动。
public struct RemoteAnnouncement: Identifiable, Sendable {
    public let id: String
    public let title: String
    public let body: String
    public let pollOptions: [String]
}

public enum RemoteAnnouncementFetcher {
    private static let seenKey = "seenAnnouncementIDs"

    public static func fetch() async -> RemoteAnnouncement? {
        guard let url = URL(string:
            "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/announcement.json")
        else { return nil }
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 8
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              json["enabled"] as? Bool == true,
              let id = (json["id"] as? String)?.trimmingCharacters(in: .whitespaces),
              let title = (json["title"] as? String)?.trimmingCharacters(in: .whitespaces),
              let body = (json["body"] as? String)?.trimmingCharacters(in: .whitespaces),
              !id.isEmpty, !title.isEmpty, !body.isEmpty
        else { return nil }
        if let platforms = json["platforms"] as? [String], !platforms.isEmpty,
           !platforms.contains(where: { $0.lowercased() == "ios" }) {
            return nil
        }
        let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        if let min = (json["minVersion"] as? String)?.trimmingCharacters(in: .whitespaces),
           !min.isEmpty, compare(current, min) < 0 {
            return nil
        }
        if let max = (json["maxVersion"] as? String)?.trimmingCharacters(in: .whitespaces),
           !max.isEmpty, compare(current, max) > 0 {
            return nil
        }
        let seen = UserDefaults.standard.stringArray(forKey: seenKey) ?? []
        guard !seen.contains(id) else { return nil }
        let options = ((json["poll"] as? [String: Any])?["options"] as? [String] ?? [])
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        return RemoteAnnouncement(id: id, title: title, body: body, pollOptions: options)
    }

    /// 匿名投票：随机 token 只存本机，服务端只存哈希防重复。返回各选项票数。
    public static func vote(announcementID: String, optionIndex: Int) async -> [Int]? {
        guard let url = URL(string: "https://pinely-feedback.pages.dev/vote") else { return nil }
        let defaults = UserDefaults.standard
        var token = defaults.string(forKey: "voterToken") ?? ""
        if token.isEmpty {
            token = UUID().uuidString
            defaults.set(token, forKey: "voterToken")
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 8
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "announcementId": announcementID,
            "optionIndex": optionIndex,
            "voterToken": token,
        ])
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let counts = json["counts"] as? [Int]
        else { return nil }
        return counts
    }

    public static func markSeen(_ id: String) {
        var seen = UserDefaults.standard.stringArray(forKey: seenKey) ?? []
        if !seen.contains(id) { seen.append(id) }
        UserDefaults.standard.set(seen, forKey: seenKey)
    }

    private static func compare(_ a: String, _ b: String) -> Int {
        let pa = a.split(separator: ".").map { Int($0) ?? 0 }
        let pb = b.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(pa.count, pb.count) {
            let x = i < pa.count ? pa[i] : 0
            let y = i < pb.count ? pb[i] : 0
            if x != y { return x < y ? -1 : 1 }
        }
        return 0
    }
}

import SwiftUI

/// 公告弹窗：普通公告显示标题正文；带 poll 选项时可投票，投完看结果。
public struct AnnouncementSheet: View {
    public let notice: RemoteAnnouncement
    public let onClose: () -> Void
    @State private var counts: [Int]?
    @State private var voting = false
    @State private var voteFailed = false

    public init(notice: RemoteAnnouncement, onClose: @escaping () -> Void) {
        self.notice = notice
        self.onClose = onClose
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(notice.title)
                .font(.title2.bold())
            Text(notice.body)
            if !notice.pollOptions.isEmpty {
                if let counts {
                    let total = max(counts.reduce(0, +), 1)
                    ForEach(Array(notice.pollOptions.enumerated()), id: \.offset) { index, option in
                        let count = index < counts.count ? counts[index] : 0
                        Text("\(option)：\(count) 票（\(count * 100 / total)%）")
                    }
                } else {
                    ForEach(Array(notice.pollOptions.enumerated()), id: \.offset) { index, option in
                        Button(option) {
                            voting = true
                            voteFailed = false
                            Task {
                                let result = await RemoteAnnouncementFetcher.vote(
                                    announcementID: notice.id,
                                    optionIndex: index
                                )
                                voting = false
                                if let result {
                                    counts = result
                                } else {
                                    voteFailed = true
                                }
                            }
                        }
                        .disabled(voting)
                    }
                    if voteFailed {
                        Text("投票失败，请稍后重试")
                            .foregroundStyle(.secondary)
                    }
                }
            }
            Spacer()
            Button("知道了") { onClose() }
                .frame(maxWidth: .infinity)
        }
        .padding(24)
        .presentationDetents([.medium])
    }
}
