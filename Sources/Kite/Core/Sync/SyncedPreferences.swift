import Combine
import Foundation

enum PreferenceValue: Codable, Equatable {
    case string(String), boolean(Bool), number(Double), strings([String])
}

struct PreferenceEdit: Codable, Equatable {
    let value: PreferenceValue
    let revision: SyncRevision
}

struct SyncedPreferences: Codable, Equatable {
    var fields: [String: PreferenceEdit] = [:]

    mutating func merge(_ other: Self) {
        fields.merge(other.fields) { local, remote in
            local.revision < remote.revision ? remote : local
        }
    }
}

extension SettingsManager {
    /// Keep the portable preference contract beside its projection and validation.
    var syncPreferenceChanges: AnyPublisher<Void, Never> {
        Publishers.MergeMany([
            $audioQuality.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $appearance.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $showLyricsTranslation.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $lyricsAnnotation.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $verbatimLyrics.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $enableUnblock.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $enabledAudioSourceIDs.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $showMainWindowAmbientBackground.removeDuplicates().map { _ in () }.eraseToAnyPublisher(),
            $mainWindowAmbientBackgroundIntensity.removeDuplicates().map { _ in () }.eraseToAnyPublisher()
        ]).eraseToAnyPublisher()
    }

    /// Explicit portable preferences; cache policy, output routing and platform
    /// layouts stay local. Unknown fields remain in SyncedPreferences for newer apps.
    var syncPreferences: [String: PreferenceValue] {
        [Keys.quality: .string(audioQuality.rawValue),
         Keys.appearance: .string(appearance.rawValue),
         Keys.showTranslation: .boolean(showLyricsTranslation),
         Keys.annotation: .string(lyricsAnnotation.rawValue),
         Keys.verbatimLyrics: .boolean(verbatimLyrics),
         Keys.unblock: .boolean(enableUnblock),
         Keys.unblockSources: .strings(enabledAudioSourceIDs.map(\.rawValue).sorted()),
         Keys.mainWindowAmbientBackground: .boolean(showMainWindowAmbientBackground),
         Keys.mainWindowAmbientBackgroundIntensity: .number(mainWindowAmbientBackgroundIntensity)]
    }

    /// Drop known fields whose value is invalid (wrong type or out
    /// of range) instead of failing the whole sync round forever:
    /// one poisoned field from another device must not block every
    /// other preference, nor be re-published by this device.
    /// Unknown fields (newer app) pass through untouched.
    func sanitizedSyncPreferences(
        _ preferences: SyncedPreferences
    ) -> SyncedPreferences {
        var result = preferences
        result.fields = preferences.fields.filter { key, edit in
            switch (key, edit.value) {
            case (Keys.quality, .string(let value)):
                return AudioQuality(rawValue: value) != nil
            case (Keys.appearance, .string(let value)):
                return AppAppearance(rawValue: value) != nil
            case (Keys.annotation, .string(let value)):
                return LyricsAnnotation(rawValue: value) != nil
            case (Keys.mainWindowAmbientBackgroundIntensity,
                  .number(let value)):
                return value.isFinite
                    && Self.mainWindowAmbientBackgroundIntensityRange
                        .contains(value)
            case (Keys.showTranslation, .boolean),
                 (Keys.verbatimLyrics, .boolean),
                 (Keys.unblock, .boolean),
                 (Keys.mainWindowAmbientBackground, .boolean),
                 (Keys.unblockSources, .strings):
                return true
            case (Keys.quality, _), (Keys.appearance, _),
                 (Keys.annotation, _),
                 (Keys.mainWindowAmbientBackgroundIntensity, _),
                 (Keys.showTranslation, _), (Keys.verbatimLyrics, _),
                 (Keys.unblock, _),
                 (Keys.mainWindowAmbientBackground, _),
                 (Keys.unblockSources, _):
                return false
            default:
                return true
            }
        }
        return result
    }

    func applySyncPreferences(_ preferences: SyncedPreferences) {
        let preferences = sanitizedSyncPreferences(preferences)
        let current = syncPreferences
        for (key, edit) in preferences.fields where current[key] != edit.value {
            switch (key, edit.value) {
            case (Keys.quality, .string(let value)):
                if let quality = AudioQuality(rawValue: value) { audioQuality = quality }
            case (Keys.appearance, .string(let value)):
                if let theme = AppAppearance(rawValue: value) { appearance = theme }
            case (Keys.annotation, .string(let value)):
                if let annotation = LyricsAnnotation(rawValue: value) { lyricsAnnotation = annotation }
            case (Keys.showTranslation, .boolean(let value)): showLyricsTranslation = value
            case (Keys.verbatimLyrics, .boolean(let value)): verbatimLyrics = value
            case (Keys.unblock, .boolean(let value)): enableUnblock = value
            case (Keys.mainWindowAmbientBackground, .boolean(let value)): showMainWindowAmbientBackground = value
            case (Keys.mainWindowAmbientBackgroundIntensity, .number(let value)): mainWindowAmbientBackgroundIntensity = value
            case (Keys.unblockSources, .strings(let value)):
                enabledAudioSourceIDs = Set(value.compactMap(AudioSourceID.init(rawValue:)))
            default: break
            }
        }
    }
}
