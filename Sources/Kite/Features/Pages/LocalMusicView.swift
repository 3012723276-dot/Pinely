import SwiftUI
import UniformTypeIdentifiers

/// 本地音乐 (stage 2): import audio files from Files/iCloud Drive into
/// the app's own library and play them through the normal queue. Files
/// are copied into `LocalMusicStore`'s directory — account-independent
/// and separate from NetEase offline downloads.
struct LocalMusicView: View {
    @ObservedObject private var store = LocalMusicStore.shared
    @EnvironmentObject private var player: PlayerService
    @EnvironmentObject private var settings: SettingsManager
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    @State private var showImporter = false
    @State private var isImporting = false
    @State private var errorMessage: String?

    /// 本地音乐横屏封面流（2026-12-27）：横屏+开关开+有歌曲
    /// 整页封面墙点居中播放，底栏+播放条整排删；空/竖屏列表。
    private var showsCoverFlow: Bool {
        #if os(iOS)
        settings.coverFlowEnabled && verticalSizeClass == .compact
            && !store.items.isEmpty
        #else
        false
        #endif
    }

    var body: some View {
        Group {
            if showsCoverFlow {
                #if os(iOS)
                TrackCoverFlowView(tracks: store.tracks) { index in
                    player.play(tracks: store.tracks, source: .none,
                                startAt: store.tracks[index])
                }
                #endif
            } else {
                listContent
            }
        }
        .navigationTitle("本地音乐")
        #if os(iOS)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showImporter = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("导入本地音乐")
                .disabled(isImporting)
            }
        }
        #endif
        .fileImporter(isPresented: $showImporter,
                      allowedContentTypes: [.audio],
                      allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls):
                importFiles(urls)
            case .failure(let error):
                if (error as? CocoaError)?.code != .userCancelled {
                    errorMessage = error.localizedDescription
                }
            }
        }
        .alert("导入失败", isPresented: Binding(
            get: { errorMessage != nil },
            set: { if !$0 { errorMessage = nil } }
        )) {
            Button("好", role: .cancel) { errorMessage = nil }
        } message: {
            Text(errorMessage ?? "")
        }
    }

    private var listContent: some View {
        List {
            if store.items.isEmpty {
                Section {
                    VStack(spacing: 16) {
                        EmptyStateView(icon: "folder", title: "还没有本地音乐",
                                       subtitle: "从「文件」导入音频，离线也能播放")
                            .frame(minHeight: 220)
                        importButton
                    }
                    .listRowBackground(Color.clear)
                    .settledSnow(seed: "localmusicview-1")
                }
            } else {
                Section {
                    Button {
                        player.play(tracks: store.tracks, source: .none)
                    } label: {
                        Label("播放全部", systemImage: "play.circle.fill")
                            .foregroundStyle(Theme.accent)
                    }
                    .settledSnow(seed: "localmusicview-2")
                    importButton
                }

                Section("本地歌曲") {
                    ForEach(store.items) { item in
                        Button {
                            player.play(tracks: store.tracks, source: .none,
                                        startAt: item.track)
                        } label: {
                            row(item)
                        }
                        .buttonStyle(.plain)
                        .settledSnow(seed: "local-music-tracks",
                                     enabled: item.id == store.items.first?.id)
                    }
                    .onDelete { offsets in
                        store.delete(atOffsets: offsets)
                    }
                }
            }

            Section {
                PlayerClearanceSpacer()
                    .listRowBackground(Color.clear)
            }
        }
    }

    private var importButton: some View {
        Button {
            showImporter = true
        } label: {
            HStack(spacing: 8) {
                if isImporting {
                    ProgressView().controlSize(.small)
                }
                Label(isImporting ? "导入中…" : "导入音频文件",
                      systemImage: "square.and.arrow.down")
            }
            .foregroundStyle(Theme.accent)
        }
        .disabled(isImporting)
    }

    private func row(_ item: LocalMusicStore.Item) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "music.note")
                .font(.system(size: 15))
                .foregroundStyle(Theme.accent)
                .frame(width: 36, height: 36)
                .background(Theme.accent.opacity(0.1),
                            in: RoundedRectangle(cornerRadius: 6, style: .continuous))
            VStack(alignment: .leading, spacing: 1) {
                Text(item.title)
                    .font(.system(size: 14))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Text(item.artist.isEmpty ? item.album : item.artist)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer()
            if item.durationMS > 0 {
                Text(Formatters.duration(TimeInterval(item.durationMS) / 1000))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.tertiary)
            }
        }
        .contentShape(Rectangle())
    }

    private func importFiles(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        isImporting = true
        Task {
            defer { isImporting = false }
            do {
                let added = try await store.importFiles(urls)
                RunLogStore.shared.log("导入本地音乐 \(added.count) 首",
                                       category: "local-music")
            } catch {
                errorMessage = error.localizedDescription
                RunLogStore.shared.log("本地音乐导入失败：\(error.localizedDescription)",
                                       level: .warning, category: "local-music")
            }
        }
    }
}
