import Foundation

/// 远程公告：启动拉仓库 main 的 announcement.json，编辑那个文件推 main
/// 就能给用户弹窗。enabled=false 不弹；同一 id 只弹一次（已看 id 存
/// UserDefaults）；platforms 决定哪端弹；min/maxVersion 按本平台
/// 版本号比，留空不限。拉不到/解析失败就当没公告，绝不挡启动。
public struct RemoteAnnouncement: Identifiable, Sendable {
    public let id: String
    public let title: String
    public let body: String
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
        return RemoteAnnouncement(id: id, title: title, body: body)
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
