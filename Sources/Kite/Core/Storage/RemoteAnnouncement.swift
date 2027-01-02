import Foundation
import Security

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
              data.count <= 256 * 1024,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              json["enabled"] as? Bool == true,
              let id = (json["id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              let title = (json["title"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              let body = (json["body"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !id.isEmpty, id.count <= 100,
              !title.isEmpty, title.count <= 200,
              !body.isEmpty, body.count <= 10_000
        else { return nil }
        if let rawPlatforms = json["platforms"] {
            // Backend-identical口径: empty array = all
            // platforms; at most 10 entries, each a non-empty
            // string of at most 20 chars after trimming;
            // anything else invalidates the announcement.
            guard let platforms = rawPlatforms as? [String],
                  platforms.count <= 10 else { return nil }
            let normalized = platforms.map {
                $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            }
            guard normalized.allSatisfy({
                !$0.isEmpty && $0.count <= 20
            }) else { return nil }
            if !normalized.isEmpty, !normalized.contains("ios") {
                return nil
            }
        }
        let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        // min/maxVersion 出现了就必须是字符串，类型不对当公告无效，
        // 不能默默当不限版本（安卓端同口径）。
        for key in ["minVersion", "maxVersion"] {
            if let raw = json[key] {
                guard let value = raw as? String,
                      value.trimmingCharacters(
                        in: .whitespacesAndNewlines).count <= 64
                else { return nil }
            }
        }
        // Malformed bounds invalidate the announcement instead of
        // being treated as version 0. Prerelease-aware compare:
        // 0.2.0-beta.1 < 0.2.0.
        if let min = (json["minVersion"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !min.isEmpty {
            guard ReleaseChecker.isValidVersion(min),
                  ReleaseChecker.compareVersions(current, min) >= 0 else { return nil }
        }
        if let max = (json["maxVersion"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !max.isEmpty {
            guard ReleaseChecker.isValidVersion(max),
                  ReleaseChecker.compareVersions(current, max) <= 0 else { return nil }
        }
        let seen = UserDefaults.standard.stringArray(forKey: seenKey) ?? []
        guard !seen.contains(id) else { return nil }
        // Poll options are strict and keep their original
        // indices, backend-identical: poll absent/null or an
        // EMPTY options array is a plain announcement with no
        // vote (never invalid); otherwise at most 20 options,
        // each a non-empty string of at most 200 chars after
        // trimming. Filtering an empty option would shift
        // every later index away from the server's
        // optionIndex numbering, so it invalidates instead.
        var options: [String] = []
        if let rawPoll = json["poll"], !(rawPoll is NSNull) {
            guard let poll = rawPoll as? [String: Any],
                  let rawOptions = poll["options"] as? [String],
                  rawOptions.count <= 20 else { return nil }
            options = rawOptions.map {
                $0.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            guard options.allSatisfy({ !$0.isEmpty && $0.count <= 200 })
            else { return nil }
        }
        return RemoteAnnouncement(id: id, title: title, body: body, pollOptions: options)
    }

    /// 匿名投票：随机 token 只存本机钥匙串，服务端只存哈希防
    /// 重复。返回服务端确认的选项下标（重复投票时以服务端记
    /// 的第一次为准）和各选项票数。
    public static func vote(
        announcementID: String, optionIndex: Int, optionCount: Int
    ) async -> (option: Int, counts: [Int])? {
        guard optionCount > 0, (0..<optionCount).contains(optionIndex),
              let url = URL(string: "https://pinely-feedback.pages.dev/vote")
        else { return nil }
        let token = voterToken()
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 8
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        // platform+version let the backend re-check targeting
        // (platforms/min/max) instead of trusting the client.
        request.httpBody = try? JSONSerialization.data(withJSONObject: [
            "announcementId": announcementID,
            "optionIndex": optionIndex,
            "voterToken": token,
            "platform": "ios",
            "version": Bundle.main.infoDictionary?[
                "CFBundleShortVersionString"] as? String ?? "0",
        ])
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              data.count <= 64 * 1024,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              json["ok"] as? Bool == true,
              let counts = json["counts"] as? [Int],
              counts.count == optionCount,
              let serverOption = json["optionIndex"] as? Int,
              (0..<optionCount).contains(serverOption)
        else { return nil }
        return (serverOption,
                counts.map { min(max($0, 0), 10_000_000) })
    }

    private static let keychainService = "im.missuo.Kite.announcement"
    private static let keychainAccount = "voterToken"

    /// Token lives in the Keychain (this-device only), not in
    /// UserDefaults plaintext. A legacy defaults token is migrated
    /// once and scrubbed; if the Keychain is unavailable the token
    /// is kept in defaults only as a last resort so voting still
    /// dedupes instead of minting a fresh identity every launch.
    private static func voterToken() -> String {
        if let stored = keychainRead(), !stored.isEmpty { return stored }
        let defaults = UserDefaults.standard
        let legacy = defaults.string(forKey: "voterToken") ?? ""
        let token = legacy.isEmpty ? UUID().uuidString : legacy
        if keychainWrite(token) {
            defaults.removeObject(forKey: "voterToken")
        } else if legacy.isEmpty {
            defaults.set(token, forKey: "voterToken")
        }
        return token
    }

    private static func keychainRead() -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private static func keychainWrite(_ token: String) -> Bool {
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
        ]
        let update: [String: Any] = [
            kSecValueData as String: Data(token.utf8),
            kSecAttrAccessible as String:
                kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemUpdate(identity as CFDictionary, update as CFDictionary)
        if status == errSecSuccess { return true }
        guard status == errSecItemNotFound else { return false }
        var query = identity
        query.merge(update) { _, new in new }
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    /// 已投结果本机持久化：公告被更新弹窗顶掉再回来，直接显示
    /// 结果。下标/票数必须与当前选项数吻合，否则清掉失效缓存
    /// （选项改过之后旧下标会锁死在错误选项上）。
    public static func storedVote(
        _ id: String, optionCount: Int
    ) -> (option: Int, counts: [Int])? {
        let key = "announcementVote:\(id)"
        guard let dict = UserDefaults.standard.dictionary(forKey: key),
              let option = dict["option"] as? Int,
              let counts = dict["counts"] as? [Int],
              optionCount > 0, (0..<optionCount).contains(option),
              counts.count == optionCount
        else {
            UserDefaults.standard.removeObject(forKey: key)
            return nil
        }
        return (option, counts.map { min(max($0, 0), 10_000_000) })
    }

    public static func saveVote(_ id: String, option: Int, counts: [Int]) {
        let defaults = UserDefaults.standard
        defaults.set(
            ["option": option, "counts": Array(counts.prefix(20))],
            forKey: "announcementVote:\(id)"
        )
        // Bound growth: keep only the most recent 50 vote records.
        var ids = defaults.stringArray(forKey: "announcementVoteIDs") ?? []
        ids.removeAll { $0 == id }
        ids.append(id)
        while ids.count > 50 {
            defaults.removeObject(forKey: "announcementVote:\(ids.removeFirst())")
        }
        defaults.set(ids, forKey: "announcementVoteIDs")
    }

    public static func markSeen(_ id: String) {
        var seen = UserDefaults.standard.stringArray(forKey: seenKey) ?? []
        seen.removeAll { $0 == id }
        seen.append(id)
        // Bound growth: only the most recent 100 ids are kept.
        if seen.count > 100 { seen.removeFirst(seen.count - 100) }
        UserDefaults.standard.set(seen, forKey: seenKey)
    }
}

import SwiftUI

/// 公告弹窗：普通公告显示标题正文；带 poll 选项时可投票，投完看结果。
public struct AnnouncementSheet: View {
    public let notice: RemoteAnnouncement
    public let onClose: () -> Void
    @State private var counts: [Int]?
    @State private var votedOption: Int?
    @State private var voting = false
    @State private var voteFailed = false

    public init(notice: RemoteAnnouncement, onClose: @escaping () -> Void) {
        self.notice = notice
        self.onClose = onClose
        let stored = RemoteAnnouncementFetcher.storedVote(
            notice.id, optionCount: notice.pollOptions.count)
        _counts = State(initialValue: stored?.counts)
        _votedOption = State(initialValue: stored?.option)
    }

    public var body: some View {
        ScrollView {
        VStack(alignment: .leading, spacing: 16) {
            Text(notice.title)
                .font(.title2.bold())
            Text(notice.body)
            if !notice.pollOptions.isEmpty {
                if let counts {
                    let total = max(counts.reduce(0) { $0 + min(max($1, 0), 10_000_000) }, 1)
                    ForEach(Array(notice.pollOptions.enumerated()), id: \.offset) { index, option in
                        let count = index < counts.count ? min(max(counts[index], 0), 10_000_000) : 0
                        Text("\(option)：\(count) 票（\(Int(Double(count) * 100 / Double(total)))%）\(votedOption == index ? "（已投）" : "")")
                    }
                } else {
                    ForEach(Array(notice.pollOptions.enumerated()), id: \.offset) { index, option in
                        Button(option) {
                            voting = true
                            voteFailed = false
                            Task {
                                let result = await RemoteAnnouncementFetcher.vote(
                                    announcementID: notice.id,
                                    optionIndex: index,
                                    optionCount: notice.pollOptions.count
                                )
                                voting = false
                                if let result {
                                    // Server's optionIndex wins: a
                                    // repeat vote reports the first
                                    // choice, not this tap.
                                    counts = result.counts
                                    votedOption = result.option
                                    RemoteAnnouncementFetcher.saveVote(
                                        notice.id, option: result.option,
                                        counts: result.counts
                                    )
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
                .disabled(voting)
                .frame(maxWidth: .infinity)
        }
        .padding(24)
        }
        .presentationDetents([.medium, .large])
        // 投票中不许下滑关掉，免得票投了结果没看到、公告还被标已看。
        .interactiveDismissDisabled(voting)
    }
}
