import Foundation

/// Corrupt-index recovery shared by the local JSON stores.
/// A decode failure must never turn into "empty list, then the next
/// save overwrites the only copy": the bad file is quarantined
/// (copied aside, original removed only after the copy succeeds),
/// and array elements that still decode are recovered one by one.
enum ResilientJSON {
    struct LoadResult<Element> {
        var elements: [Element]
        /// True when the file existed but did not decode cleanly.
        var wasCorrupt: Bool
        /// False only when a corrupt file could not be quarantined;
        /// callers must then refuse to persist over it.
        var safeToPersist: Bool
    }

    static func loadArray<Element: Decodable>(
        _ type: Element.Type, from url: URL,
        decoder: JSONDecoder = JSONDecoder()
    ) -> LoadResult<Element> {
        guard let data = try? Data(contentsOf: url) else {
            // Missing (or unreadable) file: nothing to quarantine.
            // An existing-but-unreadable file is not safe to clobber.
            let exists = FileManager.default.fileExists(atPath: url.path)
            return LoadResult(elements: [], wasCorrupt: exists,
                              safeToPersist: !exists)
        }
        if let decoded = try? decoder.decode([Element].self, from: data) {
            return LoadResult(elements: decoded, wasCorrupt: false,
                              safeToPersist: true)
        }
        // Per-element recovery: keep every entry that still decodes.
        var recovered: [Element] = []
        if let raw = try? JSONSerialization.jsonObject(with: data),
           let array = raw as? [Any] {
            for entry in array {
                guard JSONSerialization.isValidJSONObject(entry),
                      let entryData = try? JSONSerialization.data(
                        withJSONObject: entry),
                      let element = try? decoder.decode(
                        Element.self, from: entryData)
                else { continue }
                recovered.append(element)
            }
        }
        let quarantined = quarantine(url, data: data)
        return LoadResult(elements: recovered, wasCorrupt: true,
                          safeToPersist: quarantined)
    }

    /// Copy the corrupt file to `<name>.corrupt-<stamp>` beside it,
    /// then remove the original so the next save creates a fresh
    /// file instead of overwriting the only (bad) copy. Returns
    /// false when the copy failed — the original is left untouched.
    @discardableResult
    static func quarantine(_ url: URL, data: Data? = nil) -> Bool {
        let fm = FileManager.default
        guard fm.fileExists(atPath: url.path) else { return true }
        let stamp = Int(Date().timeIntervalSince1970)
        var backup = url.appendingPathExtension("corrupt-\(stamp)")
        var suffix = 1
        while fm.fileExists(atPath: backup.path) {
            // Same-second retry: reuse an identical backup.
            if let data,
               (try? Data(contentsOf: backup)) == data {
                try? fm.removeItem(at: url)
                return !fm.fileExists(atPath: url.path)
            }
            suffix += 1
            backup = url.appendingPathExtension(
                "corrupt-\(stamp)-\(suffix)")
        }
        do {
            try fm.copyItem(at: url, to: backup)
            try fm.removeItem(at: url)
            return true
        } catch {
            return false
        }
    }
}
