import Foundation

/// 歌单/专辑内搜索匹配：原文（歌名/歌手/专辑）之外，
/// 支持拼音首字母和全拼——「孤独患者」打 gdhz、g、
/// guduhuanzhe 都能搜出来（2026-12-27）。
enum TrackSearchMatcher {
    static func matches(query: String, fields: [String]) -> Bool {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return true }
        if fields.contains(where: {
            $0.localizedStandardContains(query)
        }) { return true }
        // 拼音只认字母数字查询（中文查询走上面的原文匹配）。
        let latin = query.lowercased().filter {
            $0.isLetter && $0.isASCII || $0.isNumber
        }
        guard !latin.isEmpty, latin.count == query.count else {
            return false
        }
        return fields.contains { field in
            let (initials, full) = pinyinKeys(for: field)
            return initials.contains(latin) || full.contains(latin)
        }
    }

    // MARK: - Pinyin keys (cached: filtering runs per keystroke)

    private static let lock = NSLock()
    private static var cache: [String: (initials: String, full: String)] = [:]

    private static func pinyinKeys(
        for text: String
    ) -> (initials: String, full: String) {
        lock.lock()
        if let cached = cache[text] {
            lock.unlock()
            return cached
        }
        lock.unlock()

        // CFStringTransform MandarinLatin: 孤独患者 →
        // "gū dú huàn zhě"；去声调后每段首字母即首字母串。
        let mutable = NSMutableString(string: text)
        CFStringTransform(mutable, nil,
                          kCFStringTransformMandarinLatin, false)
        CFStringTransform(mutable, nil,
                          kCFStringTransformStripDiacritics, false)
        var initials = ""
        var full = ""
        for token in (mutable as String).lowercased()
            .split(whereSeparator: { !$0.isLetter && !$0.isNumber }) {
            if let first = token.first { initials.append(first) }
            full += token
        }
        let keys = (initials, full)

        lock.lock()
        if cache.count > 4096 { cache.removeAll() }
        cache[text] = keys
        lock.unlock()
        return keys
    }
}
