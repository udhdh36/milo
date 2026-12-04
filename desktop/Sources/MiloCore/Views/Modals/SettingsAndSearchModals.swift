import AppKit
import SwiftUI

public struct SettingsModalView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var branchPrefixDraft = ""
    @State private var projectsRootDraft = ""
    @State private var editProjName = ""
    @State private var editProjSub = ""
    @State private var editProjBranch = ""
    @State private var editProjPath = ""
    @State private var showInternalPairHostSheet = false
    @State private var confirmResetDemo = false
    @State private var expandedConfigProvider: String? = nil
    @State private var providerApiKeyDraft = ""
    @State private var providerBaseUrlDraft = ""
    @State private var providerDefaultModelDraft = ""
    @State private var providerModelsDraft = ""
    @State private var relayUrlDraft = ""
    @State private var customTunnelDraft = ""
    @State private var tunnelBusy = false
    @State private var showAdvancedConnection = false
    @State private var rotatingOffer = false
    @State private var customThemeHexDraft = ""
    @State private var confirmDeleteProject: ProjectItem? = nil

    public init(store: AppStore) {
        self.store = store
    }

    private var state: AppState { store.state }

    // Same icons as the Android settings root list (SettingsView.kt).
    private var navItems: [(SettingsCategory, String, MiloIcon)] {
        [
            (.APPEARANCE, L("外观与语言", "Appearance & Language"), .THEME_TOGGLE),
            (.EXECUTION, L("默认模型与权限", "Models & Permissions"), .SPARKLE),
            (.HOSTS, L("设备连接", "Devices & Pairing"), .DEVICES),
            (.SUBSCRIPTIONS, L("提供商与用量", "Providers & Usage"), .USAGE),
            (.PROJECT_MANAGEMENT, L("项目与 Worktree", "Projects & Worktree"), .FOLDER),
            (.NOTIFICATIONS, L("通知与后台保活", "Notifications & Stream"), .ZAP),
            (.INTERACTION, L("交互与展示偏好", "Interaction & Layout"), .PANEL),
            (.DATA_STORAGE, L("数据与缓存管理", "Data & Cache"), .ARCHIVE),
            (.ABOUT, L("关于 Milo", "About Milo"), .CODE)
        ]
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(L("偏好设置", "Preferences"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { store.closeSettings() }
            }
            .padding(.horizontal, 20)
            .frame(height: 54)
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            HStack(spacing: 0) {
                // Left Category Nav
                ScrollView {
                    VStack(spacing: 4) {
                        ForEach(navItems, id: \.0) { cat, label, icon in
                            let active = state.settingsCategory == cat
                            Button {
                                store.setSettingsCategory(cat)
                            } label: {
                                HStack(spacing: 9) {
                                    MiloIconView(icon, size: 17)
                                        .foregroundStyle(active ? palette.accent : palette.textSecondary)
                                    Text(label)
                                        .font(.system(size: MiloTypography.base, weight: active ? .semibold : .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                        .truncationMode(.tail)
                                    Spacer(minLength: 4)
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 38)
                                .background(active ? palette.bgActive : Color.clear, in: RoundedRectangle(cornerRadius: 9))
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                    .padding(12)
                }
                .frame(width: 218)
                .background(palette.bgSidebar)
                .overlay(alignment: .trailing) { Rectangle().fill(palette.border).frame(width: 1) }

                // Right Content
                ScrollViewReader { scrollProxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 18) {
                            settingsBody
                        }
                        .padding(20)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(maxWidth: .infinity)
                    .onChange(of: expandedConfigProvider) { _, newVal in
                        if newVal == "Custom" {
                            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                                withAnimation(.easeOut(duration: 0.2)) {
                                    scrollProxy.scrollTo("custom_provider_form", anchor: .bottom)
                                }
                            }
                        }
                    }
                }
            }
        }
        .frame(minWidth: 740, idealWidth: 856, maxWidth: 900, minHeight: 520, idealHeight: 600, maxHeight: 680)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            if !showInternalPairHostSheet && !confirmResetDemo && confirmDeleteProject == nil {
                store.closeSettings()
                return .handled
            }
            return .ignored
        }
        .onAppear {
            branchPrefixDraft = state.defaultBranchPrefix
            projectsRootDraft = state.defaultProjectsRootPath
            customThemeHexDraft = state.customThemeColorHex
            store.refreshLocalCacheBytes()
        }
        .sheet(isPresented: $showInternalPairHostSheet) {
            ZStack(alignment: .topTrailing) {
                PairHostModalView(store: store, initialTab: .remote) {
                    showInternalPairHostSheet = false
                }
                ToastOverlayView(store: store)
                    .zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .alert(
            L("删除项目「\(confirmDeleteProject?.name ?? "")」？", "Delete project \"\(confirmDeleteProject?.name ?? "")\"?"),
            isPresented: Binding(
                get: { confirmDeleteProject != nil },
                set: { if !$0 { confirmDeleteProject = nil } }
            )
        ) {
            Button(L("确认删除", "Delete"), role: .destructive) {
                if let p = confirmDeleteProject {
                    store.deleteProject(p.id, deleteInnerSessions: false)
                    store.showToast(L("已删除项目「\(p.name)」", "Deleted project \"\(p.name)\""))
                }
                confirmDeleteProject = nil
            }
            Button(L("取消", "Cancel"), role: .cancel) { confirmDeleteProject = nil }
        } message: {
            Text(L("将移除项目纳管记录，项目内的历史会话将保留在独立对话列表中。", "This removes the project entry while keeping its chat threads in your standalone list."))
        }
        .alert(L("恢复初始完整演示数据？", "Reset to Initial Demo Data?"), isPresented: $confirmResetDemo) {
            Button(L("确认重置", "Reset"), role: .destructive) {
                store.resetDemoData()
                store.showToast(L("已恢复初始演示数据", "Demo data restored"))
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        } message: {
            Text(L("将清空当前自定义对话、Bot 与项目修改，并恢复默认种子数据。", "This clears your custom chats, Bots, and project edits and restores default seed data."))
        }
    }

    @ViewBuilder
    private var settingsBody: some View {
        switch state.settingsCategory {
        case .APPEARANCE:
            settingsSection(L("语言与外观", "Language & Appearance")) {
                settingsRow(L("界面语言", "Language")) {
                    HStack(spacing: 6) {
                        ForEach(AppLanguage.allCases, id: \.self) { lang in
                            MiloPillButton(title: lang.optionLabel, isActive: state.appLanguage == lang) {
                                store.setAppLanguage(lang)
                            }
                        }
                    }
                }
                Divider()
                settingsRow(L("外观模式", "Appearance")) {
                    HStack(spacing: 6) {
                        ForEach([
                            (ThemeMode.SYSTEM, L("跟随系统", "System")),
                            (.LIGHT, L("浅色", "Light")),
                            (.DARK, L("深色", "Dark"))
                        ], id: \.0) { mode, title in
                            MiloPillButton(title: title, isActive: state.themeMode == mode) {
                                store.setThemeMode(mode)
                            }
                        }
                    }
                }
                Divider()
                settingsRow(L("对话字号", "Chat Font Size")) {
                    HStack(spacing: 6) {
                        ForEach([
                            (ChatFontScale.COMPACT, L("紧凑 14.5pt", "Compact 14.5pt")),
                            (.STANDARD, L("标准 15.5pt", "Standard 15.5pt")),
                            (.LARGE, L("大号 17.5pt", "Large 17.5pt"))
                        ], id: \.0) { sc, title in
                            MiloPillButton(title: title, isActive: state.chatFontScale == sc) {
                                store.setChatFontScale(sc)
                            }
                        }
                    }
                }
                Divider()
                settingsRow(L("代码块自动换行", "Wrap Code Blocks")) {
                    MiloSwitch(isOn: state.codeWordWrap) {
                        store.setCodeWordWrap(!state.codeWordWrap)
                    }
                }
            }

            settingsSection(L("主题颜色", "Theme Accent")) {
                VStack(alignment: .leading, spacing: 14) {
                    // Live preview of unread dot, reasoning capsule, underlined link, and user bubble
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(spacing: 8) {
                            ActivityDotView(activity: .COMPLETED_DOT, size: 8)
                            HStack(spacing: 6) {
                                ActivityDotView(activity: .RUNNING, size: 7)
                                Text(L("正在推理", "Reasoning"))
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                            }
                            .padding(.horizontal, 10)
                            .frame(height: 26)
                            .background(palette.bgElevated, in: Capsule())
                            .overlay(Capsule().stroke(palette.accent.opacity(0.32), lineWidth: 1))

                            Text(L("引用链接.swift", "ReferenceLink.swift"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.accent)
                                .underline()

                            Spacer()
                        }

                        HStack {
                            Spacer(minLength: 10)
                            let needBorder = MiloColorMath.bubbleNeedsContrastOutline(
                                bubbleHex: palette.userBubbleHex,
                                canvasHex: palette.bgChatHex
                            )
                            Text(L("我的发送气泡", "My Bubble"))
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                .foregroundStyle(palette.userBubbleText)
                                .padding(.horizontal, 13)
                                .padding(.vertical, 7)
                                .background(palette.userBubble, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(needBorder ? palette.borderStrong : Color.clear, lineWidth: 1)
                                )
                        }
                    }
                    .padding(12)
                    .background(palette.bgChat, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))

                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 8)], spacing: 8) {
                        ForEach(ThemeColorPreset.allCases, id: \.self) { preset in
                            let isSelected = state.themeColorPreset == preset
                            let swatchHex = preset.swatchHex(isDark: palette.isDark, customHex: state.customThemeColorHex)
                            let checkInk = Color(hex: MiloColorMath.contrastingInkHex(fillHex: swatchHex))
                            Button {
                                if preset == .CUSTOM {
                                    let targetHex = MiloColorMath.normalizeHex(customThemeHexDraft) ?? state.customThemeColorHex
                                    customThemeHexDraft = targetHex
                                    store.setCustomThemeColorHex(targetHex)
                                } else {
                                    store.setThemeColorPreset(preset)
                                }
                            } label: {
                                VStack(spacing: 6) {
                                    ZStack {
                                        Circle()
                                            .fill(Color(hex: swatchHex))
                                            .frame(width: 28, height: 28)
                                            .overlay(
                                                Circle().stroke(isSelected ? palette.textPrimary : palette.borderStrong, lineWidth: isSelected ? 2 : 1)
                                            )
                                        if isSelected {
                                            MiloIconView(.CHECK, size: 13)
                                                .foregroundStyle(checkInk)
                                        }
                                    }
                                    Text(preset.label)
                                        .font(.system(size: MiloTypography.xs, weight: isSelected ? .semibold : .regular))
                                        .foregroundStyle(isSelected ? palette.textPrimary : palette.textSecondary)
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 8)
                                .background(isSelected ? palette.bgElevated : Color.clear, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .stroke(isSelected ? palette.borderStrong : Color.clear, lineWidth: 1)
                                )
                                .contentShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }

                    Divider()

                    HStack(spacing: 10) {
                        Circle()
                            .fill(Color(hex: state.customThemeColorHex))
                            .frame(width: 18, height: 18)
                            .overlay(Circle().stroke(palette.borderStrong, lineWidth: 1))
                        Text(L("自定义颜色", "Custom Color"))
                            .font(.system(size: MiloTypography.base))
                            .foregroundStyle(palette.textPrimary)
                        ColorPicker(
                            "",
                            selection: Binding(
                                get: { Color(hex: state.customThemeColorHex) },
                                set: { picked in
                                    if let ns = NSColor(picked).usingColorSpace(.sRGB) {
                                        let hex = String(
                                            format: "#%02X%02X%02X",
                                            Int((ns.redComponent * 255).rounded()),
                                            Int((ns.greenComponent * 255).rounded()),
                                            Int((ns.blueComponent * 255).rounded())
                                        )
                                        customThemeHexDraft = hex
                                        store.setCustomThemeColorHex(hex)
                                    }
                                }
                            ),
                            supportsOpacity: false
                        )
                        .labelsHidden()
                        Spacer()
                        TextField("#2563EB", text: $customThemeHexDraft)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .frame(width: 96)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            .overlay(RoundedRectangle(cornerRadius: 8).stroke(palette.border, lineWidth: 1))
                            .onSubmit {
                                if let norm = MiloColorMath.normalizeHex(customThemeHexDraft) {
                                    customThemeHexDraft = norm
                                    store.setCustomThemeColorHex(norm)
                                } else {
                                    store.showToast(L("请输入 6 位十六进制色值，如 #2563EB", "Enter a 6-digit hex color such as #2563EB"))
                                }
                            }
                        MiloPillButton(title: L("应用", "Apply")) {
                            if let norm = MiloColorMath.normalizeHex(customThemeHexDraft) {
                                customThemeHexDraft = norm
                                store.setCustomThemeColorHex(norm)
                            } else {
                                store.showToast(L("请输入 6 位十六进制色值，如 #2563EB", "Enter a 6-digit hex color such as #2563EB"))
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
            }

        case .EXECUTION:
            let models = store.modelCatalog.filter { $0.provider == state.defaultProviderName }
            let selectedModel = models.first { $0.name == state.defaultModelName || $0.slug == state.defaultModelName } ?? models.first
            let supportedEfforts = selectedModel?.supportedEfforts ?? [.LOW, .MEDIUM, .HIGH]
            let providers = store.availableProviders

            settingsSection(L("新对话默认模型与策略", "Default Model & Execution Policy")) {
                settingsRow(L("默认供应商", "Default Provider")) {
                    let chips = HStack(spacing: 6) {
                        ForEach(providers, id: \.self) { prov in
                            MiloPillButton(title: prov, isActive: state.defaultProviderName == prov) {
                                if let m = store.modelCatalog.first(where: { $0.provider == prov }) {
                                    store.setDefaultModelSelection(providerName: prov, modelName: m.name)
                                }
                            }
                        }
                    }
                    if providers.count > 4 {
                        ScrollView(.horizontal, showsIndicators: false) { chips }
                    } else {
                        chips
                    }
                }
                Divider()
                VStack(alignment: .leading, spacing: 10) {
                    Text(L("默认模型（\(state.defaultProviderName)）", "Default Model (\(state.defaultProviderName))"))
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textPrimary)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 6)], alignment: .leading, spacing: 6) {
                        ForEach(models) { m in
                            MiloPillButton(title: m.name, isActive: state.defaultModelName == m.name) {
                                store.setDefaultModelSelection(providerName: state.defaultProviderName, modelName: m.name)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                Divider()
                VStack(alignment: .leading, spacing: 10) {
                    Text(L("默认推理强度", "Default Reasoning Effort"))
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textPrimary)
                    if supportedEfforts.isEmpty {
                        Text(L("当前模型采用内置自适应推理，无需手动调节档位", "This model uses built-in adaptive reasoning"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textMuted)
                    } else {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 6)], alignment: .leading, spacing: 6) {
                            ForEach(supportedEfforts, id: \.self) { eff in
                                MiloPillButton(
                                    title: SeedData.effortLabel(for: eff, provider: state.defaultProviderName),
                                    isActive: state.defaultReasoningEffort == eff
                                ) {
                                    store.setDefaultModelSelection(
                                        providerName: state.defaultProviderName,
                                        modelName: state.defaultModelName,
                                        effort: eff
                                    )
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                if selectedModel?.supportsFastMode == true {
                    Divider()
                    settingsRow(L("极速输出通道", "Fast Mode")) {
                        MiloSwitch(isOn: state.defaultFastMode) {
                            store.setDefaultModelSelection(
                                providerName: state.defaultProviderName,
                                modelName: state.defaultModelName,
                                fastMode: !state.defaultFastMode
                            )
                        }
                    }
                }
                Divider()
                settingsRow(L("默认执行权限", "Default Permission")) {
                    HStack(spacing: 6) {
                        ForEach(ModelPermission.allCases, id: \.self) { perm in
                            MiloPillButton(title: SeedData.permissionMeta(perm).label, isActive: state.defaultModelPermission == perm) {
                                store.setDefaultPermission(perm)
                            }
                        }
                    }
                }
                Divider()
                settingsRow(L("运行中发送方式", "Mid-Turn Send Mode")) {
                    VStack(alignment: .trailing, spacing: 4) {
                        HStack(spacing: 6) {
                            ForEach(MidTurnSendMode.allCases, id: \.self) { mode in
                                MiloPillButton(title: mode.label, isActive: state.midTurnSendMode == mode) {
                                    store.setMidTurnSendMode(mode)
                                }
                            }
                        }
                        Text(state.midTurnSendMode.hint)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                }
            }

        case .HOSTS:
            let pendingDevices = store.livePairedDevices.filter { $0.status == "PENDING" }
            let approvedDevices = store.livePairedDevices.filter { $0.status == "APPROVED" }
            let hasWifi = !store.hostLANEndpoints.isEmpty
            let tunnelRunning = store.liveTunnelStatus == "running" && !store.liveTunnelURL.isEmpty
            let tunnelStarting = store.liveTunnelStatus == "starting" || tunnelBusy
            let hasRemoteReady = tunnelRunning || !store.liveTailscaleEndpoints.isEmpty || !store.liveRelayURL.isEmpty
            let remoteSwitchOn = tunnelRunning || tunnelStarting

            settingsSection(L("控制电脑", "Managed Hosts")) {
                settingsRow(L("连接其他电脑", "Connect Another Computer")) {
                    MiloPillButton(title: L("添加电脑", "Add Host"), icon: .PLUS) {
                        showInternalPairHostSheet = true
                    }
                }
                ForEach(state.connectedDevices) { dev in
                    Divider()
                    settingsRow(dev.name) {
                        if dev.isCurrent && store.isDaemonConnected {
                            Text(L("当前电脑", "Current Host"))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                        } else {
                            MiloPillButton(title: dev.isCurrent ? L("重连", "Reconnect") : L("切换", "Switch")) {
                                store.selectHostDevice(dev.id)
                            }
                        }
                    }
                }
                if state.connectedDevices.count > 1 {
                    Divider()
                    settingsRow(L("已保存的电脑", "Saved Hosts")) {
                        MiloPillButton(title: L("移除其他", "Remove Others")) {
                            let removed = store.signOutOtherDevices()
                            store.showToast(L("已移除 \(removed) 台其他电脑", "Removed \(removed) other host(s)"))
                        }
                    }
                }
            }

            // 1. Hero Card: Direct QR code + Copy Link / Refresh (zero pairing codes)
            MiloSurfaceCard(padding: 16, radius: 14) {
                HStack(alignment: .center, spacing: 18) {
                    MiloQRCodeCanvasView(text: store.livePairingOfferURI, size: 176)

                    VStack(alignment: .leading, spacing: 12) {
                        HStack(spacing: 8) {
                            Text(L("扫码连接到这台电脑", "Scan to Pair This Computer"))
                                .font(.system(size: MiloTypography.lg, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Spacer()
                            if store.liveOfferExpiresAtUnix > 0 {
                                TimelineView(.periodic(from: .now, by: 1)) { ctx in
                                    let left = max(0, Int(store.liveOfferExpiresAtUnix - Int64(ctx.date.timeIntervalSince1970)))
                                    Text(String(format: "%d:%02d", left / 60, left % 60))
                                        .font(.system(size: MiloTypography.sm, design: .monospaced).monospacedDigit())
                                        .foregroundStyle(left <= 60 ? palette.warning : palette.textMuted)
                                }
                            }
                        }

                        HStack(spacing: 8) {
                            connectionStatusBadge(
                                "Wi-Fi",
                                dotColor: hasWifi ? Color(hex: "#10B981") : palette.textMuted.opacity(0.45)
                            )
                            if tunnelStarting {
                                connectionStatusBadge(L("远程开启中…", "Starting Remote…"), dotColor: palette.warning)
                            } else {
                                connectionStatusBadge(
                                    hasRemoteReady ? L("远程", "Remote") : L("远程未开", "Remote Off"),
                                    dotColor: hasRemoteReady ? Color(hex: "#10B981") : palette.textMuted.opacity(0.45)
                                )
                            }
                        }

                        HStack(spacing: 8) {
                            MiloPillButton(title: L("复制链接", "Copy Link"), icon: .COPY, isActive: true) {
                                let uri = store.livePairingOfferURI
                                guard !uri.isEmpty else {
                                    store.showToast(L("正在生成连接链接…", "Generating pairing link…"))
                                    return
                                }
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(uri, forType: .string)
                                store.showToast(L("已复制连接链接", "Pairing link copied"))
                            }
                            MiloPillButton(title: rotatingOffer ? L("刷新中…", "Refreshing…") : L("刷新二维码", "Refresh QR"), icon: .REFRESH) {
                                guard !rotatingOffer else { return }
                                rotatingOffer = true
                                Task { @MainActor in
                                    _ = await store.refreshPairingOffer(rotate: true)
                                    rotatingOffer = false
                                    store.showToast(L("已刷新二维码", "QR code refreshed"))
                                }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .task {
                if !store.isDaemonConnected {
                    await MiloDaemonSupervisor.shared.ensureRunningIfSupervised(
                        for: MiloDaemonSupervisor.shared.baseWSURL()
                    )
                }
                _ = await store.refreshPairingOffer(rotate: false)
            }

            // 2. Pending approval requests (only visible when a device is waiting)
            if !pendingDevices.isEmpty {
                VStack(spacing: 8) {
                    ForEach(pendingDevices) { dev in
                        HStack(spacing: 12) {
                            MiloIconView(.DEVICES, size: 17)
                                .foregroundStyle(palette.warning)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(L("\(dev.deviceName) 请求连接", "\(dev.deviceName) requests to connect"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                if let fp = dev.safetyFingerprint, !fp.isEmpty {
                                    Text(L("安全码 \(fp)", "Safety Code \(fp)"))
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .foregroundStyle(palette.textSecondary)
                                }
                            }
                            Spacer()
                            MiloPillButton(title: L("拒绝", "Deny")) {
                                Task { @MainActor in
                                    let ok = await store.revokePairedDevice(deviceId: dev.deviceId)
                                    store.showToast(ok ? L("已拒绝「\(dev.deviceName)」", "Denied \"\(dev.deviceName)\"") : L("操作失败", "Action failed"))
                                }
                            }
                            MiloPillButton(title: L("允许", "Allow"), icon: .CHECK, isActive: true) {
                                Task { @MainActor in
                                    let ok = await store.approvePairedDevice(idOrCode: dev.deviceId)
                                    store.showToast(ok ? L("已允许「\(dev.deviceName)」连接", "Allowed \"\(dev.deviceName)\"") : L("操作失败", "Action failed"))
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .background(palette.warningSoft, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .stroke(palette.warning.opacity(0.45), lineWidth: 1)
                        )
                    }
                }
            }

            // 3. Connected devices list
            settingsSection(approvedDevices.isEmpty ? L("已连接设备", "Paired Devices") : L("已连接设备 (\(approvedDevices.count))", "Paired Devices (\(approvedDevices.count))")) {
                if approvedDevices.isEmpty {
                    HStack {
                        Text(L("暂无已连接设备", "No paired devices yet"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textMuted)
                        Spacer()
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 14)
                } else {
                    ForEach(Array(approvedDevices.enumerated()), id: \.element.id) { idx, dev in
                        if idx > 0 { Divider() }
                        HStack(spacing: 12) {
                            MiloIconView(.DEVICES, size: 17)
                                .foregroundStyle(palette.textSecondary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(dev.deviceName)
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                HStack(spacing: 6) {
                                    Circle()
                                        .fill(Color(hex: "#10B981"))
                                        .frame(width: 7, height: 7)
                                    Text(friendlyDeviceTransport(dev.transport))
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                }
                            }
                            Spacer()
                            Button {
                                Task { @MainActor in
                                    let ok = await store.revokePairedDevice(deviceId: dev.deviceId)
                                    store.showToast(ok ? L("已断开「\(dev.deviceName)」", "Disconnected \"\(dev.deviceName)\"") : L("断开失败", "Failed to disconnect"))
                                }
                            } label: {
                                Text(L("断开", "Disconnect"))
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.danger)
                                    .padding(.horizontal, 12)
                                    .frame(height: 30)
                                    .background(palette.dangerSoft, in: Capsule())
                            }
                            .buttonStyle(.miloPlain)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                    }
                }
            }

            // 4. Remote access toggle + collapsible Advanced settings
            MiloSurfaceCard(padding: 0, radius: 14) {
                VStack(spacing: 0) {
                    settingsRow(L("外出远程连接", "Remote Access")) {
                        HStack(spacing: 10) {
                            if tunnelStarting {
                                Text(L("开启中…", "Starting…"))
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.warning)
                            } else if tunnelRunning {
                                Text(L("已开启", "Active"))
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(Color(hex: "#10B981"))
                            } else if !store.liveTailscaleEndpoints.isEmpty {
                                Text(L("已就绪", "Ready"))
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(Color(hex: "#10B981"))
                            }
                            MiloSwitch(isOn: remoteSwitchOn) {
                                if remoteSwitchOn {
                                    Task { @MainActor in
                                        _ = await store.stopTunnel()
                                        store.showToast(L("已关闭远程连接", "Remote access stopped"))
                                    }
                                } else {
                                    guard !tunnelBusy else { return }
                                    tunnelBusy = true
                                    Task { @MainActor in
                                        let res = await store.startQuickTunnel()
                                        tunnelBusy = false
                                        if res.ok {
                                            store.showToast(L("正在开启外出远程连接…", "Starting remote tunnel…"))
                                        } else {
                                            store.showToast(res.error.isEmpty ? L("开启失败，请重试", "Failed to start, please retry") : res.error)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Divider()

                    Button {
                        withAnimation(.easeOut(duration: 0.16)) {
                            showAdvancedConnection.toggle()
                        }
                    } label: {
                        HStack {
                            Text(L("高级设置", "Advanced Settings"))
                                .font(.system(size: MiloTypography.base))
                                .foregroundStyle(palette.textPrimary)
                            Spacer()
                            MiloIconView(showAdvancedConnection ? .CHEVRON_DOWN : .CHEVRON_RIGHT, size: 14)
                                .foregroundStyle(palette.textMuted)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 13)
                    }
                    .buttonStyle(.miloRow)

                    if showAdvancedConnection {
                        Divider()
                        VStack(spacing: 0) {
                            settingsRow(L("新设备需本机确认", "Require Approval for New Devices")) {
                                MiloSwitch(isOn: store.requireDeviceApproval) {
                                    let next = !store.requireDeviceApproval
                                    Task { @MainActor in
                                        _ = await store.setRequireDeviceApproval(next)
                                    }
                                }
                            }

                            if let sc = store.liveSafetyCode, !sc.isEmpty {
                                Divider()
                                settingsRow(L("安全码", "Safety Code")) {
                                    Text(sc)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .foregroundStyle(palette.textSecondary)
                                        .textSelection(.enabled)
                                }
                            }

                            Divider()
                            VStack(alignment: .leading, spacing: 8) {
                                HStack {
                                    Text(L("自定义远程地址", "Custom Remote URL"))
                                        .font(.system(size: MiloTypography.sm, weight: .medium))
                                        .foregroundStyle(palette.textSecondary)
                                    Spacer()
                                    if !store.liveTailscaleEndpoints.isEmpty {
                                        Text(L("Tailscale 已检测", "Tailscale Detected"))
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                    }
                                }
                                HStack(spacing: 8) {
                                    TextField("https://milo.yourdomain.com", text: $customTunnelDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    MiloPillButton(title: L("保存", "Save")) {
                                        let u = customTunnelDraft
                                        Task { @MainActor in
                                            let res = await store.configureCustomTunnel(tunnelUrl: u)
                                            store.showToast(res.ok ? L("已保存远程地址", "Remote URL saved") : res.error)
                                        }
                                    }
                                }
                            }
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                            .onAppear {
                                if customTunnelDraft.isEmpty { customTunnelDraft = store.liveTunnelURL }
                            }

                            Divider()
                            VStack(alignment: .leading, spacing: 8) {
                                Text(L("中继服务器", "Relay Server"))
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textSecondary)
                                HStack(spacing: 8) {
                                    TextField("wss://relay.example.com/v1/relay/host", text: $relayUrlDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    MiloPillButton(title: L("保存", "Save")) {
                                        let draft = relayUrlDraft
                                        Task { @MainActor in
                                            let ok = await store.configureRelay(relayUrl: draft)
                                            store.showToast(ok ? L("已保存中继地址", "Relay URL saved") : L("保存失败", "Failed to save"))
                                        }
                                    }
                                }
                            }
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                            .onAppear {
                                if relayUrlDraft.isEmpty { relayUrlDraft = store.liveRelayURL }
                            }
                        }
                        .background(palette.bgPrimary.opacity(0.45))
                    }
                }
            }

        case .SUBSCRIPTIONS:
            HStack {
                Text(L("提供商与用量（\(store.modelCatalog.count) 个可用模型）", "Providers & Usage (\(store.modelCatalog.count) Models)")).font(.system(size: MiloTypography.base, weight: .semibold))
                Spacer()
                MiloPillButton(title: L("自定义 OpenAI 兼容", "Custom OpenAI-Compatible")) {
                    expandedConfigProvider = (expandedConfigProvider == "Custom") ? nil : "Custom"
                    let cfg = store.providerConfigs["Custom"]
                    providerApiKeyDraft = ""
                    providerBaseUrlDraft = cfg?.baseUrl ?? "https://api.openai.com/v1"
                    providerDefaultModelDraft = cfg?.defaultModel ?? ""
                    providerModelsDraft = cfg?.customModels.joined(separator: ", ") ?? ""
                }
                MiloPillButton(title: L("刷新模型与用量", "Refresh Models & Usage"), icon: .REFRESH) {
                    let cnt = store.refreshHostSubscriptions()
                    store.showToast(L("正在重新探测模型列表与用量（当前 \(cnt) 个通道已启用）", "Refreshing models & usage (\(cnt) enabled)"))
                }
            }
            MiloSurfaceCard(padding: 0, radius: 14) {
                VStack(spacing: 0) {
                    ForEach(Array(state.providerSubscriptions.enumerated()), id: \.element.id) { idx, sub in
                        let isExpanded = expandedConfigProvider == sub.provider
                        let cfg = store.providerConfigs[sub.provider]
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                ProviderLogoView(provider: sub.provider, size: 18)
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 6) {
                                        Text("\(sub.provider) · \(MiloL10n.localize(sub.cliLabel))")
                                            .font(.system(size: MiloTypography.base, weight: .semibold))
                                        if !sub.versionLabel.isEmpty {
                                            Text(sub.versionLabel)
                                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                                .foregroundStyle(palette.textMuted)
                                        }
                                        if cfg?.hasApiKey == true {
                                            Text(L("已配 Key", "Key Set"))
                                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                                .foregroundStyle(palette.accent)
                                        }
                                    }
                                    let subLine: String = {
                                        let plan = MiloQuotaFormatter.compactPlanTier(provider: sub.provider, rawPlan: sub.planLabel)
                                        let detail = MiloL10n.localize(sub.authDetail)
                                        let reset = MiloL10n.localize(sub.windowResetLabel)
                                        if sub.authenticated && !sub.quotaWindows.isEmpty {
                                            if plan.isEmpty { return detail }
                                            return detail.isEmpty ? plan : "\(plan) · \(detail)"
                                        }
                                        let extraDetail = (detail.isEmpty || detail == reset) ? "" : " · \(detail)"
                                        if plan.isEmpty { return "\(reset)\(extraDetail)" }
                                        return "\(plan) · \(reset)\(extraDetail)"
                                    }()
                                    Text(subLine)
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(sub.authenticated ? palette.textSecondary : palette.warning)
                                }
                                Spacer()
                                if !(sub.authenticated && sub.hasQuotaWindow && !sub.quotaWindows.isEmpty) {
                                    Text(
                                        !sub.authenticated
                                            ? L("未登录", "Signed Out")
                                            : (!sub.isEnabled
                                                ? L("已停用", "Disabled")
                                                : (sub.hasQuotaWindow ? "\(sub.windowRemainingPercent)%" : L("按需", "On-Demand")))
                                    )
                                        .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                                        .foregroundStyle(
                                            !sub.authenticated || !sub.isEnabled
                                                ? palette.textMuted
                                                : (sub.hasQuotaWindow && sub.windowRemainingPercent <= 20 ? palette.danger : palette.textSecondary)
                                        )
                                }
                                MiloPillButton(title: isExpanded ? L("收起配置", "Hide") : L("配置密钥", "Configure"), isActive: isExpanded) {
                                    if isExpanded {
                                        expandedConfigProvider = nil
                                    } else {
                                        expandedConfigProvider = sub.provider
                                        providerApiKeyDraft = ""
                                        providerBaseUrlDraft = cfg?.baseUrl ?? (sub.provider == "Ollama" ? "http://127.0.0.1:11434" : "")
                                        providerDefaultModelDraft = cfg?.defaultModel ?? ""
                                        providerModelsDraft = cfg?.customModels.joined(separator: ", ") ?? ""
                                    }
                                }
                                MiloSwitch(isOn: sub.isEnabled) {
                                    store.toggleProviderSubscription(sub.provider)
                                }
                            }
                            if sub.authenticated && sub.hasQuotaWindow {
                                if !sub.quotaWindows.isEmpty {
                                    VStack(alignment: .leading, spacing: 6) {
                                        ForEach(sub.quotaWindows) { win in
                                            MiloQuotaWindowBar(
                                                label: MiloQuotaFormatter.compactWindowLabel(windowId: win.id, rawLabel: win.label),
                                                resetLabel: MiloQuotaFormatter.compactResetCountdown(win.resetLabel),
                                                remainingPercent: win.remainingPercent,
                                                isEnabled: sub.isEnabled,
                                                height: 32
                                            )
                                        }
                                    }
                                    .padding(.leading, 26)
                                } else {
                                    MiloQuotaWindowBar(
                                        label: L("额度", "Quota"),
                                        resetLabel: MiloQuotaFormatter.compactResetCountdown(sub.windowResetLabel),
                                        remainingPercent: sub.windowRemainingPercent,
                                        isEnabled: sub.isEnabled,
                                        height: 32
                                    )
                                    .padding(.leading, 26)
                                }
                            }
                            if isExpanded {
                                VStack(alignment: .leading, spacing: 8) {
                                    SecureField(cfg?.hasApiKey == true ? L("已配置 API Key（留空保持不变）", "API Key configured (leave blank to keep)") : L("输入 API Key", "Enter API Key"), text: $providerApiKeyDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    TextField(L("Base URL（如 Ollama http://127.0.0.1:11434 或中转端点）", "Base URL (e.g. Ollama http://127.0.0.1:11434 or proxy)"), text: $providerBaseUrlDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    TextField(L("默认模型（可选，如 gpt-5.4 / qwen2.5-coder:14b）", "Default Model (optional, e.g. gpt-5.4 / qwen2.5-coder:14b)"), text: $providerDefaultModelDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    HStack {
                                        if cfg?.hasApiKey == true {
                                            MiloPillButton(title: L("清除密钥", "Clear Key")) {
                                                let prov = sub.provider
                                                let base = providerBaseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                                let defMod = providerDefaultModelDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                                let mods = providerModelsDraft.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                                                Task { @MainActor in
                                                    let res = await store.configureProviderDetailed(
                                                        provider: prov,
                                                        apiKey: nil,
                                                        baseUrl: base,
                                                        defaultModel: defMod,
                                                        customModels: mods,
                                                        clearApiKey: true
                                                    )
                                                    store.showToast(res.ok ? L("已清除 \(prov) API Key", "Cleared \(prov) API Key") : (res.error ?? L("清除失败", "Failed to clear")))
                                                    if res.ok { providerApiKeyDraft = "" }
                                                }
                                            }
                                        }
                                        Spacer()
                                        MiloPillButton(title: L("保存到宿主机", "Save to Host"), icon: .CHECK, isActive: true) {
                                            let prov = sub.provider
                                            let key = providerApiKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                            let base = providerBaseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                            let defMod = providerDefaultModelDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                            let mods = providerModelsDraft.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                                            Task { @MainActor in
                                                let res = await store.configureProviderDetailed(provider: prov, apiKey: key.isEmpty ? nil : key, baseUrl: base, defaultModel: defMod, customModels: mods)
                                                store.showToast(res.ok ? L("已保存 \(prov) 配置", "Saved \(prov) configuration") : (res.error ?? L("配置保存失败", "Failed to save configuration")))
                                                if res.ok { expandedConfigProvider = nil }
                                            }
                                        }
                                    }
                                }
                                .padding(.top, 6)
                            }
                        }
                        .padding(14)
                        if idx < state.providerSubscriptions.count - 1 { Divider() }
                    }
                    if expandedConfigProvider == "Custom" && !state.providerSubscriptions.contains(where: { $0.provider == "Custom" }) {
                        Divider()
                        VStack(alignment: .leading, spacing: 8) {
                            Text(L("自定义 OpenAI 兼容通道（Custom）", "Custom OpenAI-Compatible Provider")).font(.system(size: MiloTypography.base, weight: .semibold))
                            SecureField("API Key", text: $providerApiKeyDraft)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .padding(8)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            TextField(L("Base URL (如 https://api.openai.com/v1)", "Base URL (e.g. https://api.openai.com/v1)"), text: $providerBaseUrlDraft)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .padding(8)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            TextField(L("模型列表（逗号分隔，如 my-model-1, my-model-2）", "Models (comma-separated, e.g. my-model-1, my-model-2)"), text: $providerModelsDraft)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .padding(8)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            HStack {
                                Spacer()
                                MiloPillButton(title: L("启用并保存 Custom", "Enable & Save Custom"), icon: .CHECK, isActive: true) {
                                    let key = providerApiKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                    let base = providerBaseUrlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                    let mods = providerModelsDraft.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                                    Task { @MainActor in
                                        let res = await store.configureProviderDetailed(provider: "Custom", apiKey: key, baseUrl: base, defaultModel: mods.first, customModels: mods)
                                        store.showToast(res.ok ? L("已保存 Custom 通道", "Saved Custom provider") : (res.error ?? L("配置保存失败", "Failed to save configuration")))
                                        if res.ok { expandedConfigProvider = nil }
                                    }
                                }
                            }
                        }
                        .padding(14)
                        .id("custom_provider_form")
                    }
                }
            }

        case .PROJECT_MANAGEMENT:
            if let editId = state.settingsEditingProjectId,
               let proj = state.projects.first(where: { $0.id == editId }) {
                MiloPillButton(title: L("返回项目列表", "Back to Projects"), icon: .BACK) {
                    store.setSettingsCategory(.PROJECT_MANAGEMENT)
                }
                MiloSurfaceCard(padding: 18, radius: 14) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(L("编辑项目「\(proj.name)」", "Edit Project \"\(proj.name)\"")).font(.system(size: MiloTypography.lg, weight: .semibold))
                        TextField(L("名称", "Name"), text: $editProjName)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.base))
                            .padding(10)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                        TextField(L("描述", "Description"), text: $editProjSub)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.base))
                            .padding(10)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                        TextField(L("分支", "Branch"), text: $editProjBranch)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.base))
                            .padding(10)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                        TextField(L("目录路径", "Directory Path"), text: $editProjPath)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .padding(10)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                        let canSaveProject = !editProjName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        HStack {
                            Button(L("保存更改", "Save Changes")) {
                                let trimmedName = editProjName.trimmingCharacters(in: .whitespacesAndNewlines)
                                guard !trimmedName.isEmpty else {
                                    store.showToast(L("项目名称不能为空", "Project name cannot be empty"))
                                    return
                                }
                                store.updateProjectAllSettings(
                                    proj.id,
                                    name: trimmedName,
                                    subtitle: editProjSub,
                                    workspacePath: editProjPath,
                                    branch: editProjBranch
                                )
                                store.showToast(L("已保存项目修改", "Project settings saved"))
                            }
                            .buttonStyle(.miloPlain)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.bgSurface)
                            .padding(.horizontal, 16)
                            .frame(height: 36)
                            .background(palette.textPrimary.opacity(canSaveProject ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 10))
                            .disabled(!canSaveProject)
                            Spacer()
                            Button(L("删除项目", "Delete Project")) {
                                confirmDeleteProject = proj
                            }
                            .buttonStyle(.miloPlain)
                            .foregroundStyle(palette.danger)
                        }
                    }
                }
                .onAppear {
                    editProjName = proj.name
                    editProjSub = proj.subtitle
                    editProjBranch = proj.branch
                    editProjPath = proj.workspacePath
                }
                .onChange(of: proj.id) { _, _ in
                    editProjName = proj.name
                    editProjSub = proj.subtitle
                    editProjBranch = proj.branch
                    editProjPath = proj.workspacePath
                }
            } else {
                settingsSection(L("默认 Worktree 与仓库规范", "Default Worktree & Git Rules")) {
                    settingsRow(L("隔离策略", "Isolation Strategy")) {
                        HStack(spacing: 6) {
                            MiloPillButton(title: "Git Worktree", isActive: state.defaultWorkspaceIsolation == .WORKTREE) {
                                store.setDefaultWorkspaceIsolation(.WORKTREE)
                            }
                            MiloPillButton(title: L("本地目录", "Local Directory"), isActive: state.defaultWorkspaceIsolation == .LOCAL) {
                                store.setDefaultWorkspaceIsolation(.LOCAL)
                            }
                        }
                    }
                    Divider()
                    settingsRow(L("Worktree 存放位置", "Worktree Location")) {
                        HStack(spacing: 6) {
                            ForEach(WorktreeLocationMode.allCases, id: \.self) { m in
                                MiloPillButton(title: SeedData.worktreeLocationMeta(m).label, isActive: state.worktreeLocationMode == m) {
                                    store.setWorktreeLocationMode(m)
                                }
                            }
                        }
                    }
                    Divider()
                    settingsRow(L("默认项目根目录", "Default Projects Root")) {
                        HStack(spacing: 6) {
                            TextField("~/Workspace", text: $projectsRootDraft)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .padding(8)
                                .frame(width: 220)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            MiloPillButton(title: L("应用", "Apply")) {
                                store.setDefaultProjectsRootPath(projectsRootDraft)
                                projectsRootDraft = state.defaultProjectsRootPath
                                store.showToast(L("已更新项目根目录", "Projects root updated"))
                            }
                        }
                    }
                    Divider()
                    settingsRow(L("默认分支前缀", "Default Branch Prefix")) {
                        HStack(spacing: 6) {
                            TextField("feat/", text: $branchPrefixDraft)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.base))
                                .padding(8)
                                .frame(width: 120)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                            MiloPillButton(title: L("应用", "Apply")) {
                                store.setDefaultBranchPrefix(branchPrefixDraft)
                                store.showToast(L("已更新前缀", "Branch prefix updated"))
                            }
                        }
                    }
                    Divider()
                    settingsRow(L("新建项目自动初始化 Git", "Auto-Init Git on New Project")) {
                        MiloSwitch(isOn: state.autoInitGitOnCreate) {
                            store.setAutoInitGitOnCreate(!state.autoInitGitOnCreate)
                        }
                    }
                    Divider()
                    settingsRow(L("派生 Worktree 前自动拉取基线", "Auto-Pull Before Creating Worktree")) {
                        MiloSwitch(isOn: state.autoPullBeforeWorktree) {
                            store.setAutoPullBeforeWorktree(!state.autoPullBeforeWorktree)
                        }
                    }
                }

                Text(L("已纳管项目 (\(state.projects.count))", "Managed Projects (\(state.projects.count))")).font(.system(size: MiloTypography.base, weight: .semibold))
                ForEach(state.projects) { p in
                    MiloSurfaceCard(padding: 14, radius: 12) {
                        HStack {
                            Text(p.name).font(.system(size: MiloTypography.base, weight: .semibold))
                            Text(p.branch).font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
                            Spacer()
                            MiloPillButton(title: L("详情配置", "Configure")) {
                                store.openSettingsProjectDetail(p.id)
                            }
                        }
                    }
                }
            }

        case .NOTIFICATIONS:
            settingsSection(L("审批与后台流保活", "Approvals & Background Stream")) {
                settingsRow(L("需要审批或接管时提醒", "Notify on Approval or Takeover")) {
                    MiloSwitch(isOn: state.notifyOnApprovalRequired) {
                        store.setNotifyOnApprovalRequired(!state.notifyOnApprovalRequired)
                    }
                }
                Divider()
                settingsRow(L("任务执行完成后推送提醒", "Notify When Tasks Complete")) {
                    MiloSwitch(isOn: state.notifyOnTaskComplete) {
                        store.setNotifyOnTaskComplete(!state.notifyOnTaskComplete)
                    }
                }
                Divider()
                settingsRow(L("后台保活 SSE 流连接", "Keep Background Stream Alive")) {
                    MiloSwitch(isOn: state.keepBackgroundStreamAlive) {
                        store.setKeepBackgroundStreamAlive(!state.keepBackgroundStreamAlive)
                    }
                }
            }

        case .INTERACTION:
            settingsSection(L("设备列表与交互反馈", "Device Visibility & Feedback")) {
                settingsRow(L("Bot 列表同时展示其他宿主机", "Show Bots from Other Hosts")) {
                    MiloSwitch(isOn: state.showOtherDevices) {
                        store.setShowOtherDevices(!state.showOtherDevices)
                    }
                }
                Divider()
                settingsRow(L("启用微触感与操作反馈", "Enable Micro-Haptics & Feedback")) {
                    MiloSwitch(isOn: state.hapticsEnabled) {
                        store.setHapticsEnabled(!state.hapticsEnabled)
                    }
                }
                Divider()
                VStack(alignment: .leading, spacing: 10) {
                    Text(L("小程序入口布局方案", "Mini-App Entry Layout"))
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textPrimary)
                    HStack(spacing: 6) {
                        ForEach(MiniProgramScheme.allCases, id: \.self) { scheme in
                            MiloPillButton(
                                title: SeedData.miniProgramSchemeMeta(scheme).label,
                                isActive: state.miniProgramScheme == scheme
                            ) {
                                store.setMiniProgramScheme(scheme)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
            }

        case .DATA_STORAGE:
            settingsSection(L("本地缓存与演示数据", "Local Cache & Demo Data")) {
                settingsRow(L("当前本地缓存占用：\(store.localCacheSizeLabel())", "Local Cache Size: \(store.localCacheSizeLabel())")) {
                    MiloPillButton(title: L("清理缓存", "Clear Cache")) {
                        if store.clearMobileLocalCache() {
                            store.showToast(L("已释放本地缓存", "Local cache cleared"))
                        } else {
                            store.showToast(L("当前无需清理", "Cache is already clean"))
                        }
                    }
                }
                Divider()
                settingsRow(L("恢复初始完整演示数据（包含所有 Bot 与会话）", "Restore Initial Demo Data (All Bots & Threads)")) {
                    Button(L("重置演示数据", "Reset Demo Data")) {
                        confirmResetDemo = true
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.danger)
                    .padding(.horizontal, 12)
                    .frame(height: 32)
                    .background(palette.dangerSoft, in: Capsule())
                }
            }

        case .ABOUT:
            MiloSurfaceCard(padding: 20, radius: 14) {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 12) {
                        MiloBrandEmblemView(size: 46, framed: true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("Milo Desktop · 原生 Swift 6 + SwiftUI", "Milo Desktop · Native Swift 6 + SwiftUI"))
                                .font(.system(size: MiloTypography.lg, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Text(L(
                                "版本 v2.35.8 (Build 79)\(store.isDaemonConnected ? " · milod 在线" : " · 等待守护进程")",
                                "Version v2.35.8 (Build 79)\(store.isDaemonConnected ? " · milod online" : " · waiting for daemon")"
                            ))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                        }
                    }
                    Text(L(
                        "采用最新版三栏设计规范与手机端功能同源数据模型，零 WebView 开销，专为高信噪比、大字号易读性与高性能本地协同打造。",
                        "Built on a native three-column architecture sharing the same state model as mobile, with zero WebView overhead for high readability and fast local collaboration."
                    ))
                        .font(.system(size: MiloTypography.base))
                        .foregroundStyle(palette.textSecondary)
                }
            }
            settingsSection(L("系统与隐私架构", "System & Privacy Architecture")) {
                settingsRow(L("连接模式", "Connection Mode")) {
                    Text(L("个人宿主机 CLI 订阅透传", "Personal Host CLI Subscription Passthrough"))
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                }
                Divider()
                settingsRow(L("当前活跃主机", "Active Host")) {
                    Text(store.hostById(store.currentHostId())?.name ?? L("未添加", "None"))
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                }
                Divider()
                settingsRow(L("隐私与数据边界", "Privacy & Data Boundary")) {
                    Text(L("零第三方遥测 · 源码不出宿主", "Zero Telemetry · Source Code Stays on Host"))
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                }
            }
        }
    }

    @ViewBuilder
    private func settingsSection<Content: View>(_ title: String, @ViewBuilder content: @escaping () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)
            MiloSurfaceCard(padding: 0, radius: 14) {
                VStack(spacing: 0) {
                    content()
                }
            }
        }
    }

    @ViewBuilder
    private func settingsRow<Trailing: View>(_ title: String, @ViewBuilder trailing: () -> Trailing) -> some View {
        HStack(spacing: 12) {
            Text(title)
                .font(.system(size: MiloTypography.base))
                .foregroundStyle(palette.textPrimary)
            Spacer()
            trailing()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 13)
    }

    @ViewBuilder
    private func connectionStatusBadge(_ label: String, dotColor: Color) -> some View {
        HStack(spacing: 6) {
            Circle()
                .fill(dotColor)
                .frame(width: 7, height: 7)
            Text(label)
                .font(.system(size: MiloTypography.xs, weight: .medium))
                .foregroundStyle(palette.textSecondary)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(palette.bgElevated, in: Capsule())
    }

    private func friendlyDeviceTransport(_ raw: String?) -> String {
        let upper = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if upper.contains("SSH") { return L("已连接 · SSH", "Connected · SSH") }
        if upper.contains("USB") { return L("已连接 · USB", "Connected · USB") }
        if upper.contains("LAN") || upper.contains("WIFI") { return L("已连接 · Wi-Fi", "Connected · Wi-Fi") }
        if upper.contains("TAILSCALE") || upper.contains("TUNNEL") || upper.contains("RELAY") { return L("已连接 · 远程", "Connected · Remote") }
        return L("已连接", "Connected")
    }
}

private struct SearchThumbnailPreviewView: View {
    @Environment(\.miloPalette) private var palette
    let localPath: String?
    let remotePath: String?
    let fileName: String
    let isImage: Bool
    let badgeText: String

    @State private var loadedImage: NSImage? = nil

    var body: some View {
        ZStack(alignment: .topLeading) {
            if isImage, let img = loadedImage {
                Image(nsImage: img)
                    .resizable()
                    .scaledToFill()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipped()
            } else {
                ZStack {
                    LinearGradient(
                        colors: isImage
                            ? [palette.accent.opacity(0.22), palette.bgElevated]
                            : [palette.bgElevated, palette.bgSurface],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                    MiloIconView(isImage ? .IMAGE : .FILE, size: 22)
                        .foregroundStyle(isImage ? palette.accent : palette.textSecondary)
                }
            }

            if !badgeText.isEmpty {
                Text(badgeText)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(isImage && loadedImage != nil ? Color.white : palette.textPrimary)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(
                        isImage && loadedImage != nil ? Color.black.opacity(0.56) : palette.bgSurface.opacity(0.90),
                        in: Capsule()
                    )
                    .padding(6)
            }
        }
        .task(id: "\(localPath ?? "")|\(remotePath ?? "")") {
            guard isImage else { return }
            if let lp = localPath?.trimmingCharacters(in: .whitespacesAndNewlines), !lp.isEmpty {
                let normalized = lp.hasPrefix("file://") ? (URL(string: lp)?.path ?? lp) : lp
                if FileManager.default.fileExists(atPath: normalized), let img = NSImage(contentsOfFile: normalized) {
                    loadedImage = img
                    return
                }
            }
            if let rp = remotePath?.trimmingCharacters(in: .whitespacesAndNewlines), !rp.isEmpty {
                let att = ComposerAttachment(
                    id: "search_thumb_\(MiloAttachmentResolver.deterministicCacheKey(for: rp))",
                    kind: .IMAGE,
                    name: fileName.isEmpty ? "image.png" : fileName,
                    uriString: localPath,
                    remotePath: rp
                )
                let res = await MiloAttachmentResolver.shared.loadMediaThumbnail(for: att)
                if let img = res.image {
                    loadedImage = img
                }
            }
        }
    }
}

public struct WorkspaceSearchModalView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var query = ""
    @State private var category: SearchCategory = .ALL
    @State private var filters = SearchFilterOptions()
    @State private var showFilterPopover = false
    @State private var selectedIndex = 0
    @FocusState private var searchFocused: Bool

    public init(store: AppStore) {
        self.store = store
    }

    private struct FlattenedHit {
        let key: String
        let action: () -> Void
    }

    private func openImageHit(_ hit: SearchImageHit) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        let lp = hit.localPath?.trimmingCharacters(in: .whitespacesAndNewlines)
        let rp = hit.remotePath?.trimmingCharacters(in: .whitespacesAndNewlines)
        if (lp?.isEmpty == false) || (rp?.isEmpty == false) {
            store.setSearchModalOpen(false)
            store.globalLightboxAttachment = ComposerAttachment(
                id: hit.id,
                kind: .IMAGE,
                name: hit.fileName.isEmpty ? hit.title : hit.fileName,
                uriString: (lp?.isEmpty == false) ? lp : nil,
                remotePath: (rp?.isEmpty == false) ? rp : nil
            )
            return
        }
        if let sid = hit.sessionId {
            store.selectSession(sid, allowArchived: true)
        } else if let cid = hit.botConversationId {
            store.openBotConversation(cid, targetTopicId: hit.botTopicId, highlightBubbleId: hit.botBubbleId)
        } else {
            store.openDrawingStudioWithPrompt(hit.title)
        }
        store.setSearchModalOpen(false)
    }

    private func openDocumentHit(_ hit: SearchDocumentHit) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        let lp = hit.localPath?.trimmingCharacters(in: .whitespacesAndNewlines)
        let rp = hit.remotePath?.trimmingCharacters(in: .whitespacesAndNewlines)
        if (lp?.isEmpty == false) || (rp?.isEmpty == false) {
            store.setSearchModalOpen(false)
            store.globalLightboxAttachment = ComposerAttachment(
                id: hit.id,
                kind: .FILE,
                name: hit.title,
                uriString: (lp?.isEmpty == false) ? lp : nil,
                remotePath: (rp?.isEmpty == false) ? rp : nil
            )
            return
        }
        if let sid = hit.sessionId {
            store.selectSession(sid, allowArchived: true)
        } else if let cid = hit.botConversationId {
            store.openBotConversation(cid, targetTopicId: hit.botTopicId, highlightBubbleId: hit.botBubbleId)
        }
        store.setSearchModalOpen(false)
    }

    private func openSessionHit(_ sess: ChatSession) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            store.recordRecentSearch(trimmed)
            let titleMatches = sess.title.range(of: trimmed, options: [.caseInsensitive, .diacriticInsensitive]) != nil
            if !titleMatches {
                store.pendingInChatSearchQuery = trimmed
            }
        }
        store.selectSession(sess.id, allowArchived: true)
        store.setSearchModalOpen(false)
    }

    private func openBotContactHit(_ b: BotContact) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        store.openBotChat(b.id)
        store.setSearchModalOpen(false)
    }

    private func openBotMessageHit(_ hit: SearchBotMessageHit) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        store.openBotConversation(
            hit.conversationId,
            targetTopicId: hit.topicId ?? hit.sideChatId,
            highlightBubbleId: hit.bubbleId
        )
        store.setSearchModalOpen(false)
    }

    private func openProjectHit(_ p: ProjectItem) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        store.openProjectOverview(p.id, fromProjectsHub: false)
        store.setSearchModalOpen(false)
    }

    private func openTaskHit(_ t: ScheduledTaskItem) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        store.openScheduledTasks()
        store.setSearchModalOpen(false)
    }

    private func openMiniProgramHit(_ mp: MiniProgramItem) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        store.openMiniProgram(mp)
        store.setSearchModalOpen(false)
    }

    private func openToolHit(_ tool: SearchToolHit) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { store.recordRecentSearch(trimmed) }
        switch tool.kind {
        case .STUDIO:
            if let tile = tool.tile {
                store.openFeatureTile(tile)
            }
            store.setSearchModalOpen(false)
        case .PLUGIN:
            if let pl = tool.plugin {
                let willEnable = !pl.isEnabled
                store.togglePlugin(pl.id)
                store.showToast(
                    willEnable
                        ? L("已启用插件「\(tool.title)」", "Enabled \"\(tool.title)\"")
                        : L("已停用插件「\(tool.title)」", "Disabled \"\(tool.title)\"")
                )
            }
        }
    }

    private func buildFlattenedHits(res: WorkspaceSearchResult, isAll: Bool) -> [FlattenedHit] {
        var list: [FlattenedHit] = []
        let chatSlice = isAll ? Array(res.sessions.prefix(3)) : res.sessions
        for sess in chatSlice {
            list.append(FlattenedHit(key: "s_\(sess.id)") { openSessionHit(sess) })
        }
        let botSlice = isAll ? Array(res.bots.prefix(3)) : res.bots
        for b in botSlice {
            list.append(FlattenedHit(key: "b_\(b.id)") { openBotContactHit(b) })
        }
        let msgSlice = isAll ? Array(res.botMessages.prefix(3)) : res.botMessages
        for m in msgSlice {
            list.append(FlattenedHit(key: "bm_\(m.id)") { openBotMessageHit(m) })
        }
        let imgSlice = isAll ? Array(res.images.prefix(6)) : res.images
        for img in imgSlice {
            list.append(FlattenedHit(key: "img_\(img.id)") { openImageHit(img) })
        }
        let docSlice = isAll ? Array(res.documents.prefix(3)) : res.documents
        for doc in docSlice {
            list.append(FlattenedHit(key: "doc_\(doc.id)") { openDocumentHit(doc) })
        }
        let projSlice = isAll ? Array(res.projects.prefix(3)) : res.projects
        for p in projSlice {
            list.append(FlattenedHit(key: "p_\(p.id)") { openProjectHit(p) })
        }
        let taskSlice = isAll ? Array(res.scheduledTasks.prefix(3)) : res.scheduledTasks
        for t in taskSlice {
            list.append(FlattenedHit(key: "t_\(t.id)") { openTaskHit(t) })
        }
        let mpSlice = isAll ? Array(res.miniPrograms.prefix(3)) : res.miniPrograms
        for mp in mpSlice {
            list.append(FlattenedHit(key: "mp_\(mp.id)") { openMiniProgramHit(mp) })
        }
        let toolSlice = isAll ? Array(res.tools.prefix(4)) : res.tools
        for tool in toolSlice {
            list.append(FlattenedHit(key: "tool_\(tool.id)") { openToolHit(tool) })
        }
        return list
    }

    public var body: some View {
        let trimmedQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let isZeroQuery = trimmedQuery.isEmpty
        let res = store.searchWorkspace(query: trimmedQuery, category: category, filters: filters)
        let isAll = category == .ALL
        let allHits = isZeroQuery ? [] : buildFlattenedHits(res: res, isAll: isAll)
        let activeKey = allHits.indices.contains(selectedIndex) ? allHits[selectedIndex].key : nil

        VStack(spacing: 0) {
            // Minimalist search input header ("搜索" only, no subtitle or clutter)
            HStack(spacing: 10) {
                MiloIconView(.SEARCH, size: 16)
                    .foregroundStyle(palette.textMuted)
                TextField(L("搜索", "Search"), text: $query)
                    .textFieldStyle(.plain)
                    .focused($searchFocused)
                    .font(.system(size: MiloTypography.lg))
                    .onSubmit {
                        if !trimmedQuery.isEmpty {
                            store.recordRecentSearch(trimmedQuery)
                        }
                        if allHits.indices.contains(selectedIndex) {
                            allHits[selectedIndex].action()
                        }
                    }
                if !query.isEmpty {
                    MiloIconButton(icon: .CLOSE, size: 13, helpText: L("清空", "Clear")) {
                        query = ""
                    }
                }
                MiloIconButton(icon: .CLOSE, size: 14, helpText: L("关闭", "Close")) {
                    store.setSearchModalOpen(false)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            // 9-category scrollable pill bar + secondary filter button (visible when query non-empty)
            if !isZeroQuery {
                HStack(spacing: 8) {
                    if supportsFilterPopover(for: category) {
                        let hasActive = filters.hasActiveFilter(for: category)
                        Button {
                            showFilterPopover.toggle()
                        } label: {
                            ZStack(alignment: .topTrailing) {
                                MiloIconView(.LIST_FILTER, size: 15)
                                    .foregroundStyle(hasActive ? palette.accent : palette.textSecondary)
                                    .frame(width: 30, height: 28)
                                    .background(hasActive ? palette.accentSoft : palette.bgElevated, in: Capsule())
                                    .overlay(Capsule().stroke(hasActive ? palette.accent.opacity(0.45) : palette.border, lineWidth: 1))
                                if hasActive {
                                    Circle()
                                        .fill(palette.accent)
                                        .frame(width: 6, height: 6)
                                        .offset(x: 1, y: -1)
                                }
                            }
                        }
                        .buttonStyle(.miloPlain)
                        .help(L("筛选条件", "Filters"))
                        .popover(isPresented: $showFilterPopover, arrowEdge: .bottom) {
                            filterPopoverContent
                                .environment(\.miloPalette, palette)
                                .environment(\.miloLanguage, store.effectiveLanguage)
                                .miloPopoverChrome()
                        }
                    }

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(SearchCategory.allCases, id: \.self) { cat in
                                MiloPillButton(title: cat.label, isActive: category == cat) {
                                    category = cat
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
            }

            // Results or Zero-Query Discovery
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        if isZeroQuery {
                            zeroQueryDiscoveryContent
                        } else if res.isEmpty {
                            emptySearchStateView(trimmedQuery: trimmedQuery)
                        } else {
                            activeResultsContent(res: res, isAll: isAll, activeKey: activeKey)
                        }
                    }
                    .padding(16)
                }
                .onChange(of: selectedIndex) { _, nextIdx in
                    if allHits.indices.contains(nextIdx) {
                        proxy.scrollTo(allHits[nextIdx].key, anchor: .center)
                    }
                }
            }
        }
        .frame(width: 740, height: 560)
        .miloSheetChrome()
        .onAppear {
            selectedIndex = 0
            searchFocused = true
        }
        .onChange(of: query) { _, _ in selectedIndex = 0 }
        .onChange(of: category) { _, _ in selectedIndex = 0 }
        .onKeyPress(.downArrow) {
            guard !allHits.isEmpty else { return .ignored }
            selectedIndex = min(allHits.count - 1, selectedIndex + 1)
            return .handled
        }
        .onKeyPress(.upArrow) {
            guard !allHits.isEmpty else { return .ignored }
            selectedIndex = max(0, selectedIndex - 1)
            return .handled
        }
        .onKeyPress(.escape) {
            if showFilterPopover {
                showFilterPopover = false
            } else {
                store.setSearchModalOpen(false)
            }
            return .handled
        }
    }

    private func supportsFilterPopover(for cat: SearchCategory) -> Bool {
        switch cat {
        case .ALL, .CHATS, .BOTS, .IMAGES, .TOOLS: return true
        default: return false
        }
    }

    @ViewBuilder
    private var filterPopoverContent: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("筛选范围", "Filter Scope"))
                .font(.system(size: MiloTypography.sm, weight: .semibold))
                .foregroundStyle(palette.textSecondary)

            switch category {
            case .ALL, .CHATS:
                Button {
                    filters.includeArchivedChats.toggle()
                } label: {
                    HStack(spacing: 8) {
                        MiloIconView(filters.includeArchivedChats ? .CHECK : .ARCHIVE, size: 14)
                            .foregroundStyle(filters.includeArchivedChats ? palette.accent : palette.textMuted)
                        Text(L("包含已归档聊天", "Include Archived Chats"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textPrimary)
                        Spacer()
                    }
                    .padding(.horizontal, 10)
                    .frame(height: 32)
                    .background(filters.includeArchivedChats ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.miloPlain)

            case .BOTS:
                filterOptionRow(L("全部（队友 + 聊天记录）", "All (Teammates + Messages)"), selected: filters.botScope == .ALL) {
                    filters.botScope = .ALL
                }
                filterOptionRow(L("仅 Bot 队友", "Bot Teammates Only"), selected: filters.botScope == .CONTACTS_ONLY) {
                    filters.botScope = .CONTACTS_ONLY
                }
                filterOptionRow(L("仅聊天记录", "Chat Messages Only"), selected: filters.botScope == .MESSAGES_ONLY) {
                    filters.botScope = .MESSAGES_ONLY
                }

            case .IMAGES:
                filterOptionRow(L("全部图像", "All Images"), selected: filters.imageScope == .ALL) {
                    filters.imageScope = .ALL
                }
                filterOptionRow(L("仅 AI 绘画", "AI Drawing Only"), selected: filters.imageScope == .STUDIO_ONLY) {
                    filters.imageScope = .STUDIO_ONLY
                }
                filterOptionRow(L("仅对话图片", "Chat & Bot Images Only"), selected: filters.imageScope == .CONVERSATION_ONLY) {
                    filters.imageScope = .CONVERSATION_ONLY
                }

            case .TOOLS:
                filterOptionRow(L("全部（工具 + 插件）", "All (Studios + Plugins)"), selected: filters.toolScope == .ALL) {
                    filters.toolScope = .ALL
                }
                filterOptionRow(L("仅工具工作台", "Studios Only"), selected: filters.toolScope == .STUDIOS_ONLY) {
                    filters.toolScope = .STUDIOS_ONLY
                }
                filterOptionRow(L("仅已启用插件", "Enabled Plugins Only"), selected: filters.toolScope == .ENABLED_PLUGINS_ONLY) {
                    filters.toolScope = .ENABLED_PLUGINS_ONLY
                }

            default:
                EmptyView()
            }
        }
        .padding(12)
        .frame(width: 240)
    }

    @ViewBuilder
    private func filterOptionRow(_ title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            action()
            showFilterPopover = false
        } label: {
            HStack(spacing: 8) {
                MiloIconView(.CHECK, size: 13)
                    .foregroundStyle(selected ? palette.accent : Color.clear)
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: selected ? .semibold : .regular))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
            }
            .padding(.horizontal, 10)
            .frame(height: 32)
            .background(selected ? palette.accentSoft : Color.clear, in: RoundedRectangle(cornerRadius: 8))
        }
        .buttonStyle(.miloPlain)
    }

    @ViewBuilder
    private var zeroQueryDiscoveryContent: some View {
        let recents = store.recentSearches
        let recentMedia = store.recentMediaAndFiles(limit: 8)
        let recentChats = Array(store.searchWorkspace(query: "", category: .CHATS).sessions.prefix(5))

        if !recents.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(L("最近搜索", "Recent Searches"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textMuted)
                    Spacer()
                    Button {
                        store.clearRecentSearches()
                    } label: {
                        Text(L("清除", "Clear"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textMuted)
                    }
                    .buttonStyle(.miloPlain)
                }

                VStack(spacing: 4) {
                    ForEach(recents, id: \.self) { term in
                        HStack(spacing: 8) {
                            Button {
                                query = term
                            } label: {
                                HStack(spacing: 10) {
                                    MiloIconView(.CLOCK, size: 14)
                                        .foregroundStyle(palette.textMuted)
                                    Text(term)
                                        .font(.system(size: MiloTypography.base))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Spacer()
                                }
                                .frame(height: 36)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.miloPlain)

                            MiloIconButton(icon: .CLOSE, size: 12, helpText: L("移除", "Remove")) {
                                store.removeRecentSearch(term)
                            }
                        }
                        .padding(.horizontal, 10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9))
                    }
                }
            }
        }

        if !recentMedia.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text(L("最近的文件", "Recent Files"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textMuted)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(recentMedia) { item in
                            Button {
                                if let img = item.imageHit {
                                    openImageHit(img)
                                } else if let doc = item.documentHit {
                                    openDocumentHit(doc)
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 6) {
                                    SearchThumbnailPreviewView(
                                        localPath: item.localPath,
                                        remotePath: item.remotePath,
                                        fileName: item.title,
                                        isImage: item.isImage,
                                        badgeText: item.badge
                                    )
                                    .frame(width: 148, height: 96)
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                                            .stroke(palette.border, lineWidth: 1)
                                    )

                                    Text(item.title)
                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Text(item.subtitle)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                }
                                .frame(width: 148, alignment: .leading)
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                }
            }
        }

        if !recentChats.isEmpty {
            searchGroup(L("最近聊天", "Recent Chats")) {
                ForEach(recentChats) { sess in
                    searchResultRow(
                        icon: .CHAT,
                        title: sess.title,
                        subtitle: nil,
                        badge: sess.isArchived ? L("已归档", "Archived") : sess.modelName,
                        isHighlighted: false
                    ) {
                        openSessionHit(sess)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func activeResultsContent(res: WorkspaceSearchResult, isAll: Bool, activeKey: String?) -> some View {
        // 1. CHATS
        if !res.sessions.isEmpty {
            let slice = isAll ? Array(res.sessions.prefix(3)) : res.sessions
            searchGroup(
                L("聊天", "Chats"),
                showAllCount: isAll && res.sessions.count > 3 ? res.sessions.count : nil,
                onShowAll: { category = .CHATS }
            ) {
                ForEach(slice) { sess in
                    let key = "s_\(sess.id)"
                    searchResultRow(
                        icon: .CHAT,
                        title: sess.title,
                        subtitle: res.sessionSnippets[sess.id],
                        badge: sess.isArchived ? L("已归档", "Archived") : sess.modelName,
                        isHighlighted: activeKey == key
                    ) {
                        openSessionHit(sess)
                    }
                    .id(key)
                }
            }
        }

        // 2. BOTS (Teammates + Messages)
        if !res.bots.isEmpty || !res.botMessages.isEmpty {
            let botSlice = isAll ? Array(res.bots.prefix(3)) : res.bots
            let msgSlice = isAll ? Array(res.botMessages.prefix(3)) : res.botMessages

            if !botSlice.isEmpty {
                searchGroup(
                    L("Bot 队友", "Bot Teammates"),
                    showAllCount: isAll && (res.bots.count > 3 || res.botMessages.count > 3) ? (res.bots.count + res.botMessages.count) : nil,
                    onShowAll: { category = .BOTS }
                ) {
                    ForEach(botSlice) { b in
                        let key = "b_\(b.id)"
                        Button {
                            openBotContactHit(b)
                        } label: {
                            HStack(spacing: 10) {
                                BotAvatarView(style: b.avatarStyle, color: b.avatarColor, size: 28)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(b.name)
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Text("@\(b.handle)")
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                }
                                Spacer()
                                Text(b.roleTag)
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.textSecondary)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 3)
                                    .background(palette.bgSurface, in: Capsule())
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(activeKey == key ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(activeKey == key ? palette.accent : Color.clear, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                        .id(key)
                    }
                }
            }

            if !msgSlice.isEmpty {
                searchGroup(
                    L("Bot 聊天记录", "Bot Messages"),
                    showAllCount: isAll && botSlice.isEmpty && res.botMessages.count > 3 ? res.botMessages.count : nil,
                    onShowAll: { category = .BOTS }
                ) {
                    ForEach(msgSlice) { hit in
                        let key = "bm_\(hit.id)"
                        let scopeSuffix: String = {
                            if let tt = hit.topicTitle, !tt.isEmpty { return " · #\(tt)" }
                            if let st = hit.sideChatTitle, !st.isEmpty { return " · \(st)" }
                            return ""
                        }()
                        Button {
                            openBotMessageHit(hit)
                        } label: {
                            HStack(spacing: 10) {
                                if let bot = hit.speakerBot {
                                    BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 28)
                                } else {
                                    ZStack {
                                        Circle().fill(palette.accentSoft).frame(width: 28, height: 28)
                                        MiloIconView(.BOT, size: 14).foregroundStyle(palette.accent)
                                    }
                                }
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 6) {
                                        Text("\(hit.conversationTitle)\(scopeSuffix)")
                                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                                            .foregroundStyle(palette.textPrimary)
                                            .lineLimit(1)
                                        Spacer()
                                        Text(
                                            hit.createdAtMs > 0
                                                ? BotTimeFormat.formatEpochForSidebar(hit.createdAtMs)
                                                : MiloL10n.localize(hit.timestamp)
                                        )
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                    }
                                    Text("\(hit.senderName): \(hit.snippet)")
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textSecondary)
                                        .lineLimit(1)
                                }
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(activeKey == key ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(activeKey == key ? palette.accent : Color.clear, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                        .id(key)
                    }
                }
            }
        }

        // 3. IMAGES (Visual 3-column thumbnail grid)
        if !res.images.isEmpty {
            let imgSlice = isAll ? Array(res.images.prefix(6)) : res.images
            searchGroup(
                L("图像", "Images"),
                showAllCount: isAll && res.images.count > 6 ? res.images.count : nil,
                onShowAll: { category = .IMAGES }
            ) {
                let columns = [
                    GridItem(.flexible(), spacing: 10),
                    GridItem(.flexible(), spacing: 10),
                    GridItem(.flexible(), spacing: 10)
                ]
                LazyVGrid(columns: columns, spacing: 10) {
                    ForEach(imgSlice) { img in
                        let key = "img_\(img.id)"
                        let isHighlighted = activeKey == key
                        Button {
                            openImageHit(img)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                SearchThumbnailPreviewView(
                                    localPath: img.localPath,
                                    remotePath: img.remotePath,
                                    fileName: img.fileName,
                                    isImage: true,
                                    badgeText: img.source.label
                                )
                                .frame(height: 118)
                                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(img.title)
                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Text(img.subtitle)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                }
                                .padding(.horizontal, 4)
                                .padding(.bottom, 4)
                            }
                            .padding(5)
                            .background(isHighlighted ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(isHighlighted ? palette.accent : palette.border, lineWidth: 1)
                            )
                        }
                        .buttonStyle(.miloPlain)
                        .id(key)
                    }
                }
            }
        }

        // 4. DOCUMENTS
        if !res.documents.isEmpty {
            let slice = isAll ? Array(res.documents.prefix(3)) : res.documents
            searchGroup(
                L("文档", "Documents"),
                showAllCount: isAll && res.documents.count > 3 ? res.documents.count : nil,
                onShowAll: { category = .DOCUMENTS }
            ) {
                ForEach(slice) { doc in
                    let key = "doc_\(doc.id)"
                    searchResultRow(
                        icon: .FILE,
                        title: doc.title,
                        subtitle: doc.subtitle,
                        badge: doc.extensionBadge,
                        isHighlighted: activeKey == key
                    ) {
                        openDocumentHit(doc)
                    }
                    .id(key)
                }
            }
        }

        // 5. PROJECTS
        if !res.projects.isEmpty {
            let slice = isAll ? Array(res.projects.prefix(3)) : res.projects
            searchGroup(
                L("项目", "Projects"),
                showAllCount: isAll && res.projects.count > 3 ? res.projects.count : nil,
                onShowAll: { category = .PROJECTS }
            ) {
                ForEach(slice) { p in
                    let key = "p_\(p.id)"
                    searchResultRow(
                        icon: .FOLDER,
                        title: p.name,
                        subtitle: p.subtitle.isEmpty ? p.workspacePath : p.subtitle,
                        badge: p.branch,
                        accentHex: p.accentColor,
                        isHighlighted: activeKey == key
                    ) {
                        openProjectHit(p)
                    }
                    .id(key)
                }
            }
        }

        // 6. TASKS
        if !res.scheduledTasks.isEmpty {
            let slice = isAll ? Array(res.scheduledTasks.prefix(3)) : res.scheduledTasks
            searchGroup(
                L("任务", "Tasks"),
                showAllCount: isAll && res.scheduledTasks.count > 3 ? res.scheduledTasks.count : nil,
                onShowAll: { category = .TASKS }
            ) {
                ForEach(slice) { t in
                    let key = "t_\(t.id)"
                    searchResultRow(
                        icon: .CLOCK,
                        title: t.title,
                        subtitle: t.prompt,
                        badge: MiloL10n.localize(t.nextRunLabel),
                        isHighlighted: activeKey == key
                    ) {
                        openTaskHit(t)
                    }
                    .id(key)
                }
            }
        }

        // 7. MINI_PROGRAMS
        if !res.miniPrograms.isEmpty {
            let slice = isAll ? Array(res.miniPrograms.prefix(3)) : res.miniPrograms
            searchGroup(
                L("小程序", "Mini Apps"),
                showAllCount: isAll && res.miniPrograms.count > 3 ? res.miniPrograms.count : nil,
                onShowAll: { category = .MINI_PROGRAMS }
            ) {
                ForEach(slice) { mp in
                    let key = "mp_\(mp.id)"
                    searchResultRow(
                        icon: mp.icon.miloIcon,
                        title: localizedMiniProgramName(mp),
                        subtitle: localizedMiniProgramSummary(mp),
                        badge: localizedMiniProgramCategory(mp.category),
                        accentHex: mp.accentColor,
                        isHighlighted: activeKey == key
                    ) {
                        openMiniProgramHit(mp)
                    }
                    .id(key)
                }
            }
        }

        // 8. TOOLS (Studios + Plugins)
        if !res.tools.isEmpty {
            let slice = isAll ? Array(res.tools.prefix(4)) : res.tools
            searchGroup(
                L("工具", "Tools"),
                showAllCount: isAll && res.tools.count > 4 ? res.tools.count : nil,
                onShowAll: { category = .TOOLS }
            ) {
                ForEach(slice) { tool in
                    let key = "tool_\(tool.id)"
                    searchResultRow(
                        icon: tool.icon.miloIcon,
                        title: tool.title,
                        subtitle: tool.subtitle,
                        badge: tool.badge,
                        accentHex: tool.accentHex,
                        isHighlighted: activeKey == key
                    ) {
                        openToolHit(tool)
                    }
                    .id(key)
                }
            }
        }
    }

    @ViewBuilder
    private func emptySearchStateView(trimmedQuery: String) -> some View {
        let cta: (title: String, icon: MiloIcon, action: () -> Void)? = {
            switch category {
            case .IMAGES:
                return (L("用当前词去绘画", "Draw This Prompt"), .DRAWING, {
                    store.recordRecentSearch(trimmedQuery)
                    store.openDrawingStudioWithPrompt(trimmedQuery)
                    store.setSearchModalOpen(false)
                })
            case .BOTS:
                return (L("新建 Bot", "New Bot"), .BOT, {
                    store.openCreateBotPage()
                    store.setSearchModalOpen(false)
                })
            case .PROJECTS:
                return (L("新建项目", "New Project"), .FOLDER, {
                    store.openCreateProjectSheet()
                    store.setSearchModalOpen(false)
                })
            case .TASKS:
                return (L("新建定时任务", "New Task"), .CLOCK, {
                    store.openScheduleSheet()
                    store.setSearchModalOpen(false)
                })
            case .MINI_PROGRAMS:
                return (L("浏览全部小程序", "Browse Mini Apps"), .MINI_PROGRAM, {
                    store.selectDockItem(SeedData.corePanelId)
                    store.setActivePanelSection(PanelSection.miniPrograms.rawValue)
                    store.setSearchModalOpen(false)
                })
            case .TOOLS:
                return (L("打开插件市场", "Open Plugins"), .PLUGIN, {
                    store.selectDockItem(SeedData.corePanelId)
                    store.setActivePanelSection(PanelSection.plugins.rawValue)
                    store.setSearchModalOpen(false)
                })
            case .ALL, .CHATS:
                return (L("新建对话", "New Chat"), .NEW_CHAT, {
                    store.openOrReuseBlankStandaloneSession()
                    store.setSearchModalOpen(false)
                })
            case .DOCUMENTS:
                return nil
            }
        }()

        VStack(spacing: 12) {
            MiloIconView(.SEARCH, size: 28)
                .foregroundStyle(palette.textMuted)
            Text(L("未找到匹配的\(category == .ALL ? "结果" : category.label)", "No matching \(category == .ALL ? "results" : category.label.lowercased())"))
                .font(.system(size: MiloTypography.base, weight: .medium))
                .foregroundStyle(palette.textSecondary)

            if let cta {
                MiloPillButton(title: cta.title, icon: cta.icon, isActive: true) {
                    cta.action()
                }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 64)
    }

    @ViewBuilder
    private func searchGroup<Content: View>(
        _ title: String,
        showAllCount: Int? = nil,
        onShowAll: (() -> Void)? = nil,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textMuted)
                Spacer()
                if let count = showAllCount, let onShowAll {
                    Button(action: onShowAll) {
                        HStack(spacing: 3) {
                            Text(L("全部 (\(count))", "All (\(count))"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                            MiloIconView(.CHEVRON_RIGHT, size: 12)
                        }
                        .foregroundStyle(palette.accent)
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            content()
        }
    }

    @ViewBuilder
    private func searchResultRow(
        icon: MiloIcon,
        title: String,
        subtitle: String?,
        badge: String,
        accentHex: String? = nil,
        isHighlighted: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .fill(accentHex.map { Color(hex: $0).opacity(0.16) } ?? palette.bgSurface)
                        .frame(width: 28, height: 28)
                    MiloIconView(icon, size: 14)
                        .foregroundStyle(accentHex.map { Color(hex: $0) } ?? palette.textSecondary)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    if let sub = subtitle?.trimmingCharacters(in: .whitespacesAndNewlines), !sub.isEmpty {
                        Text(sub)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                if !badge.isEmpty {
                    Text(badge)
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(palette.bgSurface, in: Capsule())
                        .lineLimit(1)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(isHighlighted ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(isHighlighted ? palette.accent : Color.clear, lineWidth: 1))
        }
        .buttonStyle(.miloPlain)
    }
}

public struct MiloQRCodeCanvasView: View {
    public let text: String
    public var size: CGFloat = 176

    public init(text: String, size: CGFloat = 176) {
        self.text = text
        self.size = size
    }

    private static func makeCrispQRImage(text: String) -> CGImage? {
        guard let encoded = NativeComputeKernel.encodeQRMatrix(text) else { return nil }
        let quiet = 4
        let side = encoded.size
        let total = side + quiet * 2
        var pixels = [UInt8](repeating: 255, count: total * total)
        for y in 0..<side {
            let rowDst = (y + quiet) * total + quiet
            let rowSrc = y * side
            for x in 0..<side {
                if encoded.modules[rowSrc + x] != 0 {
                    pixels[rowDst + x] = 0
                }
            }
        }
        guard let provider = CGDataProvider(data: Data(pixels) as CFData) else { return nil }
        return CGImage(
            width: total,
            height: total,
            bitsPerComponent: 8,
            bitsPerPixel: 8,
            bytesPerRow: total,
            space: CGColorSpaceCreateDeviceGray(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue),
            provider: provider,
            decode: nil,
            shouldInterpolate: false,
            intent: .defaultIntent
        )
    }

    public var body: some View {
        let qrImage = Self.makeCrispQRImage(text: text)
        ZStack {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(Color.white)
            if let qrImage {
                Image(decorative: qrImage, scale: 1.0)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .padding(6)
            } else {
                Text(L("加载中…", "Loading…"))
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(Color.gray)
            }
        }
        .frame(width: size, height: size)
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(Color.black.opacity(0.08), lineWidth: 1))
    }
}

public struct PairHostModalView: View {
    public enum Mode: Hashable {
        case phone
        case remote
    }

    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public var onClose: (() -> Void)? = nil

    @State private var mode: Mode
    @State private var name = ""
    @State private var endpoint = ""
    @State private var isPairing = false
    @State private var pairingTask: Task<Void, Never>?
    @State private var offerURI: String = ""

    public init(store: AppStore, initialTab: Mode = .phone, onClose: (() -> Void)? = nil) {
        self.store = store
        self.onClose = onClose
        _mode = State(initialValue: initialTab)
    }

    private func closeModal() {
        if let onClose {
            onClose()
        } else {
            store.setPairHostModalOpen(false)
        }
    }

    public var body: some View {
        let canPair = !endpoint.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !isPairing
        let effectiveOffer = offerURI.isEmpty ? store.livePairingOfferURI : offerURI
        let hasWifi = !store.hostLANEndpoints.isEmpty
        let hasRemote = (!store.liveTunnelURL.isEmpty && store.liveTunnelStatus == "running") || !store.liveTailscaleEndpoints.isEmpty || !store.liveRelayURL.isEmpty

        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text(mode == .phone ? L("连接手机", "Pair Phone") : L("连接其他电脑", "Connect Another Computer"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                HStack(spacing: 4) {
                    MiloPillButton(title: L("连接手机", "Phone"), isActive: mode == .phone) { mode = .phone }
                    MiloPillButton(title: L("其他电脑", "Remote Host"), isActive: mode == .remote) { mode = .remote }
                }
                MiloIconButton(icon: .CLOSE, size: 14) { closeModal() }
            }

            if mode == .phone {
                HStack(alignment: .center, spacing: 18) {
                    MiloQRCodeCanvasView(text: effectiveOffer, size: 176)
                    VStack(alignment: .leading, spacing: 12) {
                        Text(L("扫码连接手机", "Scan with Phone"))
                            .font(.system(size: MiloTypography.lg, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)

                        HStack(spacing: 8) {
                            HStack(spacing: 5) {
                                Circle().fill(hasWifi ? Color(hex: "#10B981") : palette.textMuted.opacity(0.45)).frame(width: 7, height: 7)
                                Text("Wi-Fi").font(.system(size: MiloTypography.xs, weight: .medium))
                            }
                            .padding(.horizontal, 9).padding(.vertical, 4)
                            .background(palette.bgSurface, in: Capsule())

                            HStack(spacing: 5) {
                                Circle().fill(hasRemote ? Color(hex: "#10B981") : palette.textMuted.opacity(0.45)).frame(width: 7, height: 7)
                                Text(hasRemote ? L("远程", "Remote") : L("远程未开", "Remote Off")).font(.system(size: MiloTypography.xs, weight: .medium))
                            }
                            .padding(.horizontal, 9).padding(.vertical, 4)
                            .background(palette.bgSurface, in: Capsule())
                        }

                        HStack(spacing: 8) {
                            if !effectiveOffer.isEmpty {
                                MiloPillButton(title: L("复制链接", "Copy Link"), icon: .COPY, isActive: true) {
                                    NSPasteboard.general.clearContents()
                                    NSPasteboard.general.setString(effectiveOffer, forType: .string)
                                    store.showToast(L("已复制连接链接", "Pairing link copied"))
                                }
                            }
                            MiloPillButton(title: L("刷新二维码", "Refresh QR"), icon: .REFRESH) {
                                Task { @MainActor in
                                    if let info = await store.refreshPairingOffer(rotate: true) {
                                        offerURI = info.offerUri ?? store.livePairingOfferURI
                                        store.showToast(L("已刷新二维码", "QR code refreshed"))
                                    }
                                }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    TextField(L("粘贴连接链接或输入电脑地址（IP / Tailscale）", "Paste pairing link or host address (IP / Tailscale)"), text: $endpoint)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base, design: .monospaced))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(palette.border, lineWidth: 1))

                    TextField(L("名称（可选）", "Name (optional)"), text: $name)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(palette.border, lineWidth: 1))
                }

                HStack {
                    Spacer()
                    Button(L("取消", "Cancel")) { closeModal() }
                        .buttonStyle(.miloPlain)
                        .padding(.horizontal, 14)
                        .frame(height: 36)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                    Button(isPairing ? L("连接中…", "Connecting…") : L("连接", "Connect")) {
                        guard canPair else { return }
                        isPairing = true
                        pairingTask = Task { @MainActor in
                            let res = await store.pairWithRemoteHost(endpoint: endpoint, customName: name)
                            isPairing = false
                            guard !Task.isCancelled else { return }
                            store.showToast(res.message)
                            if res.ok { closeModal() }
                        }
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 16)
                    .frame(height: 36)
                    .background(palette.textPrimary.opacity(canPair ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 10))
                    .disabled(!canPair)
                }
            }
        }
        .padding(20)
        .frame(width: 480)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            closeModal()
            return .handled
        }
        .onDisappear { pairingTask?.cancel() }
        .task(id: mode) {
            guard mode == .phone else { return }
            if let info = await store.refreshPairingOffer(rotate: false) {
                offerURI = info.offerUri ?? ""
            }
        }
    }
}

public struct PendingDeviceApprovalOverlay: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    public init(store: AppStore) {
        self.store = store
    }

    public var body: some View {
        let pending = store.livePairedDevices.filter { $0.status == "PENDING" }
        if !pending.isEmpty {
            VStack(alignment: .trailing, spacing: 8) {
                ForEach(pending) { dev in
                    HStack(spacing: 12) {
                        MiloIconView(.DEVICES, size: 17)
                            .foregroundStyle(palette.warning)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("\(dev.deviceName) 请求连接", "\(dev.deviceName) wants to connect"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            if let fp = dev.safetyFingerprint, !fp.isEmpty {
                                Text(L("安全码 \(fp)", "Safety Code \(fp)"))
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(palette.textSecondary)
                            }
                        }
                        MiloPillButton(title: L("拒绝", "Deny")) {
                            Task { @MainActor in
                                let ok = await store.revokePairedDevice(deviceId: dev.deviceId)
                                store.showToast(ok ? L("已拒绝「\(dev.deviceName)」", "Denied \"\(dev.deviceName)\"") : L("操作失败", "Action failed"))
                            }
                        }
                        MiloPillButton(title: L("允许", "Allow"), icon: .CHECK, isActive: true) {
                            Task { @MainActor in
                                let ok = await store.approvePairedDevice(idOrCode: dev.deviceId)
                                store.showToast(ok ? L("已允许「\(dev.deviceName)」连接", "Allowed \"\(dev.deviceName)\"") : L("操作失败", "Action failed"))
                            }
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 11)
                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(palette.warning.opacity(0.55), lineWidth: 1)
                    )
                    .shadow(color: Color.black.opacity(0.22), radius: 14, y: 5)
                }
            }
            .padding(.top, 58)
            .padding(.trailing, 20)
        }
    }
}

public struct ToastOverlayView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    public init(store: AppStore) {
        self.store = store
    }

    public var body: some View {
        VStack(alignment: .trailing, spacing: 8) {
            ForEach(store.toasts) { toast in
                Text(toast.message)
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .shadow(color: Color.black.opacity(0.25), radius: 12, y: 4)
            }
        }
        .padding(.top, 58)
        .padding(.trailing, 20)
        .allowsHitTesting(false)
    }
}
