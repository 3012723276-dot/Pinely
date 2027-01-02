import SwiftUI

#if os(iOS)
/// 批量添加到歌单 (mirrors Android): multi-select tracks on a
/// playlist/album page, then add them to a LOCAL playlist only —
/// platform （网易云/QQ/汽水） playlists are never offered or written.

struct BatchSelectionCircle: View {
    let selected: Bool

    var body: some View {
        ZStack {
            Circle()
                .fill(selected ? Color.primary
                      : Color.primary.opacity(0.08))
                .frame(width: 24, height: 24)
            if selected {
                Image(systemName: "checkmark")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(Color(.systemBackground))
            }
        }
    }
}

/// Bottom bar while batch-selecting: 已选 N 首 + 全选/取消全选
/// (scoped to the currently shown/filtered tracks; hidden
/// selections are kept) + 添加到歌单 (disabled at zero) + 完成.
struct BatchAddSelectionBar: View {
    let selectedCount: Int
    let allSelected: Bool
    let onToggleSelectAll: () -> Void
    let onAdd: () -> Void
    let onDone: () -> Void

    var body: some View {
        HStack(spacing: 4) {
            Text("已选 \(selectedCount) 首")
                .font(.system(size: 13, weight: .semibold))
            Button(allSelected ? "取消全选" : "全选",
                   action: onToggleSelectAll)
                .font(.system(size: 13))
                .foregroundStyle(.primary)
            Spacer(minLength: 0)
            Button(action: onAdd) {
                Text("添加到歌单")
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundStyle(selectedCount > 0
                                     ? Color(.systemBackground)
                                     : Color.secondary.opacity(0.5))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(selectedCount > 0
                                ? Color.primary
                                : Color.primary.opacity(0.08),
                                in: Capsule())
            }
            .buttonStyle(.plain)
            .disabled(selectedCount == 0)
            Button("完成", action: onDone)
                .font(.system(size: 13))
                .foregroundStyle(.primary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.regularMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(Color.primary.opacity(0.08),
                                        lineWidth: 0.5))
        .shadow(color: .black.opacity(0.15), radius: 10, y: 4)
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
    }
}

/// Pick the target for 批量添加到歌单. Local aggregate playlists
/// only; `excludingID` hides the playlist the selection came from.
/// A new local playlist can be created and used as the target.
struct BatchAddLocalPlaylistPickerSheet: View {
    let tracks: [Track]
    var excludingID: UUID?
    var onFinished: () -> Void = {}

    @ObservedObject private var store = LocalAggregatePlaylistStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var newName = ""

    private var targets: [LocalAggregatePlaylist] {
        store.playlists.filter { $0.id != excludingID }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("已选 \(tracks.count) 首，只能添加到本地歌单")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                if targets.isEmpty {
                    Section {
                        Text("还没有本地歌单，在下面新建一个")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                } else {
                    Section("添加到本地歌单") {
                        ForEach(targets) { playlist in
                            Button {
                                add(to: playlist)
                            } label: {
                                HStack(spacing: 12) {
                                    LocalPlaylistCoverView(
                                        playlist: playlist, size: 40)
                                    VStack(alignment: .leading,
                                           spacing: 2) {
                                        Text(playlist.name.isEmpty
                                             ? "未命名歌单" : playlist.name)
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                        Text("\(playlist.entries.count) 首 · 本地歌单")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer(minLength: 0)
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.tertiary)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                Section {
                    HStack {
                        TextField("新建本地歌单", text: $newName)
                        Button("创建并添加") { createAndAdd() }
                            .disabled(newName.trimmingCharacters(
                                in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
            .navigationTitle("添加到本地歌单")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func add(to playlist: LocalAggregatePlaylist) {
        let result = store.addAll(tracks, to: playlist.id)
        Self.toast(added: result.added, skipped: result.skipped,
                   targetName: playlist.name)
        dismiss()
        onFinished()
    }

    private func createAndAdd() {
        let playlist = store.create(name: newName)
        add(to: playlist)
    }

    static func toast(added: Int, skipped: Int, targetName: String) {
        var message = String(localized:
            "已添加 \(added) 首到本地歌单「\(targetName)」")
        if skipped > 0 {
            message += String(localized:
                "，跳过 \(skipped) 首已存在或无法添加")
        }
        ToastCenter.shared.show(message)
    }
}
#endif
