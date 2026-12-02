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
            (.SUBSCRIPTIONS, L("CLI 订阅与通道", "Subscriptions & APIs"), .USAGE),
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
                if state.appLanguage == .SYSTEM {
                    Text(L("已开启跟随系统，当前语言：\(store.effectiveLanguage.displayName)", "Following system language: \(store.effectiveLanguage.displayName)"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 10)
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
                if state.themeMode == .SYSTEM {
                    Text(L("已开启跟随系统，当前系统外观：\(store.effectiveIsDark ? "深色" : "浅色")", "Following system appearance: \(store.effectiveIsDark ? "Dark" : "Light")"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 10)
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
                            Text(L("未读圆点、推理状态、下划线链接与发送气泡会同步切换。", "Unread dots, reasoning badges, links, and message bubbles update together."))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textPrimary)
                            Spacer(minLength: 10)
                            let needBorder = MiloColorMath.bubbleNeedsContrastOutline(
                                bubbleHex: palette.userBubbleHex,
                                canvasHex: palette.isDark ? "#0E0E11" : "#FFFFFF"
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
                Text(L("多订阅、API 密钥与本地模型", "Subscriptions, API Keys & Local Models")).font(.system(size: MiloTypography.base, weight: .semibold))
                Spacer()
                MiloPillButton(title: L("自定义 OpenAI 兼容", "Custom OpenAI-Compatible")) {
                    expandedConfigProvider = (expandedConfigProvider == "Custom") ? nil : "Custom"
                    let cfg = store.providerConfigs["Custom"]
                    providerApiKeyDraft = ""
                    providerBaseUrlDraft = cfg?.baseUrl ?? "https://api.openai.com/v1"
                    providerDefaultModelDraft = cfg?.defaultModel ?? ""
                    providerModelsDraft = cfg?.customModels.joined(separator: ", ") ?? ""
                }
                MiloPillButton(title: L("刷新检测", "Refresh"), icon: .REFRESH) {
                    let cnt = store.refreshHostSubscriptions()
                    store.showToast(L("已触发本机探测（\(cnt) 个通道已启用）", "Host probe triggered (\(cnt) enabled)"))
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
                                        let plan = MiloL10n.localize(sub.planLabel)
                                        let detail = MiloL10n.localize(sub.authDetail)
                                        let reset = MiloL10n.localize(sub.windowResetLabel)
                                        if sub.authenticated && !sub.quotaWindows.isEmpty {
                                            return detail.isEmpty ? plan : "\(plan) · \(detail)"
                                        }
                                        let extraDetail = (detail.isEmpty || detail == reset) ? "" : " · \(detail)"
                                        return "\(plan) · \(reset)\(extraDetail)"
                                    }()
                                    Text(subLine)
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(sub.authenticated ? palette.textSecondary : palette.warning)
                                }
                                Spacer()
                                Text(
                                    !sub.authenticated
                                        ? L("未登录", "Signed Out")
                                        : (!sub.isEnabled
                                            ? L("已停用", "Disabled")
                                            : (sub.hasQuotaWindow ? L("余量 \(sub.windowRemainingPercent)%", "\(sub.windowRemainingPercent)% left") : L("按需", "On-Demand")))
                                )
                                    .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                                    .foregroundStyle(
                                        !sub.authenticated || !sub.isEnabled
                                            ? palette.textMuted
                                            : (sub.hasQuotaWindow && sub.windowRemainingPercent <= 20 ? palette.danger : palette.accent)
                                    )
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
                                    VStack(alignment: .leading, spacing: 8) {
                                        ForEach(sub.quotaWindows) { win in
                                            let winColor: Color = sub.isEnabled
                                                ? (win.remainingPercent <= 20 ? palette.danger : (win.remainingPercent <= 45 ? palette.warning : palette.accent))
                                                : palette.textMuted
                                            VStack(alignment: .leading, spacing: 4) {
                                                HStack(spacing: 8) {
                                                    Text(MiloL10n.localize(win.label))
                                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                                        .foregroundStyle(palette.textSecondary)
                                                    Spacer()
                                                    if !win.resetLabel.isEmpty {
                                                        Text(MiloL10n.localize(win.resetLabel))
                                                            .font(.system(size: MiloTypography.xs))
                                                            .foregroundStyle(palette.textMuted)
                                                    }
                                                    Text("\(win.remainingPercent)%")
                                                        .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                                        .foregroundStyle(winColor)
                                                }
                                                MiloProgressBar(
                                                    fraction: sub.isEnabled ? Double(max(0, min(100, win.remainingPercent))) / 100.0 : 0,
                                                    height: 5,
                                                    trackColor: palette.bgElevated,
                                                    fillStyle: AnyShapeStyle(winColor)
                                                )
                                            }
                                        }
                                    }
                                    .padding(.leading, 26)
                                } else {
                                    MiloProgressBar(
                                        fraction: sub.isEnabled ? Double(sub.windowRemainingPercent) / 100.0 : 0,
                                        height: 4,
                                        trackColor: palette.bgElevated,
                                        fillStyle: AnyShapeStyle(
                                            sub.isEnabled
                                                ? (sub.windowRemainingPercent <= 20 ? palette.danger : (sub.windowRemainingPercent <= 45 ? palette.warning : palette.accent))
                                                : palette.textMuted
                                        )
                                    )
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
                        BotAvatarView(style: .WISE_OWL, color: "#171922", size: 42)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("Milo Desktop · 原生 Swift 6 + SwiftUI", "Milo Desktop · Native Swift 6 + SwiftUI"))
                                .font(.system(size: MiloTypography.lg, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Text(L(
                                "版本 v2.35.2 (Build 73)\(store.isDaemonConnected ? " · milod 在线" : " · 等待守护进程")",
                                "Version v2.35.2 (Build 73)\(store.isDaemonConnected ? " · milod online" : " · waiting for daemon")"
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

public struct WorkspaceSearchModalView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var query = ""
    @State private var category: SearchCategory = .ALL
    @State private var selectedIndex = 0
    @FocusState private var searchFocused: Bool

    public init(store: AppStore) {
        self.store = store
    }

    private struct FlattenedHit {
        let key: String
        let action: () -> Void
    }

    public var body: some View {
        let res = store.searchWorkspace(query: query, category: category)
        let sessionHits = res.sessions.map { sess in
            FlattenedHit(key: "s_\(sess.id)") {
                store.selectSession(sess.id, allowArchived: true)
                store.setSearchModalOpen(false)
            }
        }
        let projectHits = res.projects.map { p in
            FlattenedHit(key: "p_\(p.id)") {
                store.openProjectOverview(p.id, fromProjectsHub: false)
                store.setSearchModalOpen(false)
            }
        }
        let botHits = res.bots.map { b in
            FlattenedHit(key: "b_\(b.id)") {
                store.openBotChat(b.id)
                store.setSearchModalOpen(false)
            }
        }
        let taskHits = res.scheduledTasks.map { t in
            FlattenedHit(key: "t_\(t.id)") {
                store.openScheduledTasks()
                store.setSearchModalOpen(false)
            }
        }
        let allHits = sessionHits + projectHits + botHits + taskHits
        let activeKey = allHits.indices.contains(selectedIndex) ? allHits[selectedIndex].key : nil

        VStack(spacing: 0) {
            HStack(spacing: 10) {
                MiloIconView(.SEARCH, size: 16)
                    .foregroundStyle(palette.textMuted)
                TextField(L("全局检索项目、对话、Bot 队友与定时任务…", "Search projects, chats, Bots, and scheduled tasks…"), text: $query)
                    .textFieldStyle(.plain)
                    .focused($searchFocused)
                    .font(.system(size: MiloTypography.lg))
                    .onSubmit {
                        if allHits.indices.contains(selectedIndex) {
                            allHits[selectedIndex].action()
                        }
                    }
                if !query.isEmpty {
                    MiloIconButton(icon: .CLOSE, size: 13, helpText: L("清空关键词", "Clear query")) {
                        query = ""
                    }
                }
                MiloIconButton(icon: .CLOSE, size: 14) { store.setSearchModalOpen(false) }
            }
            .padding(16)
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            HStack(spacing: 6) {
                ForEach([
                    (SearchCategory.ALL, L("全部", "All")),
                    (.SESSIONS, L("对话", "Chats")),
                    (.PROJECTS, L("项目", "Projects")),
                    (.BOTS, "Bot"),
                    (.SCHEDULED_TASKS, L("定时任务", "Scheduled"))
                ], id: \.0) { cat, title in
                    MiloPillButton(title: title, isActive: category == cat) { category = cat }
                }
                Spacer()
                if !allHits.isEmpty {
                    Text(L("↑↓ 选择 · ⏎ 打开 · Esc 关闭", "↑↓ Navigate · ⏎ Open · Esc Close"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if allHits.isEmpty {
                            VStack(spacing: 8) {
                                MiloIconView(.SEARCH, size: 26)
                                    .foregroundStyle(palette.textMuted)
                                Text(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                    ? L("输入关键词以全局定位项目、对话或助手", "Type keywords to search projects, chats, or Bots")
                                    : L("未找到匹配的记录", "No matching results"))
                                    .font(.system(size: MiloTypography.base, weight: .medium))
                                    .foregroundStyle(palette.textSecondary)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 64)
                        } else {
                            if !res.sessions.isEmpty {
                                searchGroup(L("会话线程", "Threads")) {
                                    ForEach(res.sessions) { sess in
                                        let key = "s_\(sess.id)"
                                        searchResultRow(sess.title, badge: sess.isArchived ? L("已归档", "Archived") : sess.modelName, isHighlighted: activeKey == key) {
                                            store.selectSession(sess.id, allowArchived: true)
                                            store.setSearchModalOpen(false)
                                        }
                                        .id(key)
                                    }
                                }
                            }
                            if !res.projects.isEmpty {
                                searchGroup(L("项目", "Projects")) {
                                    ForEach(res.projects) { p in
                                        let key = "p_\(p.id)"
                                        searchResultRow(p.name, badge: p.branch, isHighlighted: activeKey == key) {
                                            store.openProjectOverview(p.id, fromProjectsHub: false)
                                            store.setSearchModalOpen(false)
                                        }
                                        .id(key)
                                    }
                                }
                            }
                            if !res.bots.isEmpty {
                                searchGroup(L("Bot 队友", "Bots")) {
                                    ForEach(res.bots) { b in
                                        let key = "b_\(b.id)"
                                        Button {
                                            store.openBotChat(b.id)
                                            store.setSearchModalOpen(false)
                                        } label: {
                                            HStack(spacing: 10) {
                                                BotAvatarView(style: b.avatarStyle, color: b.avatarColor, size: 26)
                                                Text(b.name)
                                                    .font(.system(size: MiloTypography.base, weight: .medium))
                                                    .foregroundStyle(palette.textPrimary)
                                                Spacer()
                                                Text(b.roleTag)
                                                    .font(.system(size: MiloTypography.sm))
                                                    .foregroundStyle(palette.textSecondary)
                                            }
                                            .padding(.horizontal, 12)
                                            .frame(height: 40)
                                            .background(activeKey == key ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10))
                                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(activeKey == key ? palette.accent : Color.clear, lineWidth: 1))
                                        }
                                        .buttonStyle(.miloPlain)
                                        .id(key)
                                    }
                                }
                            }
                            if !res.scheduledTasks.isEmpty {
                                searchGroup(L("定时任务", "Scheduled Tasks")) {
                                    ForEach(res.scheduledTasks) { t in
                                        let key = "t_\(t.id)"
                                        searchResultRow(t.title, badge: MiloL10n.localize(t.nextRunLabel), isHighlighted: activeKey == key) {
                                            store.openScheduledTasks()
                                            store.setSearchModalOpen(false)
                                        }
                                        .id(key)
                                    }
                                }
                            }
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
        .frame(width: 680, height: 500)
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
            store.setSearchModalOpen(false)
            return .handled
        }
    }

    @ViewBuilder
    private func searchGroup<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title)
                .font(.system(size: MiloTypography.sm, weight: .semibold))
                .foregroundStyle(palette.textMuted)
            content()
        }
    }

    @ViewBuilder
    private func searchResultRow(_ title: String, badge: String, isHighlighted: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).font(.system(size: MiloTypography.base, weight: .medium)).foregroundStyle(palette.textPrimary)
                Spacer()
                Text(badge).font(.system(size: MiloTypography.sm)).foregroundStyle(palette.textSecondary)
            }
            .padding(.horizontal, 12)
            .frame(height: 38)
            .background(isHighlighted ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 9))
            .overlay(RoundedRectangle(cornerRadius: 9).stroke(isHighlighted ? palette.accent : Color.clear, lineWidth: 1))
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
