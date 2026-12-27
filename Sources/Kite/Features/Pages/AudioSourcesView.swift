import SwiftUI
#if os(iOS)
import UIKit
#endif

/// Beta26: 查看音源 — everything that used to sit under 设置→音源
/// (the source switches and their hints) moved behind this page.
/// Beta31: one reorderable list — QQ音乐 / 汽水音乐 / pyncmd
/// (locked on, but reorderable), the plugin sources
/// each with its own switch, and the combined 酷狗/酷我音乐
/// row. Gray tracks try enabled sources in this exact order.
/// Beta32: user-imported plugin sources sync into this
/// list automatically on import, switchable and
/// sortable like the bundled ones.
struct AudioSourcesView: View {
    @EnvironmentObject private var settings: SettingsManager
    @ObservedObject private var pluginManager = PluginManager.shared
    /// Local mirror of the order while this page is open.
    /// Dragging directly against the @Published array on
    /// the shared SettingsManager rebounded sometimes:
    /// any publish from that big object (or the settled
    /// snow's 1-second TimelineView on the first row)
    /// re-rendered the Form mid-drag and the row snapped
    /// back to its old place without saving. The drag
    /// now moves this local copy first, then persists
    /// the finished order to Settings in one write.
    @State private var order: [String] = []

    /// Long-press drag reorder state.
    ///
    /// The native List `onMove` only reorders in edit
    /// mode. Long-pressing a row outside edit mode lifts
    /// a drag-and-drop preview instead: the row slides
    /// over its neighbours, they never make room, and
    /// on release it rebounds to its old place unsaved
    /// (exactly what the user filmed). So the reorder
    /// is done by hand here: long-press lifts the row,
    /// dragging shifts the rows in between out of the
    /// way, and releasing commits the new order.
    @State private var draggingToken: String?
    @State private var dragTranslation: CGFloat = 0
    @State private var rowHeights: [String: CGFloat] = [:]

    var body: some View {
        Group {
            #if os(iOS)
            // Hand-drawn grouped card instead of Form on
            // iOS: List cells clip and stack in cell
            // order, so a row dragged down slides under
            // its neighbour — the overlap the user
            // filmed. In a plain VStack the dragged row
            // stays on top and the rest shift aside.
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    header
                        .padding(.horizontal, 32)
                    card
                        .padding(.horizontal, 16)
                    captions
                        .padding(.horizontal, 32)
                        .padding(.top, 4)
                }
                .padding(.vertical, 16)
            }
            .background(Color(.systemGroupedBackground))
            #else
            Form {
                Section {
                    ForEach(order, id: \.self) { token in
                        row(for: token)
                    }
                    .onMove { offsets, destination in
                        var newOrder = order
                        newOrder.move(
                            fromOffsets: offsets,
                            toOffset: destination)
                        order = newOrder
                        settings.audioSourceOrder = newOrder
                    }
                    captions
                } header: {
                    header
                }
            }
            .formStyle(.grouped)
            #endif
        }
        .navigationTitle("查看音源")
        // Once a row is lifted, the page must not scroll
        // away under the finger mid-drag.
        .scrollDisabled(draggingToken != nil)
        .onAppear { order = settings.audioSourceOrder }
        .onChange(of: settings.audioSourceOrder) { newValue in
            // Adopt outside changes (plugin installed or
            // removed syncing the list); our own drag
            // writes the same set, so it is ignored here
            // and cannot snap the rows back. Never adopt
            // mid-drag either.
            if draggingToken == nil, Set(newValue) != Set(order) {
                order = newValue
            }
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("音源")
            Text("长按拖动可以排序：遇到灰度歌曲时，会按这里排的顺序依次试每个音源能不能播放，排越前越先试")
                .font(.caption)
                .foregroundStyle(.secondary)
                .textCase(nil)
        }
    }

    private var captions: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("QQ音乐、汽水音乐与 pyncmd 音源固定开启、不能关，但可以排序；取链失败时按上面排的顺序依次找替代链接")
            Text("pyncmd 是补网易云会员歌曲的：没开通网易云会员时靠它才能听会员歌，所以锁定开启、不能关")
            Text("导入的插件音源会自动同步到这里，可以开关和排序")
            Text("因版权问题，部分歌曲目前暂不支持播放，建议从云端导入")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }

    #if os(iOS)
    private var card: some View {
        VStack(spacing: 0) {
            ForEach(Array(order.enumerated()), id: \.element) { index, token in
                if index > 0 {
                    Divider()
                        .padding(.leading, 16)
                        .opacity(draggingToken == nil ? 1 : 0)
                }
                row(for: token)
                    .frame(minHeight: 48)
                    .padding(.horizontal, 16)
                    .background {
                        GeometryReader { geo in
                            Color.clear
                                .onAppear {
                                    rowHeights[token] = geo.size.height
                                }
                                .onChange(of: geo.size.height) { height in
                                    rowHeights[token] = height
                                }
                        }
                    }
                    .background {
                        if draggingToken == token {
                            RoundedRectangle(cornerRadius: 10)
                                .fill(draggedRowBackground)
                                .shadow(
                                    color: .black.opacity(0.35),
                                    radius: 8, y: 3)
                                .padding(.horizontal, 4)
                        }
                    }
                    .offset(y: rowOffset(for: token))
                    .zIndex(draggingToken == token ? 1 : 0)
                    .simultaneousGesture(reorderGesture(for: token))
            }
        }
        .background(
            Color(.secondarySystemGroupedBackground),
            in: RoundedRectangle(cornerRadius: 10))
    }
    #endif

    private var draggedRowBackground: Color {
        #if os(iOS)
        Color(.secondarySystemGroupedBackground)
        #else
        Color(nsColor: .controlBackgroundColor)
        #endif
    }

    // MARK: - Long-press drag reorder

    private func reorderGesture(for token: String) -> some Gesture {
        LongPressGesture(minimumDuration: 0.35)
            .sequenced(before: DragGesture(
                minimumDistance: 0, coordinateSpace: .global))
            .onChanged { value in
                switch value {
                case .first(true):
                    // Long-press landed: lift the row.
                    if draggingToken == nil {
                        draggingToken = token
                        dragTranslation = 0
                        #if os(iOS)
                        UIImpactFeedbackGenerator(style: .medium)
                            .impactOccurred()
                        #endif
                    }
                case .second(true, let drag):
                    guard draggingToken == token, let drag else { return }
                    dragTranslation = clampedTranslation(
                        drag.translation.height, for: token)
                default:
                    break
                }
            }
            .onEnded { _ in
                guard draggingToken == token else { return }
                commitDrag(of: token)
            }
    }

    private func rowHeight(of token: String) -> CGFloat {
        max(rowHeights[token] ?? 44, 1)
    }

    private func clampedTranslation(
        _ translation: CGFloat, for token: String
    ) -> CGFloat {
        guard let from = order.firstIndex(of: token) else { return 0 }
        let height = rowHeight(of: token)
        let minTranslation = -CGFloat(from) * height
        let maxTranslation = CGFloat(order.count - 1 - from) * height
        return min(max(translation, minTranslation), maxTranslation)
    }

    /// Where the dragged row would land if released now.
    private func targetIndex(from: Int, token: String) -> Int {
        let steps = Int((dragTranslation / rowHeight(of: token)).rounded())
        return min(max(from + steps, 0), max(order.count - 1, 0))
    }

    /// Dragged row follows the finger; rows between its
    /// old and new slot shift one row-height out of the
    /// way so nothing overlaps.
    private func rowOffset(for token: String) -> CGFloat {
        guard let draggingToken,
              let from = order.firstIndex(of: draggingToken),
              let index = order.firstIndex(of: token)
        else { return 0 }
        if token == draggingToken { return dragTranslation }
        let target = targetIndex(from: from, token: draggingToken)
        let height = rowHeight(of: draggingToken)
        if from < target, index > from, index <= target {
            return -height
        }
        if target < from, index >= target, index < from {
            return height
        }
        return 0
    }

    private func commitDrag(of token: String) {
        guard let from = order.firstIndex(of: token) else {
            draggingToken = nil
            dragTranslation = 0
            return
        }
        let target = targetIndex(from: from, token: token)
        var newOrder = order
        if target != from {
            newOrder.move(
                fromOffsets: IndexSet(integer: from),
                toOffset: target > from ? target + 1 : target)
        }
        withAnimation(.spring(response: 0.3, dampingFraction: 0.85)) {
            order = newOrder
            draggingToken = nil
            dragTranslation = 0
        }
        if newOrder != settings.audioSourceOrder {
            settings.audioSourceOrder = newOrder
        }
    }

    @ViewBuilder
    private func row(for token: String) -> some View {
        if token == "builtin:kugouKuwo" {
            // Kugou and Kuwo share one switch and one slot
            // in the order; kugou is tried before kuwo.
            Toggle("酷狗/酷我音乐", isOn: Binding(
                get: {
                    settings.enabledAudioSourceIDs.contains(.kugou)
                        && settings.enabledAudioSourceIDs.contains(.kuwo)
                },
                set: { isEnabled in
                    if isEnabled {
                        settings.enabledAudioSourceIDs.insert(.kugou)
                        settings.enabledAudioSourceIDs.insert(.kuwo)
                    } else {
                        settings.enabledAudioSourceIDs.remove(.kugou)
                        settings.enabledAudioSourceIDs.remove(.kuwo)
                    }
                }
            ))
            .tint(.green)
            // While a row is being dragged, switches must
            // not flip under the dragging finger.
            .allowsHitTesting(draggingToken == nil)
        } else if token.hasPrefix("builtin:"),
                  let source = AudioSourceID(
                    rawValue: String(token.dropFirst("builtin:".count))) {
            // Locked sources: always on, but the row
            // still moves in the order. A disabled
            // Toggle also killed the row's drag, so
            // locked sources rebounded when dragged;
            // draw the switch instead and leave the row
            // itself fully interactive. Drawn a touch
            // larger and brighter than a stock toggle:
            // at stock size with dimmed colours it read
            // as a small, half-off switch next to the
            // real ones.
            HStack {
                Text(source.displayName)
                Spacer()
                ZStack(alignment: .trailing) {
                    Capsule()
                        .fill(Color.green.opacity(0.8))
                        .frame(width: 58, height: 35)
                    Circle()
                        .fill(Color(white: 0.92))
                        .frame(width: 31, height: 31)
                        .padding(.trailing, 2)
                }
                .accessibilityHidden(true)
            }
        } else if token.hasPrefix("plugin:"),
                  let plugin = pluginManager.plugin(
                    id: String(token.dropFirst("plugin:".count))) {
            Toggle(plugin.manifest.name, isOn: Binding(
                get: { plugin.isEnabled },
                set: { isEnabled in
                    pluginManager.setEnabled(
                        isEnabled, pluginID: plugin.id)
                    if isEnabled {
                        settings.enablePluginAudioSources = true
                    }
                }
            ))
            .tint(.green)
            .allowsHitTesting(draggingToken == nil)
        }
    }
}
