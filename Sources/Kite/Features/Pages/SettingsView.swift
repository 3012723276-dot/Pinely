import SwiftUI
#if os(macOS)
import Combine
#endif

struct SettingsView: View {
    @EnvironmentObject private var settings: SettingsManager
    @Environment(\.openDestination) private var openDestination
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    #if os(macOS)
    @State private var navigationPath: [SettingsPage] = []
    #else
    @State private var showOnboarding = false
    #endif

    private enum SettingsPage: Hashable {
        case storage
        #if os(macOS)
        case shortcuts
        #endif
    }

    var body: some View {
        #if os(macOS)
        NavigationStack(path: $navigationPath) { settingsForm }
            .toolbar {
                if !navigationPath.isEmpty {
                    ToolbarItem(placement: .navigation) {
                        Button {
                            _ = navigationPath.popLast()
                        } label: {
                            Label("返回", systemImage: "chevron.backward")
                        }
                        .labelStyle(.iconOnly)
                    }
                }
            }
            .background(SettingsWindowToolbar(onClose: { navigationPath.removeAll() }))
            .frame(width: 520, height: 620)
            .overlay(alignment: .top) { SettingsToastOverlay() }
        #else
        settingsForm
        #endif
    }

    private var settingsForm: some View {
        Form {
            #if os(iOS)
            Section("冬季下雪") {
                Toggle("冬季下雪", isOn: Binding(
                    get: { settings.winterSnowfall },
                    set: { newValue in
                        withAnimation {
                            settings.winterSnowfall = newValue
                        }
                    }
                ))
                    .tint(.green)
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                // 冬季下雪关时整栏收起，只留上面的冬季开关；
                // 横屏封面流开关同时被关（SettingsManager 里
                // 连带关闭），三个数值调节也不再显示。重新
                // 打开冬季开关时整栏展开，横屏封面流开关默认
                // 同时打开（可再手动关），三个数值调节回来。
                if settings.winterSnowfall {
                    Text("冬季特别版：界面持续满屏下雪，营造冬季氛围")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Toggle("横屏封面流下雪", isOn: $settings.winterSnowfallCoverFlow)
                        .tint(.green)
                    Text("横屏封面流状态下是否下雪")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Toggle("雪花随手机倾斜", isOn: $settings.winterSnowfallTilt)
                        .tint(.green)
                    Text("手机往左偏雪往左飘，往右偏雪往右飘，积雪也会跟着动")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    // 重力感应开关打开后才出来强度调节，
                    // 关掉就收起来。
                    if settings.winterSnowfallTilt {
                        snowfallSlider("重力感应强度", value: $settings.winterSnowfallTiltIntensity, range: SettingsManager.winterSnowfallTiltIntensityRange)
                    }
                    snowfallSlider("雪花大小", value: $settings.winterSnowfallSize, range: SettingsManager.winterSnowfallSizeRange)
                    snowfallSlider("雪花数量", value: $settings.winterSnowfallCount, range: SettingsManager.winterSnowfallCountRange)
                    snowfallSlider("雪花速度", value: $settings.winterSnowfallSpeed, range: SettingsManager.winterSnowfallSpeedRange)
                    Text("长按数值可手动编辑")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            #endif

            Section("播放") {
                Toggle("灰色歌曲解锁", isOn: $settings.enableUnblock)
                    .tint(.green)
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                Text("无版权或下架歌曲将从已启用音源中匹配播放")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                #if os(iOS)
                // Beta33: 常用音乐软件 replaces 播放源顺序.
                // Menu picker in the same shape as 语言 below
                // (checkmark on the current choice). Display
                // only: 我喜欢 opens on this platform and
                // 我的歌单 shows its section first; playback
                // order stays with 查看音源.
                Picker("常用音乐软件",
                       selection: $settings.commonMusicPlatform) {
                    ForEach([PlaybackSourceID.netease, .qqmusic,
                             .qishui]) { platform in
                        Text(platform.commonMusicDisplayName)
                            .tag(platform)
                            .foregroundStyle(
                                platform == settings.commonMusicPlatform
                                    ? .primary : .secondary)
                    }
                }
                .tint(.secondary)
                #endif
            }
            #if os(macOS)

            AutoMixSettingsSection()
            #endif

            if settings.enableUnblock {
                Section {
                    NavigationLink {
                        AudioSourcesView()
                    } label: {
                        Label("查看音源", systemImage: "waveform")
                    }
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                } header: {
                    Text("音源")
                }
            }

            Section("外观") {
                Picker("主题", selection: $settings.appearance) {
                    ForEach(AppAppearance.allCases) { appearance in
                        Text(appearance.displayName).tag(appearance)
                            .foregroundStyle(appearance == settings.appearance ? .primary : .secondary)
                    }
                }
                .tint(.secondary)
                .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                #if os(macOS)
                // macOS only renders two now-playing layouts — 黑胶 and the
                // regular page; the iOS 沉浸/简洁 options all fall back to the
                // regular page here, so offering four was misleading (#105).
                // Map any non-vinyl value onto 经典模式 so a stored default (e.g.
                // 沉浸模式) still shows a valid selection.
                Picker("播放页模式", selection: Binding(
                    get: { settings.nowPlayingMode == .vinyl ? .vinyl : .classic },
                    set: { settings.nowPlayingMode = $0 }
                )) {
                    Text(NowPlayingMode.vinyl.displayName).tag(NowPlayingMode.vinyl)
                        .foregroundStyle(settings.nowPlayingMode == .vinyl ? .primary : .secondary)
                    Text(NowPlayingMode.classic.displayName).tag(NowPlayingMode.classic)
                        .foregroundStyle(settings.nowPlayingMode == .vinyl ? .secondary : .primary)
                }
                .tint(.secondary)
                #else
                Picker("播放页模式", selection: $settings.nowPlayingMode) {
                    ForEach(NowPlayingMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                            .foregroundStyle(mode == settings.nowPlayingMode ? .primary : .secondary)
                    }
                }
                .tint(.secondary)
                #endif
                // Language row (beta2): sits between the player-page mode
                // picker and the artwork toggle. The trailing
                // value is the current language, shown in its own script;
                // the picker lists the current language first, then the
                // other two, with a checkmark on the current one (the
                // Picker's selection). Names are verbatim, never localized.
                Picker("语言", selection: Binding(
                    get: { settings.effectiveAppLanguage },
                    set: { settings.appLanguage = $0 }
                )) {
                    ForEach(settings.orderedAppLanguages) { language in
                        Text(verbatim: language.nativeName).tag(language)
                            .foregroundStyle(language == settings.effectiveAppLanguage ? .primary : .secondary)
                    }
                }
                .tint(.secondary)
                // Beta8: between 语言 and 点击封面打开专辑. On by
                // default; when on,「我的」shows the current
                // account's membership level badge by the nickname.
                #if os(iOS)
                Toggle("显示会员标识", isOn: $settings.showMembershipBadge)
                    .tint(.green)
                #endif
                Toggle("点击封面打开专辑", isOn: $settings.openAlbumOnArtworkClick)
                    .tint(.green)
                #if os(iOS)
                Toggle("锁屏歌词", isOn: $settings.lockScreenLyrics)
                    .tint(.green)
                Toggle("流光背景", isOn: $settings.fluidNowPlayingBackground)
                    .tint(.green)
                Text("播放页背景随封面颜色缓慢流动；低电量或减少动态效果时自动静止")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Toggle("横屏封面流", isOn: $settings.coverFlowEnabled)
                    .tint(.green)
                Text("iPhone 横屏时在资料库以封面流浏览歌单")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                #endif
                Toggle("显示歌词翻译", isOn: $settings.showLyricsTranslation)
                    .tint(.green)
                Toggle("逐字歌词（卡拉OK）", isOn: $settings.verbatimLyrics)
                    .tint(.green)
                Picker("日文歌词读音", selection: $settings.lyricsAnnotation) {
                    ForEach(LyricsAnnotation.allCases) { annotation in
                        Text(annotation.displayName).tag(annotation)
                            .foregroundStyle(annotation == settings.lyricsAnnotation ? .primary : .secondary)
                    }
                }
                .tint(.secondary)
                Text("罗马音在歌词上方另起一行，汉字读音把假名标在汉字正上方；缺少官方罗马音时自动生成读音")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Toggle("主界面环境色", isOn: $settings.showMainWindowAmbientBackground)
                    .tint(.green)
                if settings.showMainWindowAmbientBackground {
                    PercentSliderRow(
                        title: "背景色强度",
                        value: $settings.mainWindowAmbientBackgroundIntensity,
                        range: SettingsManager.mainWindowAmbientBackgroundIntensityRange
                    )
                    Text("长按数值可手动编辑")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                #if os(macOS)
                Toggle("桌面歌词", isOn: $settings.showDesktopLyrics)
                    .tint(.green)
                if settings.showDesktopLyrics {
                    Toggle("桌面歌词水平居中", isOn: $settings.desktopLyricsCentered)
                    .tint(.green)
                }
                Text("在屏幕上悬浮显示当前歌词，可拖动调整位置")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                #endif
            }


            Section("存储") {
                #if os(iOS)
                // 直达式链接，和插件/平台账号等行一致：
                // 值式 NavigationLink(value:) 的目的地
                // 注册在 Form 上，但设置页本身是被
                // navigationDestination(isPresented:) 推
                // 进来的，值式链接点了没反应（2026-12-28
                // 反馈存储空间点了没用）。macOS 仍走
                // 路径式导航（工具栏返回靠它）。
                NavigationLink {
                    StorageSpaceView {
                        dismiss()
                        openDestination(.downloaded)
                    }
                } label: {
                    Label("存储空间", systemImage: "internaldrive")
                }
                .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                #else
                NavigationLink(value: SettingsPage.storage) {
                    Label("存储空间", systemImage: "internaldrive")
                }
                .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                #endif
            }

            #if os(macOS)
            Section("通用") {
                NavigationLink(value: SettingsPage.shortcuts) {
                    Label("快捷键", systemImage: "keyboard")
                }
            }
            #endif

            SyncSettingsSection()


            Section("更新") {
                Toggle("启动时自动检查更新", isOn: $settings.autoCheckUpdates)
                    .tint(.green)
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                Text("关闭后启动不再自动弹出更新提示，仍可手动检查更新")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            #if os(iOS)
            Section("通用") {
                Button {
                    showOnboarding = true
                } label: {
                    Label("新手引导", systemImage: "hand.wave")
                }
                .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                NavigationLink {
                    PluginsView()
                } label: {
                    Label("插件", systemImage: "puzzlepiece.extension")
                }
                NavigationLink {
                    PlatformAccountsView()
                } label: {
                    Label("平台账号", systemImage: "person.2.fill")
                }
            }
            #endif

            Section("关于") {
                LabeledContent("Pinely", value: appVersion)
                    .snowLandingSurface(grainYOffset: -11, topOffset: -11, fullWidthCard: true)
                #if os(iOS)
                NavigationLink {
                    AboutView()
                } label: {
                    Label("关于 Pinely", systemImage: "info.circle")
                }
                NavigationLink {
                    RunLogView()
                } label: {
                    Label("运行日志", systemImage: "list.bullet.rectangle")
                }
                NavigationLink {
                    ChangelogView()
                } label: {
                    Label("更新日志", systemImage: "doc.text")
                }
                #endif
                #if os(iOS)
                Button {
                    IOSUpdater.shared.check(interactive: true)
                } label: {
                    Label("检查更新", systemImage: "arrow.triangle.2.circlepath")
                }
                Text("装有 TrollStore（巨魔）可在应用内一键自动安装；否则可下载 IPA 用侧载工具重装（登录状态与设置保留）")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                #endif
            }

            Section("联系作者") {
                // No leading icons in this section. The three link rows are
                // plain-style buttons so they render in primary /
                // secondary colors instead of the app's red accent color
                // that a default Button would use.
                // Every row also has a long-press menu that copies the
                // contact value on the right; tapping the first three rows
                // still opens their link / mail app.
                Button {
                    if let url = URL(string: "https://t.me/Kite_090127") {
                        openURL(url)
                    }
                } label: {
                    HStack {
                        Text("Telegram")
                        Spacer()
                        Text("t.me/Kite_090127")
                            .foregroundStyle(.secondary)
                    }
                }
                .buttonStyle(.plain)
                .tint(.secondary)
                .contextMenu {
                    Button("复制") {
                        Platform.copyToPasteboard(string: "t.me/Kite_090127")
                    }
                }
                Button {
                    if let url = URL(string: "https://x.com/kite_090127?s=11") {
                        openURL(url)
                    }
                } label: {
                    HStack {
                        Text("Twitter")
                        Spacer()
                        Text("x.com/kite_090127")
                            .foregroundStyle(.secondary)
                    }
                }
                .buttonStyle(.plain)
                .tint(.secondary)
                .contextMenu {
                    Button("复制") {
                        Platform.copyToPasteboard(string: "x.com/kite_090127")
                    }
                }
                Button {
                    if let url = URL(string: "mailto:kite090127@gmail.com") {
                        openURL(url)
                    }
                } label: {
                    HStack {
                        Text("Email")
                        Spacer()
                        Text("kite090127@gmail.com")
                            .foregroundStyle(.secondary)
                    }
                }
                .buttonStyle(.plain)
                // The email address is data-detected as a link by the system
                // and a link's color comes from tint, not from the Text's
                // foregroundStyle — that is why this value stayed red in
                // beta3 while the other rows turned gray. Pin the tint to
                // secondary so the detected link matches the other rows.
                .tint(.secondary)
                .contextMenu {
                    Button("复制") {
                        Platform.copyToPasteboard(string: "kite090127@gmail.com")
                    }
                }
                #if os(iOS)
                NavigationLink {
                    BugReportView()
                } label: {
                    HStack {
                        Text("反馈 Bug")
                        Spacer()
                    }
                }
                .buttonStyle(.plain)
                NavigationLink {
                    SupportAuthorView()
                } label: {
                    HStack {
                        Text("支持 / 赞赏")
                        Spacer()
                    }
                }
                .buttonStyle(.plain)
                #endif
            }
        }
        .formStyle(.grouped)
        .navigationDestination(for: SettingsPage.self) { page in
            Group {
                switch page {
                case .storage:
                    StorageSpaceView {
                        #if os(iOS)
                        dismiss()
                        #endif
                        openDestination(.downloaded)
                    }
                #if os(macOS)
                case .shortcuts:
                    ShortcutSettingsView()
                #endif
                }
            }
            #if os(macOS)
            .navigationBarBackButtonHidden()
            .toolbar(removing: .title)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    switch page {
                    case .storage: Text("存储空间").font(.headline)
                    case .shortcuts: Text("快捷键").font(.headline)
                    }
                }
            }
            #endif
        }
        #if os(iOS)
        .sheet(isPresented: $showOnboarding) {
            OnboardingView()
                .environmentObject(settings)
                .sheetSnowfall()
        }
        #endif
    }

    #if os(iOS)
    private func snowfallSlider(
        _ title: LocalizedStringKey,
        value: Binding<Double>,
        range: ClosedRange<Double>
    ) -> some View {
        PercentSliderRow(title: title, value: value, range: range)
    }
    #endif

    private struct PercentSliderRow: View {
        let title: LocalizedStringKey
        @Binding var value: Double
        let range: ClosedRange<Double>
        @State private var isEditingValue = false
        @State private var editText = ""

        var body: some View {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(title)
                    Spacer()
                    Text("\(Int((value * 100).rounded()))%")
                        .foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
                .onLongPressGesture {
                    editText = "\(Int((value * 100).rounded()))"
                    isEditingValue = true
                }
                Slider(value: $value, in: range, step: 0.01)
                    .tint(.primary)
                HStack {
                    Text("\(Int(range.lowerBound * 100))%")
                    Spacer()
                    Text("\(Int(range.upperBound * 100))%")
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
            .alert(title, isPresented: $isEditingValue) {
                #if os(iOS)
                TextField("\(Int(range.lowerBound * 100))–\(Int(range.upperBound * 100))", text: $editText)
                    .keyboardType(.numberPad)
                #else
                TextField("\(Int(range.lowerBound * 100))–\(Int(range.upperBound * 100))", text: $editText)
                #endif
                Button("取消", role: .cancel) {}
                Button("保存") { commitEdit() }
            } message: {
                Text("输入百分比数值")
            }
        }

        private func commitEdit() {
            let cleaned = editText
                .trimmingCharacters(in: .whitespacesAndNewlines)
                .replacingOccurrences(of: "%", with: "")
            guard let percent = Double(cleaned) else { return }
            let clamped = min(max(percent, range.lowerBound * 100),
                              range.upperBound * 100)
            value = clamped.rounded() / 100
        }
    }

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "dev"
    }

}

#if os(macOS)
private struct SettingsToastOverlay: View {
    @ObservedObject private var toasts = ToastCenter.shared

    var body: some View {
        Group {
            if let toast = toasts.current {
                ToastView(toast: toast)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .padding(.top, 12)
                    .accessibilityAddTraits(.updatesFrequently)
            }
        }
        .animation(.spring(duration: 0.3), value: toasts.current)
        .allowsHitTesting(false)
    }
}

/// Keep navigation and the title in the native, compact titlebar toolbar.
/// Settings scenes retain their view state when closed, so reset the path here.
struct SettingsWindowToolbar: NSViewRepresentable {
    let onClose: () -> Void

    func makeNSView(context: Context) -> ToolbarHost {
        let view = ToolbarHost()
        view.onClose = onClose
        return view
    }

    func updateNSView(_ nsView: ToolbarHost, context: Context) {
        nsView.onClose = onClose
        nsView.updateToolbar()
    }

    final class ToolbarHost: NSView {
        var onClose: () -> Void = {}
        private var closeObserver: AnyCancellable?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            closeObserver = window.map { window in
                NotificationCenter.default.publisher(for: NSWindow.willCloseNotification, object: window)
                    .sink { [weak self] _ in self?.onClose() }
            }
            updateToolbar()
        }

        func updateToolbar() {
            guard let window, window.toolbarStyle != .unifiedCompact else { return }
            DispatchQueue.main.async { [weak self] in
                guard let window = self?.window, window.toolbarStyle != .unifiedCompact else { return }
                window.toolbarStyle = .unifiedCompact
            }
        }
    }
}
#endif
