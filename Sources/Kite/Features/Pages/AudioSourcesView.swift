import SwiftUI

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

    var body: some View {
        Form {
            Section {
                ForEach(order, id: \.self) { token in
                    row(for: token)
                        .moveDisabled(false)
                        // Static snow here: the melting
                        // TimelineView ticking every second
                        // on a movable row interrupts the
                        // drag reorder (row rebounds).
                        .settledSnow(seed: "audio-sources",
                                     enabled: token == order.first,
                                     animated: false)
                }
                .onMove { offsets, destination in
                    var newOrder = order
                    newOrder.move(
                        fromOffsets: offsets,
                        toOffset: destination)
                    order = newOrder
                    settings.audioSourceOrder = newOrder
                }
                Text("QQ音乐、汽水音乐与 pyncmd 音源固定开启、不能关，但可以排序；取链失败时按上面排的顺序依次找替代链接")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .moveDisabled(true)
                Text("pyncmd 是补网易云会员歌曲的：没开通网易云会员时靠它才能听会员歌，所以锁定开启、不能关")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .moveDisabled(true)
                Text("导入的插件音源会自动同步到这里，可以开关和排序")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .moveDisabled(true)
                Text("因版权问题，部分歌曲目前暂不支持播放，建议从云端导入")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .moveDisabled(true)
            } header: {
                VStack(alignment: .leading, spacing: 4) {
                    Text("音源")
                    Text("长按拖动可以排序：遇到灰度歌曲时，会按这里排的顺序依次试每个音源能不能播放，排越前越先试")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .textCase(nil)
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle("查看音源")
        .onAppear { order = settings.audioSourceOrder }
        .onChange(of: settings.audioSourceOrder) { newValue in
            // Adopt outside changes (plugin installed or
            // removed syncing the list); our own drag
            // writes the same set, so it is ignored here
            // and cannot snap the rows back.
            if Set(newValue) != Set(order) {
                order = newValue
            }
        }
        #if os(iOS)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                EditButton()
            }
        }
        #endif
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
        } else if token.hasPrefix("builtin:"),
                  let source = AudioSourceID(
                    rawValue: String(token.dropFirst("builtin:".count))) {
            // Locked sources: always on, but the row
            // still moves in the order. A disabled
            // Toggle also killed the row's drag, so
            // locked sources rebounded when dragged;
            // draw the dimmed switch instead and leave
            // the row itself fully interactive.
            HStack {
                Text(source.displayName)
                Spacer()
                ZStack(alignment: .trailing) {
                    Capsule()
                        .fill(Color.green.opacity(0.55))
                        .frame(width: 51, height: 31)
                    Circle()
                        .fill(Color(white: 0.75))
                        .frame(width: 27, height: 27)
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
        }
    }
}
