import SwiftUI
#if os(iOS)
import CoreImage
import UIKit
import WebKit
#endif

/// 登录音乐账号 — one entry for every platform account (iOS).
/// NetEase reuses the existing `LoginSheet` (QR + SMS), QQ Music uses
/// the ptlogin QR flow, and 汽水音乐 signs in through its web page
/// (Douyin account) since it has no public QR API.
struct LoginCenterView: View {
    @EnvironmentObject private var account: AccountStore
    @ObservedObject private var platformAccounts = PlatformAccountStore.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink {
                        LoginSheet()
                    } label: {
                        row(icon: "music.note",
                            title: "网易云音乐",
                            subtitle: neteaseSubtitle)
                    }
                    NavigationLink {
                        QQQRLoginView()
                    } label: {
                        row(icon: "q.circle.fill",
                            title: "QQ音乐",
                            subtitle: qqSubtitle)
                    }
                    #if os(iOS)
                    NavigationLink {
                        QishuiLoginView()
                    } label: {
                        row(icon: "drop.fill",
                            title: "汽水音乐",
                            subtitle: qishuiSubtitle)
                    }
                    #endif
                } footer: {
                    Text("登录态只保存在本机钥匙串，不会上传，也不会提供给插件")
                }
            }
            .navigationTitle("登录音乐账号")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
    }

    private var neteaseSubtitle: LocalizedStringKey {
        if account.isLoggedIn, let profile = account.profile {
            return "已登录 · \(profile.nickname)"
        }
        return "扫码或手机验证码登录"
    }

    private var qqSubtitle: LocalizedStringKey {
        if platformAccounts.hasQQCookie {
            if let uin = platformAccounts.qqUin {
                return "已登录 · QQ号 \(uin)"
            }
            return "已登录"
        }
        return "使用 QQ 或微信扫码登录"
    }

    private var qishuiSubtitle: LocalizedStringKey {
        guard platformAccounts.hasQishuiCookie else {
            return "汽水扫码登录"
        }
        // Car-OAuth-only login (luna_* without sessionid) cannot
        // sync 我喜欢/歌单 — pc/me answers 1000016 — so say so
        // instead of a plain 已登录. Beta27 PC scan replaces it.
        let fields = PlatformAccountStore.cookieFields(
            PlatformAccountStore.storedQishuiCookie ?? "")
        if fields["sessionid"] == nil, fields["sessionid_ss"] == nil {
            return "已登录（旧车机登录，请用汽水扫码重新登录）"
        }
        return "已登录"
    }

    private func row(icon: String, title: LocalizedStringKey,
                     subtitle: LocalizedStringKey) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 26))
                .foregroundStyle(Theme.updateBlue)
                .frame(width: 34)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.headline)
                    .foregroundStyle(.primary)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - QQ Music QR login

struct QQQRLoginView: View {
    private enum Phase: Equatable {
        case loading
        case waiting
        case scanned(String?)
        case expired
        case exchanging
        case success
        case failed(String)
    }

    @ObservedObject private var platformAccounts = PlatformAccountStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var phase: Phase = .loading
    @State private var qrImage: PlatformImage?
    @State private var pollTask: Task<Void, Never>?
    @State private var channel: Channel = .qq

    private enum Channel: String, CaseIterable {
        case qq, wechat
        var title: LocalizedStringKey {
            self == .qq ? "QQ扫码" : "微信扫码"
        }
        var appName: String { self == .qq ? "QQ" : "微信" }
    }

    var body: some View {
        VStack(spacing: 20) {
            Picker("登录方式", selection: $channel) {
                ForEach(Channel.allCases, id: \.self) { item in
                    Text(item.title).tag(item)
                }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 24)
            .onChange(of: channel) { _ in start() }

            Text(channel == .qq
                 ? "使用 QQ 扫码登录 QQ音乐"
                 : "使用微信扫码登录 QQ音乐")
                .font(.system(size: 13))
                .foregroundStyle(.secondary)

            ZStack {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(.white)
                    .frame(width: 208, height: 208)
                    .shadow(color: .black.opacity(0.12), radius: 12, y: 4)

                if let qrImage {
                    Image(platformImage: qrImage)
                        .resizable()
                        .interpolation(.none)
                        .frame(width: 180, height: 180)
                        .blur(radius: overlayVisible ? 3 : 0)
                } else {
                    ProgressView()
                }

                if overlayVisible {
                    VStack(spacing: 10) {
                        switch phase {
                        case .expired:
                            Image(systemName: "arrow.clockwise.circle.fill")
                                .font(.system(size: 34))
                                .foregroundStyle(Theme.specifiedBlue)
                            Text("二维码已失效")
                                .font(.system(size: 12, weight: .medium))
                            Button("刷新") { start() }
                                .buttonStyle(.borderedProminent)
                                .tint(Theme.specifiedBlue)
                                .controlSize(.small)
                        case .scanned(let nickname):
                            Image(systemName: "checkmark.circle.fill")
                                .font(.system(size: 34))
                                .foregroundStyle(.green)
                            Text("已扫码")
                                .font(.system(size: 13, weight: .semibold))
                            if let nickname {
                                Text("\(nickname)，请在 \(channel.appName) 上确认")
                                    .font(.system(size: 11))
                                    .foregroundStyle(.secondary)
                            } else {
                                Text("请在 \(channel.appName) 上确认")
                                    .font(.system(size: 11))
                                    .foregroundStyle(.secondary)
                            }
                        default:
                            EmptyView()
                        }
                    }
                    .padding(12)
                    .background(.regularMaterial,
                                in: RoundedRectangle(cornerRadius: 10,
                                                     style: .continuous))
                }
            }

            Group {
                switch phase {
                case .loading:
                    Text("正在获取二维码…")
                case .waiting:
                    Text("打开 \(channel.appName)，扫一扫登录")
                case .scanned:
                    Text("等待 \(channel.appName) 确认…")
                case .expired:
                    Text("二维码已失效，请刷新")
                case .exchanging:
                    Text("正在完成登录…")
                case .success:
                    Text("登录成功！")
                case .failed(let message):
                    VStack(spacing: 10) {
                        Text(message).foregroundStyle(.red)
                        Button { start() } label: {
                            Text("重试")
                                .foregroundStyle(Theme.accent)
                        }
                        .buttonStyle(.borderedProminent)
                            .tint(Theme.specifiedBlue)
                            .controlSize(.small)
                    }
                }
            }
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 24)

            #if os(iOS)
            Text("只有一台设备？截图二维码，到 \(channel.appName) 的扫一扫里选择相册识别，然后回到这里即可")
                .font(.system(size: 11))
                .foregroundStyle(.tertiary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)
            #endif

            Spacer()
        }
        .padding(.top, 24)
        .navigationTitle("QQ音乐扫码登录")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .onAppear { start() }
        .onDisappear { pollTask?.cancel() }
    }

    private var overlayVisible: Bool {
        switch phase {
        case .expired, .scanned: return true
        default: return false
        }
    }

    private func start() {
        pollTask?.cancel()
        phase = .loading
        qrImage = nil
        pollTask = Task {
            let client = QQQRLoginClient()
            do {
                if channel == .wechat {
                    try await runWeChat(client)
                    return
                }
                let (data, qrsig) = try await client.fetchQRCode()
                guard !Task.isCancelled else { return }
                qrImage = PlatformImage(data: data)
                phase = .waiting

                var consecutiveErrors = 0
                while !Task.isCancelled {
                    try await Task.sleep(for: .seconds(2))
                    let status: QQQRLoginClient.PollStatus
                    do {
                        status = try await client.poll(qrsig: qrsig)
                        consecutiveErrors = 0
                    } catch {
                        consecutiveErrors += 1
                        if consecutiveErrors >= 10 { throw error }
                        continue
                    }
                    switch status {
                    case .waiting:
                        if case .waiting = phase {} else { phase = .waiting }
                    case .scanned(let nickname):
                        phase = .scanned(nickname)
                    case .expired:
                        phase = .expired
                        return
                    case .failed(let message):
                        phase = .failed(message)
                        return
                    case .success(let jumpURL, _):
                        phase = .exchanging
                        let cookie = try await client.exchangeCookie(
                            jumpURL: jumpURL)
                        // Cancelled (left the page / switched
                        // channel) while exchanging: the old
                        // flow must not save or activate.
                        guard !Task.isCancelled else { return }
                        try platformAccounts.saveQQCookie(cookie)
                        phase = .success
                        try? await Task.sleep(for: .seconds(0.8))
                        dismiss()
                        return
                    }
                }
            } catch {
                if !Task.isCancelled {
                    phase = .failed(error.localizedDescription)
                }
            }
        }
    }

    private func runWeChat(_ client: QQQRLoginClient) async throws {
        let (data, uuid) = try await client.fetchWeChatQRCode()
        guard !Task.isCancelled else { return }
        qrImage = PlatformImage(data: data)
        phase = .waiting
        var consecutiveErrors = 0
        while !Task.isCancelled {
            try await Task.sleep(for: .seconds(2))
            let status: QQQRLoginClient.WeChatPollStatus
            do {
                status = try await client.pollWeChat(uuid: uuid)
                consecutiveErrors = 0
            } catch {
                consecutiveErrors += 1
                if consecutiveErrors >= 10 { throw error }
                continue
            }
            switch status {
            case .waiting:
                if case .waiting = phase {} else { phase = .waiting }
            case .scanned:
                phase = .scanned(nil)
            case .expired, .refused:
                phase = .expired
                return
            case .confirmed(let code):
                phase = .exchanging
                let cookie = try await client.exchangeWeChatCode(code)
                guard !Task.isCancelled else { return }
                try platformAccounts.saveQQCookie(cookie)
                phase = .success
                try? await Task.sleep(for: .seconds(0.8))
                dismiss()
                return
            }
        }
    }
}

// MARK: - 汽水音乐 sign-in (iOS)

#if os(iOS)
/// Soda sign-in. Beta31: 汽水扫码 is the PC client QR done
/// inside an isolated WKWebView running the official
/// security SDK (ttwid + bdms), because manual HTTP
/// polling answered error_code=7 after every scan
/// (Beta27-30). The QR encodes scan_login with the
/// qrcode_index_url token; polling inside the page uses
/// the response token. Beta32: 网页登录 removed —
/// PC scan is the only 汽水 sign-in.
///
/// 2046 (extra security verification), ported from the
/// Android SodaPcLogin rework (2027-01-02): the page
/// retains biz_params, expands the decision via
/// /passport/safe/pack_verify_ways_data/ when needed,
/// loads decision.url as the official ucWebSecondVerify
/// component script (bundled React 17 UMD, single
/// options object + verifyFinishCallback) and this view
/// expands the login WebView fullscreen while it renders.
/// Verified (or 已完成验证 after the pack url/schema
/// fallback — official verify page in a second WebView
/// sharing the data store, or an sslocal/app deep link
/// handed to the official app) resends check_qrconnect /
/// get_qrcode on the same token with biz_params +
/// isResend=true; polling pauses while verification is
/// open and the QR deadline extends. No third-party
/// signer, no cookie leaves the device, tickets never
/// reach the run log.
struct QishuiLoginView: View {
    @ObservedObject private var platformAccounts = PlatformAccountStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var saveError: String?
    @State private var qrImage: UIImage?
    @State private var qrSessionID = UUID()
    @State private var loginGeneration = 0
    @State private var pcDevice: SodaMusicClient.PCDevice?
    @State private var qrStatus = ""
    /// Beta18: risk-block / polling-failure status renders
    /// red and semibold — a plain secondary caption was how
    ///「扫了没反应」stayed invisible.
    @State private var qrStatusIsError = false
    @State private var finished = false
    /// Set when the page goes away: a late confirmation from
    /// the dismantled web view must not save/activate.
    @State private var cancelled = false
    /// One isolated login session per QR: owns the
    /// non-persistent data store (shared with the 2046
    /// verify page) and the login WebView handle used to
    /// signal verification completion back into the page.
    @State private var session = SodaPCLoginSession()
    /// 2046 component rendering inside the login WebView:
    /// expand it from hidden to a fullscreen verify surface.
    @State private var challengeVisible = false
    /// 2046 pack verify page, shown instead of the QR box
    /// while polling pauses behind it.
    @State private var challengeURL: URL?
    /// True when challengeURL came from the pack flow,
    /// whose page installed __pinelyVerifyDone and must be
    /// signalled; the terminal challenge2046 verifyUrl
    /// fallback has no such handler.
    @State private var challengeURLNeedsSignal = false
    /// 2046 deep link handed to the official app: prompt
    /// 已完成验证 once the user comes back.
    @State private var challengeDeepLink = false
    /// Terminal 2046: offer 清隔离并换新PC设备重试.
    @State private var challenge2046 = false

    var body: some View {
        let currentSession = session
        return ZStack {
            // Isolated SDK web view driving the PC QR flow;
            // native UI renders the QR it posts. Full-size
            // behind the native UI (a 1x1 frame gave bdms a
            // 1x1 viewport fingerprint); when the 2046
            // component renders in-page, the same WebView
            // comes to the front opaque and fullscreen.
            if let pcDevice {
                SodaPCLoginWebView(
                    device: pcDevice,
                    session: session,
                    onQR: { url in
                        guard session === currentSession else { return }
                        qrImage = Self.qrImage(for: url)
                        qrStatus = ""
                        qrStatusIsError = false
                        challenge2046 = false
                        challengeURL = nil
                        challengeURLNeedsSignal = false
                        challengeDeepLink = false
                        challengeVisible = false
                        RunLogStore.shared.log(
                            "汽水PC客户端二维码已生成（官方安全SDK会话）",
                            category: "qishui")
                    },
                    onStatus: { text, isError in
                        guard session === currentSession else { return }
                        qrStatus = text
                        qrStatusIsError = isError
                    },
                    onConfirmed: { header in
                        guard session === currentSession else { return }
                        guard !finished, !cancelled else { return }
                        finished = true
                        challengeVisible = false
                        challengeURL = nil
                        challengeDeepLink = false
                        qrStatus = String(localized:
                            "已确认，正在保存登录态…")
                        RunLogStore.shared.log(
                            "汽水PC客户端扫码已确认，登录态已保存",
                            category: "qishui")
                        do {
                            try saveMerged(header)
                            dismiss()
                        } catch {
                            finished = false
                            saveError = String(localized:
                                "扫码成功但保存登录态失败，请刷新二维码重试")
                        }
                    },
                    onError: { message in
                        guard session === currentSession else { return }
                        qrStatusIsError = true
                        qrStatus = message
                        challengeVisible = false
                        RunLogStore.shared.log(
                            message, level: .warning,
                            category: "qishui")
                    },
                    onChallengeVisible: {
                        challengeVisible = true
                        challenge2046 = true
                    },
                    onChallengeHidden: {
                        challengeVisible = false
                    },
                    onChallengeURL: { url in
                        // Pack official verify page; polling
                        // pauses in-page until 已完成验证
                        // signals the resend.
                        challenge2046 = true
                        challengeVisible = false
                        challengeDeepLink = false
                        challengeURLNeedsSignal = true
                        challengeURL = url
                        qrStatus = String(localized:
                            "请完成下方安全验证，完成后点「已完成验证」")
                        qrStatusIsError = false
                    },
                    onChallengeDeepLink: { opened in
                        challenge2046 = true
                        challengeVisible = false
                        challengeURL = nil
                        challengeURLNeedsSignal = false
                        challengeDeepLink = true
                        qrStatus = opened
                            ? String(localized:
                                "已打开官方 App 验证，完成后回到这里点「已完成验证」")
                            : String(localized:
                                "请在汽水音乐 App 里完成安全验证，完成后回到这里点「已完成验证」")
                        qrStatusIsError = false
                    },
                    onChallenge2046: { stage, verifyURL in
                        challengeVisible = false
                        challenge2046 = true
                        challengeDeepLink = false
                        challengeURLNeedsSignal = false
                        challengeURL = verifyURL
                        qrStatusIsError = true
                        qrStatus = verifyURL != nil
                            ? String(localized:
                                "请完成下方安全验证，完成后点「已完成验证」")
                            : SodaVerifyURLPolicy
                                .challenge2046Message(stage: stage)
                    })
                .id(qrSessionID)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .opacity(challengeVisible ? 1 : 0.01)
                .zIndex(challengeVisible ? 2 : 0)
                .allowsHitTesting(challengeVisible)
            }
            VStack(spacing: 0) {
                Spacer()
                if let challengeURL {
                    // Challenge page replaces the QR box;
                    // polling is paused behind it.
                    SodaChallengeWebView(
                        url: challengeURL,
                        dataStore: session.dataStore,
                        onDone: {
                            if challengeURLNeedsSignal {
                                signalVerifyDone {
                                    self.challengeURL = nil
                                    challengeURLNeedsSignal = false
                                    qrStatus = String(localized:
                                        "验证完成，正在继续登录…")
                                    qrStatusIsError = false
                                }
                            } else {
                                self.challengeURL = nil
                                qrStatus = String(localized:
                                    "验证完成，正在继续登录…")
                                qrStatusIsError = false
                            }
                        },
                        onBlocked: {
                            // Verify page tried to leave the
                            // allowlist: reset the in-page
                            // state so the next 2046 re-packs
                            // a fresh ticket.
                            session.resetVerify()
                            self.challengeURL = nil
                            challengeURLNeedsSignal = false
                            qrStatusIsError = true
                            qrStatus = String(localized:
                                "验证页跳到了不允许的地址，已拦截。请点「清隔离并换新PC设备重试」")
                        })
                } else if let qrImage {
                    Image(uiImage: qrImage)
                        .resizable()
                        .interpolation(.none)
                        .frame(width: 220, height: 220)
                        .padding(12)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                } else {
                    ProgressView()
                        .frame(width: 220, height: 220)
                }
                Text("汽水扫码：请自备两台设备，用另一台设备的汽水音乐 App 扫码（PC客户端登录，播放和歌单同步都靠它）。")
                    .font(.subheadline)
                    .multilineTextAlignment(.center)
                    .padding(.top, 16)
                    .padding(.horizontal, 32)
                if !qrStatus.isEmpty {
                    Text(qrStatus)
                        .font(qrStatusIsError
                              ? .subheadline.weight(.semibold)
                              : .caption)
                        .foregroundStyle(qrStatusIsError
                                         ? Color.red : Color.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.top, 8)
                        .padding(.horizontal, 32)
                }
                if challengeDeepLink {
                    Button("已完成验证") {
                        signalVerifyDone {
                            challengeDeepLink = false
                            qrStatus = String(localized:
                                "验证完成，正在继续登录…")
                            qrStatusIsError = false
                        }
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Theme.specifiedBlue)
                    .padding(.top, 16)
                }
                if challenge2046 {
                    // 2046 retry: fresh isolation (every
                    // restart builds a new non-persistent
                    // store) PLUS a newly registered PC
                    // device, in case the challenge is bound
                    // to the persisted device_id. Plain
                    // refresh keeps the device.
                    Button("清隔离并换新PC设备重试") {
                        Task { await startPCLogin(resetDevice: true) }
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Theme.specifiedBlue)
                    .padding(.top, 16)
                }
                Button("刷新二维码") { Task { await startPCLogin() } }
                    .foregroundStyle(Theme.specifiedBlue)
                    .padding(.top, 16)
                Spacer()
                if let saveError {
                    Text(saveError)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .opacity(challengeVisible ? 0 : 1)
            .zIndex(1)
            if challengeVisible {
                VStack {
                    HStack {
                        Spacer()
                        Button("取消验证") {
                            session.cancelVerify()
                            challengeVisible = false
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.specifiedBlue)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .background(.regularMaterial,
                                    in: Capsule())
                    }
                    Spacer()
                }
                .padding(8)
                .zIndex(3)
            }
        }
        .navigationTitle("汽水音乐登录")
        .navigationBarTitleDisplayMode(.inline)
        .task { await startPCLogin() }
        .onDisappear { cancelled = true }
    }

    /// Signals manual verification completion into the
    /// polling page and only treats it as done when the
    /// page accepts: __pinelyVerifyDone returns true for
    /// this round's open page/deep link, "already-done"
    /// for a repeat tap, false for a stale/premature tap.
    /// Real completion is still detected server-side by
    /// the poll (still-2046 resets + re-packs).
    private func signalVerifyDone(onAccepted: @escaping () -> Void) {
        session.signalVerifyDone { accepted in
            if accepted {
                onAccepted()
            } else {
                qrStatusIsError = true
                qrStatus = String(localized:
                    "验证还没打开或已过期，请等验证页出现后再点，或刷新二维码重试")
            }
        }
    }

    /// Saves a fresh login header. Merging over the stored
    /// cookie happens ONLY for the same account (matched by
    /// uid_tt): carrying the previous account's luna_* car
    /// credential — ticket, cert and guard private key —
    /// into a new account's slot made the new login inherit
    /// (and sign as) the old account. A different account
    /// starts from its own header alone; if it later needs
    /// car fields it must earn its own via its own login.
    /// Same-account lookup checks every saved slot, not just
    /// the active one, so re-logging a non-active account
    /// still keeps its own luna_* fields.
    private func saveMerged(_ header: String) throws {
        let newFields = PlatformAccountStore.cookieFields(header)
        let newID = PlatformAccountStore.qishuiAccountID(header)
        let sameSlot = PlatformAccountStore.qishuiAccounts()
            .first { $0.id == newID }
        let merged = PlatformAccountStore.mergedQishuiCookie(
            existing: sameSlot?.cookie ?? "",
            refreshed: newFields)
        try platformAccounts.saveQishuiCookie(merged)
    }

    private func startPCLogin(resetDevice: Bool = false) async {
        loginGeneration += 1
        let generation = loginGeneration
        cancelled = false
        qrStatus = ""
        qrStatusIsError = false
        saveError = nil
        finished = false
        qrImage = nil
        pcDevice = nil
        challengeVisible = false
        challengeURL = nil
        challengeURLNeedsSignal = false
        challengeDeepLink = false
        challenge2046 = false
        // Fresh isolation per QR so a previous account's
        // session can never be harvested as this login's.
        session = SodaPCLoginSession()
        qrSessionID = UUID()
        do {
            let device = try await SodaMusicClient.pcDevice(
                forceNew: resetDevice)
            guard generation == loginGeneration,
                  !cancelled else { return }
            pcDevice = device
        } catch {
            guard generation == loginGeneration else { return }
            qrStatusIsError = true
            qrStatus = String(localized:
                "二维码获取失败，点刷新重试")
            RunLogStore.shared.log(
                "汽水PC客户端设备注册失败："
                + error.localizedDescription,
                level: .warning, category: "qishui")
        }
    }

    /// Renders the scan_login URL the SDK page posts.
    private static func qrImage(for url: URL) -> UIImage? {
        let filter = CIFilter(name: "CIQRCodeGenerator")
        filter?.setValue(Data(url.absoluteString.utf8),
                         forKey: "inputMessage")
        filter?.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter?.outputImage else { return nil }
        let scaled = output.transformed(
            by: CGAffineTransform(scaleX: 12, y: 12))
        guard let cg = CIContext().createCGImage(
            scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// Handle for one isolated PC-login session: the
/// non-persistent data store both WebViews share and the
/// login WebView itself, for signalling 2046 completion
/// back into the polling page.
private final class SodaPCLoginSession {
    let dataStore = WKWebsiteDataStore.nonPersistent()
    weak var webView: WKWebView?

    func signalVerifyDone(completion: @escaping (Bool) -> Void) {
        guard let webView else {
            completion(false)
            return
        }
        webView.evaluateJavaScript(
            "window.__pinelyVerifyDone && "
            + "window.__pinelyVerifyDone()") { result, _ in
            let accepted = (result as? Bool) == true
                || (result as? String) == "already-done"
            completion(accepted)
        }
    }

    func cancelVerify() {
        webView?.evaluateJavaScript(
            "window.__pinelyVerifyCancel && "
            + "window.__pinelyVerifyCancel()",
            completionHandler: nil)
    }

    func resetVerify() {
        webView?.evaluateJavaScript(
            "window.__pinelyVerifyReset && "
            + "window.__pinelyVerifyReset()",
            completionHandler: nil)
    }
}

/// 2046 URL policy, ported from Android SodaPcLoginHelper:
/// server-controlled verify URLs/deep links are only ever
/// opened after native re-validation, and log lines carry
/// scheme + host + redacted path only (tickets hide in
/// query, fragment, userinfo and path segments).
private enum SodaVerifyURLPolicy {
    static let verifyProxyHosts: Set<String> = [
        "auth.zijieapi.com", "verify.zijieapi.com",
        "verify.snssdk.com", "rmc.bytedance.com",
        "mssdk.bytedance.com", "bff-pc.qishui.com",
    ]

    private static let staticAssetExtensions = [
        ".js", ".mjs", ".css", ".json", ".map", ".png", ".jpg",
        ".jpeg", ".gif", ".svg", ".webp", ".ico", ".woff",
        ".woff2", ".ttf",
    ]

    private static let verifyHostSuffixes = [
        "douyin.com", "qishui.com", "iesdouyin.com",
        "snssdk.com", "bytedance.com", "byteoversea.com",
        "zijieapi.com", "bytedance.net", "bytecdn.cn",
        "pstatp.com", "toutiao.com", "ixigua.com",
        "amemv.com", "byteimg.com", "ibytedtos.com",
        "douyinpic.com", "volces.com", "byted.org",
        "bytedanceapi.com", "douyinstatic.com", "bytegecko.com",
        "bytedstatic.com", "bytescm.com", "bytegoofy.com",
        "bytetos.com", "yhgfb-cn-static.com",
    ]

    /// A 2046 verify URL is only ever opened in the
    /// challenge WebView when it is https on a ByteDance
    /// passport host. Static assets (the component JS
    /// bundle) are not verification pages.
    static func isAllowedVerifyURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https",
              url.user == nil, url.password == nil,
              url.port == nil || url.port == 443,
              let host = url.host?.lowercased()
        else { return false }
        let path = url.path.lowercased()
        if staticAssetExtensions.contains(where: path.hasSuffix) {
            return false
        }
        return verifyHostSuffixes.contains {
            host == $0 || host.hasSuffix("." + $0)
        }
    }

    /// ByteDance app deep link from pack data.schema.
    /// EXACT schemes only (snssdk<digits> is the one
    /// patterned family); lookalikes any app can register
    /// never receive the verify ticket. iOS cannot pin a
    /// scheme to an official bundle the way Android pins
    /// packages, so exact-scheme is the whole check.
    static func isAllowedDeepLink(_ url: URL) -> Bool {
        guard url.user == nil, url.password == nil,
              let scheme = url.scheme?.lowercased()
        else { return false }
        let schemes: Set<String> = [
            "snssdk", "qishui", "douyin", "bytedance",
            "iesdouyin", "aweme", "luna",
            // Device log 2027-01-02 (Android): pack
            // data.schema is an sslocal:// link (ByteDance
            // in-app local routing).
            "sslocal",
        ]
        if schemes.contains(scheme) { return true }
        return scheme.hasPrefix("snssdk")
            && scheme.dropFirst(6).allSatisfy(\.isNumber)
            && scheme.count > 6
    }

    /// Log-safe URL shape: scheme + host + REDACTED path.
    static func urlForLog(_ url: URL) -> String {
        let scheme = (url.scheme ?? "?").lowercased()
        let host = url.host?.lowercased() ?? "-"
        let segments = url.path.split(separator: "/")
            .map(String.init)
        let redacted = segments.enumerated().map { index, segment in
            let previous = index > 0
                ? segments[index - 1].lowercased() : nil
            let tokenish = segment.count >= 12
                || (segment.count >= 8
                    && segment.contains(where: \.isNumber))
                || segment.contains("%")
                || ["ticket", "token", "verify_ticket",
                    "auth_ticket", "session", "code"]
                    .contains(previous ?? "")
            return tokenish ? "***" : String(segment.prefix(32))
        }
        let path = redacted.isEmpty
            ? "" : "/" + redacted.joined(separator: "/")
        return "\(scheme)://\(host)\(path)"
    }

    /// Why a candidate was refused, for the run log.
    static func rejectReason(_ url: URL) -> String {
        let scheme = url.scheme?.lowercased()
        if scheme != "https", !isAllowedDeepLink(url) {
            return "scheme=\(scheme ?? "-")"
        }
        if url.user != nil || url.password != nil {
            return "userinfo"
        }
        if let port = url.port, port != 443 {
            return "port=\(port)"
        }
        guard let host = url.host?.lowercased() else {
            return "no-host"
        }
        let path = url.path.lowercased()
        if staticAssetExtensions.contains(where: path.hasSuffix) {
            return "static-asset"
        }
        return "host-not-allowlisted:\(host)"
    }

    /// Strips any scheme://... run from free text (server
    /// descriptions, error messages) before it reaches
    /// the log — a verify URL embeds the ticket.
    static func scrubForLog(_ text: String) -> String {
        let pattern = "[a-z][a-z0-9+.-]*://[^\\s'\"]+"
        guard let regex = try? NSRegularExpression(
            pattern: pattern, options: [.caseInsensitive])
        else { return String(text.prefix(300)) }
        let range = NSRange(text.startIndex..., in: text)
        var result = text
        for match in regex.matches(in: text, range: range)
            .reversed() {
            guard let matchRange = Range(match.range, in: text)
            else { continue }
            let raw = String(text[matchRange])
            let host = URL(string: raw)?.host ?? "-"
            let scheme = raw.split(separator: ":").first
                .map { $0.lowercased() } ?? "?"
            guard let resultRange = Range(match.range, in: result)
            else { continue }
            result.replaceSubrange(
                resultRange, with: "\(scheme)://\(host)/***")
        }
        return String(result.prefix(300))
    }

    static func challenge2046Message(stage: String) -> String {
        "汽水在\(stage)环节要求额外安全验证（2046），这张二维码已失效。"
            + "先打开汽水音乐 App 看有没有安全验证提示，有就完成它；"
            + "然后点「清隔离并换新PC设备重试」重新扫码。"
            + "反复出现多半是账号或当前网络被风控，换个网络或稍后再试。"
    }
}

/// Beta31: isolated WKWebView running the official Soda
/// security SDK (sdk-glue + ttwid + bdms) and completing
/// the PC passport QR flow from inside the browser
/// session — manual HTTP polling answered error_code=7
/// after every scan because it lacked that session.
/// Protocol facts checked against the MIT
/// xTreeRoot/mygo-music-soda 0.4.x login page and the
/// official SodaMusic 3.7.0 login component; this page
/// is an independent implementation. The QR URL and
/// status come back over a message handler; on
/// confirmation the session cookies are harvested from
/// this web view's own non-persistent store. The 2046
/// in-page verification state machine is the Android
/// SodaPcLogin page ported to the WKWebView bridges
/// (async reply handler for the verify-host proxy).
private struct SodaPCLoginWebView: UIViewRepresentable {
    var device: SodaMusicClient.PCDevice
    var session: SodaPCLoginSession
    var onQR: (URL) -> Void
    var onStatus: (String, Bool) -> Void
    var onConfirmed: (String) -> Void
    var onError: (String) -> Void
    var onChallengeVisible: () -> Void
    var onChallengeHidden: () -> Void
    var onChallengeURL: (URL) -> Void
    var onChallengeDeepLink: (Bool) -> Void
    var onChallenge2046: (String, URL?) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(session: session, onQR: onQR,
                    onStatus: onStatus,
                    onConfirmed: onConfirmed, onError: onError,
                    onChallengeVisible: onChallengeVisible,
                    onChallengeHidden: onChallengeHidden,
                    onChallengeURL: onChallengeURL,
                    onChallengeDeepLink: onChallengeDeepLink,
                    onChallenge2046: onChallenge2046)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = session.dataStore
        configuration.userContentController.add(
            context.coordinator, name: "pinelySodaLogin")
        configuration.userContentController
            .addScriptMessageHandler(
                context.coordinator, contentWorld: .page,
                name: "pinelySodaProxy")
        let webView = WKWebView(frame: .zero,
                                configuration: configuration)
        webView.customUserAgent = SodaMusicClient.pcUserAgent
        webView.navigationDelegate = context.coordinator
        webView.uiDelegate = context.coordinator
        webView.isOpaque = false
        webView.backgroundColor = .clear
        webView.scrollView.backgroundColor = .clear
        session.webView = webView
        webView.loadHTMLString(
            Self.html(device: device),
            baseURL: URL(string: "https://api.qishui.com/passport/"))
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        context.coordinator.onQR = onQR
        context.coordinator.onStatus = onStatus
        context.coordinator.onConfirmed = onConfirmed
        context.coordinator.onError = onError
        context.coordinator.onChallengeVisible = onChallengeVisible
        context.coordinator.onChallengeHidden = onChallengeHidden
        context.coordinator.onChallengeURL = onChallengeURL
        context.coordinator.onChallengeDeepLink = onChallengeDeepLink
        context.coordinator.onChallenge2046 = onChallenge2046
    }

    static func dismantleUIView(
        _ webView: WKWebView, coordinator: Coordinator
    ) {
        coordinator.cancelled = true
        webView.stopLoading()
        let controller = webView.configuration.userContentController
        controller.removeScriptMessageHandler(
            forName: "pinelySodaLogin")
        controller.removeScriptMessageHandler(
            forName: "pinelySodaProxy", contentWorld: .page)
        if coordinator.session.webView === webView {
            coordinator.session.webView = nil
        }
    }

    final class Coordinator: NSObject, WKScriptMessageHandler,
        WKScriptMessageHandlerWithReply, WKNavigationDelegate,
        WKUIDelegate {
        let session: SodaPCLoginSession
        var onQR: (URL) -> Void
        var onStatus: (String, Bool) -> Void
        var onConfirmed: (String) -> Void
        var onError: (String) -> Void
        var onChallengeVisible: () -> Void
        var onChallengeHidden: () -> Void
        var onChallengeURL: (URL) -> Void
        var onChallengeDeepLink: (Bool) -> Void
        var onChallenge2046: (String, URL?) -> Void
        var cancelled = false
        private var confirmed = false
        private var reactInjected = false

        init(session: SodaPCLoginSession,
             onQR: @escaping (URL) -> Void,
             onStatus: @escaping (String, Bool) -> Void,
             onConfirmed: @escaping (String) -> Void,
             onError: @escaping (String) -> Void,
             onChallengeVisible: @escaping () -> Void,
             onChallengeHidden: @escaping () -> Void,
             onChallengeURL: @escaping (URL) -> Void,
             onChallengeDeepLink: @escaping (Bool) -> Void,
             onChallenge2046: @escaping (String, URL?) -> Void) {
            self.session = session
            self.onQR = onQR
            self.onStatus = onStatus
            self.onConfirmed = onConfirmed
            self.onError = onError
            self.onChallengeVisible = onChallengeVisible
            self.onChallengeHidden = onChallengeHidden
            self.onChallengeURL = onChallengeURL
            self.onChallengeDeepLink = onChallengeDeepLink
            self.onChallenge2046 = onChallenge2046
        }

        /// Only our main-frame page (exact origin
        /// https://api.qishui.com) may use the bridges;
        /// an iframe (verify component / ad / injected
        /// frame) must not post confirmed/proxy messages.
        private func isTrustedFrame(_ message: WKScriptMessage) -> Bool {
            let frame = message.frameInfo
            guard frame.isMainFrame else { return false }
            let origin = frame.securityOrigin
            return origin.protocol == "https"
                && origin.host == "api.qishui.com"
                && (origin.port == 0 || origin.port == 443)
        }

        // MARK: Page messages

        func userContentController(
            _ userContentController: WKUserContentController,
            didReceive message: WKScriptMessage
        ) {
            guard !cancelled, isTrustedFrame(message),
                  let body = message.body as? [String: Any],
                  let type = body["type"] as? String
            else { return }
            switch type {
            case "qr":
                // QR content is rendered by native UI: only
                // the Soda scan_login https URL, never an
                // arbitrary page-chosen target. Never log
                // it: it carries the scan token.
                if let raw = body["url"] as? String,
                   let url = URL(string: raw),
                   url.scheme == "https",
                   url.host == "bff-pc.qishui.com" {
                    onQR(url)
                }
            case "status":
                onStatus(String(
                    (body["text"] as? String ?? "").prefix(300)),
                    body["isError"] as? Bool ?? false)
            case "confirmed":
                guard !confirmed else { return }
                confirmed = true
                harvestCookies(
                    from: message.webView, attempt: 0)
            case "challengeVisible":
                RunLogStore.shared.log(
                    "汽水2046验证组件已在登录页内显示，等待用户完成验证",
                    category: "qishui")
                onChallengeVisible()
            case "challengeHidden":
                onChallengeHidden()
            case "challengeUrl":
                handleChallengeCandidates(body)
            case "challenge2046":
                handleTerminalChallenge(body)
            case "verifyLog":
                // Value-free shape/stage only, never
                // biz_params values (scrubbed again here).
                let text = SodaVerifyURLPolicy.scrubForLog(
                    String((body["text"] as? String ?? "")
                        .prefix(600)))
                if !text.isEmpty {
                    RunLogStore.shared.log(
                        text, level: .warning, category: "qishui")
                }
            case "error":
                let text = String(
                    (body["text"] as? String ?? "").prefix(300))
                onError(text.isEmpty
                    ? String(localized:
                        "汽水扫码登录失败，请刷新二维码重试")
                    : text)
            default:
                break
            }
        }

        /// Terminal 2046 (component + pack candidates both
        /// failed, or 取码 challenge unresolvable): log
        /// stage/description/shape evidence, surface the
        /// verify page only if it passes the allowlist.
        private func handleTerminalChallenge(
            _ body: [String: Any]
        ) {
            let stage = String(
                (body["stage"] as? String ?? "扫码轮询")
                    .prefix(40))
            let description = (body["description"] as? String)
                .map { SodaVerifyURLPolicy.scrubForLog(
                    String($0.prefix(300))) }
            let verifyURL = (body["verifyUrl"] as? String)
                .flatMap(URL.init(string:))
                .flatMap {
                    SodaVerifyURLPolicy.isAllowedVerifyURL($0)
                        ? $0 : nil
                }
            let shape = (body["shape"] as? String)
                .map { String($0.prefix(600)) }
            var log = "汽水PC客户端登录被要求额外安全验证"
                + "（2046，阶段=\(stage)"
            if let description, !description.isEmpty {
                log += "，服务端描述=\(description)"
            }
            log += verifyURL.map {
                "，验证页=" + SodaVerifyURLPolicy.urlForLog($0)
            } ?? "，响应无验证链接"
            if let shape, !shape.isEmpty {
                log += "，响应形状=\(shape)"
            }
            log += "）"
            RunLogStore.shared.log(
                log, level: .warning, category: "qishui")
            onChallenge2046(
                stage.isEmpty ? "扫码轮询" : stage, verifyURL)
        }

        /// Pack verify candidates, best first. Native
        /// re-validates EVERY candidate (server-controlled
        /// URLs) and falls through to the next when one is
        /// rejected or a deep link cannot be opened —
        /// previously the single picked URL being refused
        /// dead-ended 2046 even when a usable deep link
        /// followed. Logs are scheme+host+redacted path.
        private func handleChallengeCandidates(
            _ body: [String: Any]
        ) {
            var candidates: [String] = []
            if let urls = body["urls"] as? [Any] {
                for item in urls.prefix(8) {
                    if let url = item as? String, !url.isEmpty,
                       !candidates.contains(url) {
                        candidates.append(url)
                    }
                }
            }
            if let single = body["url"] as? String,
               !single.isEmpty, !candidates.contains(single) {
                candidates.insert(single, at: 0)
            }
            tryCandidate(candidates, index: 0, sawDeepLink: false)
        }

        private func tryCandidate(
            _ candidates: [String], index: Int,
            sawDeepLink: Bool
        ) {
            guard !cancelled else { return }
            guard index < candidates.count else {
                if sawDeepLink {
                    // Deep link(s) exist but none opened
                    // and no page candidate followed: keep
                    // the manual route (verify in the
                    // official app, tap 已完成验证, resend
                    // with this ticket).
                    onChallengeDeepLink(false)
                } else {
                    // Nothing usable: reset the in-page
                    // state machine (urlOpen was set before
                    // posting) so the next 2046 poll
                    // re-packs with a FRESH ticket instead
                    // of waiting forever. JS caps re-packs.
                    session.resetVerify()
                    onChallenge2046("扫码轮询", nil)
                }
                return
            }
            let raw = candidates[index]
            guard let url = URL(string: raw) else {
                RunLogStore.shared.log(
                    "汽水2046候选#\(index + 1)无法解析，已拒绝并试下一个",
                    level: .warning, category: "qishui")
                tryCandidate(candidates, index: index + 1,
                             sawDeepLink: sawDeepLink)
                return
            }
            if SodaVerifyURLPolicy.isAllowedDeepLink(url) {
                UIApplication.shared.open(url) { [weak self] opened in
                    guard let self, !self.cancelled else { return }
                    RunLogStore.shared.log(
                        "汽水2046候选#\(index + 1)官方App深链="
                        + SodaVerifyURLPolicy.urlForLog(url)
                        + "，打开=\(opened)",
                        category: "qishui")
                    if opened {
                        self.onChallengeDeepLink(true)
                    } else {
                        self.tryCandidate(
                            candidates, index: index + 1,
                            sawDeepLink: true)
                    }
                }
            } else if SodaVerifyURLPolicy.isAllowedVerifyURL(url) {
                RunLogStore.shared.log(
                    "汽水2046候选#\(index + 1)官方验证页="
                    + SodaVerifyURLPolicy.urlForLog(url),
                    category: "qishui")
                onChallengeURL(url)
            } else {
                RunLogStore.shared.log(
                    "汽水2046候选#\(index + 1)不在允许名单，"
                    + "已拒绝并试下一个："
                    + SodaVerifyURLPolicy.urlForLog(url)
                    + "，拒因="
                    + SodaVerifyURLPolicy.rejectReason(url),
                    level: .warning, category: "qishui")
                tryCandidate(candidates, index: index + 1,
                             sawDeepLink: sawDeepLink)
            }
        }

        // MARK: Navigation containment

        /// The bridges must never be exposed to a
        /// navigated-to page: this WebView only ever runs
        /// our loadHTMLString page (QR get/poll + in-page
        /// verify component are XHR/iframe, never top-level
        /// navigation). Block every main-frame navigation
        /// away from it.
        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard navigationAction.targetFrame?.isMainFrame == true
            else {
                decisionHandler(.allow)
                return
            }
            let target = navigationAction.request.url
            if target == nil
                || target?.absoluteString == "about:blank"
                || target?.absoluteString.hasPrefix(
                    "https://api.qishui.com/passport/") == true {
                decisionHandler(.allow)
                return
            }
            if let target {
                RunLogStore.shared.log(
                    "汽水登录页拦截顶层跳转："
                    + SodaVerifyURLPolicy.urlForLog(target),
                    level: .warning, category: "qishui")
            }
            decisionHandler(.cancel)
        }

        func webView(
            _ webView: WKWebView,
            createWebViewWith configuration: WKWebViewConfiguration,
            for navigationAction: WKNavigationAction,
            windowFeatures: WKWindowFeatures
        ) -> WKWebView? {
            nil
        }

        func webView(
            _ webView: WKWebView, didFinish navigation: WKNavigation!
        ) {
            // React 17 UMD for the official ucWebSecondVerify
            // component (it externalises React); injected
            // once per login page from bundled MIT assets,
            // never fetched from a third-party CDN into this
            // cookie-bearing page.
            guard !cancelled, !reactInjected,
                  webView.url?.absoluteString.hasPrefix(
                    "https://api.qishui.com/passport/") == true
            else { return }
            reactInjected = true
            guard let js = Self.reactAssets() else {
                RunLogStore.shared.log(
                    "汽水2046 React资产读取失败，验证组件将走深链兜底",
                    level: .warning, category: "qishui")
                return
            }
            webView.evaluateJavaScript(js, completionHandler: nil)
        }

        private static var reactCache: String?

        private static func reactAssets() -> String? {
            if let reactCache { return reactCache }
            func load(_ name: String) -> String? {
                let url = Bundle.main.url(
                    forResource: name, withExtension: "js",
                    subdirectory: "qishui")
                    ?? Bundle.main.url(
                        forResource: name, withExtension: "js")
                guard let url else { return nil }
                return try? String(contentsOf: url, encoding: .utf8)
            }
            guard let react = load("react.production.min"),
                  let reactDOM = load("react-dom.production.min")
            else { return nil }
            let js = react + "\n" + reactDOM
                + "\nwindow.__pinelyReactReady"
                + "&&window.__pinelyReactReady();"
            reactCache = js
            return js
        }

        // MARK: Verify-host proxy

        /// Native proxy for the verify component's
        /// cross-origin XHR/fetch. Exact https hosts only
        /// (the passport verify backends CORS-block the
        /// api.qishui.com origin in-page); cookies come
        /// from this session's store scoped to the target
        /// host only, Set-Cookie goes back only when its
        /// Domain matches the responding host, redirects
        /// are NOT followed, sizes are capped, and only
        /// host+status are logged — never path/query/body.
        func userContentController(
            _ userContentController: WKUserContentController,
            didReceive message: WKScriptMessage,
            replyHandler: @escaping (Any?, String?) -> Void
        ) {
            func reply(status: Int, text: String,
                       contentType: String = "") {
                let payload: [String: Any] = [
                    "status": status, "text": text,
                    "contentType": contentType,
                ]
                let data = try? JSONSerialization.data(
                    withJSONObject: payload)
                let text = data.flatMap {
                    String(data: $0, encoding: .utf8)
                } ?? "{\"status\":0,\"text\":\"\"}"
                DispatchQueue.main.async {
                    replyHandler(text, nil)
                }
            }
            guard !cancelled, isTrustedFrame(message),
                  let body = message.body as? [String: Any],
                  let method = (body["method"] as? String)?
                      .uppercased(),
                  ["GET", "POST"].contains(method),
                  let rawURL = body["url"] as? String,
                  rawURL.utf8.count <= 8192,
                  let url = URL(string: rawURL),
                  url.scheme?.lowercased() == "https",
                  url.user == nil, url.password == nil,
                  url.port == nil || url.port == 443,
                  url.fragment == nil,
                  !url.path.contains(".."),
                  let host = url.host?.lowercased(),
                  SodaVerifyURLPolicy.verifyProxyHosts
                      .contains(host)
            else {
                if let rawURL = (message.body as? [String: Any])?["url"]
                    as? String,
                   let host = URL(string: rawURL)?.host {
                    RunLogStore.shared.log(
                        "汽水2046代理拒绝 host=\(host.lowercased())",
                        level: .warning, category: "qishui")
                }
                reply(status: 403, text: "")
                return
            }
            let requestBody = body["body"] as? String ?? ""
            guard requestBody.utf8.count <= 512 * 1024 else {
                reply(status: 413, text: "")
                return
            }
            let headers = body["headers"] as? [String: Any] ?? [:]
            let cookieStore = session.dataStore.httpCookieStore
            cookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.cancelled else {
                    reply(status: 0, text: "")
                    return
                }
                var request = URLRequest(url: url)
                request.httpMethod = method
                request.timeoutInterval = 20
                request.setValue(
                    SodaMusicClient.pcUserAgent,
                    forHTTPHeaderField: "User-Agent")
                // Cookie domain isolation: only cookies
                // scoped to THIS target host ride along —
                // never api.qishui.com's session leaking
                // across domains.
                let scoped = cookies.filter { cookie in
                    Self.cookieDomainMatches(
                        host: host, cookieDomain: cookie.domain)
                        && (cookie.expiresDate.map { $0 > Date() }
                            ?? true)
                }
                if !scoped.isEmpty {
                    request.setValue(
                        scoped.map { "\($0.name)=\($0.value)" }
                            .joined(separator: "; "),
                        forHTTPHeaderField: "Cookie")
                }
                var forwarded = 0
                for (key, value) in headers where forwarded < 32 {
                    let lower = key.lowercased()
                    let allowed = ["content-type", "accept",
                                   "accept-language", "x-ss-stub",
                                   "x-tt-passport-verify-portrait",
                                   "x-tt-passport-csrf-token"]
                        .contains(lower)
                    guard allowed,
                          let text = value as? String,
                          text.count <= 4096,
                          !text.contains("\r"), !text.contains("\n")
                    else { continue }
                    request.setValue(text, forHTTPHeaderField: key)
                    forwarded += 1
                }
                if method != "GET", !requestBody.isEmpty {
                    request.httpBody = Data(requestBody.utf8)
                }
                Self.proxySession.dataTask(with: request) {
                    [weak self] data, response, _ in
                    guard let self, !self.cancelled else {
                        reply(status: 0, text: "")
                        return
                    }
                    guard let http = response as? HTTPURLResponse
                    else {
                        RunLogStore.shared.log(
                            "汽水2046代理失败 host=\(host)",
                            level: .warning, category: "qishui")
                        reply(status: 0, text: "")
                        return
                    }
                    // Set-Cookie back into the session store,
                    // same-host Domain match only (a verify
                    // host must not plant qishui cookies).
                    var headerFields: [String: String] = [:]
                    for (key, value) in http.allHeaderFields {
                        if let key = key as? String,
                           let value = value as? String {
                            headerFields[key] = value
                        }
                    }
                    for cookie in HTTPCookie.cookies(
                        withResponseHeaderFields: headerFields,
                        for: url)
                    where Self.cookieDomainMatches(
                        host: host, cookieDomain: cookie.domain) {
                        cookieStore.setCookie(cookie)
                    }
                    RunLogStore.shared.log(
                        "汽水2046代理 host=\(host) "
                        + "status=\(http.statusCode)",
                        category: "qishui")
                    let capped = (data ?? Data())
                        .prefix(2 * 1024 * 1024)
                    reply(
                        status: http.statusCode,
                        text: String(decoding: capped,
                                     as: UTF8.self),
                        contentType: http.value(
                            forHTTPHeaderField: "Content-Type")
                            ?? "")
                }.resume()
            }
        }

        private static func cookieDomainMatches(
            host: String, cookieDomain: String
        ) -> Bool {
            var domain = cookieDomain.lowercased()
            if domain.hasPrefix(".") { domain.removeFirst() }
            // Public-suffix guard: "com"/"com.cn" style
            // domains must never scope cookies broadly.
            let labels = domain.split(separator: ".")
            guard labels.count >= 2,
                  !["com.cn", "net.cn", "org.cn", "co.jp",
                    "co.uk", "com.hk", "com.tw"]
                    .contains(domain)
            else { return false }
            return host == domain
                || host.hasSuffix("." + domain)
        }

        /// Ephemeral, cookie-less (cookies are attached
        /// manually, host-scoped) and redirect-blocking: a
        /// redirect must not carry the session to an
        /// unlisted host.
        private static let proxySession: URLSession = {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.httpCookieStorage = nil
            configuration.httpShouldSetCookies = false
            configuration.timeoutIntervalForRequest = 20
            return URLSession(
                configuration: configuration,
                delegate: SodaProxyRedirectBlocker(),
                delegateQueue: nil)
        }()

        // MARK: Cookie harvest

        /// Confirmation sets sessionid in this store; give
        /// the cookie write a few retries to land.
        private func harvestCookies(
            from webView: WKWebView?, attempt: Int
        ) {
            guard let store = webView?.configuration
                .websiteDataStore.httpCookieStore else {
                onError(String(localized:
                    "扫码已确认但没拿到登录态，请刷新二维码重试"))
                return
            }
            store.getAllCookies { [weak self] cookies in
                let header = PlatformAccountStore
                    .qishuiCookieHeader(from: cookies.map {
                        (name: $0.name, value: $0.value,
                         domain: $0.domain)
                    })
                let fields = PlatformAccountStore
                    .cookieFields(header)
                DispatchQueue.main.async {
                    guard let self, !self.cancelled else { return }
                    if fields["sessionid"] != nil
                        || fields["sessionid_ss"] != nil {
                        self.onConfirmed(header)
                    } else if attempt < 5 {
                        DispatchQueue.main.asyncAfter(
                            deadline: .now() + 0.5
                        ) {
                            self.harvestCookies(
                                from: webView,
                                attempt: attempt + 1)
                        }
                    } else {
                        RunLogStore.shared.log(
                            "汽水PC客户端扫码已确认但没拿到 sessionid，cookie名="
                            + cookies.map(\.name).sorted()
                                .joined(separator: ","),
                            level: .warning, category: "qishui")
                        self.onError(String(localized:
                            "扫码已确认但没拿到登录态，请刷新二维码重试"))
                    }
                }
            }
        }
    }

    private static func html(
        device: SodaMusicClient.PCDevice
    ) -> String {
        pageTemplate
            .replacingOccurrences(
                of: "__DEVICE_ID__", with: device.id)
            .replacingOccurrences(
                of: "__INSTALL_ID__", with: device.install)
    }

    private static let pageTemplate = #"""
    <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <title>登录汽水音乐</title><style>
    html,body{margin:0;padding:0;background:transparent;color:#111;
      font-family:sans-serif}
    #pinely-verify{display:none;padding:16px;background:#fff;
      min-height:100vh;box-sizing:border-box}
    #pinely-verify h1{font-size:18px;margin:0 0 8px}
    #pinely-verify p{font-size:14px;color:#555}
    </style></head><body>
    <div id="pinely-verify"><h1>汽水安全验证</h1>
    <p>请完成下方验证，完成后会自动继续登录。</p>
    <div id="pinely-verify-root"></div></div><script>
    (function () {
      // Fingerprint consistency shim, installed before
      // sdk-glue/bdms load: when the WebView cannot override
      // UA metadata, JS still reports Android/mobile via
      // navigator.userAgentData + platform + touch, flatly
      // contradicting the Windows Chrome UA string. Align
      // the JS-visible fields with that UA. This cannot fix
      // Sec-CH-UA request headers (only UA-metadata support
      // can), so it reduces, not eliminates, the tell.
      try {
        var brands = [
          { brand: 'Not_A Brand', version: '8' },
          { brand: 'Chromium', version: '120' },
          { brand: 'Google Chrome', version: '120' }];
        var uaData = {
          brands: brands, mobile: false, platform: 'Windows',
          getHighEntropyValues: function () {
            return Promise.resolve({
              architecture: 'x86', bitness: '64',
              brands: brands, fullVersionList: brands.map(
                function (b) { return { brand: b.brand,
                  version: b.version + '.0.0.0' }; }),
              mobile: false, model: '',
              platform: 'Windows', platformVersion: '10.0.0',
              uaFullVersion: '120.0.0.0', wow64: false });
          },
          toJSON: function () { return { brands: brands,
            mobile: false, platform: 'Windows' }; } };
        Object.defineProperty(navigator, 'userAgentData',
          { value: uaData, configurable: true });
        Object.defineProperty(navigator, 'platform',
          { value: 'Win32', configurable: true });
        Object.defineProperty(navigator, 'maxTouchPoints',
          { value: 0, configurable: true });
        Object.defineProperty(navigator, 'vendor',
          { value: 'Google Inc.', configurable: true });
      } catch (e) { /* best-effort shim */ }
      var api = 'https://api.qishui.com';
      var device = { id: '__DEVICE_ID__', install: '__INSTALL_ID__' };
      var post = function (msg) {
        window.webkit.messageHandlers.pinelySodaLogin.postMessage(msg);
      };
      var delay = function (ms) {
        return new Promise(function (r) { setTimeout(r, ms); });
      };
      // Verify-component cross-origin proxy: the official
      // component XHRs auth/verify backends that CORS-block
      // this origin, so exact-host requests go through the
      // native bridge (allowlist enforced natively too).
      (function installVerifyProxy() {
        var hosts = { 'auth.zijieapi.com': 1,
          'verify.zijieapi.com': 1, 'verify.snssdk.com': 1,
          'rmc.bytedance.com': 1, 'mssdk.bytedance.com': 1,
          'bff-pc.qishui.com': 1 };
        function target(addr) {
          try {
            var u = new URL(String(addr), location.href);
            return u.protocol === 'https:' &&
              hosts[u.hostname] ? u.href : null;
          } catch (e) { return null; }
        }
        function proxy(method, url, headers, body) {
          // iOS has no synchronous JS bridge: the native reply
          // handler resolves with the same JSON string Android's
          // bridge returns synchronously.
          return window.webkit.messageHandlers
            .pinelySodaProxy.postMessage({
              method: method, url: url,
              headers: headers || {},
              body: body == null ? '' : String(body)
            }).then(function (raw) { return JSON.parse(raw); });
        }
        var origOpen = XMLHttpRequest.prototype.open;
        var origHdr =
          XMLHttpRequest.prototype.setRequestHeader;
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open = function (m, u) {
          this.__pinelyTarget = target(u);
          this.__pinelyMethod =
            String(m || 'GET').toUpperCase();
          this.__pinelyHeaders = {};
          return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.setRequestHeader =
          function (k, v) {
            if (this.__pinelyTarget) {
              this.__pinelyHeaders[String(k)] = String(v);
            }
            return origHdr.apply(this, arguments);
          };
        XMLHttpRequest.prototype.send = function (body) {
          if (!this.__pinelyTarget) {
            return origSend.apply(this, arguments);
          }
          var x = this;
          setTimeout(function () {
            function def(k, v) {
              try {
                Object.defineProperty(x, k,
                  { configurable: true, value: v });
              } catch (e) {}
            }
            function emit(n) {
              try { x.dispatchEvent(new Event(n)); }
              catch (e) {}
            }
            proxy(x.__pinelyMethod,
                x.__pinelyTarget, x.__pinelyHeaders, body)
            .then(function (r) {
              def('status', r.status || 0);
              def('statusText', '');
              def('responseURL', x.__pinelyTarget);
              def('responseText', r.text || '');
              var resp = r.text || '';
              if (x.responseType === 'json') {
                try { resp = JSON.parse(resp || 'null'); }
                catch (e) { resp = null; }
              } else if (x.responseType === 'blob') {
                resp = new Blob([resp],
                  { type: r.contentType || '' });
              }
              def('response', resp);
              def('readyState', 4);
              if (x.onreadystatechange) {
                x.onreadystatechange();
              }
              emit('readystatechange');
              if (x.onload) x.onload();
              emit('load');
              if (x.onloadend) x.onloadend();
              emit('loadend');
            }, function (e) {
              def('readyState', 4);
              if (x.onerror) x.onerror();
              emit('error');
              if (x.onloadend) x.onloadend();
              emit('loadend');
            });
          }, 0);
        };
        var origFetch = window.fetch;
        window.fetch = function (input, init) {
          var addr = typeof input === 'string'
            ? input : (input && input.url);
          var t = target(addr);
          if (!t) return origFetch.apply(this, arguments);
          var method = String((init && init.method) ||
            (typeof input === 'object' && input.method) ||
            'GET').toUpperCase();
          var headers = {};
          try {
            if (init && init.headers) {
              new Headers(init.headers).forEach(
                function (v, k) { headers[k] = v; });
            }
          } catch (e) {}
          var body = init && init.body != null
            ? String(init.body) : '';
          return proxy(method, t, headers, body)
            .then(function (r) {
            var st = r.status >= 200 && r.status <= 599
              ? r.status : 502;
            var nullBody = st === 204 || st === 205 ||
              st === 304;
            return new Response(
              nullBody ? null : (r.text || ''),
              { status: st,
                headers: r.contentType
                  ? { 'content-type': r.contentType } : {} });
          });
        };
      })();
      // msToken seed: bdms/passport expect xmst/xmsty in
      // localStorage and msToken on passport requests; a
      // missing seed is another fingerprint tell.
      var msSeed = (function () {
        var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ' +
          'abcdefghijklmnopqrstuvwxyz0123456789-_';
        var bytes = new Uint8Array(118);
        crypto.getRandomValues(bytes);
        var out = '';
        for (var i = 0; i < bytes.length; i++) {
          out += chars[bytes[i] % chars.length];
        }
        return out + '==';
      })();
      try {
        localStorage.setItem('xmst', msSeed);
        localStorage.setItem('xmsty', msSeed);
      } catch (e) {}
      var cookie = function (name) {
        var parts = document.cookie.split(';');
        for (var i = 0; i < parts.length; i++) {
          var p = parts[i].trim();
          if (p.indexOf(name + '=') === 0) return p.slice(name.length + 1);
        }
        return '';
      };
      var traceBytes = new Uint8Array(4);
      crypto.getRandomValues(traceBytes);
      var trace = Array.from(traceBytes, function (v) {
        return v.toString(16).padStart(2, '0');
      }).join('');
      var traceFull = trace + trace + trace + trace;
      var portrait = (crypto.randomUUID ? crypto.randomUUID()
        : String(Date.now()) + Math.random()) + '.login';
      document.cookie = 'biz_trace_id=' + trace + ';path=/;Secure;SameSite=Lax';
      var sourceInfo = '';
      function request(path, fields, body, json) {
        var url = new URL(path, api);
        if (fields) Object.keys(fields).forEach(function (k) {
          url.searchParams.set(k, fields[k]);
        });
        var headers = { Accept: 'application/json, text/javascript' };
        if (path.indexOf('/passport/') === 0) {
          url.searchParams.set('p_zt', window.$SECURE_VERSION || '0');
          url.searchParams.set('p_bd',
            (window._sdkGlueVersionMap || {}).bdmsVersion || '0');
          url.searchParams.set('request_host',
            encodeURIComponent(location.origin));
          url.searchParams.set('account_sdk_source_info', sourceInfo);
          url.searchParams.set('msToken', msSeed);
          headers['x-tt-passport-csrf-token'] =
            cookie('passport_csrf_token') ||
            cookie('passport_csrf_token_default');
          headers['x-tt-passport-verify-portrait'] = portrait;
          headers['x-tt-passport-trace-id'] = trace;
          headers['x-tt-trace-id'] = '00-' + traceFull +
            '-' + traceFull.slice(0, 16) + '-01';
        }
        if (body != null) {
          headers['Content-Type'] = json
            ? 'application/json'
            : 'application/x-www-form-urlencoded';
        }
        var controller = new AbortController();
        var timer = setTimeout(function () { controller.abort(); }, 15000);
        return fetch(url.href, {
          method: body == null ? 'GET' : 'POST',
          credentials: 'include', redirect: 'error',
          headers: headers, body: body, signal: controller.signal
        }).then(function (response) {
          if (!response.ok) {
            throw new Error('汽水登录接口暂时不可用（HTTP ' +
              response.status + '）');
          }
          return response.text();
        }).then(function (text) {
          if (text.length > 2 * 1024 * 1024) {
            throw new Error('汽水登录响应过大');
          }
          return JSON.parse(text);
        }).finally(function () { clearTimeout(timer); });
      }
      // 2046 challenge extraction: passport's identity-
      // verification step may carry a verify URL / ways /
      // auth ticket in the response (official dialog turns
      // into 身份验证 and polls verify_auth_ticket until
      // check_qrconnect confirms). We surface any https URL
      // on a passport-ish field for the native challenge
      // WebView, plus a value-free SHAPE (key paths + types)
      // for the run log so the contract can be pinned from a
      // user log when no URL is offered.
      // Host suffixes native will accept for a verify page
      // (keep in sync with VERIFY_HOST_SUFFIXES natively).
      // A candidate on any other host is refused natively,
      // so it must never outrank a usable deep link/page.
      var knownVerifyHost =
        /(^|\.)(douyin\.com|qishui\.com|iesdouyin\.com|snssdk\.com|bytedance\.(com|net)|byteoversea\.com|zijieapi\.com|bytecdn\.cn|pstatp\.com|toutiao\.com|ixigua\.com|amemv\.com|byteimg\.com|ibytedtos\.com|douyinpic\.com|volces\.com|byted\.org|bytedanceapi\.com|douyinstatic\.com|bytegecko\.com|bytedstatic\.com|bytescm\.com|bytegoofy\.com|bytetos\.com|yhgfb-cn-static\.com)$/;
      // How specific a field name is as a verify target:
      // dedicated verify fields first, generic url last
      // (data.url is as often a help/protocol/avatar link
      // as the verify page — it must not win by walk
      // order). Nested under verify_ways boosts a field:
      // that url belongs to an actual verification way.
      function verifyFieldRank(field, path) {
        var base = { verify_url: 0, verification_url: 0,
          verifyUrl: 0, auth_url: 1, schema: 1,
          deep_link: 1, deeplink: 1, redirect_url: 2,
          jump_url: 2, open_url: 2, target_url: 2,
          url: 3 }[field];
        if (base == null) base = 3;
        if (path && path.indexOf('verify_way') >= 0 &&
            base > 0) base -= 1;
        return base;
      }
      function challengeInfo(value) {
        // NOTE: no generic 'url'/'captcha_url' — those carry
        // captcha JS bundle assets (index.umd.production.js),
        // which render as raw source text if opened as a page.
        var urlFields = ['verify_url', 'verification_url',
          'verifyUrl', 'redirect_url', 'jump_url', 'auth_url'];
        var found = [], ways = '', hasTicket = false;
        var shape = [];
        function walk(node, path, depth) {
          if (!node || typeof node !== 'object' || depth > 4) return;
          Object.keys(node).slice(0, 40).forEach(function (k) {
            var v = node[k];
            var p = path ? path + '.' + k : k;
            shape.push(p + ':' + (Array.isArray(v) ? 'array'
              : typeof v));
            if (urlFields.indexOf(k) >= 0 &&
                typeof v === 'string') {
              // Collect ALL, rank later: the first walked
              // URL used to win even on an unknown host
              // (native then refused it and the usable
              // one behind it was lost). Userinfo / odd
              // port / static asset are never verify pages.
              try {
                var u = new URL(v.trim());
                if (u.protocol === 'https:' && !u.username &&
                    !u.password &&
                    (!u.port || u.port === '443') &&
                    !/\.(js|mjs|css|json|map|png|jpe?g|gif|svg|webp|ico|woff2?|ttf)$/i
                      .test(u.pathname)) {
                  found.push({ url: u.href,
                    rank: verifyFieldRank(k, p),
                    known: knownVerifyHost
                      .test(u.hostname.toLowerCase()),
                    order: found.length });
                }
              } catch (e) { /* not a URL, ignore */ }
            }
            if ((k === 'verify_way_name_list' ||
                 k === 'verify_ways' || k === 'verify_way') &&
                typeof v === 'string') ways = v.slice(0, 120);
            if (k.indexOf('auth_ticket') >= 0 && v) hasTicket = true;
            walk(v, p, depth + 1);
          });
        }
        walk(value, '', 0);
        found.sort(function (a, b) {
          if (a.known !== b.known) return a.known ? -1 : 1;
          if (a.rank !== b.rank) return a.rank - b.rank;
          return a.order - b.order;
        });
        return { url: found.length ? found[0].url : '',
          shape: shape.slice(0, 60).join(',') +
            (ways ? ' ways=' + ways : '') +
            ' authTicket=' + hasTicket };
      }
      function checked(value, stage) {
        var codes = [value && value.data && value.data.error_code,
          value && value.error_code, value && value.status_code];
        var code = null;
        for (var i = 0; i < codes.length; i++) {
          var n = Number(codes[i]);
          if (Number.isFinite(n) && n !== 0) { code = n; break; }
        }
        if (code !== null || !value || value.message !== 'success') {
          var err;
          if (code === 2046) {
            err = new Error('汽水要求额外安全验证（2046）');
            err.sodaCode = 2046;
            err.sodaStage = stage;
            var desc = (value && value.data &&
                value.data.description) ||
              (value && value.description) || '';
            err.sodaDescription = String(desc).slice(0, 200);
            var info = challengeInfo(value);
            err.sodaVerifyUrl = info.url;
            err.sodaShape = info.shape;
            // Retained in-page only (never posted native):
            // biz_params drives pack_verify_ways_data and
            // the isResend resend of the original request.
            err.sodaData = value || {};
          } else if (code === 2 || code === 7) {
            err = new Error('汽水二维码已失效，请刷新二维码重试');
            err.sodaCode = code;
          } else {
            err = new Error('汽水PC客户端' + stage + '失败（错误码：' +
              (code === null ? '未提供' : code) + '）');
            err.sodaCode = code;
          }
          throw err;
        }
        return value.data;
      }

      // ---- 2046 in-page verification (clean-room from the
      // documented behaviour: pack_verify_ways_data expand
      // -> official ucWebSecondVerify component -> resend
      // original request with biz_params + isResend=true).
      // State machine, resettable: done used to latch
      // forever, so a second 2046 (or a premature manual
      // 已完成验证 tap) resent the OLD ticket in a poll
      // loop until QR expiry and never re-packed. Now a
      // new biz_params fingerprint, a still-2046 resend
      // after a grace of polls, a native rejection of all
      // candidates, or the wait timeout each reset to a
      // fresh pack (new ticket), capped per login so a
      // permanently-refused challenge cannot spin.
      var verifyState = { running: false, done: false,
        resendParams: null, pendingResend: null,
        promise: null, waitDone: null, doneResolve: null,
        urlOpen: false, cycle: 0, packs: 0,
        fingerprint: '', doneFingerprint: '',
        donePolls: 0 };
      var MAX_VERIFY_PACKS = 3;
      // In-page only identity of a challenge: which
      // biz_params it arrived with. Never posted/logged.
      function bizFingerprint(biz) {
        return Object.keys(biz || {}).sort().map(
          function (k) {
            var v = biz[k];
            return k + '=' + (v != null &&
              typeof v === 'object' ? '[obj]' : String(v));
          }).join('&');
      }
      function resetVerifyState(reason) {
        var resolve = verifyState.doneResolve;
        verifyState.done = false;
        verifyState.urlOpen = false;
        verifyState.resendParams = null;
        verifyState.pendingResend = null;
        verifyState.doneFingerprint = '';
        verifyState.donePolls = 0;
        verifyState.waitDone = null;
        verifyState.doneResolve = null;
        // cycle bump invalidates any stale
        // __pinelyVerifyDone closure from the old round;
        // packs is NOT reset (cap must survive resets).
        verifyState.cycle += 1;
        if (reason) {
          post({ type: 'verifyLog', text:
            '汽水2046验证状态重置（' + reason +
            '），下一次2046重新pack拿新票，已pack=' +
            verifyState.packs + '/' + MAX_VERIFY_PACKS });
        }
        if (resolve) resolve(false);
      }
      // Native calls this when every candidate was
      // refused/unopenable or the verify page navigated
      // somewhere blocked: unstick urlOpen so the next
      // 2046 poll re-packs instead of waiting forever.
      window.__pinelyVerifyReset = function () {
        if (verifyState.done) return false;
        resetVerifyState('native拒绝全部候选');
        return true;
      };
      function markVerifyDone(pending) {
        verifyState.done = true;
        verifyState.urlOpen = false;
        verifyState.resendParams = pending;
        verifyState.pendingResend = null;
        verifyState.doneFingerprint =
          verifyState.fingerprint;
        verifyState.donePolls = 0;
        post({ type: 'challengeHidden' });
        post({ type: 'status',
          text: '验证完成，正在继续登录…',
          isError: false });
        if (verifyState.doneResolve) {
          var resolve = verifyState.doneResolve;
          verifyState.doneResolve = null;
          resolve(true);
        }
      }
      // Error messages can embed a full verify URL
      // (ticket in query/path/userinfo); strip any
      // scheme://... run before it reaches the log.
      function scrubForLog(text) {
        return String(text).replace(
          /[a-z][a-z0-9+.-]*:\/\/[^\s'"]+/gi,
          function (m) {
            var host = '';
            try { host = new URL(m).hostname; }
            catch (e) { host = ''; }
            return m.split(':')[0].toLowerCase() +
              '://' + (host || '-') + '/***';
          }).slice(0, 200);
      }
      function shapeOf(value) {
        var out = [];
        (function walk(node, path, depth) {
          if (!node || typeof node !== 'object' || depth > 4) return;
          Object.keys(node).slice(0, 40).forEach(function (k) {
            var v = node[k];
            var pth = path ? path + '.' + k : k;
            out.push(pth + ':' + (Array.isArray(v) ? 'array'
              : typeof v));
            walk(v, pth, depth + 1);
          });
        })(value, '', 0);
        return out.slice(0, 60).join(',');
      }
      // Official verify page from the pack response.
      // Device log 2027-01-02: data.url and data.schema
      // are strings and data.verify_ways is an OBJECT
      // (not an array), yet the old picker said "no
      // usable url/schema" — it only accepted https://
      // non-asset strings at the top level and only
      // walked verify_ways when it was an array, so an
      // http/protocol-relative URL, an app deep link in
      // schema, or a URL nested in the verify_ways
      // object were all silently dropped with no reason
      // logged. Now: deep-collect every url/schema-ish
      // field, normalise http and protocol-relative to
      // https, accept known ByteDance app deep links as
      // a fallback route, and log a value-free diagnosis
      // (field, scheme, host, extension, length, reject
      // reason — never the query, which may carry the
      // verify ticket).
      // Returns ranked candidates (best first) for native
      // to try in order with fallthrough, plus a
      // value-free diagnosis. Ranking: field specificity
      // (verify_url/schema before generic url), then page
      // before deep link at the same rank, then discovery
      // order — stable, no unshift reversal (the old
      // unshift made the LAST known-host page win).
      // Unknown-host https is rejected here, not merely
      // deprioritised: native refuses it, and as the sole
      // pick it used to shadow a usable deep link.
      // Diagnosis never carries userinfo, path, query or
      // fragment (ticket can hide in any of them): field,
      // rank, scheme, host, extension, length, verdict.
      function packVerifyUrl(packedData) {
        var candidates = [], diag = [], seen = {};
        var deepSchemes = ['snssdk', 'qishui', 'douyin',
          'bytedance', 'iesdouyin', 'aweme', 'luna',
          'sslocal'];
        function isDeepScheme(scheme) {
          // Exact schemes only (snssdk<digits> is the one
          // patterned family); douyinevil/lunaXYZ are
          // lookalikes any app can register.
          return deepSchemes.indexOf(scheme) >= 0 ||
            /^snssdk[0-9]+$/.test(scheme);
        }
        function describe(field, path, v) {
          if (typeof v !== 'string') {
            diag.push(path + ':not-string'); return;
          }
          var raw = v.trim();
          if (!raw) { diag.push(path + ':empty'); return; }
          var norm = raw;
          if (norm.indexOf('//') === 0) norm = 'https:' + norm;
          if (/^http:\/\//i.test(norm)) {
            norm = 'https://' + norm.slice(7);
          }
          var u = null;
          try { u = new URL(norm); } catch (e) { u = null; }
          if (!u) {
            diag.push(path + ':unparseable len=' +
              raw.length);
            return;
          }
          var scheme = u.protocol.replace(/:$/, '')
            .toLowerCase();
          var host = (u.hostname || '').toLowerCase();
          var ext = ((u.pathname || '')
            .match(/\.([a-z0-9]+)$/i) || [])[1] || '';
          var asset = /^(js|mjs|css|json|map|png|jpe?g|gif|svg|webp|ico|woff2?|ttf)$/i
            .test(ext);
          var rank = verifyFieldRank(field, path);
          var tag = path + ' r' + rank + ':' + scheme +
            '://' + (host || '-') +
            (ext ? '.' + ext.toLowerCase() : '') +
            ' len=' + raw.length;
          function accept(url, kind) {
            if (seen[url]) {
              diag.push(tag + ' dup'); return;
            }
            seen[url] = true;
            candidates.push({ url: url, kind: kind,
              rank: rank, order: candidates.length });
            diag.push(tag + ' OK-' + kind);
          }
          if (u.username || u.password) {
            diag.push(tag + ' reject=userinfo');
          } else if (asset) {
            diag.push(tag + ' reject=static-asset');
          } else if (scheme === 'https') {
            if (!host) {
              diag.push(tag + ' reject=no-host');
            } else if (u.port && u.port !== '443') {
              diag.push(tag + ' reject=port');
            } else if (!knownVerifyHost.test(host)) {
              diag.push(tag + ' reject=unknown-host');
            } else {
              accept(u.href, 'page');
            }
          } else if (isDeepScheme(scheme)) {
            accept(raw, 'deeplink');
          } else {
            diag.push(tag + ' reject=scheme');
          }
        }
        var urlFields = ['url', 'verify_url',
          'verification_url', 'verifyUrl', 'redirect_url',
          'jump_url', 'auth_url', 'schema', 'deep_link',
          'deeplink', 'open_url', 'target_url'];
        (function walk(node, path, depth) {
          if (!node || typeof node !== 'object' ||
              depth > 5) return;
          Object.keys(node).slice(0, 60).forEach(
            function (k) {
              var v = node[k];
              var pth = path ? path + '.' + k : k;
              if (urlFields.indexOf(k) >= 0) {
                describe(k, pth, v);
              }
              walk(v, pth, depth + 1);
            });
        })(packedData, 'data', 0);
        candidates.sort(function (a, b) {
          if (a.rank !== b.rank) return a.rank - b.rank;
          if (a.kind !== b.kind) {
            return a.kind === 'page' ? -1 : 1;
          }
          return a.order - b.order;
        });
        var urls = candidates.slice(0, 6).map(
          function (c) { return c.url; });
        return { url: urls[0] || '', urls: urls,
          diag: diag.slice(0, 12).join(' | ') ||
            'no url/schema field at all' };
      }
      // Decision = resp merged with resp.data, unwrapping
      // verify_decision / verify_center_decision_conf /
      // decision_conf (object or JSON string) for missing
      // fields. The old code only kept resp.data and looked
      // for a component global that is never exposed until
      // decision.url (the official verify JS bundle) is
      // loaded as a script with React present.
      function asObject(v) {
        if (v && typeof v === 'object') return v;
        if (typeof v === 'string' &&
            v.trim().indexOf('{') === 0) {
          try { return JSON.parse(v); } catch (e) {}
        }
        return null;
      }
      function unwrapDecision(raw, depth) {
        var out = {};
        Object.keys(raw || {}).forEach(function (k) {
          out[k] = raw[k];
        });
        if ((depth || 0) >= 4) return out;
        ['verify_decision', 'verify_center_decision_conf',
          'decision_conf'].forEach(function (key) {
          var child = asObject(raw && raw[key]);
          if (!child) return;
          var nested = unwrapDecision(child, (depth || 0) + 1);
          Object.keys(nested).forEach(function (k) {
            if (out[k] == null ||
                String(out[k]).trim() === '') {
              out[k] = nested[k];
            }
          });
        });
        return out;
      }
      function decisionOf(value) {
        var merged = {};
        Object.keys(value || {}).forEach(function (k) {
          merged[k] = value[k];
        });
        var data = (value && value.data) || {};
        Object.keys(data).forEach(function (k) {
          merged[k] = data[k];
        });
        delete merged.data;
        return unwrapDecision(merged, 0);
      }
      function parseBizParams(raw) {
        var out = {};
        var obj = asObject(raw);
        if (obj) {
          Object.keys(obj).forEach(function (k) {
            if (obj[k] != null &&
                typeof obj[k] !== 'object') {
              out[k] = String(obj[k]);
            }
          });
          return out;
        }
        if (typeof raw === 'string' &&
            raw.indexOf('=') >= 0) {
          raw.split('&').forEach(function (part) {
            var eq = part.indexOf('=');
            if (eq > 0) {
              try {
                out[decodeURIComponent(part.slice(0, eq))] =
                  decodeURIComponent(
                    part.slice(eq + 1).replace(/\+/g, '%20'));
              } catch (e) {
                out[part.slice(0, eq)] = part.slice(eq + 1);
              }
            }
          });
        }
        return out;
      }
      // decision.url / verify_url / h5_url is the official
      // verify component script (string, or {host,path}),
      // NOT a page to open. Exact ByteDance static hosts.
      function resolveComponentUrl(decision) {
        var keys = ['url', 'verify_url', 'h5_url'];
        for (var i = 0; i < keys.length; i++) {
          var raw = decision[keys[i]];
          var addr = '';
          var obj = asObject(raw);
          if (typeof raw === 'string') {
            addr = raw.trim();
            if (addr.indexOf('{') === 0 ||
                addr.indexOf('[') === 0) continue;
          } else if (obj) {
            var host = String(obj.host || '').trim()
              .replace(/^https:\/\//i, '');
            var path = String(obj.path || '').trim();
            if (host) {
              if (path.indexOf('/') !== 0) path = '/' + path;
              addr = 'https://' + host + path;
            }
          }
          if (!addr) continue;
          try {
            var u = new URL(addr, api);
            if (u.protocol === 'https:' && !u.username &&
                !u.password &&
                knownVerifyHost.test(
                  u.hostname.toLowerCase())) {
              return u.href;
            }
          } catch (e) {}
        }
        return '';
      }
      function loadScriptOnce(src, useCors) {
        return new Promise(function (resolve, reject) {
          var script = document.createElement('script');
          script.charset = 'utf-8';
          if (useCors) script.crossOrigin = 'anonymous';
          script.src = src;
          var timer = setTimeout(function () {
            script.remove();
            reject(new Error('component timeout'));
          }, 15000);
          script.onload = function () {
            clearTimeout(timer); resolve();
          };
          script.onerror = function () {
            clearTimeout(timer); script.remove();
            if (useCors) {
              loadScriptOnce(src, false)
                .then(resolve, reject);
            } else {
              reject(new Error('component unavailable'));
            }
          };
          document.head.appendChild(script);
        });
      }
      function waitReact() {
        if (window.React && window.ReactDOM) {
          return Promise.resolve(true);
        }
        return new Promise(function (resolve) {
          var timer = setTimeout(function () {
            resolve(!!(window.React && window.ReactDOM));
          }, 10000);
          window.__pinelyReactReady = function () {
            clearTimeout(timer);
            resolve(!!(window.React && window.ReactDOM));
          };
        });
      }
      // Official component, single options object +
      // verifyFinishCallback({status:true}). Renders
      // itself fullscreen; native expands this WebView.
      function runComponent(decision, general, pending) {
        var resourceUrl = resolveComponentUrl(decision);
        if (!resourceUrl) return Promise.resolve('failed');
        decision.url = resourceUrl;
        var host = '';
        try { host = new URL(resourceUrl).hostname; }
        catch (e) {}
        post({ type: 'verifyLog', text:
          '汽水2046 加载官方验证组件 host=' + host });
        post({ type: 'challengeVisible' });
        return waitReact().then(function (hasReact) {
          if (!hasReact) {
            post({ type: 'verifyLog', text:
              '汽水2046 React未就绪，组件无法渲染' });
            return 'failed';
          }
          window.ucSecondVerifyReact = window.React;
          window.ucSecondVerifyReactDom = window.ReactDOM;
          window['$$account_verify_portrait_id'] =
            String(decision.verify_portrait_id || portrait);
          var event = asObject(decision.event_params) || {};
          var resource = new URL(resourceUrl);
          resource.searchParams.set('aid', '386088');
          resource.searchParams.set('verify_reason',
            String(event.verify_reason || ''));
          resource.searchParams.set('verify_scene',
            String(event.verify_scene || ''));
          var load = typeof window.ucWebSecondVerify ===
              'function'
            ? Promise.resolve()
            : loadScriptOnce(resource.href, true);
          return load.then(function () {
            if (typeof window.ucWebSecondVerify !==
                'function') {
              throw new Error('verification unavailable');
            }
            var box = document.getElementById('pinely-verify');
            if (box) box.style.display = 'block';
            var rootEl =
              document.getElementById('pinely-verify-root');
            if (rootEl) rootEl.replaceChildren();
            return new Promise(function (resolve) {
              var finished = false;
              var timer = setTimeout(function () {
                finish({ status: false });
              }, 300000);
              function finish(r) {
                if (finished) return;
                finished = true;
                clearTimeout(timer);
                window.__pinelyVerifyCancel = null;
                var box2 =
                  document.getElementById('pinely-verify');
                if (box2) box2.style.display = 'none';
                var st = r && r.status;
                resolve(st === true || st === 1 ||
                  st === 'success' || st === 'true'
                  ? 'verified' : 'failed');
              }
              window.__pinelyVerifyCancel = function () {
                finish({ status: false });
              };
              var options = {};
              Object.keys(decision).forEach(function (k) {
                options[k] = decision[k];
              });
              options.aid = 386088;
              options.isNewVerifyUI = true;
              options.event_params = event;
              options.generalParams = general;
              options.verifyFinishCallback = finish;
              options.newSecondVerifyWebOptions = {
                host: api, verifyAppName: '汽水音乐移动端' };
              options.newSecondVerificationCall = {
                reportAppLog: function () {} };
              options.fun =
                decision.verify_from === 'verify_center'
                  ? 'verify_center' : 'verify';
              options.uc_account_verify_version = '1.0.29';
              options.monitorTime = {
                startTime: Date.now(),
                fetchEndTime: Date.now(),
                scriptLoadStartTime: 0,
                scriptLoadEndTime: Date.now(),
                renderStartTime: Date.now() };
              window.ucWebSecondVerify(options);
            });
          }).then(function (result) {
            if (result === 'verified') {
              markVerifyDone(pending);
            } else {
              post({ type: 'challengeHidden' });
              post({ type: 'verifyLog', text:
                '汽水2046 验证组件未完成（取消/超时/失败）' });
            }
            return result;
          });
        }).catch(function (e) {
          post({ type: 'challengeHidden' });
          post({ type: 'verifyLog', text:
            '汽水2046 验证组件加载失败：' +
            scrubForLog(e && e.message || e) });
          return 'failed';
        });
      }
      // Resolves 'verified' (component completed in-page),
      // 'url' (official verify page/deep link handed to
      // native; caller pauses polling until the done
      // signal, then resends), or 'failed'.
      function runVerification(data, common) {
        var decision = decisionOf(data);
        if (!decision.verify_portrait_id) {
          decision.verify_portrait_id = portrait;
        }
        var biz = parseBizParams(decision.biz_params);
        var fingerprint = bizFingerprint(biz);
        if (verifyState.done) {
          if (fingerprint ===
              verifyState.doneFingerprint) {
            return Promise.resolve('verified');
          }
          resetVerifyState('新2046挑战');
        }
        if (verifyState.urlOpen) return Promise.resolve('url');
        if (verifyState.running) {
          return verifyState.promise ||
            Promise.resolve('failed');
        }
        if (verifyState.packs >= MAX_VERIFY_PACKS) {
          post({ type: 'verifyLog', text:
            '汽水2046已pack ' + verifyState.packs +
            ' 次仍未通过，不再自动重pack，等刷新二维码' });
          return Promise.resolve('failed');
        }
        verifyState.packs += 1;
        verifyState.fingerprint = fingerprint;
        verifyState.running = true;
        var general = {
          device_id: device.id, install_id: device.install,
          did: device.id, iid: device.install,
          device_platform: 'PC', version_code: '3.5.2' };
        post({ type: 'verifyLog', text:
          '汽水2046 decision verify_from=' +
          String(decision.verify_from || '-') +
          ' bizKeys=' + Object.keys(biz).join(',') +
          ' hasUrl=' + !!decision.url +
          ' hasVerifyUrl=' + !!decision.verify_url });
        var expand = Promise.resolve();
        if (decision.verify_from === 'verify_center' ||
            !resolveComponentUrl(decision)) {
          // Pack form is the flattened decision (objects
          // JSON-stringified) + aid + general, minus
          // is_login — biz_params alone is not enough.
          var packBody = new URLSearchParams();
          Object.keys(decision).forEach(function (k) {
            var v = decision[k];
            if (v == null) return;
            packBody.set(k, typeof v === 'object'
              ? JSON.stringify(v) : String(v));
          });
          packBody.set('aid', '386088');
          packBody.delete('is_login');
          Object.keys(general).forEach(function (k) {
            packBody.set(k, String(general[k]));
          });
          expand = request(
            '/passport/safe/pack_verify_ways_data/',
            { aid: '386088' }, String(packBody))
          .then(function (packed) {
            post({ type: 'verifyLog', text:
              '汽水2046 pack_verify_ways_data 响应形状=' +
              shapeOf(packed) });
            var expanded = decisionOf(packed);
            Object.keys(expanded).forEach(function (k) {
              decision[k] = expanded[k];
            });
            if (!decision.verify_portrait_id) {
              decision.verify_portrait_id = portrait;
            }
          });
        }
        verifyState.promise = expand.then(function () {
          // biz_params AFTER expansion (pack may replace
          // them); token/next never ride the resend.
          biz = parseBizParams(decision.biz_params);
          var pending = {};
          Object.keys(biz).forEach(function (k) {
            if (k !== 'token' && k !== 'next') {
              pending[k] = biz[k];
            }
          });
          if (decision.verify_ticket &&
              !pending.verify_ticket) {
            pending.verify_ticket =
              String(decision.verify_ticket);
          }
          post({ type: 'verifyLog', text:
            '汽水2046 重发参数keys=' +
            Object.keys(pending).join(',') });
          function openVerifyPage() {
            var picked = packVerifyUrl(decision);
            post({ type: 'verifyLog', text:
              '汽水2046 pack url/schema 候选诊断：' +
              picked.diag });
            var componentUrl =
              resolveComponentUrl(decision);
            var urls = picked.urls.filter(function (u) {
              return u !== componentUrl;
            });
            if (!urls.length) return '';
            verifyState.pendingResend = pending;
            verifyState.urlOpen = true;
            verifyState.cycle += 1;
            var cycle = verifyState.cycle;
            window.__pinelyVerifyDone = function () {
              if (verifyState.done) return 'already-done';
              if (!verifyState.urlOpen ||
                  verifyState.cycle !== cycle) return false;
              markVerifyDone(verifyState.pendingResend);
              return true;
            };
            verifyState.waitDone = new Promise(
              function (resolve) {
                verifyState.doneResolve = resolve;
                setTimeout(function () {
                  if (!verifyState.done &&
                      verifyState.urlOpen &&
                      verifyState.cycle === cycle) {
                    resetVerifyState('等待验证超时');
                  }
                }, 300000);
              });
            post({ type: 'challengeUrl',
              url: urls[0], urls: urls });
            return 'url';
          }
          return runComponent(decision, general, pending)
            .then(function (result) {
              if (result === 'verified') return result;
              var viaUrl = openVerifyPage();
              post({ type: 'verifyLog', text: viaUrl
                ? '汽水2046 组件未完成，改走 pack ' +
                  'url/schema 官方验证页/深链'
                : '汽水2046 组件未完成且无可用 ' +
                  'url/schema，无法完成验证' });
              return viaUrl || 'failed';
            });
        }).catch(function (e) {
          post({ type: 'verifyLog', text:
            '汽水2046 pack_verify_ways_data 失败：' +
            scrubForLog(e && e.message || e) });
          return 'failed';
        }).then(function (result) {
          verifyState.running = false;
          return result;
        });
        return verifyState.promise;
      }
      function loadSDK() {
        return new Promise(function (resolve, reject) {
          var script = document.createElement('script');
          script.charset = 'utf-8';
          script.src = 'https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/glue/1.0.0.36/sdk-glue.js';
          var timer = setTimeout(function () {
            reject(new Error('汽水官方登录组件加载超时'));
          }, 20000);
          script.onload = function () { clearTimeout(timer); resolve(); };
          script.onerror = function () {
            clearTimeout(timer);
            reject(new Error('汽水官方登录组件无法加载'));
          };
          document.head.appendChild(script);
        }).then(function () {
          window._SdkGlueInit({
            self: { aid: 386088, pageId: 24554 },
            bdms: { aid: 386088, paths: ['/passport'] }
          });
          var deadline = Date.now() + 20000;
          function wait() {
            if (typeof (window.bdms || {}).init === 'function' &&
                !(window._SdkGlueLoadingMap || {}).bdms) {
              return Promise.resolve();
            }
            if (Date.now() > deadline) {
              return Promise.reject(
                new Error('汽水官方登录组件初始化超时'));
            }
            return delay(100).then(wait);
          }
          return wait();
        }).then(function () {
          var info = {
            hardwareConcurrency: navigator.hardwareConcurrency,
            webdriver: navigator.webdriver === true,
            plugins: (navigator.plugins || []).length,
            innerHeight: innerHeight, innerWidth: innerWidth,
            outerHeight: outerHeight, outerWidth: outerWidth,
            notificationPermission:
              (window.Notification || {}).permission || 'none',
            request_host: location.host,
            request_pathname: location.pathname,
            browser: { t: String(Date.now()).split('').reverse().join('') }
          };
          sourceInfo = Array.from(
            new TextEncoder().encode(JSON.stringify(info)),
            function (v) { return (v ^ 5).toString(16); }).join('');
          var options = {
            aid: 386088, service: 'api.qishui.com', host: api,
            unionHost: '', union: false, needFid: false, fid: '',
            migrate_priority: 0
          };
          return request('/ttwid/check/', null,
            JSON.stringify(options), true).then(function (state) {
            if (!Number.isFinite(Number(state.status_code))) {
              throw new Error('汽水浏览器会话初始化失败');
            }
            if (Number(state.status_code) > 1001) {
              var next = Object.assign({}, options,
                { migrate_info: state.migrate_info });
              return request('/ttwid/register/', null,
                JSON.stringify(next), true).then(function (reg) {
                if (Number(reg.status_code) !== 0) {
                  throw new Error('汽水浏览器会话注册失败');
                }
              });
            }
          });
        });
      }
      var common = null;
      function login() {
        return loadSDK().then(function () {
          common = {
            aid: '386088', passport_jssdk_version: '2.4.13',
            passport_jssdk_type: 'normal', is_from_ttaccountsdk: '1',
            account_sdk_source: 'web', language: 'zh',
            is_new_login: '1', is_from_iesaccountsaas: '1',
            device_platform: 'PC', version_code: '3.7.0',
            device_id: device.id, did: device.id,
            install_id: device.install, iid: device.install,
            biz_trace_id: trace, p_js_v: '2.4.13', p_js_t: 'pro',
            p_ver: '1.0.29'
          };
          var extra = {
            next: api, need_logo: 'false',
            need_short_url: 'false', is_new_login: '1'
          };
          var qrFields = Object.assign({}, common, extra);
          if (verifyState.done && verifyState.resendParams) {
            Object.keys(verifyState.resendParams)
              .forEach(function (k) {
                if (!(k in qrFields)) {
                  qrFields[k] =
                    verifyState.resendParams[k];
                }
              });
            qrFields.isResend = 'true';
          }
          return request('/passport/web/get_qrcode/',
            qrFields, undefined)
          .then(function (value) {
            var data = checked(value, '取码');
            var original = new URL(data.qrcode_index_url);
            var scanToken = original.searchParams.get('token');
            if (original.origin !== 'https://bff-pc.qishui.com' ||
                !scanToken || typeof data.token !== 'string') {
              throw new Error('汽水返回的二维码无效');
            }
            var scan = new URL(
              'https://bff-pc.qishui.com/light/invoke/scan_login');
            scan.search = String(new URLSearchParams({
              token: scanToken, os: 'Windows',
              computer_name: 'Pinely'
            })).replace(/\+/g, '%20');
            post({ type: 'qr', url: scan.href });
            var body = String(new URLSearchParams(
              Object.assign({}, extra,
                { is_frontier: 'true', token: data.token })));
            var deadline = Date.now() + 210000;
            var challengeExtended = false;
            var disconnects = 0;
            var challengePosted = false;
            function poll() {
              if (Date.now() >= deadline) {
                throw new Error('汽水二维码已过期，请刷新二维码重试');
              }
              return delay(2000).then(function () {
                var pollBody = body;
                var pollCommon = common;
                if (verifyState.resendParams) {
                  var params = new URLSearchParams(body);
                  Object.keys(verifyState.resendParams)
                    .forEach(function (k) {
                      var v = verifyState.resendParams[k];
                      // Append-only: biz_params must never
                      // overwrite token/next/is_frontier.
                      if (v != null &&
                          typeof v !== 'object' &&
                          !params.has(k)) {
                        params.set(k, String(v));
                      }
                    });
                  pollBody = String(params);
                  pollCommon = Object.assign({}, common,
                    { isResend: 'true' });
                }
                return request('/passport/web/check_qrconnect/',
                  pollCommon, pollBody);
              }).then(function (value) {
                disconnects = 0;
                var result = checked(value, '扫码轮询');
                var state = String(result && result.status);
                if (state === 'confirmed' || state === '3') {
                  post({ type: 'confirmed' });
                  return;
                }
                if (state === 'scanned' || state === '2') {
                  post({ type: 'status',
                    text: '已扫码，请在手机上确认', isError: false });
                  return poll();
                }
                if (state === 'new' || state === '1') return poll();
                throw new Error('汽水二维码已失效，请刷新二维码重试');
              }).catch(function (error) {
                if (error && error.sodaCode === 2046) {
                  if (!challengeExtended) {
                    challengeExtended = true;
                    deadline = Math.max(deadline,
                      Date.now() + 600000);
                  }
                  // Run the in-page verification first
                  // (pack -> ucWebSecondVerify -> resend
                  // with biz_params/isResend on this same
                  // token). Only if no component can be
                  // rendered, surface the challenge to the
                  // UI once and keep polling in case the
                  // user verifies in the Soda app.
                  if (verifyState.done) {
                    // Verification claimed done (component
                    // or manual tap) but the resend still
                    // answers 2046. Grace of 2 polls for
                    // server-side propagation, then treat
                    // it as not-actually-verified: reset
                    // and re-pack a FRESH ticket from this
                    // 2046's biz_params instead of resending
                    // the old ticket until QR expiry. This
                    // is the detection a manual tap lacks.
                    verifyState.donePolls += 1;
                    if (verifyState.donePolls < 2) {
                      return delay(3000).then(poll);
                    }
                    resetVerifyState('重发仍2046');
                    challengePosted = false;
                    post({ type: 'status',
                      text: '验证还没生效，正在重新打开验证…',
                      isError: false });
                  }
                  return runVerification(
                    error.sodaData || {}, common)
                  .then(function (result) {
                    // 'url': official verify page is up in
                    // native; keep polling this token —
                    // after 已完成验证 the resend carries
                    // biz_params + verify_ticket.
                    if (result !== 'failed') {
                      challengePosted = false;
                    }
                    if (result === 'failed' &&
                        !challengePosted) {
                      challengePosted = true;
                      post({ type: 'challenge2046',
                        stage: error.sodaStage || '扫码轮询',
                        description:
                          error.sodaDescription || '',
                        verifyUrl: error.sodaVerifyUrl || '',
                        shape: error.sodaShape || '' });
                    }
                    if (result === 'url' &&
                        verifyState.waitDone) {
                      // Pause polling while the verify
                      // page/deep link is open; hammering
                      // check_qrconnect every 3s during
                      // verification burns the challenge.
                      return verifyState.waitDone
                        .then(function () { return poll(); });
                    }
                    return delay(3000).then(poll);
                  });
                }
                if ((error instanceof TypeError ||
                     error.name === 'AbortError') &&
                    ++disconnects <= 2) {
                  return poll();
                }
                throw error;
              });
            }
            return poll();
          });
        });
      }
      function startLogin(attempt) {
        return login().catch(function (error) {
        if (error && error.sodaCode === 2046 &&
            attempt < 2 &&
            error.sodaStage === '取码') {
          return runVerification(error.sodaData || {},
            common || {}).then(function (result) {
            if (result === 'verified') {
              return startLogin(attempt + 1);
            }
            if (result === 'url' && verifyState.waitDone) {
              // Verify page is up; only re-ask for a QR
              // after the user signals completion.
              return verifyState.waitDone.then(
                function (done) {
                  if (done) return startLogin(attempt + 1);
                  post({ type: 'challenge2046',
                    stage: error.sodaStage || '',
                    description:
                      error.sodaDescription || '',
                    verifyUrl: error.sodaVerifyUrl || '',
                    shape: error.sodaShape || '' });
                });
            }
            post({ type: 'challenge2046',
              stage: error.sodaStage || '',
              description: error.sodaDescription || '',
              verifyUrl: error.sodaVerifyUrl || '',
              shape: error.sodaShape || '' });
          });
        }
        if (error && error.sodaCode === 2046) {
          post({ type: 'challenge2046',
            stage: error.sodaStage || '',
            description: error.sodaDescription || '',
            verifyUrl: error.sodaVerifyUrl || '',
            shape: error.sodaShape || '' });
          return;
        }
        var message = /^汽水/.test(error.message || '')
          ? error.message
          : '汽水登录连接中断，请检查网络后刷新二维码重试';
        post({ type: 'error', text: message });
        });
      }
      startLogin(0);
    })();
    </script></body></html>
    """#
}

/// Blocks every redirect in the 2046 verify-host proxy.
private final class SodaProxyRedirectBlocker: NSObject,
    URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

/// 2046 identity-verification page (pack url fallback).
/// Shares the login session's non-persistent data store,
/// so completing verification is visible to the paused
/// polling page — bounded instead by navigation policy:
/// EVERY main-frame navigation must stay on allowlisted
/// ByteDance https hosts, http is upgraded, app deep
/// links must match the exact-scheme allowlist, and
/// everything else is blocked and reported via onBlocked.
private struct SodaChallengeWebView: View {
    var url: URL
    var dataStore: WKWebsiteDataStore
    var onDone: () -> Void
    var onBlocked: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            SodaChallengeWebViewRepresentable(
                url: url, dataStore: dataStore,
                onBlocked: onBlocked)
                .frame(maxWidth: .infinity)
                .frame(height: 420)
                .padding(.horizontal, 16)
                .clipShape(RoundedRectangle(cornerRadius: 14))
            Button("已完成验证") { onDone() }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
        }
    }
}

private struct SodaChallengeWebViewRepresentable:
    UIViewRepresentable {
    var url: URL
    var dataStore: WKWebsiteDataStore
    var onBlocked: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onBlocked: onBlocked)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = dataStore
        let webView = WKWebView(frame: .zero,
                                configuration: configuration)
        webView.customUserAgent = SodaMusicClient.pcUserAgent
        webView.navigationDelegate = context.coordinator
        webView.uiDelegate = context.coordinator
        context.coordinator.loadedURL = url
        webView.load(URLRequest(url: url))
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        context.coordinator.onBlocked = onBlocked
        // A fresh challenge round replaces the URL while
        // this view stays up; makeUIView alone would keep
        // showing the previous round's page.
        if context.coordinator.loadedURL != url {
            context.coordinator.loadedURL = url
            webView.load(URLRequest(url: url))
        }
    }

    static func dismantleUIView(
        _ webView: WKWebView, coordinator: Coordinator
    ) {
        // Stop only — never wipe cookies here, the store
        // is shared with the still-polling login page.
        webView.stopLoading()
    }

    final class Coordinator: NSObject, WKNavigationDelegate,
        WKUIDelegate {
        var onBlocked: () -> Void
        var loadedURL: URL?
        private var blocked = false

        init(onBlocked: @escaping () -> Void) {
            self.onBlocked = onBlocked
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard navigationAction.targetFrame?.isMainFrame == true,
                  let target = navigationAction.request.url
            else {
                decisionHandler(.allow)
                return
            }
            if target.absoluteString == "about:blank"
                || SodaVerifyURLPolicy.isAllowedVerifyURL(target) {
                decisionHandler(.allow)
                return
            }
            decisionHandler(.cancel)
            if target.scheme?.lowercased() == "http",
               var components = URLComponents(
                   url: target, resolvingAgainstBaseURL: false) {
                components.scheme = "https"
                if let upgraded = components.url,
                   SodaVerifyURLPolicy
                       .isAllowedVerifyURL(upgraded) {
                    loadedURL = upgraded
                    webView.load(URLRequest(url: upgraded))
                    return
                }
            }
            if SodaVerifyURLPolicy.isAllowedDeepLink(target) {
                UIApplication.shared.open(target) { _ in }
                return
            }
            RunLogStore.shared.log(
                "汽水2046验证页跳转到不允许地址，已拦截："
                + SodaVerifyURLPolicy.urlForLog(target),
                level: .warning, category: "qishui")
            if !blocked {
                blocked = true
                onBlocked()
            }
        }

        func webView(
            _ webView: WKWebView,
            createWebViewWith configuration: WKWebViewConfiguration,
            for navigationAction: WKNavigationAction,
            windowFeatures: WKWindowFeatures
        ) -> WKWebView? {
            nil
        }
    }
}

#endif
